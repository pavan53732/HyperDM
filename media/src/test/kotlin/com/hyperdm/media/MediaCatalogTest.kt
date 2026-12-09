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
    ) = MediaObservation(
        url = url,
        contentType = contentType,
        statusCode = statusCode,
        tabId = "tab-1",
        documentId = documentId,
        contentLength = null,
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
}
