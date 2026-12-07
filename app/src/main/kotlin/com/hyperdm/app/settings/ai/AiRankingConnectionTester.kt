package com.hyperdm.app.settings.ai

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
    data class Failed(val message: String) : AiRankingTestOutcome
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
    private val caller: AiEndpointCaller = DefaultAiEndpointCaller(HttpClient()),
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
                AiRankingTestOutcome.Failed("Model endpoint returned HTTP ${response.code}")
            } else {
                try {
                    AiRankingTestOutcome.Verified(parser(response.body, candidateIds))
                } catch (e: RankingFormatException) {
                    AiRankingTestOutcome.Failed(e.message ?: "Ranking response format error")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AiRankingTestOutcome.Failed(e.message ?: "Connection failed")
        }
    }

    private fun validate(baseUrl: String, modelId: String, credential: String): String? {
        if (baseUrl.isEmpty()) return "Enter a Base URL"
        if (modelId.isEmpty()) return "Enter a Model ID"
        val url = runCatching { URI(baseUrl) }.getOrNull()
            ?: return "Base URL is not a valid URL"
        if (url.scheme != "https" && url.scheme != "http") return "Base URL must use http or https"
        if (!url.userInfo.isNullOrEmpty()) return "Base URL must not contain user info"
        if (url.scheme == "http") {
            if (credential.isNotEmpty()) return "Cleartext HTTP is only allowed without an API key"
            if (!isLocalHost(url.host)) return "Cleartext HTTP is confined to local endpoints"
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
) : AiRankingConnectionTester.AiEndpointCaller {

    override suspend fun call(
        request: AiRankingConnectionTester.AiEndpointRequest,
    ): AiRankingConnectionTester.AiEndpointResponse {
        val ctx = RequestContext(url = request.url, headers = request.headers)
        val result = client.postJson(ctx, request.body, maxBytes = MAX_RESPONSE_BYTES)
        return AiRankingConnectionTester.AiEndpointResponse(
            code = result.code,
            body = result.bytes?.toString(Charsets.UTF_8).orEmpty(),
        )
    }

    private companion object {
        const val MAX_RESPONSE_BYTES = 64_000L
    }
}
