package com.hyperdm.app.manage

import com.hyperdm.browser.protection.SiteKey
import com.hyperdm.browser.session.IdGenerator
import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.session.TabMetadata
import com.hyperdm.browser.session.TabRegistry
import com.hyperdm.browser.session.TabStore
import com.hyperdm.browser.tabs.TabEngine
import com.hyperdm.browser.tabs.TabEngineFactory
import com.hyperdm.browser.tabs.TabEngineState
import com.hyperdm.browser.tabs.TabManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ManageCoordinatorTest {

    @Test
    fun `history records only ordinary committed visits through the registry`() {
        val c = ManageCoordinator()
        val tab = c.openTab()
        tab.onTopLevelNavigationCommitted("https://example.com/a")
        tab.onTitleChanged("Example A")

        val priv = c.openPrivateTab()
        priv.onTopLevelNavigationCommitted("https://secret.example.com")

        assertEquals(1, c.recentHistory().size)
        assertEquals("example.com/…", c.recentHistory().single().urlLabel)
        assertEquals(1, c.privateTabIds.size)
        assertTrue(c.privateSessionActive)
    }

    @Test
    fun `bookmarks are created from tab metadata and listed newest first`() {
        val c = ManageCoordinator()
        val tab = c.openTab()
        tab.onTopLevelNavigationCommitted("https://example.com/a")
        tab.onTitleChanged("Example A")

        val b = c.addBookmark(tab.tabId)
        assertNotNull(b)
        assertEquals("Example A", b!!.title)
        assertEquals("example.com/…", b.urlLabel)
        assertEquals(1, c.bookmarks().size)

        assertTrue(c.removeBookmark(b.id))
        assertTrue(c.bookmarks().isEmpty())
        assertNull(c.addBookmark("missing-tab"))
    }

    @Test
    fun `closing the private session revokes download consents`() {
        val c = ManageCoordinator()
        val priv = c.openPrivateTab()

        val consent = c.requestDownloadConsent()
        assertTrue(c.durableDownloadAllowed(priv.tabId, consent))
        assertFalse(c.durableDownloadAllowed(priv.tabId, consent))

        val priv2 = c.openPrivateTab()
        val consent2 = c.requestDownloadConsent()
        c.closePrivateSession()
        assertFalse(c.durableDownloadAllowed(priv2.tabId, consent2))
        assertFalse(c.privateSessionActive)
    }

    @Test
    fun `import sanitizes and export is url-free and round-trips`() {
        val c = ManageCoordinator()

        val link = c.importLink("https://user:pw@example.com/video.mp4")
        assertNotNull(link)
        assertEquals("https://example.com/video.mp4", link!!.url)
        assertTrue(link.likelyDirectFile)

        val tab = c.openTab()
        tab.onTopLevelNavigationCommitted("https://example.com/a")
        c.addBookmark(tab.tabId)

        val exported = c.exportBookmarks()
        assertFalse(exported.contains("://"))
        assertFalse(exported.contains("@"))
        assertEquals(1, c.importBookmarks(exported).size)
    }

    @Test
    fun `batch selection is bounded and confirm is explicit`() {
        val c = ManageCoordinator()
        val sel = c.batchSelection()

        for (i in 1..20) {
            assertTrue(sel.select("link-$i"))
        }
        assertFalse(sel.select("link-21"))

        val confirmed = c.confirmBatch()
        assertEquals(20, confirmed.ids.size)
        assertEquals(20, sel.count)
    }

    @Test
    fun `site controls toggle per site`() {
        val c = ManageCoordinator()
        val site = SiteKey("example.com")

        assertEquals(com.hyperdm.browser.protection.ProtectionLevel.STANDARD, c.siteControlState(site).protectionLevel)
        val relaxed = c.toggleSiteProtection(site)
        assertEquals(com.hyperdm.browser.protection.ProtectionLevel.RELAXED, relaxed.protectionLevel)
        assertEquals(
            com.hyperdm.browser.protection.ProtectionLevel.STANDARD,
            c.siteControlState(SiteKey("other.example")).protectionLevel,
        )
    }

    // ------------------------------------------------------- one registry with TabManager

    @Test
    fun `coordinator and tab manager share one registry in both directions`() = runTest {
        val registry = TabRegistry(IdGenerator.sequential("id"))
        val manager = newTabManager(registry)
        val coordinator = ManageCoordinator(registry = registry)

        // TabManager's path: it creates the tab through the shared registry, Manage sees it.
        val fromManager = manager.openTab("https://manager.example/a")!!
        assertSame(registry.get(fromManager), coordinator.tab(fromManager))

        // The reverse: a tab opened on Manage lands in the registry TabManager persists from.
        val fromManage = coordinator.openTab()
        assertSame(fromManage, registry.get(fromManage.tabId))
        assertTrue(registry.persistentMetadata().any { it.tabId == fromManage.tabId })
        assertTrue(registry.persistentMetadata().any { it.tabId == fromManager })
        assertEquals(2, registry.size())

        advanceUntilIdle()
    }

    @Test
    fun `history recorder is attached once and records committed ordinary visits only`() = runTest {
        val registry = TabRegistry(IdGenerator.sequential("id"))
        val coordinator = ManageCoordinator(registry = registry)
        val recorder = registry.historyRecorder
        assertNotNull(recorder)

        // A second coordinator (e.g. a recreated ViewModel) must not replace the recorder that
        // already-created tabs captured.
        ManageCoordinator(registry = registry)
        assertSame(recorder, registry.historyRecorder)

        val manager = newTabManager(registry)
        val ordinary = manager.openTab("https://example.com/a")!!
        val private = manager.openTab("https://secret.example.com", PrivacyMode.PRIVATE)!!
        advanceUntilIdle()

        registry.get(ordinary)!!.onTopLevelNavigationCommitted("https://example.com/a")
        registry.get(private)!!.onTopLevelNavigationCommitted("https://secret.example.com")

        val history = coordinator.recentHistory()
        assertEquals(1, history.size)
        assertEquals(ordinary, history.single().tabId)
        assertEquals("example.com/…", history.single().urlLabel)
    }

    // ------------------------------------------------------------------ test doubles

    private fun TestScope.newTabManager(registry: TabRegistry): TabManager =
        TabManager(
            engineFactory = FakeEngineFactory(),
            tabStore = FakeTabStore(),
            scope = CoroutineScope(StandardTestDispatcher(testScheduler)),
            registry = registry,
            clock = { 1_000L },
        )

    private class FakeEngineFactory : TabEngineFactory {
        override fun create(tabId: String, isPrivate: Boolean): TabEngine = FakeTabEngine()
    }

    private class FakeTabEngine : TabEngine {
        private val _state = MutableStateFlow(TabEngineState(finished = true))
        override val state: Flow<TabEngineState> = _state

        override suspend fun load(url: String) {
            _state.value = TabEngineState(url = url, title = "ready:$url", finished = true)
        }

        override fun goBack() = Unit
        override fun goForward() = Unit
        override fun reload() = Unit
        override fun close() = Unit
    }

    private class FakeTabStore : TabStore {
        val saves = mutableListOf<List<TabMetadata>>()

        override suspend fun saveOrdinaryTabs(metadata: List<TabMetadata>) {
            saves += metadata
        }

        override suspend fun loadOrdinaryTabs(): List<TabMetadata> = emptyList()
    }
}
