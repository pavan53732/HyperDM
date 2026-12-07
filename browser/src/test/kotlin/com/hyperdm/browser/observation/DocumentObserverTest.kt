package com.hyperdm.browser.observation

import com.hyperdm.browser.session.IdGenerator
import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.session.TabRegistry
import com.hyperdm.core.media.MediaObservation
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentObserverTest {

    private val ids = IdGenerator.sequential("id")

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
    fun `observations stamped with the current document are accepted`() = runTest {
        val registry = TabRegistry(ids)
        val tab = registry.create()
        val observer = DocumentObserver(registry)

        val obs = observation(tab.tabId, tab.currentDocumentId)
        assertTrue(observer.isCurrent(tab.tabId, tab.currentDocumentId))
        assertSame(obs, observer.filter(obs))

        val inbox = flowOf(obs).attributed(observer).toList()
        assertEquals(listOf(obs), inbox)
    }

    @Test
    fun `late observations from a replaced document are rejected`() = runTest {
        val registry = TabRegistry(ids)
        val tab = registry.create()
        val observer = DocumentObserver(registry)

        val firstDocument = tab.currentDocumentId
        tab.onTopLevelNavigationCommitted("https://example.com/page2")

        val stale = observation(tab.tabId, firstDocument)
        val fresh = observation(tab.tabId, tab.currentDocumentId)

        assertFalse(observer.isCurrent(tab.tabId, firstDocument))
        assertTrue(observer.isCurrent(tab.tabId, tab.currentDocumentId))
        assertNull(observer.filter(stale))
        assertSame(fresh, observer.filter(fresh))
        assertEquals(1, flowOf(stale, fresh).attributed(observer).toList().size)
    }

    @Test
    fun `unattributable and unknown-tab observations are rejected`() {
        val registry = TabRegistry(ids)
        val tab = registry.create()
        val observer = DocumentObserver(registry)

        assertNull(observer.filter(observation(null, tab.currentDocumentId)))
        assertNull(observer.filter(observation(tab.tabId, null)))
        assertNull(observer.filter(observation("no-such-tab", tab.currentDocumentId)))
        assertFalse(observer.isCurrent("no-such-tab", tab.currentDocumentId))
        assertFalse(observer.isCurrent(tab.tabId, null))
    }

    @Test
    fun `committing in one tab does not reject another tab's observations`() {
        val registry = TabRegistry(ids)
        val a = registry.create()
        val b = registry.create()
        val observer = DocumentObserver(registry)

        val aOld = a.currentDocumentId
        val bDoc = b.currentDocumentId
        a.onTopLevelNavigationCommitted("https://a.example.com/next")

        val aStale = observation(a.tabId, aOld)
        val bFresh = observation(b.tabId, bDoc)

        assertNull(observer.filter(aStale))
        assertTrue(observer.isCurrent(b.tabId, bDoc))
        assertSame(bFresh, observer.filter(bFresh))
    }

    @Test
    fun `private tabs participate in attribution like ordinary tabs`() {
        val registry = TabRegistry(ids)
        val priv = registry.create(PrivacyMode.PRIVATE)
        val observer = DocumentObserver(registry)
        val obs = observation(priv.tabId, priv.currentDocumentId)

        assertTrue(observer.isCurrent(priv.tabId, priv.currentDocumentId))
        assertSame(obs, observer.filter(obs))
    }
}
