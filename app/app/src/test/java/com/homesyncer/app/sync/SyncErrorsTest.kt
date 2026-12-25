package com.homesyncer.app.sync

import com.homesyncer.app.network.ApiException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncErrorsTest {
    @Test
    fun retryPolicyCoversServerErrorsRateLimitsAndMalformedBodies() {
        assertTrue(SyncErrors.isRetryable(ApiException(500, "{}")))
        assertTrue(SyncErrors.isRetryable(ApiException(503, "")))
        assertTrue(SyncErrors.isRetryable(ApiException(429, "{}")))
        assertTrue(SyncErrors.isRetryable(ApiException(200, "<html>", malformed = true)))
        assertFalse(SyncErrors.isRetryable(ApiException(400, "{}")))
        assertFalse(SyncErrors.isRetryable(ApiException(404, """{"detail":"device not found"}""")))
    }

    @Test
    fun classifiesUploadAndDeviceErrors() {
        val uploadMissing = ApiException(404, """{"detail":"upload not found"}""")
        val deviceMissing = ApiException(404, """{"detail":"device not found"}""")
        val forgotten = ApiException(403, """{"detail":"device has been forgotten"}""")

        assertTrue(SyncErrors.isUploadSessionMissing(uploadMissing))
        assertFalse(SyncErrors.isDeviceNotFound(uploadMissing))
        assertTrue(SyncErrors.isDeviceNotFound(deviceMissing))
        assertFalse(SyncErrors.isDeviceNotFound(forgotten))
        assertTrue(SyncErrors.isUploadRestartable(uploadMissing))
        assertTrue(SyncErrors.isUploadRestartable(ApiException(409, """{"detail":"upload is failed"}""")))
        assertFalse(SyncErrors.isUploadRestartable(ApiException(400, "{}")))
        assertFalse(SyncErrors.isUploadRestartable(deviceMissing))
        assertFalse(SyncErrors.isUploadRestartable(ApiException(404, "not json")))

        // 403 revoke responses must never be treated as a missing/restartable upload.
        assertFalse(SyncErrors.isUploadRestartable(forgotten))
        assertFalse(SyncErrors.isUploadSessionMissing(ApiException(404, "<html>oops</html>")))
    }

    @Test
    fun formatsUserFacingMessages() {
        assertEquals("PC returned HTTP 503", SyncErrors.httpFailureMessage(ApiException(503, "")))
        assertEquals(
            "PC returned HTTP 400: bad chunk",
            SyncErrors.httpFailureMessage(ApiException(400, """{"detail":"bad chunk"}"""))
        )
        assertEquals(
            "PC sent an unexpected response (HTTP 200)",
            SyncErrors.httpFailureMessage(ApiException(200, "oops", malformed = true))
        )
        assertEquals(
            "Media access is off on this phone",
            SyncErrors.MEDIA_ACCESS_OFF
        )
    }
}
