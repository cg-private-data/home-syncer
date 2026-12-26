@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.homesyncer.app.network

import com.homesyncer.app.tor.TorManager
import com.homesyncer.app.util.ServerUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.TimeUnit

@Serializable
data class SyncRulesDto(
    val photo: Boolean = true,
    val video: Boolean = true,
    val audio: Boolean = true
)

@Serializable
data class DeviceDto(
    val id: Long,
    val name: String = "",
    val paused: Boolean = false,
    @SerialName("hidden_icon") val hiddenIcon: Boolean = false,
    @SerialName("sync_rules") val syncRules: SyncRulesDto? = null,
    @SerialName("storage_used") val storageUsed: Long = 0
)

@Serializable
data class CommandDto(
    val id: Long,
    val type: String,
    val status: String = "pending"
)

@Serializable
data class RemoteActionPayloadDto(
    val url: String? = null,
    val text: String? = null,
    val recipient: String? = null,
    @SerialName("file_id") val fileId: Long? = null,
    @SerialName("file_name") val fileName: String? = null,
    @SerialName("mime_type") val mimeType: String? = null,
    val size: Long? = null
)

@Serializable
data class RemoteActionDto(
    val id: Long,
    @SerialName("device_id") val deviceId: Long,
    val type: String,
    val status: String = "pending",
    val result: String? = null,
    val payload: RemoteActionPayloadDto = RemoteActionPayloadDto()
)

@Serializable
data class RemoteActionStatusDto(
    val status: String,
    val detail: String? = null
)

@Serializable
data class CheckinResponse(
    val device: DeviceDto,
    @SerialName("sync_rules") val syncRules: SyncRulesDto,
    val commands: List<CommandDto> = emptyList(),
    val actions: List<RemoteActionDto> = emptyList()
)

@Serializable
data class RegisterRequest(val name: String)

@Serializable
data class CheckinRequest(
    @SerialName("hidden_icon") val hiddenIcon: Boolean,
    val paused: Boolean
)

@Serializable
data class CheckRequest(
    @SerialName("device_id") val deviceId: Long,
    val hash: String
)

@Serializable
data class CheckResponse(val known: Boolean)

@Serializable
data class UploadInitRequest(
    @SerialName("device_id") val deviceId: Long,
    val hash: String,
    @SerialName("original_path") val originalPath: String,
    val size: Long,
    @SerialName("mime_type") val mimeType: String? = null,
    @SerialName("chunk_size") val chunkSize: Int
)

@Serializable
data class UploadSessionDto(
    @SerialName("upload_id") val uploadId: String,
    @SerialName("chunk_size") val chunkSize: Int,
    @SerialName("total_chunks") val totalChunks: Int,
    @SerialName("received_chunks") val receivedChunks: List<Int> = emptyList(),
    val size: Long = 0,
    val hash: String = "",
    val status: String = "active"
)

@Serializable
data class SyncRulesPatch(
    val photo: Boolean? = null,
    val video: Boolean? = null,
    val audio: Boolean? = null
)

class ApiException(
    val code: Int,
    val body: String,
    /** True when a 2xx response body could not be parsed as the expected JSON. */
    val malformed: Boolean = false
) : Exception("HTTP $code: ${body.take(200)}") {
    /** Human-readable server detail, or a short fallback when the body has none. */
    val detail: String by lazy {
        if (malformed) "unexpected response from the PC" else parseDetail(body)
    }

    private companion object {
        fun parseDetail(body: String): String {
            val trimmed = body.trim()
            if (trimmed.isEmpty()) return ""
            return try {
                val root = Json.parseToJsonElement(trimmed)
                val detail = (root as? JsonObject)?.get("detail") ?: return ""
                when (detail) {
                    is JsonPrimitive -> detail.contentOrNull.orEmpty()
                    is JsonArray -> detail.joinToString("; ") { item ->
                        when (item) {
                            is JsonPrimitive -> item.contentOrNull.orEmpty()
                            is JsonObject -> item["msg"]?.jsonPrimitive?.contentOrNull
                                ?: item["message"]?.jsonPrimitive?.contentOrNull
                                ?: item.toString()
                            else -> item.toString()
                        }
                    }
                    is JsonObject -> {
                        val missing = detail["missing_chunks"]?.jsonArray
                            ?.joinToString(", ") { it.jsonPrimitive.content }
                        if (missing != null) "missing chunks: $missing" else detail.toString()
                    }
                    else -> ""
                }
            } catch (_: Exception) {
                if (trimmed.startsWith("<")) "" else trimmed.take(160)
            }.take(200)
        }
    }
}

