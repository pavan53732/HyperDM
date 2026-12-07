package com.hyperdm.media.ranking

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Sends a chat completion request to the configured OpenAI-compatible endpoint and returns the
 * model-generated content string (the text that [RankParser] then validates against the contract).
 *
 * This transport sends no cookies, browser headers, referrer, or anything except the Authorization
 * header for the configured API key (when present). The endpoint must use HTTPS; cleartext HTTP is
 * allowed only for loopback endpoints and only without an API key (explicit keyless local mode).
 */
interface RankingTransport {
    /** @return the model's content string from the completion envelope. */
    suspend fun postChatCompletion(request: ModelRequest): String
}

class OkHttpRankingTransport(
    private val baseUrl: String,
    private val apiKey: String? = null,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build(),
) : RankingTransport {

    override suspend fun postChatCompletion(request: ModelRequest): String =
        withContext(Dispatchers.IO) {
            val endpoint = validateAndNormalizeEndpoint()
            val http = Request.Builder()
                .url(endpoint)
                .header("Content-Type", "application/json")
                .apply {
                    apiKey?.takeIf { it.isNotBlank() }?.let { header("Authorization", "Bearer $it") }
                }
                .post(request.jsonBody.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            try {
                client.newCall(http).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw TransportException("HTTP ${response.code} from ranking endpoint")
                    }
                    val bytes = response.body?.byteStream()?.use { input ->
                        val out = ByteArrayOutputStream()
                        val buffer = ByteArray(8 * 1024)
                        var total = 0
                        while (total < MAX_RESPONSE_BYTES) {
                            val read = input.read(buffer, 0, minOf(buffer.size, MAX_RESPONSE_BYTES - total))
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            total += read
                        }
                        out.toByteArray()
                    } ?: throw TransportException("Empty response body")
                    val parsed = try {
                        StrictJson.parse(String(bytes, Charsets.UTF_8))
                    } catch (e: RankParseException) {
                        throw TransportException("Response is not JSON: ${e.message}")
                    }
                    extractContent(parsed) ?: throw TransportException("No message content in completion response")
                }
            } catch (e: IOException) {
                throw TransportException("Network error: ${e.message}")
            }
        }

    private fun validateAndNormalizeEndpoint(): String {
        val url = runCatching { baseUrl.toHttpUrl() }
            .getOrElse { throw TransportException("Invalid Base URL") }
        val secure = url.scheme == "https"
        val loopback = url.host == "localhost" ||
            url.host == "::1" ||
            url.host == "0.0.0.0" ||
            LOOPBACK_V4.matches(url.host)
        if (!secure) {
            if (!loopback) throw TransportException("Ranking endpoints must use HTTPS")
            if (!apiKey.isNullOrBlank()) throw TransportException("Cleartext endpoints are keyless only")
        }
        var path = url.encodedPath.trimEnd('/')
        if (!path.endsWith("/chat/completions")) {
            if (path.isEmpty()) path = "/v1"
            path += "/chat/completions"
        }
        return url.newBuilder().encodedPath(path).build().toString()
    }

    /** Extracts `choices[0].message.content` from a chat completion envelope. */
    internal fun extractContent(root: JsonValue): String? {
        val obj = root as? JsonValue.Obj ?: return null
        val choices = obj.members["choices"] as? JsonValue.Arr ?: return null
        val choice = choices.items.firstOrNull() as? JsonValue.Obj ?: return null
        val message = choice.members["message"] as? JsonValue.Obj ?: return null
        return (message.members["content"] as? JsonValue.Str)?.value
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val MAX_RESPONSE_BYTES = 64 * 1024
        private val LOOPBACK_V4 = Regex("127(\\.\\d{1,3}){3}")
    }
}
