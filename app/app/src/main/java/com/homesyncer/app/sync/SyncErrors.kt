package com.homesyncer.app.sync

import com.homesyncer.app.network.ApiException

/** User-facing wording and retry policy for sync failures. */
object SyncErrors {
    const val UNREACHABLE = "Can't reach the PC"
    const val TOR_UNAVAILABLE = "Tor isn't ready yet. Will try again."
    const val UNEXPECTED = "Sync failed unexpectedly"
    const val SCAN_FAILED = "Couldn't read media from this phone"
    const val MEDIA_ACCESS_OFF = "Media access is off on this phone"
    const val MEDIA_UNREADABLE = "Couldn't read a media file"

    fun isRetryableHttp(code: Int): Boolean = code >= 500 || code == 429

    fun isRetryable(e: ApiException): Boolean = e.malformed || isRetryableHttp(e.code)

    fun httpFailureMessage(e: ApiException): String = when {
        e.malformed -> "PC sent an unexpected response (HTTP ${e.code})"
        e.detail.isBlank() -> "PC returned HTTP ${e.code}"
        else -> "PC returned HTTP ${e.code}: ${e.detail.take(120)}"
    }

    /** 404 from an upload call means the server lost the session, not the device. */
    fun isUploadSessionMissing(e: ApiException): Boolean =
        e.code == 404 && !e.malformed &&
            e.body.contains("upload not found", ignoreCase = true)

    /** Session 404/409 can be recovered by opening a fresh upload on the next run. */
    fun isUploadRestartable(e: ApiException): Boolean =
        !e.malformed && (isUploadSessionMissing(e) || e.code == 409)

    /** The PC no longer knows this device id (for example after its database was reset). */
    fun isDeviceNotFound(e: ApiException): Boolean =
        e.code == 404 && !e.malformed &&
            (e.detail.contains("device not found", ignoreCase = true) ||
                e.body.contains("device not found", ignoreCase = true))
}
