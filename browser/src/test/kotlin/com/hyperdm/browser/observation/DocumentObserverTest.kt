package com.hyperdm.browser.observation

import com.hyperdm.core.media.MediaObservation
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests the document reconciliation in Gecko's id space.
 *
 * The ids used here are opaque strings shaped like the ones the extension forwards
 * (`webRequest.details.documentId`). No app-minted UUID from `TabRegistry` or
 * `GeckoBrowserSession` participates: those belong to a different id space.
 */
class DocumentObserverTest {

    private fun observation(
        tabId: String?,
        documentId: String?,
        url: String = "https://cdn.example/v.mp4",
    ) = MediaObservation(
        url = url,
        contentType = "video/mp4",
        statusCode = 200,
        tabId = tabId,
        documentId = documentId,
        contentLength = null,
        contentDisposition = null,
        resourceType = null,
    )

    @Test
    fun `first observation adopts the tab's document`() {
        val observer = DocumentObserver()

        val first = observation("tab-1", "gecko-doc-a")

        assertSame(first, observer.filter(first))
        assertTrue(observer.isCurrent("tab-1", "gecko-doc-a"))
        assertEquals(1, observer.trackedDocumentCount("tab-1"))
    }

    @Test
    fun `same document is accepted repeatedly`() {
        val observer = DocumentObserver()
        val first = observation("tab-1", "gecko-doc-a")
        val second = observation("tab-1", "gecko-doc-a", url = "https://cdn.example/other.mp4")

        assertSame(first, observer.filter(first))
        assertSame(second, observer.filter(second))
        assertEquals(1, observer.trackedDocumentCount("tab-1"))
    }

    @Test
    fun `older document is rejected after a newer one was observed`() {
        val observer = DocumentObserver()
        val old = observation("tab-1", "gecko-doc-a")
        val new = observation("tab-1", "gecko-doc-b")

        assertSame(old, observer.filter(old))
        assertSame(new, observer.filter(new))

        assertFalse(observer.isCurrent("tab-1", "gecko-doc-a"))
        assertNull(observer.filter(old))
        assertSame(new, observer.filter(new))
    }

    @Test
    fun `documents are tracked independently per tab`() {
        val observer = DocumentObserver()
        val a = observation("tab-1", "gecko-doc-a")
        val b = observation("tab-2", "gecko-doc-b")

        assertSame(a, observer.filter(a))
        assertSame(b, observer.filter(b))

        // A new document in tab 1 does not supersede tab 2's document.
        observer.filter(observation("tab-1", "gecko-doc-c"))
        assertSame(b, observer.filter(b))
        assertTrue(observer.isCurrent("tab-2", "gecko-doc-b"))
    }

    @Test
    fun `unregistering a tab clears its state`() {
        val observer = DocumentObserver()
        observer.filter(observation("tab-1", "gecko-doc-a"))
        observer.filter(observation("tab-2", "gecko-doc-b"))
        assertEquals(2, observer.trackedTabCount())

        observer.onTabUnregistered("tab-1")

        assertEquals(1, observer.trackedTabCount())
        assertEquals(0, observer.trackedDocumentCount("tab-1"))
        // The tab starts over: the old document is no longer remembered as superseded.
        assertTrue(observer.isCurrent("tab-1", "gecko-doc-a"))
        assertNotNull(observer.filter(observation("tab-1", "gecko-doc-a")))
    }

    @Test
    fun `null document id is rejected for wire observations`() {
        val observer = DocumentObserver()

        // Chosen behavior: no document provenance means the observation cannot be proven to
        // belong to the current document, so it is dropped rather than tracked.
        assertNull(observer.filter(observation("tab-1", null)))
        assertEquals(0, observer.trackedTabCount())
        assertFalse(observer.isCurrent("tab-1", null))
    }

