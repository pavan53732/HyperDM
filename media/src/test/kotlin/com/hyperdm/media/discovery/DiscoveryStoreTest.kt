package com.hyperdm.media.discovery

import com.hyperdm.core.media.MediaObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryStoreTest {

    private val store = DiscoveryStore.empty()

    private fun begin() = store.beginDocument("t1", "d1")

    private fun mediaObservation(
        url: String,
        contentType: String = "video/mp4",
        status: Int = 200,
        documentId: String? = "d1",
        tabId: String? = "t1",
    ) = MediaObservation(
        url = url,
        contentType = contentType,
        statusCode = status,
        tabId = tabId,
        documentId = documentId,
        contentLength = null,
        contentDisposition = null,
        resourceType = null,
    )

    private fun declared(url: String, kind: DeclarationKind = DeclarationKind.VIDEO_ELEMENT) =
        DeclaredMedia(url, kind)

    @Test
    fun `declarations start possible with markup origin`() {
        begin()
        store.submitDeclarations("d1", listOf(declared("https://cdn.example/v.mp4")))
        val c = store.snapshot().single()
        assertEquals(Confidence.POSSIBLE, c.confidence)
        assertEquals(SourceOrigin.MARKUP, c.primaryOrigin)
        assertTrue(SourceOrigin.NETWORK !in c.origins)
    }

    @Test
    fun `supported direct observation confirms a declared candidate without duplicate`() {
        begin()
        store.submitDeclarations("d1", listOf(declared("https://cdn.example/v.mp4")))
        store.observe(mediaObservation("https://cdn.example/v.mp4"))

        val all = store.snapshot()
        assertEquals(1, all.size)
        val c = all.single()
        assertEquals(Confidence.CONFIRMED, c.confidence)
        assertEquals(SourceOrigin.MARKUP, c.primaryOrigin)
        assertTrue(SourceOrigin.NETWORK in c.origins)
        assertEquals(listOf(c.key), store.confirmedCandidates().map { it.key })
        assertTrue(store.possibleCandidates().isEmpty())
    }

    @Test
    fun `manifest observation keeps the candidate possible until eligibility`() {
        begin()
        store.submitDeclarations("d1", listOf(declared("https://cdn.example/live.m3u8", DeclarationKind.MANIFEST_REFERENCE)))
        store.observe(mediaObservation("https://cdn.example/live.m3u8", contentType = "application/vnd.apple.mpegurl"))
        val c = store.snapshot().single()
        assertEquals(Confidence.POSSIBLE, c.confidence)
        assertTrue(SourceOrigin.NETWORK in c.origins)
        assertTrue(store.confirmedCandidates().isEmpty())
    }

    @Test
    fun `previously unknown supported observation creates a confirmed network candidate`() {
        begin()
        store.observe(mediaObservation("https://cdn.example/unknown.mp4"))
        val c = store.snapshot().single()
        assertEquals(SourceOrigin.NETWORK, c.primaryOrigin)
        assertEquals(Confidence.CONFIRMED, c.confidence)
    }

    @Test
    fun `non-2xx observation does not create or confirm`() {
        begin()
        store.observe(mediaObservation("https://cdn.example/v.mp4", status = 403))
        assertTrue(store.snapshot().isEmpty())
    }

    @Test
    fun `non-media content type is ignored`() {
        begin()
        store.submitDeclarations("d1", listOf(declared("https://cdn.example/v.mp4")))
        store.observe(mediaObservation("https://cdn.example/v.mp4", contentType = "text/html"))
        assertTrue(store.snapshot().single().confidence == Confidence.POSSIBLE)
    }

    @Test
    fun `failed observation never demotes a confirmed candidate`() {
        begin()
        store.submitDeclarations("d1", listOf(declared("https://cdn.example/v.mp4")))
        store.observe(mediaObservation("https://cdn.example/v.mp4"))
        store.observe(mediaObservation("https://cdn.example/v.mp4", contentType = "text/html"))
        store.observe(mediaObservation("https://cdn.example/v.mp4", status = 403))
        assertEquals(Confidence.CONFIRMED, store.snapshot().single().confidence)
    }

    @Test
    fun `stale-document observations are ignored`() {
        begin()
        store.submitDeclarations("d1", listOf(declared("https://cdn.example/v.mp4")))
        store.observe(mediaObservation("https://cdn.example/v.mp4", documentId = "d-old"))
        assertTrue(store.snapshot().single().confidence == Confidence.POSSIBLE)
        assertEquals(1, store.snapshot().size)
    }

    @Test
    fun `declarations for a foreign document are ignored`() {
        begin()
        store.submitDeclarations("d-other", listOf(declared("https://cdn.example/v.mp4")))
        assertTrue(store.snapshot().isEmpty())
    }

    @Test
    fun `beginDocument drops candidates from the previous document`() {
        begin()
        store.submitDeclarations("d1", listOf(declared("https://cdn.example/v.mp4")))
        store.observe(mediaObservation("https://cdn.example/v.mp4"))
        assertEquals(1, store.confirmedCandidates().size)

        store.beginDocument("t1", "d2")
        assertTrue(store.snapshot().isEmpty())
        // Late observation from the old document must not repopulate the new one.
        store.observe(mediaObservation("https://cdn.example/v.mp4", documentId = "d1"))
        assertTrue(store.snapshot().isEmpty())
    }

    @Test
    fun `distinct signed urls are never merged`() {
        begin()
        store.submitDeclarations(
            "d1",
            listOf(
                declared("https://cdn.example/v.mp4?token=111"),
                declared("https://cdn.example/v.mp4?token=222"),
            ),
        )
        store.observe(mediaObservation("https://cdn.example/v.mp4?token=111"))
        assertEquals(2, store.snapshot().size)
        assertEquals(
            listOf("https://cdn.example/v.mp4?token=111"),
            store.confirmedCandidates().map { it.key },
        )
    }

    @Test
    fun `user-shared link is possible until explicit confirmation`() {
        begin()
        store.markUserShared("https://files.example.com/clip.mp4")
        val c = store.snapshot().single()
        assertEquals(SourceOrigin.USER_SHARED, c.primaryOrigin)
        assertEquals(Confidence.POSSIBLE, c.confidence)

        store.confirmUserCandidate("https://files.example.com/clip.mp4")
        assertEquals(Confidence.CONFIRMED, store.snapshot().single().confidence)
    }

    @Test
    fun `user-shared link stays user-shared after a confirming observation`() {
        begin()
        store.markUserShared("https://files.example.com/clip.mp4")
        store.observe(mediaObservation("https://files.example.com/clip.mp4"))
        val c = store.snapshot().single()
        assertEquals(SourceOrigin.USER_SHARED, c.primaryOrigin)
        assertTrue(SourceOrigin.NETWORK in c.origins)
    }

    @Test
    fun `candidatesFor separates by primary origin`() {
        begin()
        store.submitDeclarations("d1", listOf(declared("https://cdn.example/from-markup.mp4")))
        store.observe(mediaObservation("https://cdn.example/from-network.mp4"))
        store.markUserShared("https://files.example.com/shared.mp4")

        assertEquals(
            listOf("https://cdn.example/from-markup.mp4"),
            store.candidatesFor(SourceOrigin.MARKUP).map { it.key },
        )
        assertEquals(
            listOf("https://cdn.example/from-network.mp4"),
            store.candidatesFor(SourceOrigin.NETWORK).map { it.key },
        )
        assertEquals(
            listOf("https://files.example.com/shared.mp4"),
            store.candidatesFor(SourceOrigin.USER_SHARED).map { it.key },
        )
        assertEquals(3, store.snapshot().size)
    }

    @Test
    fun `probe claims suppress duplicates until the document changes`() {
        begin()
        val url = "https://cdn.example/v.mp4"

        assertTrue(store.tryBeginProbe("d1", url)) // in flight
        assertFalse(store.tryBeginProbe("d1", url))

        store.finishProbe("d1", url, ProbeStatus.FAILED)
        assertFalse(store.tryBeginProbe("d1", url)) // terminal in this document

        store.beginDocument("t1", "d2")
        assertTrue(store.probeRecords().isEmpty())
        assertTrue(store.tryBeginProbe("d2", url))
    }

    @Test
    fun `abandoned probe can be retried in the same document`() {
        begin()
        val url = "https://cdn.example/v.mp4"

        assertTrue(store.tryBeginProbe("d1", url))
        store.abandonProbe("d1", url)

        assertTrue(store.tryBeginProbe("d1", url))
    }

    @Test
    fun `supported probe promotes but never demotes`() {
        begin()
        val url = "https://cdn.example/v.mp4"
        store.submitDeclarations("d1", listOf(declared(url)))

        store.tryBeginProbe("d1", url)
        store.finishProbe("d1", url, ProbeStatus.SUPPORTED, contentType = "video/mp4")
        assertEquals(Confidence.CONFIRMED, store.snapshot().single().confidence)

        // A later terminal failure for the same URL cannot demote the confirmed candidate.
        store.finishProbe("d1", url, ProbeStatus.FAILED)
        assertEquals(Confidence.CONFIRMED, store.snapshot().single().confidence)
    }

    @Test
    fun `confirmed candidates rank before possible candidates`() {
        begin()
        store.submitDeclarations(
            "d1",
            listOf(declared("https://cdn.example/possible.mp4"), declared("https://cdn.example/confirmed.mp4")),
        )
        store.observe(mediaObservation("https://cdn.example/confirmed.mp4"))
        val order = store.candidates.value.map { it.key }
        assertEquals("https://cdn.example/confirmed.mp4", order.first())
        assertFalse(order.indexOf("https://cdn.example/confirmed.mp4") > order.indexOf("https://cdn.example/possible.mp4"))
    }
}
