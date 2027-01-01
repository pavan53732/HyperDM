package com.hyperdm.app.settings.ai

import com.hyperdm.app.R
import com.hyperdm.app.ui.UiText
import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import com.hyperdm.media.ranking.RankParser
import com.hyperdm.media.ranking.RankingFormatException
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

sealed interface AiRankingTestOutcome {
    data class Verified(val rankedIds: List<String>) : AiRankingTestOutcome
    data class Failed(val message: UiText) : AiRankingTestOutcome
}

/** Boundary for the synthetic connection test; implemented by [AiRankingConnectionTester]. */
interface AiRankingTester {
    suspend fun test(baseUrl: String, modelId: String, credential: String): AiRankingTestOutcome
}

/**
 * Runs the synthetic connection test for the AI ranking settings draft.
 *
 * The response is validated by the shared [RankParser] owned by `:media` — the same
 * parser used for live ranking, so Test Connection and live ranking share one strict contract.
 * Request construction here is intentionally minimal and OpenAI-compatible; when the shared
 * live-ranking client lands (Assignment 18), this tester should call it instead of building its
 * own request.
 */
class AiRankingConnectionTester(
    private val caller: AiEndpointCaller = DefaultAiEndpointCaller(
        client = HttpClient(blockPrivateAddresses = true),
        localAiClient = HttpClient(blockPrivateAddresses = false),
    ),
    private val parser: RankingParser = RankParser::parse,
    private val bodyBuilder: (modelId: String) -> String = ::defaultRequestBody,
    private val candidateIds: List<String> = SYNTHETIC_CANDIDATE_IDS,
) : AiRankingTester {

    fun interface AiEndpointCaller {
        suspend fun call(request: AiEndpointRequest): AiEndpointResponse
    }

    data class AiEndpointRequest(
        val url: String,
        val headers: Map<String, String>,
        val body: String,
    )

    data class AiEndpointResponse(
        val code: Int,
        val body: String,
    )

    override suspend fun test(baseUrl: String, modelId: String, credential: String): AiRankingTestOutcome {
        val normalizedKey = credential.trim()
        val validationError = validate(baseUrl.trim(), modelId.trim(), normalizedKey)
        if (validationError != null) return AiRankingTestOutcome.Failed(validationError)

        val headers = buildMap {
            put("Content-Type", "application/json")
            if (normalizedKey.isNotEmpty()) put("Authorization", "Bearer $normalizedKey")
        }
        val request = AiEndpointRequest(
            url = buildEndpointUrl(baseUrl.trim()),
            headers = headers,
            body = bodyBuilder(modelId.trim()),
        )
        return try {
            val response = caller.call(request)
            if (response.code != 200) {
                AiRankingTestOutcome.Failed(UiText.of(R.string.ai_error_http_code, response.code))
            } else {
                try {
                    AiRankingTestOutcome.Verified(parser(response.body, candidateIds))
                } catch (e: RankingFormatException) {
                    // The parser's message is developer-facing and may name IDs; show a stable,
                    // localized explanation instead.
                    AiRankingTestOutcome.Failed(UiText.of(R.string.ai_error_format))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Never surface an exception message: it can carry the endpoint URL or credentials.
            AiRankingTestOutcome.Failed(UiText.of(R.string.ai_error_connection))
        }
    }

    private fun validate(baseUrl: String, modelId: String, credential: String): UiText? {
        if (baseUrl.isEmpty()) return UiText.of(R.string.ai_error_base_url_required)
        if (modelId.isEmpty()) return UiText.of(R.string.ai_error_model_required)
        val url = runCatching { URI(baseUrl) }.getOrNull()
            ?: return UiText.of(R.string.ai_error_invalid_url)
        if (url.scheme != "https" && url.scheme != "http") {
            return UiText.of(R.string.ai_error_scheme)
        }
        if (!url.userInfo.isNullOrEmpty()) return UiText.of(R.string.ai_error_user_info)
        if (url.scheme == "http") {
            if (credential.isNotEmpty()) return UiText.of(R.string.ai_error_cleartext_key)
            if (!isLocalHost(url.host)) return UiText.of(R.string.ai_error_cleartext_local)
        }
        return null
    }

    private fun buildEndpointUrl(baseUrl: String): String {
        val trimmed = baseUrl.trimEnd('/')
        return if (trimmed.endsWith(PATH_CHAT_COMPLETIONS)) trimmed else "$trimmed$PATH_CHAT_COMPLETIONS"
    }

    private fun isLocalHost(host: String): Boolean {
        if (host.equals("localhost", ignoreCase = true) || host == "::1") return true
        val octets = host.split('.').mapNotNull { it.toIntOrNull() }
        if (octets.size == 4) {
            if (octets[0] == 127 || octets[0] == 10) return true
            if (octets[0] == 172 && octets[1] in 16..31) return true
            if (octets[0] == 192 && octets[1] == 168) return true
        }
        return false
    }

    private companion object {
        const val PATH_CHAT_COMPLETIONS = "/chat/completions"
        val SYNTHETIC_CANDIDATE_IDS = listOf("c1", "c2", "c3")

        fun defaultRequestBody(modelId: String): String = JSONObject().apply {
            put("model", modelId)
            put("temperature", 0)
            put(
                "messages",
                JSONArray().put(
                    JSONObject().apply {
                        put("role", "user")
                        put(
                            "content",
                            "Rank the listed candidate media items by quality. Respond with JSON only: " +
                                "{\"rankedCandidateIds\":[\"c1\",\"c2\",\"c3\"]}. Every supplied ID must appear exactly once.",
                        )
                    },
                ),
            )
        }.toString()
    }
}

typealias RankingParser = (content: String, candidateIds: List<String>) -> List<String>

/**
 * Calls the endpoint through the shared `:core` client. The client's network interceptor strips
 * scoped headers (including Authorization) on cross-origin redirects, so the API key never leaves
 * the configured origin.
 */
class DefaultAiEndpointCaller(
    private val client: HttpClient,
    private val localAiClient: HttpClient? = null,
) : AiRankingConnectionTester.AiEndpointCaller {

    override suspend fun call(
        request: AiRankingConnectionTester.AiEndpointRequest,
    ): AiRankingConnectionTester.AiEndpointResponse {
        val ctx = RequestContext(url = request.url, headers = request.headers)
        val effectiveClient = if (localAiClient != null && isLoopbackEndpoint(request.url)) {
            localAiClient
        } else {
            client
        }
        val result = effectiveClient.postJson(ctx, request.body, maxBytes = MAX_RESPONSE_BYTES)
        return AiRankingConnectionTester.AiEndpointResponse(
            code = result.code,
            body = result.bytes?.toString(Charsets.UTF_8).orEmpty(),
        )
    }

    private fun isLoopbackEndpoint(rawUrl: String): Boolean {
        val host = runCatching { URI(rawUrl).host }.getOrNull()?.trim()?.removePrefix("[")?.removeSuffix("]")
            ?: return false
        return host.equals("localhost", ignoreCase = true) ||
            host == "127.0.0.1" ||
            host == "::1"
    }

    private companion object {
        const val MAX_RESPONSE_BYTES = 64_000L
    }
}
