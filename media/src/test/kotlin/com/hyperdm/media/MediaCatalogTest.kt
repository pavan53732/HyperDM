package com.hyperdm.media

import com.hyperdm.core.media.MediaObservation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaCatalogTest {

    private fun observation(
        url: String = "https://media.example/video.mp4",
        contentType: String? = "video/mp4",
        documentId: String? = "doc-a",
        statusCode: Int = 200,
        contentLength: Long? = null,
    ) = MediaObservation(
        url = url,
        contentType = contentType,
        statusCode = statusCode,
        tabId = "tab-1",
        documentId = documentId,
        contentLength = contentLength,
        contentDisposition = null,
        resourceType = "media",
    )

    @Test
    fun directMediaIsConfirmed() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation())

        val candidate = catalog.candidates.value.single()
        assertTrue(candidate.confirmed)
        assertEquals(Availability.AVAILABLE, candidate.availability)
        assertEquals("doc-a", candidate.documentId)
        assertEquals(1, catalog.confirmedCount.value)
    }

    @Test
    fun manifestStaysUnconfirmedAndUnsupported() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(contentType = "application/vnd.apple.mpegurl"))

        val candidate = catalog.candidates.value.single()
        assertFalse(candidate.confirmed)
        assertEquals(Availability.UNSUPPORTED, candidate.availability)
        assertEquals(0, catalog.confirmedCount.value)
    }

    @Test
    fun lateObservationFromPreviousDocumentIsIgnored() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-a"))
        catalog.reset("doc-b")

        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/late.mp4"))

        assertTrue(catalog.candidates.value.isEmpty())
        assertEquals(0, catalog.confirmedCount.value)
    }

    @Test
    fun resetForTheDocumentAlreadyTrackedKeepsCandidates() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-a"))
        catalog.reset("doc-a")

        assertEquals(1, catalog.candidates.value.size)
    }

    @Test
    fun newDocumentIsAttributedAndAccepted() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-a"))
        catalog.reset("doc-b")

        catalog.observe(observation(documentId = "doc-b", url = "https://media.example/b.mp4"))

        val candidate = catalog.candidates.value.single()
        assertEquals("doc-b", candidate.documentId)
        assertEquals("https://media.example/b.mp4", candidate.url)
    }

    @Test
    fun newDocumentInTheSameTabReplacesTheOldCandidates() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/a.mp4"))

        // No reset(): the observation itself is the document boundary.
        catalog.observe(observation(documentId = "doc-b", url = "https://media.example/b.mp4"))

        val candidate = catalog.candidates.value.single()
        assertEquals("doc-b", candidate.documentId)
        assertEquals("https://media.example/b.mp4", candidate.url)
        assertEquals(1, catalog.confirmedCount.value)
    }

    @Test
    fun lateObservationFromOldDocumentIsIgnoredAfterInTabNavigation() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/a.mp4"))
        catalog.observe(observation(documentId = "doc-b", url = "https://media.example/b.mp4"))

        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/late-a.mp4"))

        assertEquals(listOf("https://media.example/b.mp4"), catalog.candidates.value.map { it.url })
    }

    @Test
    fun staleDocumentIdsStayBoundedAcrossManyDocumentChanges() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-0", url = "https://media.example/0.mp4"))
        catalog.observe(observation(documentId = "doc-1", url = "https://media.example/1.mp4"))

        // doc-0 is still remembered as stale, so its late observation is rejected.
        catalog.observe(observation(documentId = "doc-0", url = "https://media.example/late-0.mp4"))
        assertEquals(listOf("https://media.example/1.mp4"), catalog.candidates.value.map { it.url })

        // Fifty more document changes push doc-0 out of the bounded FIFO stale set.
        for (i in 2..51) {
            catalog.observe(observation(documentId = "doc-$i", url = "https://media.example/$i.mp4"))
        }

        // Once evicted it is no longer remembered as stale and can be adopted again.
        catalog.observe(observation(documentId = "doc-0", url = "https://media.example/0-again.mp4"))

        val candidate = catalog.candidates.value.single()
        assertEquals("doc-0", candidate.documentId)
        assertEquals("https://media.example/0-again.mp4", candidate.url)
    }

    @Test
    fun resetThenObserveAcceptsTheNextDocument() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-a"))

        catalog.reset()
        catalog.observe(observation(documentId = "doc-b", url = "https://media.example/b.mp4"))

        assertEquals("doc-b", catalog.candidates.value.single().documentId)
    }

    @Test
    fun resetToAPreviouslyStaleDocumentAcceptsItsObservations() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/a.mp4"))
        catalog.observe(observation(documentId = "doc-b", url = "https://media.example/b.mp4"))

        // doc-a is stale now, but an explicit reset makes it current again.
        catalog.reset("doc-a")
        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/a2.mp4"))

        assertEquals("doc-a", catalog.candidates.value.single().documentId)
    }

    @Test
    fun clearDropsCandidatesWithoutPoisoningTheNextDocument() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/a.mp4"))

        // A clear for another document is ignored.
        catalog.clear("doc-b")
        assertEquals(1, catalog.candidates.value.size)

        catalog.clear("doc-a")
        assertTrue(catalog.candidates.value.isEmpty())
        assertEquals(0, catalog.confirmedCount.value)

        // The same document can be observed again: clear() did not mark it stale.
        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/a2.mp4"))
        assertEquals("doc-a", catalog.candidates.value.single().documentId)
    }

    @Test
    fun documentChangeClearsTheModelOrder() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/a.mp4", contentLength = 100))
        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/b.mp4", contentLength = 200))
        val ids = catalog.candidates.value.associateBy { it.url }
        val reversed = listOf(ids.getValue("https://media.example/a.mp4").id, ids.getValue("https://media.example/b.mp4").id)

        catalog.rankWithModel(reversed)
        assertEquals(reversed, catalog.candidates.value.map { it.id })

        // The new document observes the same URLs; the old model order must not survive.
        catalog.observe(observation(documentId = "doc-b", url = "https://media.example/a.mp4", contentLength = 100))
        catalog.observe(observation(documentId = "doc-b", url = "https://media.example/b.mp4", contentLength = 200))

        // Local ranking prefers the larger content length.
        assertEquals(
            listOf("https://media.example/b.mp4", "https://media.example/a.mp4"),
            catalog.candidates.value.map { it.url },
        )
    }

    @Test
    fun modelOrderReordersWithoutChangingTheCandidateSet() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(url = "https://media.example/a.mp4"))
        catalog.observe(observation(url = "https://media.example/b.mp4"))
        val before = catalog.candidates.value.associateBy { it.url }
        val reversed = listOf(before.getValue("https://media.example/b.mp4").id, before.getValue("https://media.example/a.mp4").id)

        catalog.rankWithModel(reversed)

        assertEquals(reversed, catalog.candidates.value.map { it.id })
        // Same entries, same URLs: only the order changed.
        assertEquals(before, catalog.candidates.value.associateBy { it.url })
    }

    @Test
    fun modelOrderThatIsNotAPermutationIsIgnored() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(url = "https://media.example/a.mp4"))
        catalog.observe(observation(url = "https://media.example/b.mp4"))
        val local = catalog.candidates.value.map { it.id }

        catalog.rankWithModel(listOf(local.first(), local.first()))
        assertEquals(local, catalog.candidates.value.map { it.id })

        catalog.rankWithModel(listOf("unknown-id"))
        assertEquals(local, catalog.candidates.value.map { it.id })
    }

    @Test
    fun aNewObservationDropsTheModelOrder() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(url = "https://media.example/a.mp4"))
        catalog.observe(observation(url = "https://media.example/b.mp4"))
        val local = catalog.candidates.value.map { it.id }
        catalog.rankWithModel(local.reversed())
        assertEquals(local.reversed(), catalog.candidates.value.map { it.id })

        // Re-observing an existing URL keeps the same ID set but still invalidates the order.
        catalog.observe(observation(url = "https://media.example/a.mp4"))

        assertEquals(local, catalog.candidates.value.map { it.id })
    }

    @Test
    fun nonSuccessResponsesAreNotCatalogued() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(statusCode = 404))

        assertTrue(catalog.candidates.value.isEmpty())
    }

    // --- page-declared media -------------------------------------------------

    private fun declared(
        url: String = "https://media.example/declared.mp4",
        contentType: String? = null,
        documentId: String? = "doc-a",
        element: String = "video",
    ) = MediaObservation(
        url = url,
        contentType = contentType,
        statusCode = 0,
        tabId = "tab-1",
        documentId = documentId,
        contentLength = null,
        contentDisposition = null,
        resourceType = element,
    )

    @Test
    fun declaredMediaIsUnconfirmedAndNeverCounted() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observeDeclared(declared(contentType = "video/mp4"))

        val candidate = catalog.candidates.value.single()
        assertFalse(candidate.confirmed)
        assertEquals(0, catalog.confirmedCount.value)
        assertEquals("doc-a", candidate.documentId)
    }

    @Test
    fun declaredMediaDeduplicatesByUrl() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observeDeclared(declared(url = "https://media.example/a.mp4", element = "video"))
        catalog.observeDeclared(declared(url = "https://media.example/a.mp4", element = "source"))

        assertEquals(1, catalog.candidates.value.size)
        assertEquals(0, catalog.confirmedCount.value)
    }

    @Test
    fun declaredMediaThatIsLaterObservedBecomesConfirmedOnce() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observeDeclared(declared(url = "https://media.example/a.mp4"))
        assertEquals(0, catalog.confirmedCount.value)

        catalog.observe(observation(url = "https://media.example/a.mp4"))

        val candidate = catalog.candidates.value.single()
        assertTrue(candidate.confirmed)
        assertEquals(1, catalog.confirmedCount.value)
    }

    @Test
    fun confirmedMediaIsNotDemotedByADeclaration() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(url = "https://media.example/a.mp4"))

        catalog.observeDeclared(declared(url = "https://media.example/a.mp4"))

        val candidate = catalog.candidates.value.single()
        assertTrue(candidate.confirmed)
        assertEquals(1, catalog.confirmedCount.value)
    }

    @Test
    fun declaredMediaFromAStaleDocumentIsIgnored() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observeDeclared(declared(documentId = "doc-a", url = "https://media.example/a.mp4"))
        catalog.reset("doc-b")

        catalog.observeDeclared(declared(documentId = "doc-a", url = "https://media.example/late.mp4"))

        assertTrue(catalog.candidates.value.isEmpty())
    }

    @Test
    fun aNewDocumentFromDeclaredMediaIsABoundary() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observeDeclared(declared(documentId = "doc-a", url = "https://media.example/a.mp4"))

        // No reset(): the declaration itself carries the new document id.
        catalog.observeDeclared(declared(documentId = "doc-b", url = "https://media.example/b.mp4"))

        val candidate = catalog.candidates.value.single()
        assertEquals("doc-b", candidate.documentId)
        assertEquals("https://media.example/b.mp4", candidate.url)
    }

    @Test
    fun declaredMediaWithoutADocumentAttachesToTheCurrentOne() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/a.mp4"))

        catalog.observeDeclared(declared(documentId = null, url = "https://media.example/b.mp4"))

        assertEquals(
            mapOf(
                "https://media.example/a.mp4" to "doc-a",
                "https://media.example/b.mp4" to "doc-a",
            ),
            catalog.candidates.value.associate { it.url to it.documentId },
        )
    }

    @Test
    fun declaredManifestStaysUnconfirmedAndUnsupported() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observeDeclared(
            declared(contentType = "application/vnd.apple.mpegurl", url = "https://media.example/a.m3u8"),
        )

        val candidate = catalog.candidates.value.single()
        assertFalse(candidate.confirmed)
        assertEquals(Availability.UNSUPPORTED, candidate.availability)
        assertEquals(0, catalog.confirmedCount.value)
    }
}
