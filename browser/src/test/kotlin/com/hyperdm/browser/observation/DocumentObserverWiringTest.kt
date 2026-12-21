package com.hyperdm.browser.observation

import com.hyperdm.browser.SessionTabIdMap
import com.hyperdm.core.media.MediaObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wiring-level tests for the attribution path in `HyperDMBrowser`: the engine session is mapped
 * to a HyperDM tab id by [SessionTabIdMap], and [DocumentObserver] reconciles Gecko document ids
 * per tab. GeckoView itself is not needed; the pieces are the same ones the native message
 * delegate uses.
 */
class DocumentObserverWiringTest {

    private val sessions = SessionTabIdMap<String>()
    private val observer = DocumentObserver()

    private fun observation(tabId: String?, documentId: String?) = MediaObservation(
        url = "https://cdn.example/v.mp4",
        contentType = "video/mp4",
        statusCode = 200,
        tabId = tabId,
        documentId = documentId,
        contentLength = null,
        contentDisposition = null,
        resourceType = null,
    )

    /** Mirrors the delegate's `media` branch. */
    private fun wire(session: String?, documentId: String?): MediaObservation? =
        observer.filter(observation(sessions.tabIdFor(session), documentId))

    /** Mirrors the delegate's `pageMedia` branch. */
    private fun declared(session: String?, documentId: String?): MediaObservation? =
        observer.filterDeclared(observation(sessions.tabIdFor(session), documentId))

    /** Mirrors the unregister path used on tab close, renderer release and session failure. */
    private fun unregister(session: String?): String? =
        session?.let(sessions::unregister)?.also(observer::onTabUnregistered)

    @Test
    fun `wire observation is stamped with the mapped tab id and accepted`() {
        sessions.register("gecko-session-1", "tab-1")

        val accepted = wire("gecko-session-1", "gecko-doc-a")

        assertNotNull(accepted)
        assertEquals("tab-1", accepted?.tabId)
        assertEquals("gecko-doc-a", accepted?.documentId)
    }

    @Test
    fun `unmapped session passes wire media through without tab state`() {
        // No sender session (background-script message) or a session that is not leased.
        // The observation keeps its document id; the app attributes it to the selected tab,
        // whose catalog still reconciles the document.
        assertEquals("gecko-doc-a", wire(null, "gecko-doc-a")?.documentId)
        assertEquals("gecko-doc-a", wire("unknown-session", "gecko-doc-a")?.documentId)
        assertEquals(0, observer.trackedTabCount())

        // Declared media is unconfirmed; with no provenance the catalog attaches it to the
        // document it is currently tracking.
        assertNotNull(declared(null, null))
    }

    @Test
    fun `unregistering a session returns its tab id and clears tracked state`() {
        sessions.register("gecko-session-1", "tab-1")
        assertNotNull(wire("gecko-session-1", "gecko-doc-a"))
        assertEquals(1, observer.trackedTabCount())

        assertEquals("tab-1", unregister("gecko-session-1"))

        assertEquals(0, observer.trackedTabCount())
        // The tab starts over: its old document is not remembered as superseded.
        sessions.register("gecko-session-1", "tab-1")
        assertNotNull(wire("gecko-session-1", "gecko-doc-a"))
        assertEquals("tab-1", unregister("gecko-session-1"))
        assertNull(unregister("gecko-session-1"))
    }

    @Test
    fun `pooled session repointed to another tab keeps per-tab state separate`() {
        // A pooled renderer is leased to tab-1 first.
        sessions.register("pool-0", "tab-1")
        assertNotNull(wire("pool-0", "gecko-doc-a"))

        // The same session object is re-leased to tab-2. The tab id, not the session, owns
        // the document state.
        sessions.register("pool-0", "tab-2")
        val tabTwo = wire("pool-0", "gecko-doc-b")
        assertNotNull(tabTwo)
        assertEquals("tab-2", tabTwo?.tabId)

        // Returning the lease to tab-1 still accepts tab-1's document.
        sessions.register("pool-0", "tab-1")
        val back = wire("pool-0", "gecko-doc-a")
        assertNotNull(back)
        assertEquals("tab-1", back?.tabId)
    }

    @Test
    fun `same gecko document id on two tabs is tracked independently`() {
        sessions.register("session-1", "tab-1")
        sessions.register("session-2", "tab-2")

        assertNotNull(wire("session-1", "gecko-doc-a"))
        assertNotNull(wire("session-2", "gecko-doc-a"))

        // Superseding tab-1's document leaves tab-2's state untouched.
        assertNotNull(wire("session-1", "gecko-doc-b"))
        assertNotNull(wire("session-2", "gecko-doc-a"))
        assertNull(wire("session-1", "gecko-doc-a"))
    }

    @Test
    fun `late observation from the previous document is rejected through the mapping`() {
        sessions.register("gecko-session-1", "tab-1")

        assertNotNull(wire("gecko-session-1", "gecko-doc-a"))
        assertNotNull(wire("gecko-session-1", "gecko-doc-b"))

        assertNull(wire("gecko-session-1", "gecko-doc-a"))
        assertTrue(observer.isCurrent("tab-1", "gecko-doc-b"))
    }

    @Test
    fun `minted-looking uuid is treated as just another opaque gecko id`() {
        sessions.register("gecko-session-1", "tab-1")
        val uuidShaped = "3f2b8c1e-9a4d-4f7e-8b2a-6c5d1e0f9a3b"

        // The observer never compares this against app-minted document ids; it reconciles it
        // only against the ids previously observed for the same tab.
        assertNotNull(wire("gecko-session-1", uuidShaped))
        assertNotNull(wire("gecko-session-1", "another-doc"))
        assertNull(wire("gecko-session-1", uuidShaped))
        assertEquals(
            "another-doc",
            wire("gecko-session-1", "another-doc")?.documentId,
        )
    }
}
