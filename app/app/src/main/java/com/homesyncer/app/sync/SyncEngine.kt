package com.homesyncer.app.sync

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import com.homesyncer.app.DefaultServers
import com.homesyncer.app.data.AppDatabase
import com.homesyncer.app.data.PendingUploadEntity
import com.homesyncer.app.data.ServerStateEntity
import com.homesyncer.app.data.SyncedMediaEntity
import com.homesyncer.app.network.ApiException
import com.homesyncer.app.network.HomeSyncerApi
import com.homesyncer.app.recovery.IconHider
import com.homesyncer.app.tor.TorLease
import com.homesyncer.app.tor.TorManager
import com.homesyncer.app.tor.TorUnavailableException
import com.homesyncer.app.util.ServerUrl
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class SyncOutcome { SUCCESS, RETRY }

private data class UploadBatchResult(val outcome: SyncOutcome, val error: String? = null)

class SyncEngine(
    context: Context,
    private val db: AppDatabase
) {
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver
    // Cap continuous upload work per run so the phone has a cool-down window.
    private val deadlineBudgetNanos = 3L * 60 * 1_000_000_000

    /**
     * Serialises runs in the app process. WorkManager may cancel and replace a
     * worker while a blocking HTTP call is still in flight; the mutex ensures the
     * replacement waits and sees the persisted device_id instead of registering
     * a second device for the same phone.
     */
    suspend fun run(): SyncOutcome = runMutex.withLock { runLocked() }

    private suspend fun runLocked(): SyncOutcome {
        val server = db.serverDao().getActive() ?: return SyncOutcome.SUCCESS
        val url = server.url
        var state = db.serverStateDao().get(url)
            ?: ServerStateEntity(serverUrl = url).also { db.serverStateDao().upsert(it) }
        if (state.revoked) return SyncOutcome.SUCCESS
        val torLease: TorLease? = if (ServerUrl.isOnion(url)) {
            try {
                TorManager.acquire(appContext)
            } catch (e: CancellationException) {
                throw e
            } catch (e: TorUnavailableException) {
                Log.w(TAG, "tor_unavailable url=$url message=${e.message}")
                markError(url, SyncErrors.TOR_UNAVAILABLE)
                return SyncOutcome.RETRY
            }
        } else {
            null
        }
        val api = HomeSyncerApi(url)

        return try {
            if (state.deviceId == null) {
                val peerUrl = DefaultServers.peer(url)
                val peerState = peerUrl?.let { db.serverStateDao().get(it) }
                if (peerState != null && peerState.deviceId != null && !peerState.revoked) {
                    state = state.copy(
                        deviceId = peerState.deviceId,
                        deviceName = peerState.deviceName
                    )
                    db.serverStateDao().upsert(state)
                    Log.i(
                        TAG,
                        "device_inherited device_id=${peerState.deviceId} url=$url from=$peerUrl"
                    )
                }
            }
            if (state.deviceId == null) {
                val device = api.register(deviceName())
                state = state.copy(
                    deviceId = device.id,
                    deviceName = device.name,
                    revoked = false,
                    paused = false,
                    rulePhoto = device.syncRules?.photo ?: state.rulePhoto,
                    ruleVideo = device.syncRules?.video ?: state.ruleVideo,
                    ruleAudio = device.syncRules?.audio ?: state.ruleAudio,
                    lastError = null
                )
                // Persist the returned id even if this worker was just replaced,
                // so the waiting replacement cannot register the phone twice.
                withContext(NonCancellable) {
                    db.serverStateDao().upsert(state)
                }
                Log.i(TAG, "device_registered device_id=${device.id} url=$url")
            }
            val deviceId = state.deviceId ?: return SyncOutcome.RETRY

            val hidden = IconHider.isHidden(appContext)
            val checkin = api.checkin(deviceId, hidden, state.paused)
            state = state.copy(
                deviceName = checkin.device.name,
                paused = checkin.device.paused,
                revoked = false,
                rulePhoto = checkin.syncRules.photo,
                ruleVideo = checkin.syncRules.video,
                ruleAudio = checkin.syncRules.audio,
                lastCheckinAt = System.currentTimeMillis(),
                lastError = null
            )
            db.serverStateDao().upsert(state)

            var forceRescan = false
            for (command in checkin.commands) {
                when (command.type) {
                    "rescan" -> {
                        forceRescan = true
                        db.syncedMediaDao().deleteByServer(url)
                    }
                    "pause" -> {
                        state = state.copy(paused = true)
                        db.serverStateDao().upsert(state)
                    }
                    "resume" -> {
                        state = state.copy(paused = false)
                        db.serverStateDao().upsert(state)
                    }
                    "unhide" -> {
                        if (!IconHider.setHidden(appContext, false)) {
                            Log.w(TAG, "unhide_failed url=$url")
                        }
                    }
                    "forget" -> {
                        revokeLocal(url)
                        return SyncOutcome.SUCCESS
                    }
                }
                api.ackCommand(deviceId, command.id)
                Log.i(TAG, "command_executed type=${command.type} id=${command.id} device_id=$deviceId")
            }
            if (forceRescan) Log.i(TAG, "rescan_requested url=$url")

            for (action in checkin.actions) {
                try {
                    if (!RemoteActionNotifications.hasPermission(appContext)) {
                        api.updateRemoteActionStatus(
                            deviceId,
                            action.id,
                            "blocked",
                            "notifications disabled"
                        )
                        continue
                    }
                    try {
                        RemoteActionNotifications.post(appContext, url, deviceId, action)
                    } catch (e: SecurityException) {
                        api.updateRemoteActionStatus(
                            deviceId,
                            action.id,
                            "blocked",
                            "notifications disabled"
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(
                        TAG,
                        "remote_action_notify_failed id=${action.id} type=${action.type} message=${e.message}"
                    )
                }
            }

            if (state.paused) {
                Log.i(TAG, "sync_paused url=$url")
                return SyncOutcome.SUCCESS
            }

            val scanError = scanMedia(url, state)
            val upload = uploadPending(api, url, deviceId, state)
            val error = upload.error ?: scanError
            if (error != null) {
                markError(url, error)
                return if (upload.outcome == SyncOutcome.RETRY) {
                    SyncOutcome.RETRY
                } else {
                    SyncOutcome.SUCCESS
                }
            }
            if (upload.outcome == SyncOutcome.SUCCESS) {
                val latest = db.serverStateDao().get(url)
                if (latest != null && !latest.revoked) {
                    db.serverStateDao().upsert(
                        latest.copy(
                            lastSyncAt = System.currentTimeMillis(),
                            lastError = null
                        )
                    )
                }
            }
            upload.outcome
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            when {
                e.code == 403 -> {
                    revokeLocal(url)
                    Log.i(TAG, "device_revoked_by_server url=$url")
                    SyncOutcome.SUCCESS
                }
                SyncErrors.isDeviceNotFound(e) -> {
                    val latest = db.serverStateDao().get(url) ?: state
                    db.serverStateDao().upsert(latest.copy(deviceId = null, lastError = null))
                    Log.w(TAG, "device_missing_register_again url=$url")
                    SyncOutcome.RETRY
                }
                else -> {
                    val message = SyncErrors.httpFailureMessage(e)
                    Log.w(
                        TAG,
                        "api_error code=${e.code} malformed=${e.malformed} url=$url detail=${e.detail.take(160)}"
                    )
                    markError(url, message)
                    if (SyncErrors.isRetryable(e)) SyncOutcome.RETRY else SyncOutcome.SUCCESS
                }
            }
        } catch (e: IOException) {
            Log.w(TAG, "network_error url=$url message=${e.message}")
            markError(url, SyncErrors.UNREACHABLE)
            SyncOutcome.RETRY
        } catch (e: Exception) {
            Log.e(TAG, "sync_error url=$url", e)
            markError(url, SyncErrors.UNEXPECTED)
            SyncOutcome.RETRY
        } finally {
            torLease?.close()
        }
    }

    /** Returns a user-visible error when any media type failed to scan, else null. */
    private suspend fun scanMedia(serverUrl: String, state: ServerStateEntity): String? {
        var scanError: String? = null
        for (mediaType in listOf("photo", "video", "audio")) {
            if (!ruleEnabled(state, mediaType)) continue
            if (!MediaPermissions.canRead(appContext, mediaType)) {
                Log.i(TAG, "scan_skipped_permission type=$mediaType")
                continue
            }
            val items = try {
                MediaScanner.scan(appContext, mediaType)
            } catch (e: SecurityException) {
                Log.w(TAG, "scan_permission_lost type=$mediaType message=${e.message}")
                scanError = SyncErrors.MEDIA_ACCESS_OFF
                continue
            } catch (e: Exception) {
                Log.w(TAG, "scan_failed type=$mediaType message=${e.message}")
                scanError = SyncErrors.SCAN_FAILED
                continue
            }
            for (item in items) {
                val existingPending = db.pendingUploadDao().findByMedia(serverUrl, item.mediaStoreId)
                if (existingPending != null &&
                    existingPending.size == item.size &&
                    existingPending.dateModified == item.dateModified
                ) {
                    if (existingPending.originalPath != item.path ||
                        existingPending.displayName != item.displayName ||
                        existingPending.mimeType != item.mimeType
                    ) {
                        db.pendingUploadDao().update(
                            existingPending.copy(
                                originalPath = item.path,
                                displayName = item.displayName,
                                mimeType = item.mimeType
                            )
                        )
                    }
                    continue
                }

                val synced = db.syncedMediaDao().get(serverUrl, item.mediaStoreId)
                if (synced != null &&
                    synced.size == item.size &&
                    synced.dateModified == item.dateModified &&
                    synced.originalPath == item.path
                ) {
                    continue
                }

                // New item, changed content, or renamed/moved file. The last case
                // deliberately goes through hash-only /files/check on the server.
                if (existingPending != null) db.pendingUploadDao().delete(existingPending)
                db.pendingUploadDao().insert(
                    PendingUploadEntity(
                        serverUrl = serverUrl,
                        mediaStoreId = item.mediaStoreId,
                        mediaType = mediaType,
                        originalPath = item.path,
                        displayName = item.displayName,
                        mimeType = item.mimeType,
                        size = item.size,
                        dateModified = item.dateModified
                    )
                )
            }
            Log.i(TAG, "scan_complete type=$mediaType items=${items.size} url=$serverUrl")
        }
        return scanError
    }

    private suspend fun uploadPending(
        api: HomeSyncerApi,
        serverUrl: String,
        deviceId: Long,
        state: ServerStateEntity
    ): UploadBatchResult {
        val deadline = System.nanoTime() + deadlineBudgetNanos
        val pendingList = db.pendingUploadDao().listForServer(serverUrl)
        var firstError: String? = null
        fun note(message: String) {
            if (firstError == null) firstError = message
        }
        for (pending in pendingList) {
            if (System.nanoTime() > deadline) {
                return UploadBatchResult(SyncOutcome.RETRY, firstError)
            }
            if (!ruleEnabled(state, pending.mediaType)) continue
            if (!MediaPermissions.canRead(appContext, pending.mediaType)) {
                note(SyncErrors.MEDIA_ACCESS_OFF)
                continue
            }

            try {
                processPending(api, serverUrl, deviceId, pending)
            } catch (e: ApiException) {
                if (e.code == 403 || SyncErrors.isDeviceNotFound(e)) throw e
                val updated = db.pendingUploadDao().getById(pending.id) ?: continue
                val attempts = updated.attempts + 1
                val resetForRehash = e.code == 400
                val restart = SyncErrors.isUploadRestartable(e)
                val message = SyncErrors.httpFailureMessage(e)
                db.pendingUploadDao().update(
                    updated.copy(
                        attempts = attempts,
                        hash = if (resetForRehash) "" else updated.hash,
                        uploadId = "",
                        nextChunk = 0,
                        lastError = message.take(200)
                    )
                )
                note(message)
                Log.w(
                    TAG,
                    "upload_item_failed id=${pending.id} code=${e.code} attempts=$attempts restart=$restart"
                )
                if (SyncErrors.isRetryable(e) || restart) {
                    return UploadBatchResult(SyncOutcome.RETRY, firstError)
                }
            } catch (e: FileNotFoundException) {
                Log.w(TAG, "media_missing media_id=${pending.mediaStoreId} path=${pending.originalPath}")
                db.pendingUploadDao().delete(pending)
            } catch (e: SecurityException) {
                Log.w(TAG, "media_permission_lost media_id=${pending.mediaStoreId}")
                note(SyncErrors.MEDIA_ACCESS_OFF)
            } catch (e: EOFException) {
                markMediaUnreadable(pending, "eof")
                note(SyncErrors.MEDIA_UNREADABLE)
            } catch (e: MediaReadException) {
                markMediaUnreadable(pending, e.message ?: "read_error")
                note(SyncErrors.MEDIA_UNREADABLE)
            } catch (e: IOException) {
                val updated = db.pendingUploadDao().getById(pending.id) ?: pending
                db.pendingUploadDao().update(
                    updated.copy(
                        attempts = updated.attempts + 1,
                        lastError = SyncErrors.UNREACHABLE
                    )
                )
                note(SyncErrors.UNREACHABLE)
                Log.w(TAG, "upload_network_error id=${pending.id} message=${e.message}")
                return UploadBatchResult(SyncOutcome.RETRY, firstError)
            }
        }
        return UploadBatchResult(SyncOutcome.SUCCESS, firstError)
    }

    private suspend fun markMediaUnreadable(pending: PendingUploadEntity, detail: String) {
        val updated = db.pendingUploadDao().getById(pending.id) ?: pending
        db.pendingUploadDao().update(
            updated.copy(
                attempts = updated.attempts + 1,
                hash = "",
                uploadId = "",
                nextChunk = 0,
                lastError = SyncErrors.MEDIA_UNREADABLE
            )
        )
        Log.w(TAG, "media_changed_during_upload id=${pending.id} detail=$detail")
    }

    private suspend fun processPending(
        api: HomeSyncerApi,
        serverUrl: String,
        deviceId: Long,
        original: PendingUploadEntity
    ) {
        var item = original
        val uri: Uri = android.content.ContentUris.withAppendedId(
            MediaScanner.collectionUri(item.mediaType),
            item.mediaStoreId
        )

        if (item.hash.isBlank()) {
            val stream = resolver.openInputStream(uri)
                ?: throw FileNotFoundException("no input stream for $uri")
            val hash = try {
                stream.use { HashUtil.sha256(it) }
            } catch (e: IOException) {
                throw MediaReadException("failed to hash media", e)
            }
            item = item.copy(hash = hash)
            db.pendingUploadDao().update(item)
        }

        val known = api.checkFile(deviceId, item.hash).known
        if (known) {
            markSynced(serverUrl, item)
            Log.i(TAG, "dedup_skip media_id=${item.mediaStoreId} hash=${item.hash}")
            return
        }

        val session = api.startUpload(
            deviceId = deviceId,
            hash = item.hash,
            originalPath = item.originalPath,
            size = item.size,
            mimeType = item.mimeType,
            chunkSize = item.chunkSize
        )
        item = item.copy(
            uploadId = session.uploadId,
            chunkSize = session.chunkSize,
            totalChunks = session.totalChunks,
            nextChunk = ChunkPlanner.firstMissing(session.totalChunks, session.receivedChunks),
            lastError = null
        )
        db.pendingUploadDao().update(item)

        if (session.totalChunks > 0) {
            val stream = resolver.openInputStream(uri)
                ?: throw FileNotFoundException("no input stream for $uri")
            stream.use { input ->
                val uploader = ChunkedUploader(session.chunkSize, item.size)
                uploader.upload(
                    input = input,
                    received = session.receivedChunks.toSet(),
                    putChunk = { index, data -> api.putChunk(session.uploadId, index, data) },
                    onChunkDone = { index ->
                        val current = db.pendingUploadDao().getById(item.id) ?: item
                        db.pendingUploadDao().update(
                            current.copy(
                                uploadId = session.uploadId,
                                chunkSize = session.chunkSize,
                                totalChunks = session.totalChunks,
                                nextChunk = index + 1
                            )
                        )
                        // Small breather between chunks to avoid sustained CPU/radio bursts.
                        if (index < session.totalChunks - 1) delay(UPLOAD_CHUNK_PAUSE_MS)
                    }
                )
            }
        }

        api.completeUpload(session.uploadId)
        markSynced(serverUrl, item)
        Log.i(TAG, "upload_complete media_id=${item.mediaStoreId} hash=${item.hash} size=${item.size}")
    }

    private suspend fun markSynced(serverUrl: String, item: PendingUploadEntity) {
        val now = System.currentTimeMillis()
        db.syncedMediaDao().upsert(
            SyncedMediaEntity(
                serverUrl = serverUrl,
                mediaStoreId = item.mediaStoreId,
                mediaType = item.mediaType,
                originalPath = item.originalPath,
                displayName = item.displayName,
                mimeType = item.mimeType,
                size = item.size,
                dateModified = item.dateModified,
                hash = item.hash,
                syncedAt = now
            )
        )
        db.pendingUploadDao().delete(item)
        val state = db.serverStateDao().get(serverUrl)
        if (state != null) {
            db.serverStateDao().upsert(state.copy(lastSyncAt = now, lastError = null))
        }
    }

    private suspend fun revokeLocal(serverUrl: String) {
        val state = db.serverStateDao().get(serverUrl) ?: ServerStateEntity(serverUrl = serverUrl)
        db.serverStateDao().upsert(
            state.copy(
                deviceId = null,
                revoked = true,
                paused = true,
                lastError = "This device was forgotten by the PC"
            )
        )
        db.pendingUploadDao().deleteByServer(serverUrl)
    }

    private suspend fun markError(serverUrl: String, message: String) {
        val state = db.serverStateDao().get(serverUrl) ?: ServerStateEntity(serverUrl = serverUrl)
        db.serverStateDao().upsert(state.copy(lastError = message))
    }

    private fun ruleEnabled(state: ServerStateEntity, mediaType: String): Boolean = when (mediaType) {
        "photo" -> state.rulePhoto
        "video" -> state.ruleVideo
        "audio" -> state.ruleAudio
        else -> false
    }

    private fun deviceName(): String {
        val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
        val model = Build.MODEL?.trim().orEmpty()
        return when {
            model.isEmpty() -> "Android phone"
            manufacturer.isEmpty() || model.startsWith(manufacturer, ignoreCase = true) -> model
            else -> "$manufacturer $model"
        }
    }

    companion object {
        private const val TAG = "HomeSyncerSync"
        const val UPLOAD_CHUNK_PAUSE_MS = 150L
        private val runMutex = Mutex()
    }
}