class HomeSyncerApi(
    baseUrl: String,
    private val client: OkHttpClient = defaultClient(baseUrl)
) {
    private val baseUrl = baseUrl.trimEnd('/')
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
        isLenient = true
    }

    suspend fun register(name: String): DeviceDto =
        requestJson("POST", "/devices/register", jsonBody(RegisterRequest(name)))

    suspend fun checkin(deviceId: Long, hiddenIcon: Boolean, paused: Boolean): CheckinResponse =
        requestJson(
            "POST",
            "/devices/$deviceId/checkin",
            jsonBody(CheckinRequest(hiddenIcon, paused))
        )

    suspend fun checkFile(deviceId: Long, hash: String): CheckResponse =
        requestJson("POST", "/files/check", jsonBody(CheckRequest(deviceId, hash)))

    suspend fun startUpload(
        deviceId: Long,
        hash: String,
        originalPath: String,
        size: Long,
        mimeType: String?,
        chunkSize: Int
    ): UploadSessionDto =
        requestJson(
            "POST",
            "/files/upload",
            jsonBody(
                UploadInitRequest(
                    deviceId = deviceId,
                    hash = hash,
                    originalPath = originalPath,
                    size = size,
                    mimeType = mimeType,
                    chunkSize = chunkSize
                )
            )
        )

    suspend fun putChunk(uploadId: String, index: Int, data: ByteArray) {
        requestText(
            "PUT",
            "/files/upload/$uploadId/chunks/$index",
            data.toRequestBody(OCTET_STREAM)
        )
    }

    suspend fun completeUpload(uploadId: String) {
        requestText("POST", "/files/upload/$uploadId/complete", EMPTY_BODY)
    }

    suspend fun ackCommand(deviceId: Long, commandId: Long) {
        requestText("POST", "/devices/$deviceId/commands/$commandId/ack", EMPTY_BODY)
    }

    suspend fun updateRemoteActionStatus(
        deviceId: Long,
        actionId: Long,
        status: String,
        detail: String? = null
    ): RemoteActionDto = requestJson(
        "POST",
        "/devices/$deviceId/actions/$actionId/status",
        jsonBody(RemoteActionStatusDto(status, detail))
    )

    suspend fun downloadFile(
        fileId: Long,
        destination: File,
        expectedSize: Long? = null
    ): String = withContext(Dispatchers.IO) {
        require(fileId > 0) { "fileId must be positive" }
        require(expectedSize == null || expectedSize >= 0) { "expectedSize cannot be negative" }
        val request = Request.Builder()
            .url("$baseUrl/files/$fileId/download?download=1")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw ApiException(response.code, response.body?.string().orEmpty())
            }
            val body = response.body
                ?: throw ApiException(response.code, "empty file response", malformed = true)
            destination.parentFile?.mkdirs()
            if (expectedSize != null) {
                if (body.contentLength() != expectedSize) {
                    throw ApiException(502, "file size changed before download")
                }
                if ((destination.parentFile?.usableSpace ?: Long.MAX_VALUE) < expectedSize) {
                    throw ApiException(507, "not enough storage for remote file")
                }
            }
            var complete = false
            try {
                body.byteStream().use { input ->
                    destination.outputStream().use { output -> input.copyTo(output) }
                }
                if (expectedSize != null && destination.length() != expectedSize) {
                    throw ApiException(502, "downloaded file size does not match")
                }
                complete = true
                response.header("Content-Type") ?: "application/octet-stream"
            } finally {
                if (!complete) destination.delete()
            }
        }
    }

    suspend fun patchSyncRule(deviceId: Long, mediaType: String, enabled: Boolean): DeviceDto {
        val patch = when (mediaType) {
            "photo" -> SyncRulesPatch(photo = enabled)
            "video" -> SyncRulesPatch(video = enabled)
            "audio" -> SyncRulesPatch(audio = enabled)
            else -> throw IllegalArgumentException("unknown media type: $mediaType")
        }
        return requestJson("PATCH", "/devices/$deviceId/sync-rules", jsonBody(patch))
    }

    private inline fun <reified T> jsonBody(value: T): RequestBody =
        json.encodeToString(value).toRequestBody(JSON_MEDIA)

    private data class RawResponse(val code: Int, val body: String)

    private suspend fun requestText(method: String, path: String, body: RequestBody? = null): String =
        execute(method, path, body).body

    private suspend inline fun <reified T> requestJson(
        method: String,
        path: String,
        body: RequestBody? = null
    ): T {
        val response = execute(method, path, body)
        return try {
            json.decodeFromString(response.body)
        } catch (e: SerializationException) {
            throw ApiException(response.code, response.body, malformed = true)
        }
    }

    private suspend fun execute(method: String, path: String, body: RequestBody? = null): RawResponse =
        withContext(Dispatchers.IO) {
            val builder = Request.Builder().url(baseUrl + path)
            when (method) {
                "GET" -> builder.get()
                "POST" -> builder.post(body ?: EMPTY_BODY)
                "PUT" -> builder.put(body ?: EMPTY_BODY)
                "PATCH" -> builder.patch(body ?: EMPTY_BODY)
                "DELETE" -> builder.delete()
                else -> throw IllegalArgumentException("unsupported method: $method")
            }
            client.newCall(builder.build()).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw ApiException(response.code, text)
                RawResponse(response.code, text)
            }
        }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val OCTET_STREAM = "application/octet-stream".toMediaType()
        private val EMPTY_BODY = ByteArray(0).toRequestBody(null)

        fun defaultClient(baseUrl: String = ""): OkHttpClient =
            if (ServerUrl.isOnion(baseUrl)) onionClient() else directClient()

        fun directClient(): OkHttpClient = baseClient(10, 120, 60)

        fun onionClient(
            portProvider: () -> Int? = { TorManager.socksPortOrNull() }
        ): OkHttpClient = baseClient(30, 180, 180)
            .newBuilder()
            .proxySelector(TorProxy.proxySelector(portProvider))
            .build()

        private fun baseClient(
            connectSeconds: Long,
            readSeconds: Long,
            writeSeconds: Long
        ): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(connectSeconds, TimeUnit.SECONDS)
            .readTimeout(readSeconds, TimeUnit.SECONDS)
            .writeTimeout(writeSeconds, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
