package com.homesyncer.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.homesyncer.app.data.AppDatabase
import com.homesyncer.app.data.ServerEntity
import com.homesyncer.app.data.ServerStateEntity
import com.homesyncer.app.data.TypeCount
import com.homesyncer.app.network.ApiException
import com.homesyncer.app.network.HomeSyncerApi
import com.homesyncer.app.recovery.IconHider
import com.homesyncer.app.sync.MediaPermissions
import com.homesyncer.app.sync.SyncErrors
import com.homesyncer.app.sync.SyncScheduler
import com.homesyncer.app.tor.TorLease
import com.homesyncer.app.tor.TorManager
import com.homesyncer.app.tor.TorUnavailableException
import com.homesyncer.app.util.ServerUrl
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class PermissionUi(
    val anyAccess: Boolean = true,
    val fullAccess: Boolean = true,
    val canPhotos: Boolean = true,
    val canVideos: Boolean = true,
    val canAudio: Boolean = true
) {
    val isPartial: Boolean get() = anyAccess && !fullAccess
}

@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application
    private val db = AppDatabase.getInstance(application)
    private val prefs = IconHider.prefs(application)

    val servers: StateFlow<List<ServerEntity>> = db.serverDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val activeServer: StateFlow<ServerEntity?> = servers
        .map { list -> list.firstOrNull { it.isActive } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val activeState: StateFlow<ServerStateEntity?> = activeServer
        .flatMapLatest { server ->
            if (server == null) flowOf(null)
            else db.serverStateDao().observe(server.url)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val activeCounts: StateFlow<List<TypeCount>> = activeServer
        .flatMapLatest { server ->
            if (server == null) flowOf(emptyList())
            else db.syncedMediaDao().observeCounts(server.url)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val pendingItems = activeServer
        .flatMapLatest { server ->
            if (server == null) flowOf(emptyList())
            else db.pendingUploadDao().observeList(server.url)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val pendingCount: StateFlow<Int> = combine(activeServer, activeState, pendingItems) {
            server, state, items ->
        if (server == null) {
            0
        } else {
            val photo = state?.rulePhoto ?: true
            val video = state?.ruleVideo ?: true
            val audio = state?.ruleAudio ?: true
            items.count { item ->
                when (item.mediaType) {
                    "photo" -> photo
                    "video" -> video
                    "audio" -> audio
                    else -> false
                }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private val _permissions = MutableStateFlow(readPermissions())
    val permissions: StateFlow<PermissionUi> = _permissions.asStateFlow()

    private val _onboardingSeen = MutableStateFlow(prefs.getBoolean(KEY_ONBOARDING_SEEN, false))
    val onboardingSeen: StateFlow<Boolean> = _onboardingSeen.asStateFlow()

    private val _hiddenIcon = MutableStateFlow(IconHider.isHidden(application))
    val hiddenIcon: StateFlow<Boolean> = _hiddenIcon.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun consumeMessage() {
        _message.value = null
    }

    fun refreshPermissions() {
        _permissions.value = readPermissions()
    }

    private fun readPermissions(): PermissionUi {
        val any = MediaPermissions.hasAnyAccess(app)
        val full = MediaPermissions.hasFullAccess(app)
        return PermissionUi(
            anyAccess = any || full,
            fullAccess = full,
            canPhotos = MediaPermissions.canRead(app, "photo"),
            canVideos = MediaPermissions.canRead(app, "video"),
            canAudio = MediaPermissions.canRead(app, "audio")
        )
    }

    fun markOnboardingSeen() {
        prefs.edit().putBoolean(KEY_ONBOARDING_SEEN, true).apply()
        _onboardingSeen.value = true
    }

    fun requestSync(replace: Boolean = true) {
        refreshPermissions()
        SyncScheduler.enqueueImmediate(app, replace = replace)
    }

    fun addServer(raw: String, onResult: (String?) -> Unit) {
        val normalized = ServerUrl.normalize(raw)
        if (normalized == null) {
            onResult("Enter a valid address like 192.168.10.26:8000")
            return
        }
        viewModelScope.launch {
            try {
                val existing = db.serverDao().getAll().any { it.url == normalized }
                if (!existing) {
                    db.serverDao().insert(
                        ServerEntity(
                            url = normalized,
                            isActive = false,
                            addedAt = System.currentTimeMillis()
                        )
                    )
                }
                db.serverDao().setActive(normalized)
                SyncScheduler.enqueueImmediate(app, replace = true)
                onResult(null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onResult("Could not save that server. Try again.")
            }
        }
    }

    fun switchServer(url: String) {
        viewModelScope.launch {
            try {
                val current = activeServer.value
                if (current?.url == url) return@launch
                db.serverDao().setActive(url)
                SyncScheduler.enqueueImmediate(app, replace = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = "Couldn't switch servers. Try again."
            }
        }
    }

    fun setHideIcon(hidden: Boolean) {
        val changed = IconHider.setHidden(app, hidden)
        _hiddenIcon.value = IconHider.isHidden(app)
        _message.value = when {
            !changed && hidden -> "Couldn't hide the app icon on this device."
            !changed -> "Couldn't restore the app icon on this device."
            hidden -> "App icon hidden. Dial *#*#4357#*#* to bring it back."
            else -> "App icon restored."
        }
        if (changed) SyncScheduler.enqueueImmediate(app, replace = true)
    }

    fun setSyncRule(mediaType: String, enabled: Boolean) {
        viewModelScope.launch {
            val server = activeServer.value ?: return@launch
            val state = db.serverStateDao().get(server.url)
            val deviceId = state?.deviceId
            if (state == null || deviceId == null || state.revoked) {
                _message.value = "Still connecting to your PC. Try again in a moment."
                return@launch
            }
            var torLease: TorLease? = null
            try {
                if (ServerUrl.isOnion(server.url)) {
                    torLease = TorManager.acquire(app)
                }
                val device = HomeSyncerApi(server.url).patchSyncRule(deviceId, mediaType, enabled)
                val rules = device.syncRules
                if (rules != null) {
                    val latest = db.serverStateDao().get(server.url) ?: return@launch
                    db.serverStateDao().upsert(
                        latest.copy(
                            rulePhoto = rules.photo,
                            ruleVideo = rules.video,
                            ruleAudio = rules.audio,
                            lastError = null
                        )
                    )
                }
                SyncScheduler.enqueueImmediate(app, replace = true)
            } catch (e: TorUnavailableException) {
                _message.value = "Tor isn't ready yet. Try again in a moment."
            } catch (e: ApiException) {
                when {
                    e.code == 403 -> {
                        val latest = db.serverStateDao().get(server.url)
                        if (latest != null) {
                            db.serverStateDao().upsert(
                                latest.copy(
                                    revoked = true,
                                    paused = true,
                                    deviceId = null,
                                    lastError = "This device was forgotten by the PC"
                                )
                            )
                        }
                        _message.value = "This phone was forgotten by the PC."
                    }
                    SyncErrors.isDeviceNotFound(e) -> {
                        val latest = db.serverStateDao().get(server.url)
                        if (latest != null) {
                            db.serverStateDao().upsert(
                                latest.copy(
                                    deviceId = null,
                                    revoked = false,
                                    paused = false,
                                    lastError = null
                                )
                            )
                        }
                        _message.value = "This phone needs to reconnect. Syncing now…"
                        SyncScheduler.enqueueImmediate(app, replace = true)
                    }
                    else -> _message.value = SyncErrors.httpFailureMessage(e)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                _message.value = "Can't reach the PC. Setting not saved."
            } catch (e: Exception) {
                _message.value = "Couldn't save the setting. Try again."
            } finally {
                torLease?.close()
            }
        }
    }

    /** Re-registers this phone after the PC forgot/revoked it. */
    fun reconnect() {
        viewModelScope.launch {
            val server = activeServer.value ?: return@launch
            try {
                val current = db.serverStateDao().get(server.url)
                    ?: ServerStateEntity(serverUrl = server.url)
                db.serverStateDao().upsert(
                    current.copy(
                        deviceId = null,
                        revoked = false,
                        paused = false,
                        lastError = null,
                        lastSyncAt = null
                    )
                )
                db.pendingUploadDao().deleteByServer(server.url)
                SyncScheduler.enqueueImmediate(app, replace = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = "Couldn't reconnect. Try again."
            }
        }
    }

    companion object {
        private const val KEY_ONBOARDING_SEEN = "permission_onboarding_seen"
    }
}
