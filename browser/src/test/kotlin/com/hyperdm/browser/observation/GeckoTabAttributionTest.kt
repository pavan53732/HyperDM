package com.hyperdm.browser.observation

import com.hyperdm.browser.SessionTabIdMap
import com.hyperdm.core.media.MediaObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Multi-tab regression for the background-script attribution path: Gecko's numeric tab id
 * forwarded by `background.js` is bound through [PageHashTabBinder] to the HyperDM tab id
 * that owns the matching session, then reconciled by [DocumentObserver] per tab.
 */
class GeckoTabAttributionTest {

    private val sessions = SessionTabIdMap<String>()
    private val geckoTabs = GeckoTabIdMap<String>()
    private val observer = DocumentObserver()
    private val urls = mutableMapOf<String, String>()
    private val binder = PageHashTabBinder(
        sessionsForHash = { hash -> urls.filter { (_, url) -> url.javaHashCode() == hash }.keys.toList() },
        tabIdsBySession = sessions,
        geckoTabIds = geckoTabs,
    )

    /** Mirrors the native `media` / `pageMedia` delegate fallback for background messages. */
    private fun attributedTabId(session: String?, geckoTabId: Int?, pageHash: String? = null): String? =
        sessions.tabIdFor(session) ?: binder.bind(geckoTabId, pageHash)

    private fun observation(tabId: String?, documentId: String?) = MediaObservation(
        url = "https://cdn.example.invalid/video.mp4",
        contentType = "video/mp4",
        statusCode = 0,
        tabId = tabId,
        documentId = documentId,
        contentLength = null,
        contentDisposition = null,
        resourceType = "video",
    )

    @Test
    fun `background messages from two tabs are attributed independently`() {
        sessions.register("session-a", "tab-a")
        sessions.register("session-b", "tab-b")
        urls["session-a"] = "https://example.invalid/a"
        urls["session-b"] = "https://example.invalid/b"
        val hashA = "https://example.invalid/a".javaHashCode().toString()
        val hashB = "https://example.invalid/b".javaHashCode().toString()

        val fromA = observer.filterDeclared(
            observation(attributedTabId(null, 11, hashA), "doc-a"),
        )
        val fromB = observer.filterDeclared(
            observation(attributedTabId(null, 22, hashB), "doc-b"),
        )
        // Once bound, later messages resolve from Gecko's tab id alone.
        assertEquals("tab-a", attributedTabId(null, 11))
        assertEquals("tab-b", attributedTabId(null, 22))

        assertEquals("tab-a", fromA?.tabId)
        assertEquals("doc-a", fromA?.documentId)
        assertEquals("tab-b", fromB?.tabId)
        assertEquals("doc-b", fromB?.documentId)
        assertEquals(2, observer.trackedTabCount())
    }

    @Test
    fun `document reconciliation rejects stale documents per tab`() {
        sessions.register("session-a", "tab-a")
        sessions.register("session-b", "tab-b")
        urls["session-a"] = "https://example.invalid/a"
        urls["session-b"] = "https://example.invalid/b"
        attributedTabId(null, 11, "https://example.invalid/a".javaHashCode().toString())
        attributedTabId(null, 22, "https://example.invalid/b".javaHashCode().toString())

        assertNotNull(observer.filter(observation(attributedTabId(null, 11), "doc-a1")))
        assertNotNull(observer.filter(observation(attributedTabId(null, 11), "doc-a2")))
        // A late message for the superseded document of tab A is dropped even when tab B
        // produces an observation in between.
        assertNotNull(observer.filter(observation(attributedTabId(null, 22), "doc-b1")))
        assertNull(observer.filter(observation(attributedTabId(null, 11), "doc-a1")))
        assertNotNull(observer.filter(observation(attributedTabId(null, 22), "doc-b1")))
    }

    @Test
    fun `gecko tab id is never used as a hyperdm tab identity`() {
        sessions.register("session-a", "tab-a")
        urls["session-a"] = "https://example.invalid/a"
        attributedTabId(null, 11, "https://example.invalid/a".javaHashCode().toString())

        assertEquals(null, attributedTabId(null, 999))
        assertEquals(null, attributedTabId(null, -1))
        assertEquals(null, attributedTabId(null, null))
        assertEquals("tab-a", attributedTabId("session-a", 999))
    }

    @Test
    fun `java hash matches signed 32 bit values and ignores invalid hashes`() {
        assertEquals(0, "".javaHashCode())
        assertEquals("Hello".hashCode(), "Hello".javaHashCode())
        sessions.register("session-a", "tab-a")
        urls["session-a"] = "https://example.invalid/a"
        val hash = "https://example.invalid/a".javaHashCode().toString()

        assertEquals("tab-a", attributedTabId(null, 11, hash))
        assertNull(attributedTabId(null, 12, "not-an-integer"))
        assertNull(attributedTabId(null, 13, null))
    }

    @Test
    fun `same url tabs bind to distinct sessions in order`() {
        sessions.register("session-a", "tab-a")
        sessions.register("session-b", "tab-b")
        val sameUrl = "https://example.invalid/same"
        urls["session-a"] = sameUrl
        urls["session-b"] = sameUrl
        val hash = sameUrl.javaHashCode().toString()

        assertEquals("tab-a", attributedTabId(null, 11, hash))
        assertEquals("tab-b", attributedTabId(null, 22, hash))
    }

    @Test
    fun `releasing a session drops its gecko mapping and document state`() {
        sessions.register("session-a", "tab-a")
        urls["session-a"] = "https://example.invalid/a"
        attributedTabId(null, 11, "https://example.invalid/a".javaHashCode().toString())
        assertNotNull(observer.filter(observation(attributedTabId(null, 11), "doc-a")))

        sessions.unregister("session-a")
        geckoTabs.unregister("session-a")
        observer.onTabUnregistered("tab-a")

        assertNull(attributedTabId(null, 11))
        assertEquals(0, observer.trackedTabCount())
    }

    @Test
    fun `pooled session leased to another tab replaces the old mapping`() {
        sessions.register("pooled", "tab-a")
        urls["pooled"] = "https://example.invalid/a"
        attributedTabId(null, 11, "https://example.invalid/a".javaHashCode().toString())
        assertEquals("tab-a", attributedTabId(null, 11))

        sessions.register("pooled", "tab-b")
        geckoTabs.unregister("pooled")
        urls["pooled"] = "https://example.invalid/b"
        attributedTabId(null, 22, "https://example.invalid/b".javaHashCode().toString())

        assertNull(attributedTabId(null, 11))
        assertEquals("tab-b", attributedTabId(null, 22))
    }

    @Test
    fun `mapping is bounded and evicts the oldest entry`() {
        val bounded = GeckoTabIdMap<String>(maxEntries = 2)
        bounded.register("s1", 1, "tab-1")
        bounded.register("s2", 2, "tab-2")
        bounded.register("s3", 3, "tab-3")

        assertEquals(2, bounded.size())
        assertNull(bounded.tabIdFor(1))
        assertEquals("tab-2", bounded.tabIdFor(2))
        assertEquals("tab-3", bounded.tabIdFor(3))
    }
}