    @Test
    fun `null tab id passes through for downstream attribution`() {
        val observer = DocumentObserver()

        // Background-script messages have no sender session. The app attributes them to the
        // selected tab, and that tab's catalog still reconciles the document id, so the
        // observation must not be dropped here.
        assertNotNull(observer.filter(observation(null, "gecko-doc-a")))
        assertEquals(0, observer.trackedTabCount())
    }

    @Test
    fun `declared media passes through when it lacks provenance but is reconciled when it has it`() {
        val observer = DocumentObserver()
        observer.filter(observation("tab-1", "gecko-doc-a"))
        observer.filter(observation("tab-1", "gecko-doc-b"))

        val noDocument = observation("tab-1", null)
        val noTab = observation(null, "gecko-doc-a")
        val stale = observation("tab-1", "gecko-doc-a")
        val fresh = observation("tab-1", "gecko-doc-b")

        // Declared media is unconfirmed and the catalog attaches it to the current document.
        assertSame(noDocument, observer.filterDeclared(noDocument))
        assertSame(noTab, observer.filterDeclared(noTab))
        // With provenance it is reconciled exactly like wire media.
        assertNull(observer.filterDeclared(stale))
        assertSame(fresh, observer.filterDeclared(fresh))
    }

    @Test
    fun `superseded ids are bounded and evicted oldest first`() {
        val observer = DocumentObserver(maxSupersededDocuments = 2)

        listOf("doc-a", "doc-b", "doc-c", "doc-d").forEach {
            assertNotNull(observer.filter(observation("tab-1", it)))
        }

        // current doc-d plus two superseded ids (doc-b, doc-c); doc-a was evicted.
        assertEquals(3, observer.trackedDocumentCount("tab-1"))
        assertNull(observer.filter(observation("tab-1", "doc-c")))
        assertNull(observer.filter(observation("tab-1", "doc-b")))
        // Evicted ids are no longer remembered, so they are indistinguishable from a new
        // document and are adopted again. This is the documented bounded-state caveat.
        assertNotNull(observer.filter(observation("tab-1", "doc-a")))
    }

    @Test
    fun `per-tab state stays bounded across 1000 tabs`() {
        val observer = DocumentObserver()
        val tabs = 1000
        val documentsPerTab = 20

        for (tab in 0 until tabs) {
            for (document in 0 until documentsPerTab) {
                observer.filter(observation("tab-$tab", "doc-$tab-$document"))
            }
        }

        assertEquals(tabs, observer.trackedTabCount())
        for (tab in 0 until tabs) {
            assertTrue(
                observer.trackedDocumentCount("tab-$tab") <=
                    1 + DocumentObserver.DEFAULT_MAX_SUPERSEDED_DOCUMENTS,
            )
        }

        for (tab in 0 until tabs) observer.onTabUnregistered("tab-$tab")
        assertEquals(0, observer.trackedTabCount())
    }

    @Test
    fun `concurrent observations keep state bounded and consistent`() {
        val observer = DocumentObserver()
        val threads = 8
        val perThread = 500
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            repeat(threads) { thread ->
                pool.execute {
                    start.await()
                    repeat(perThread) { index ->
                        observer.filter(observation("tab-1", "doc-$thread-$index"))
                    }
                }
            }
            start.countDown()
            pool.shutdown()
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }

        assertTrue(
            observer.trackedDocumentCount("tab-1") <=
                1 + DocumentObserver.DEFAULT_MAX_SUPERSEDED_DOCUMENTS,
        )
        assertEquals(1, observer.trackedTabCount())
    }

    @Test
    fun `attributed flow keeps only observations of the current document`() = runTest {
        val observer = DocumentObserver()
        val stale = observation("tab-1", "gecko-doc-a")
        val fresh = observation("tab-1", "gecko-doc-b")

        val kept = flowOf(stale, fresh, stale).attributed(observer).toList()

        // The first document is adopted, the second becomes current, the repeat is late.
        assertEquals(listOf(stale, fresh), kept)
    }
}
