package com.hyperdm.media.ranking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RankingRequestBuilderTest {

    private val builder = RankingRequestBuilder()
    private val snapshot = CandidateSnapshot(tabId = "t1", documentId = "d1", candidateIds = listOf("c1", "c2"))

    private val metadata = mapOf(
        "c1" to CandidateRankingMetadata("c1", streamType = "video", durationMs = 42_000L, qualityCount = 2, playbackAssociated = true),
        "c2" to CandidateRankingMetadata("c2", streamType = "hls", durationMs = null, qualityCount = 4, playbackAssociated = false),
    )

    @Test
    fun `payload contains only candidate IDs and minimal metadata`() {
        val request = builder.build("model-x", snapshot, metadata)
        val payload = request.userContent.substringAfter('\n')
        val root = StrictJson.parse(payload) as JsonValue.Obj

        val candidateIds = (root.members["candidateIds"] as JsonValue.Arr).items.map { (it as JsonValue.Str).value }
        assertEquals(listOf("c1", "c2"), candidateIds)

        val rawMeta = (root.members["metadata"] as JsonValue.Arr).items.map { it as JsonValue.Obj }
        assertEquals(2, rawMeta.size)
        val first = rawMeta.first().members
        assertEquals(setOf("candidateId", "streamType", "durationMs", "qualityCount", "playbackAssociated"), first.keys)
    }

    @Test
    fun `payload never contains URL-like or private fields`() {
        val request = builder.build("model-x", snapshot, metadata)
        assertFalse("url", request.jsonBody.contains("url"))
        assertFalse("http", request.jsonBody.contains("http"))
        assertFalse("cookie", request.jsonBody.contains("cookie"))
        assertFalse("header", request.jsonBody.contains("header"))
        assertFalse("token", request.jsonBody.contains("token"))
        assertFalse("page text", request.jsonBody.contains("text"))
        assertFalse("tab id", request.jsonBody.contains("t1"))
        assertFalse("document id", request.jsonBody.contains("d1"))
    }

    @Test
    fun `metadata for ids outside the snapshot is dropped`() {
        val request = builder.build("m", snapshot, metadata + ("c9" to CandidateRankingMetadata("c9", streamType = "video")))
        val payload = request.userContent.substringAfter('\n')
        val rawMeta = (StrictJson.parse(payload) as JsonValue.Obj).members["metadata"] as JsonValue.Arr
        assertEquals(2, rawMeta.items.size)
    }

    @Test
    fun `chat completion envelope shape is OpenAI-compatible`() {
        val request = builder.build("model-x", snapshot)
        val root = StrictJson.parse(request.jsonBody) as JsonValue.Obj
        assertEquals("model-x", (root.members["model"] as JsonValue.Str).value)
        val messages = (root.members["messages"] as JsonValue.Arr).items
        assertEquals(1, messages.size)
        val message = (messages.first() as JsonValue.Obj).members
        assertEquals("user", (message["role"] as JsonValue.Str).value)
        assertTrue((message["content"] as JsonValue.Str).value.startsWith(builderInstructionPrefix()))
    }

    @Test
    fun `model ID and candidate IDs are JSON-escaped`() {
        val snap = CandidateSnapshot("t", "d", listOf("a\"b", "c\\d"))
        val request = builder.build("mod\"el", snap)
        val root = StrictJson.parse(request.jsonBody) as JsonValue.Obj
        assertEquals("mod\"el", (root.members["model"] as JsonValue.Str).value)
        val payload = request.userContent.substringAfter('\n')
        val ids = (StrictJson.parse(payload) as JsonValue.Obj).members["candidateIds"] as JsonValue.Arr
        assertEquals(listOf("a\"b", "c\\d"), ids.items.map { (it as JsonValue.Str).value })
    }

    private fun builderInstructionPrefix(): String = "Reorder the given candidate IDs"
}
