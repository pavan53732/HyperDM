package com.hyperdm.media.ranking

import com.hyperdm.media.MediaCandidate
import com.hyperdm.media.MediaVariant
import com.hyperdm.media.SourceType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveRankingCoordinatorTest {

    private class FakeTransport(
        private val response: String,
        private val onPost: () -> Unit = {},
    ) : RankingTransport {
        var request: ModelRequest? = null
            private set

        override suspend fun postChatCompletion(request: ModelRequest): String {
            this.request = request
            onPost()
            return response
        }
    }

    private val failingTransport = object : RankingTransport {
        override suspend fun postChatCompletion(request: ModelRequest): String =
            throw TransportException("connection refused")
    }

    private fun candidate(
        id: String,
        durationMs: Long? = 1_000L,
        confirmed: Boolean = true,
        variants: Int = 0,
        url: String = "https://cdn.example/media/$id.mp4",
        displayName: String? = null,
    ) = MediaCandidate(
        id = id,
        url = url,
        hostLabel = "cdn.example/…",
        sourceType = SourceType.DIRECT,
        confirmed = confirmed,
        tabId = "t1",
        documentId = "d1",
        contentType = "video/mp4",
        contentLength = 100L,
        durationMs = durationMs,
        displayName = displayName,
        variants = List(variants) { MediaVariant(url = "https://cdn.example/media/$id-$it.m3u8") },
    )

    private val candidates = listOf(
        candidate("c1", durationMs = 1_000L),
        candidate("c2", durationMs = 2_000L),
        candidate("c3", durationMs = 3_000L),
    )

    /** The order local ranking produces for [candidates]: confirmed, then longest. */
    private val localOrder = listOf("c3", "c2", "c1")

    private val target = RankingTarget(tabId = "t1", documentId = "d1")

    private val configured = LiveRankingConfig(
        enabled = true,
        baseUrl = "https://ai.example/v1",
        modelId = "test-model",
        hasCredential = true,
    )

    private fun coordinator(transport: RankingTransport?) =
        LiveRankingCoordinator(transportFactory = { transport })

    private fun rank(
        transport: RankingTransport?,
        config: LiveRankingConfig = configured,
        candidates: List<MediaCandidate> = this.candidates,
        currentSnapshot: () -> CandidateSnapshot = {
            CandidateSnapshot.of(candidates, target.tabId, target.documentId)
        },
    ): LiveRankingResult = runBlocking {
        coordinator(transport).rank(target, candidates, config, currentSnapshot)
    }

    // ---------- Disabled / unconfigured ----------

    @Test
    fun `disabled model keeps local ranking and never creates a transport`() {
        var factoryCalls = 0
        val transport = FakeTransport("""{"rankedCandidateIds":["c2","c1","c3"]}""")
        val coordinator = LiveRankingCoordinator(
            transportFactory = {
                factoryCalls++
                transport
            },
        )
        val result = runBlocking {
            coordinator.rank(target, candidates, configured.copy(enabled = false))
        }
        assertEquals(LiveRankingOutcome.LocalFallback(LocalRankingReason.MODEL_DISABLED), result.outcome)
        assertEquals(0, factoryCalls)
        assertNull(transport.request)
        assertEquals(localOrder, coordinator.localOrder(candidates))
    }

    @Test
    fun `unconfigured model keeps local ranking and sends nothing`() {
        val transport = FakeTransport("""{"rankedCandidateIds":["c2","c1","c3"]}""")
        val result = rank(transport, config = configured.copy(baseUrl = ""))
        assertTrue(result.outcome is LiveRankingOutcome.LocalFallback)
        val reason = (result.outcome as LiveRankingOutcome.LocalFallback).reason
        assertTrue(
            "unconfigured must be MODEL_DISABLED or TRANSPORT_ERROR, was $reason",
            reason == LocalRankingReason.MODEL_DISABLED || reason == LocalRankingReason.TRANSPORT_ERROR,
        )
        assertNull(transport.request)
        assertEquals(localOrder, coordinator(transport).localOrder(candidates))
    }

    @Test
    fun `missing transport keeps local ranking`() {
        val result = rank(null)
        assertEquals(LiveRankingOutcome.LocalFallback(LocalRankingReason.TRANSPORT_ERROR), result.outcome)
        assertEquals(localOrder, coordinator(null).localOrder(candidates))
    }

    // ---------- Valid model response ----------

    @Test
    fun `valid model response applies the model order`() {
        val transport = FakeTransport("""{"rankedCandidateIds":["c2","c1","c3"]}""")
        val result = rank(transport)
        assertEquals(LiveRankingOutcome.ModelApplied(listOf("c2", "c1", "c3")), result.outcome)
    }

    // ---------- Invalid model responses ----------

    private fun assertInvalid(response: String, label: String) {
        val transport = FakeTransport(response)
        val result = rank(transport)
        assertEquals(
            "$label must fall back to local ranking",
            LiveRankingOutcome.LocalFallback(LocalRankingReason.INVALID_RESPONSE),
            result.outcome,
        )
        assertEquals(localOrder, coordinator(transport).localOrder(candidates))
    }

    @Test
    fun `missing id response falls back to local ranking`() =
        assertInvalid("""{"rankedCandidateIds":["c2","c1"]}""", "missing id")

    @Test
    fun `duplicate id response falls back to local ranking`() =
        assertInvalid("""{"rankedCandidateIds":["c2","c1","c1"]}""", "duplicate id")

    @Test
    fun `unknown id response falls back to local ranking`() =
        assertInvalid("""{"rankedCandidateIds":["c2","c1","c9"]}""", "unknown id")

    @Test
    fun `malformed json response falls back to local ranking`() =
        assertInvalid("```json\n{\"rankedCandidateIds\":[\"c2\",\"c1\",\"c3\"]}\n```", "malformed json")

    // ---------- Staleness between request and apply ----------

    @Test
    fun `document change between request and apply discards the model result`() {
        var documentId = "d1"
        val transport = FakeTransport("""{"rankedCandidateIds":["c2","c1","c3"]}""") {
            documentId = "d2"
        }
        val result = rank(
            transport,
            currentSnapshot = { CandidateSnapshot.of(candidates, "t1", documentId) },
        )
        assertNotNull("the request must have been sent before the document changed", transport.request)
        assertEquals(LiveRankingOutcome.LocalFallback(LocalRankingReason.OUTDATED_SNAPSHOT), result.outcome)
    }

    @Test
    fun `tab change between request and apply discards the model result`() {
        var tabId = "t1"
        val transport = FakeTransport("""{"rankedCandidateIds":["c2","c1","c3"]}""") {
            tabId = "t2"
        }
        val result = rank(
            transport,
            currentSnapshot = { CandidateSnapshot.of(candidates, tabId, "d1") },
        )
        assertNotNull(transport.request)
        assertEquals(LiveRankingOutcome.LocalFallback(LocalRankingReason.OUTDATED_SNAPSHOT), result.outcome)
    }

    @Test
    fun `candidate snapshot change between request and apply discards the model result`() {
        var ids = candidates.map { it.id }
        val transport = FakeTransport("""{"rankedCandidateIds":["c2","c1","c3"]}""") {
            ids = ids + "c4"
        }
        val result = rank(
            transport,
            currentSnapshot = { CandidateSnapshot("t1", "d1", ids) },
        )
        assertNotNull(transport.request)
        assertEquals(LiveRankingOutcome.LocalFallback(LocalRankingReason.OUTDATED_SNAPSHOT), result.outcome)
    }

    // ---------- Transport failures ----------

    @Test
    fun `transport exception falls back to local ranking`() {
        val result = rank(failingTransport)
        assertEquals(LiveRankingOutcome.LocalFallback(LocalRankingReason.TRANSPORT_ERROR), result.outcome)
        assertEquals(localOrder, coordinator(failingTransport).localOrder(candidates))
    }

    // ---------- Privacy of the request ----------

    @Test
    fun `request carries only opaque ids and allowed metadata`() {
        val items = listOf(
            candidate(
                "c1",
                durationMs = 4_000L,
                variants = 2,
                url = "https://cdn.example/private/video.mp4?token=SECRET-TOKEN",
                displayName = "Page Heading Text",
            ),
            candidate(
                "c2",
                confirmed = false,
                url = "https://other.example/a.m3u8?sig=abc",
            ),
        )
        val transport = FakeTransport("""{"rankedCandidateIds":["c2","c1"]}""")
        rank(transport, candidates = items)

        val request = requireNotNull(transport.request)
        val payload = request.userContent + "\n" + request.jsonBody

        listOf(
            "https://",
            "cdn.example",
            "other.example",
            "SECRET-TOKEN",
            "token=",
            "sig=abc",
            "video.mp4",
            "a.m3u8",
            "Page Heading Text",
            "Cookie",
            "cookie",
            "Authorization",
            "Bearer",
            "Referer",
            "User-Agent",
            "hostLabel",
            "displayName",
            "contentType",
        ).forEach { forbidden ->
            assertFalse("payload must not contain '$forbidden'", payload.contains(forbidden))
        }

        val root = StrictJson.parse(request.userContent.substringAfter('\n')) as JsonValue.Obj
        assertEquals(setOf("candidateIds", "metadata"), root.members.keys)
        val sentIds = (root.members["candidateIds"] as JsonValue.Arr).items
            .map { (it as JsonValue.Str).value }
        assertEquals(items.map { it.id }, sentIds)

        val allowed = setOf(
            "candidateId",
            "streamType",
            "durationMs",
            "qualityCount",
            "playbackAssociated",
        )
        val metadata = (root.members["metadata"] as JsonValue.Arr).items
        assertEquals(items.size, metadata.size)
        metadata.forEach { item ->
            val fields = (item as JsonValue.Obj).members.keys
            assertTrue("unexpected metadata fields: $fields", allowed.containsAll(fields))
        }
        assertTrue(payload.contains("\"streamType\":\"direct\""))
        assertTrue(payload.contains("\"playbackAssociated\":false"))
        assertTrue(payload.contains("\"qualityCount\":2"))
        assertTrue(payload.contains("\"durationMs\":4000"))
    }

    @Test
    fun `status text is redacted`() {
        val secretConfig = configured.copy(
            baseUrl = "https://secret-host.example/v1",
            modelId = "secret-model-42",
        )
        val results = listOf(
            rank(null, config = secretConfig),
            rank(FakeTransport("""{"rankedCandidateIds":["c2","c1","c3"]}"""), config = secretConfig.copy(enabled = false)),
            rank(FakeTransport("not json"), config = secretConfig),
        )
        results.forEach { result ->
            assertFalse(result.status.contains("secret-host.example"))
            assertFalse(result.status.contains("secret-model-42"))
            assertFalse(result.status.contains("https://"))
        }
    }

    // ---------- Ordering helper ----------

    @Test
    fun `applyOrder only reorders existing candidates`() {
        val ordered = coordinator(null).applyOrder(candidates, listOf("c2", "c3", "c1"))
        assertEquals(listOf("c2", "c3", "c1"), ordered.map { it.id })
        assertEquals(candidates.size, ordered.size)
        assertEquals(candidates.toSet(), ordered.toSet())
        assertEquals(candidates.map { it.url }.toSet(), ordered.map { it.url }.toSet())
    }

    @Test
    fun `applyOrder ignores an order that is not a permutation`() {
        val subject = coordinator(null)
        val invalidOrders = listOf(
            listOf("c2", "c2", "c1", "c9"), // duplicate and unknown
            listOf("c2", "c1"), // missing
            listOf("c1", "c2", "c3", "c4"), // extra
        )
        invalidOrders.forEach { order ->
            assertEquals("order $order must be ignored", candidates, subject.applyOrder(candidates, order))
        }
    }
}
