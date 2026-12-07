package com.hyperdm.media.ranking

import com.hyperdm.media.MediaCandidate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RankingClientTest {

    private fun interface FakeTransport : RankingTransport {
        override suspend fun postChatCompletion(request: ModelRequest): String
    }

    private fun candidate(id: String) = MediaCandidate(
        id = id,
        url = "https://cdn.example/video.mp4",
        hostLabel = "cdn.example/…",
        sourceType = com.hyperdm.media.SourceType.DIRECT,
        confirmed = true,
        tabId = "t1",
        documentId = "d1",
        contentType = null,
        contentLength = null,
        displayName = null,
        durationMs = 1000L,
    )

    private val candidates = listOf(candidate("c1"), candidate("c2"))
    private val snapshot = CandidateSnapshot("t1", "d1", listOf("c1", "c2"))

    private val client = RankingClient()

    // ---------- Live ranking: success ----------

    @Test
    fun `applies valid model ranking`() = runBlocking {
        val transport = FakeTransport { """{"rankedCandidateIds":["c2","c1"]}""" }
        val outcome = client.rank(snapshot, candidates, transport = transport, modelId = "m")
        assertEquals(RankingOutcome.ModelRanking(listOf("c2", "c1")), outcome)
    }

    // ---------- Live ranking: fallback paths ----------

    @Test
    fun `falls back when model ranking is disabled`() = runBlocking {
        val transport = FakeTransport { """{"rankedCandidateIds":["c2","c1"]}""" }
        assertEquals(
            RankingOutcome.LocalRanking(LocalRankingReason.MODEL_DISABLED),
            client.rank(snapshot, candidates, transport = transport, enabled = false),
        )
    }

    @Test
    fun `falls back when there are no candidates`() = runBlocking {
        val empty = CandidateSnapshot("t1", "d1", emptyList())
        assertEquals(
            RankingOutcome.LocalRanking(LocalRankingReason.NO_CANDIDATES),
            client.rank(empty, emptyList(), transport = FakeTransport { "{}" }),
        )
    }

    @Test
    fun `falls back when no transport is wired`() = runBlocking {
        assertEquals(
            RankingOutcome.LocalRanking(LocalRankingReason.TRANSPORT_ERROR),
            client.rank(snapshot, candidates, transport = null),
        )
    }

    @Test
    fun `falls back on transport error`() = runBlocking {
        val transport = object : RankingTransport {
            override suspend fun postChatCompletion(request: ModelRequest): String =
                throw TransportException("boom")
        }
        assertEquals(
            RankingOutcome.LocalRanking(LocalRankingReason.TRANSPORT_ERROR),
            client.rank(snapshot, candidates, transport = transport),
        )
    }

    @Test
    fun `falls back on malformed response`() = runBlocking {
        val transport = FakeTransport { "this is not json" }
        assertEquals(
            RankingOutcome.LocalRanking(LocalRankingReason.INVALID_RESPONSE),
            client.rank(snapshot, candidates, transport = transport),
        )
    }

    @Test
    fun `falls back on ranking-format violation`() = runBlocking {
        val duplicate = FakeTransport { """{"rankedCandidateIds":["c1","c1"]}""" }
        assertEquals(
            RankingOutcome.LocalRanking(LocalRankingReason.INVALID_RESPONSE),
            client.rank(snapshot, candidates, transport = duplicate),
        )
        val unknown = FakeTransport { """{"rankedCandidateIds":["c1","c3"]}""" }
        assertEquals(
            RankingOutcome.LocalRanking(LocalRankingReason.INVALID_RESPONSE),
            client.rank(snapshot, candidates, transport = unknown),
        )
    }

    // ---------- Staleness ----------

    @Test
    fun `discards results for an outdated document`() = runBlocking {
        val transport = FakeTransport { """{"rankedCandidateIds":["c2","c1"]}""" }
        val current = CandidateSnapshot("t1", "d2", listOf("c1", "c2"))
        assertEquals(
            RankingOutcome.LocalRanking(LocalRankingReason.OUTDATED_SNAPSHOT),
            client.rank(snapshot, candidates, transport = transport, current = current),
        )
    }

    @Test
    fun `discards results for an outdated tab`() = runBlocking {
        val transport = FakeTransport { """{"rankedCandidateIds":["c2","c1"]}""" }
        val current = CandidateSnapshot("t2", "d1", listOf("c1", "c2"))
        assertEquals(
            RankingOutcome.LocalRanking(LocalRankingReason.OUTDATED_SNAPSHOT),
            client.rank(snapshot, candidates, transport = transport, current = current),
        )
    }

    @Test
    fun `discards results for an outdated candidate snapshot`() = runBlocking {
        val transport = FakeTransport { """{"rankedCandidateIds":["c2","c1"]}""" }
        val current = CandidateSnapshot("t1", "d1", listOf("c1", "c2", "c3"))
        assertEquals(
            RankingOutcome.LocalRanking(LocalRankingReason.OUTDATED_SNAPSHOT),
            client.rank(snapshot, candidates, transport = transport, current = current),
        )
    }

    @Test
    fun `staleness is checked before calling the transport`() = runBlocking {
        var called = false
        val transport = FakeTransport {
            called = true
            """{"rankedCandidateIds":["c2","c1"]}"""
        }
        val current = CandidateSnapshot("t2", "d1", listOf("c1", "c2"))
        client.rank(snapshot, candidates, transport = transport, current = current)
        assertTrue("transport must not be called for a stale snapshot", !called)
    }

    // ---------- Test Connection ----------

    @Test
    fun `test connection verifies a valid response`() = runBlocking {
        val transport = FakeTransport { """{"rankedCandidateIds":["c2","c1","c3"]}""" }
        val result = client.testConnection(transport, modelId = "m")
        assertEquals(TestConnectionResult.Verified(listOf("c2", "c1", "c3")), result)
    }

    @Test
    fun `test connection fails with ranking-format error on invalid response`() = runBlocking {
        val transport = FakeTransport { """{"rankedCandidateIds":["c2","c1"]}""" } // missing c3
        val result = client.testConnection(transport, modelId = "m")
        assertTrue(result is TestConnectionResult.Failed)
        result as TestConnectionResult.Failed
        assertEquals(TestConnectionFailure.RANKING_FORMAT, result.reason)
    }

    @Test
    fun `test connection fails with transport error when unreachable`() = runBlocking {
        val transport = object : RankingTransport {
            override suspend fun postChatCompletion(request: ModelRequest): String =
                throw TransportException("connection refused")
        }
        val result = client.testConnection(transport, modelId = "m")
        assertTrue(result is TestConnectionResult.Failed)
        result as TestConnectionResult.Failed
        assertEquals(TestConnectionFailure.TRANSPORT, result.reason)
    }

    @Test
    fun `test connection uses synthetic candidates`() = runBlocking {
        val synthetic = SyntheticCandidates.snapshot()
        var seenSnapshot: List<String>? = null
        val transport = object : RankingTransport {
            override suspend fun postChatCompletion(request: ModelRequest): String {
                val payload = request.userContent.substringAfter('\n')
                val root = StrictJson.parse(payload) as JsonValue.Obj
                val idsArray = root.members["candidateIds"] as JsonValue.Arr
                seenSnapshot = idsArray.items.map { (it as JsonValue.Str).value }
                val ids = payload.substringAfter("[").substringBefore("]")
                return """{"rankedCandidateIds":[$ids]}"""
            }
        }
        val result = client.testConnection(transport, modelId = "m")
        assertEquals(synthetic.candidateIds, seenSnapshot)
        assertTrue(result is TestConnectionResult.Verified)
    }

    // ---------- Sanity on local ranking interface ----------

    @Test
    fun `local ranking orders confirmed longer candidates first`() {
        val ranked = client.localRank(candidates + candidate("c3").copy(durationMs = 9000L))
        assertEquals(listOf("c3", "c1", "c2"), ranked)
    }
}
