package com.homesyncer.app.network

import kotlinx.coroutines.runBlocking
import okio.Buffer
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class HomeSyncerApiTest {
    private lateinit var server: MockWebServer
    private lateinit var api: HomeSyncerApi

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = HomeSyncerApi(server.url("/").toString().trimEnd('/'))
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun json(code: Int, body: String) {
        server.enqueue(
            MockResponse()
                .setResponseCode(code)
                .setHeader("Content-Type", "application/json")
                .setBody(body)
        )
    }

    @Test
    fun registerParsesDeviceAndSendsName() = runBlocking {
        json(
            201,
            """{"id":7,"name":"Pixel 8","paused":false,"hidden_icon":false,
               "sync_rules":{"photo":true,"video":false,"audio":true},"storage_used":42}"""
        )
        val device = api.register("Pixel 8")
        assertEquals(7L, device.id)
        assertEquals("Pixel 8", device.name)
        assertEquals(false, device.syncRules?.video)
        assertEquals(42L, device.storageUsed)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/devices/register", request.path)
        assertTrue(request.body.readUtf8().contains("\"name\":\"Pixel 8\""))
    }

    @Test
    fun checkinReturnsRulesAndCommands() = runBlocking {
        json(
            200,
            """{"device":{"id":7,"name":"Pixel 8","paused":false,"hidden_icon":true,
                 "sync_rules":{"photo":true,"video":true,"audio":false},"storage_used":0},
                "sync_rules":{"photo":true,"video":true,"audio":false},
                "commands":[{"id":3,"type":"rescan","status":"pending"},
                            {"id":4,"type":"unhide","status":"pending"}],
                "actions":[{"id":9,"device_id":7,"type":"compose_message","status":"pending",
                            "payload":{"recipient":"+15551234567","text":"Hello"}}]}"""
        )
        val response = api.checkin(7, hiddenIcon = true, paused = false)
        assertEquals(2, response.commands.size)
        assertEquals("rescan", response.commands[0].type)
        assertEquals("unhide", response.commands[1].type)
        assertEquals(1, response.actions.size)
        assertEquals("compose_message", response.actions[0].type)
        assertEquals("+15551234567", response.actions[0].payload.recipient)
        assertEquals("Hello", response.actions[0].payload.text)
        assertFalse(response.syncRules.audio)

        val request = server.takeRequest()
        assertEquals("/devices/7/checkin", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"hidden_icon\":true"))
        assertTrue(body.contains("\"paused\":false"))
    }

    @Test
    fun checkFileAndUploadSequenceUseResumableEndpoints() = runBlocking {
        json(200, """{"known":false}""")
        json(
            200,
            """{"upload_id":"up-1","chunk_size":4,"total_chunks":2,
                "received_chunks":[0],"size":7,"hash":"h","status":"active"}"""
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        json(201, """{"id":9}""")

        assertFalse(api.checkFile(7, "a".repeat(64)).known)
        val session = api.startUpload(
            deviceId = 7,
            hash = "a".repeat(64),
            originalPath = "/storage/emulated/0/DCIM/a.jpg",
            size = 7,
            mimeType = "image/jpeg",
            chunkSize = 4
        )
        assertEquals("up-1", session.uploadId)
        assertEquals(listOf(0), session.receivedChunks)
        api.putChunk("up-1", 1, byteArrayOf(4, 5, 6))
        api.completeUpload("up-1")

        val checkRequest = server.takeRequest()
        assertEquals("/files/check", checkRequest.path)
        assertTrue(checkRequest.body.readUtf8().contains("\"device_id\":7"))

        val initRequest = server.takeRequest()
        assertEquals("/files/upload", initRequest.path)
        val initBody = initRequest.body.readUtf8()
        assertTrue(initBody.contains("\"hash\":\"${"a".repeat(64)}\""))
        assertTrue(initBody.contains("\"original_path\":\"/storage/emulated/0/DCIM/a.jpg\""))
        assertTrue(initBody.contains("\"chunk_size\":4"))

        val chunkRequest = server.takeRequest()
        assertEquals("PUT", chunkRequest.method)
        assertEquals("/files/upload/up-1/chunks/1", chunkRequest.path)
        assertArrayEquals(byteArrayOf(4, 5, 6), chunkRequest.body.readByteArray())

        val completeRequest = server.takeRequest()
        assertEquals("POST", completeRequest.method)
        assertEquals("/files/upload/up-1/complete", completeRequest.path)
    }

    @Test
    fun ackAndSyncRulePatchUseDeviceScopedEndpoints() = runBlocking {
        json(200, """{"id":3,"type":"unhide","status":"done"}""")
        json(
            200,
            """{"id":7,"name":"Pixel 8","paused":false,"hidden_icon":false,
                "sync_rules":{"photo":false,"video":true,"audio":true},"storage_used":0}"""
        )

        api.ackCommand(7, 3)
        val ackRequest = server.takeRequest()
        assertEquals("POST", ackRequest.method)
        assertEquals("/devices/7/commands/3/ack", ackRequest.path)

        val device = api.patchSyncRule(7, "photo", false)
        assertEquals(false, device.syncRules?.photo)
        val patchRequest = server.takeRequest()
        assertEquals("PATCH", patchRequest.method)
        assertEquals("/devices/7/sync-rules", patchRequest.path)
        val body = patchRequest.body.readUtf8()
        assertTrue(body.contains("\"photo\":false"))
        assertFalse(body.contains("\"video\""))
    }

    @Test
    fun remoteActionStatusAndFileDownloadUseSafeDeviceScopedFlows() = runBlocking {
        json(
            200,
            """{"id":11,"device_id":7,"type":"open_file","status":"handed_off"}"""
        )
        val status = api.updateRemoteActionStatus(7, 11, "handed_off", "opened on phone")
        assertEquals("handed_off", status.status)
        val statusRequest = server.takeRequest()
        assertEquals("POST", statusRequest.method)
        assertEquals("/devices/7/actions/11/status", statusRequest.path)
        val statusBody = statusRequest.body.readUtf8()
        assertTrue(statusBody.contains("\"status\":\"handed_off\""))
        assertTrue(statusBody.contains("\"detail\":\"opened on phone\""))

        val bytes = byteArrayOf(0, 1, 2, -1, 42)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "video/mp4")
                .setBody(Buffer().write(bytes))
        )
        val directory = java.nio.file.Files.createTempDirectory("homesyncer-action-test").toFile()
        val destination = java.io.File(directory, "video.bin")
        try {
            assertEquals("video/mp4", api.downloadFile(42, destination, bytes.size.toLong()))
            assertArrayEquals(bytes, destination.readBytes())
            val downloadRequest = server.takeRequest()
            assertEquals("GET", downloadRequest.method)
            assertEquals("/files/42/download?download=1", downloadRequest.path)
        } finally {
            destination.delete()
            directory.delete()
        }
    }

    @Test
    fun fileDownloadRejectsUnexpectedLengthBeforeWriting() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(byteArrayOf(1, 2, 3)))
        )
        val directory = java.nio.file.Files.createTempDirectory("homesyncer-action-size-test").toFile()
        val destination = java.io.File(directory, "video.bin")
        try {
            try {
                api.downloadFile(42, destination, expectedSize = 2)
                fail("expected ApiException")
            } catch (e: ApiException) {
                assertEquals(502, e.code)
            }
            assertFalse(destination.exists())
        } finally {
            destination.delete()
            directory.delete()
        }
    }

    @Test
    fun errorDetailParsesStringObjectAndValidationBodies() = runBlocking {
        json(403, """{"detail":"device has been forgotten"}""")
        try {
            api.checkin(7, hiddenIcon = false, paused = false)
            fail("expected ApiException")
        } catch (e: ApiException) {
            assertEquals(403, e.code)
            assertEquals("device has been forgotten", e.detail)
            assertFalse(e.malformed)
        }

        json(409, """{"detail":{"missing_chunks":[1,4]}}""")
        try {
            api.completeUpload("up-1")
            fail("expected ApiException")
        } catch (e: ApiException) {
            assertEquals(409, e.code)
            assertEquals("missing chunks: 1, 4", e.detail)
        }

        json(422, """{"detail":[{"loc":["body","name"],"msg":"field required"}]}""")
        try {
            api.register("Pixel")
            fail("expected ApiException")
        } catch (e: ApiException) {
            assertEquals(422, e.code)
            assertEquals("field required", e.detail)
        }
    }

    @Test
    fun malformedSuccessBodyRaisesMalformedApiException() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html")
                .setBody("<html>captive portal</html>")
        )
        try {
            api.register("Pixel 8")
            fail("expected ApiException")
        } catch (e: ApiException) {
            assertEquals(200, e.code)
            assertTrue(e.malformed)
            assertEquals("unexpected response from the PC", e.detail)
        }
    }

    @Test
    fun forbiddenResponseRaisesApiExceptionWithCode() = runBlocking {
        json(403, """{"detail":"device has been forgotten"}""")
        try {
            api.checkin(7, hiddenIcon = false, paused = false)
            fail("expected ApiException")
        } catch (e: ApiException) {
            assertEquals(403, e.code)
            assertTrue(e.body.contains("forgotten"))
            assertEquals("device has been forgotten", e.detail)
        }
    }
}
