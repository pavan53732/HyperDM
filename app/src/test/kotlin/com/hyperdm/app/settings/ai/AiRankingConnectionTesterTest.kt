package com.hyperdm.app.settings.ai

import com.google.common.truth.Truth.assertThat
import com.hyperdm.app.R
import com.hyperdm.app.settings.ai.AiRankingConnectionTester.AiEndpointRequest
import com.hyperdm.app.settings.ai.AiRankingConnectionTester.AiEndpointResponse
import com.hyperdm.app.ui.UiText
import com.hyperdm.media.ranking.RankingFormatException
import kotlinx.coroutines.test.runTest
import org.junit.Test

class AiRankingConnectionTesterTest {

    private class RecordingCaller(
        var handler: (AiEndpointRequest) -> AiEndpointResponse = {
            AiEndpointResponse(200, """{"rankedCandidateIds":["c1","c2","c3"]}""")
        },
    ) : AiRankingConnectionTester.AiEndpointCaller {
        val requests = mutableListOf<AiEndpointRequest>()

        override suspend fun call(request: AiEndpointRequest): AiEndpointResponse {
            requests += request
            return handler(request)
        }
    }

    /**
     * A contract-accurate test double for the shared parser. Production code always uses the real
     * [com.hyperdm.media.ranking.RankParser] from `:media` (exercised by Assignment 18's tests); this fake only
     * lets the tester's own logic be tested on the JVM without Android's org.json.
     */
    private val strictFakeParser: RankingParser = { content, candidateIds ->
        val ids = Regex("\"rankedCandidateIds\"\\s*:\\s*\\[([^\\]]*)\\]")
            .find(content)?.groupValues?.get(1)
            ?.split(",")?.map { it.trim().trim('"') }
            ?: throw RankingFormatException("Response is not a JSON object")
        if (ids.size != candidateIds.size || ids.toSet() != candidateIds.toSet()) {
            throw RankingFormatException("IDs do not match the candidate snapshot exactly")
        }
        if (ids.toSet().size != ids.size) {
            throw RankingFormatException("Duplicate ID: ${ids.joinToString()}")
        }
        ids
    }

    private fun tester(
        caller: RecordingCaller = RecordingCaller(),
        parser: RankingParser = strictFakeParser,
        body: (String) -> String = { "{\"model\":\"$it\"}" },
    ) = AiRankingConnectionTester(caller = caller, parser = parser, bodyBuilder = body)

    @Test
    fun `valid response verifies with ordered ids`() = runTest {
        val caller = RecordingCaller()
        val outcome = tester(caller).test("https://example.com/v1", "model-x", "")
        assertThat(outcome).isInstanceOf(AiRankingTestOutcome.Verified::class.java)
        assertThat((outcome as AiRankingTestOutcome.Verified).rankedIds)
            .containsExactly("c1", "c2", "c3").inOrder()
        assertThat(caller.requests).hasSize(1)
        assertThat(caller.requests[0].url).isEqualTo("https://example.com/v1/chat/completions")
        assertThat(caller.requests[0].body).contains("model-x")
        assertThat(caller.requests[0].headers).doesNotContainKey("Authorization")
    }

    @Test
    fun `non-200 response fails`() = runTest {
        val caller = RecordingCaller { AiEndpointResponse(404, "not found") }
        val outcome = tester(caller).test("https://example.com/v1", "model-x", "")
        assertThat(outcome)
            .isEqualTo(AiRankingTestOutcome.Failed(UiText.of(R.string.ai_error_http_code, 404)))
    }

    @Test
    fun `parser rejection maps to format failure`() = runTest {
        val outcome = tester(
            parser = { _, _ -> throw RankingFormatException("Duplicate ID") },
        ).test("https://example.com/v1", "model-x", "")
        assertThat(outcome)
            .isEqualTo(AiRankingTestOutcome.Failed(UiText.of(R.string.ai_error_format)))
    }

    @Test
    fun `blank fields fail without calling the endpoint`() = runTest {
        val caller = RecordingCaller()
        val tester = tester(caller)
        assertThat(tester.test("", "model-x", ""))
            .isEqualTo(AiRankingTestOutcome.Failed(UiText.of(R.string.ai_error_base_url_required)))
        assertThat(tester.test("https://example.com/v1", "", ""))
            .isEqualTo(AiRankingTestOutcome.Failed(UiText.of(R.string.ai_error_model_required)))
        assertThat(caller.requests).isEmpty()
    }

    @Test
    fun `key over cleartext remote endpoint is rejected`() = runTest {
        val caller = RecordingCaller()
        val outcome = tester(caller).test("http://api.example.com/v1", "m", "sk-abc")
        assertThat(outcome)
            .isEqualTo(AiRankingTestOutcome.Failed(UiText.of(R.string.ai_error_cleartext_key)))
        assertThat(caller.requests).isEmpty()
    }

    @Test
    fun `cleartext local keyless endpoint is allowed`() = runTest {
        val caller = RecordingCaller()
        val outcome = tester(caller).test("http://127.0.0.1:8080/v1", "m", "")
        assertThat(outcome).isInstanceOf(AiRankingTestOutcome.Verified::class.java)
        assertThat(caller.requests[0].url).isEqualTo("http://127.0.0.1:8080/v1/chat/completions")
        assertThat(caller.requests[0].headers).doesNotContainKey("Authorization")
    }

    @Test
    fun `cleartext non-local endpoint is rejected even without a key`() = runTest {
        val caller = RecordingCaller()
        val outcome = tester(caller).test("http://public.example.com/v1", "m", "")
        assertThat(outcome)
            .isEqualTo(AiRankingTestOutcome.Failed(UiText.of(R.string.ai_error_cleartext_local)))
        assertThat(caller.requests).isEmpty()
    }

    @Test
    fun `key is sent only to configured origin over HTTPS`() = runTest {
        val caller = RecordingCaller()
        val outcome = tester(caller).test("https://api.example.com/v1", "m", " sk-secret ")
        assertThat(outcome).isInstanceOf(AiRankingTestOutcome.Verified::class.java)
        assertThat(caller.requests[0].headers["Authorization"]).isEqualTo("Bearer sk-secret")
    }

    @Test
    fun `userinfo in base url is rejected`() = runTest {
        val caller = RecordingCaller()
        val outcome = tester(caller).test("https://user:pw@api.example.com/v1", "m", "")
        assertThat(outcome)
            .isEqualTo(AiRankingTestOutcome.Failed(UiText.of(R.string.ai_error_user_info)))
        assertThat(caller.requests).isEmpty()
    }

    @Test
    fun `already-suffixed chat completions path is not doubled`() = runTest {
        val caller = RecordingCaller()
        tester(caller).test("https://example.com/v1/chat/completions", "m", "")
        assertThat(caller.requests[0].url).isEqualTo("https://example.com/v1/chat/completions")
    }

    @Test
    fun `network exception maps to failure`() = runTest {
        val caller = RecordingCaller { throw RuntimeException("refused") }
        val outcome = tester(caller).test("https://example.com/v1", "m", "")
        assertThat(outcome)
            .isEqualTo(AiRankingTestOutcome.Failed(UiText.of(R.string.ai_error_connection)))
    }
}
