package com.hyperdm.browser.session

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TabRegistryTest {

    @Test
    fun `tabs get stable unique ids and are independent`() {
        val registry = TabRegistry(IdGenerator.sequential("id"))
        val a = registry.create()
        val b = registry.create()

        assertTrue(a.tabId != b.tabId)
        assertEquals(a.tabId, registry.get(a.tabId)?.tabId)

        val aBefore = a.currentDocumentId
        val bBefore = b.currentDocumentId
        val bState = b.navigation.value

        a.onTopLevelNavigationCommitted("https://a.example.com")

        assertFalse(a.currentDocumentId == aBefore)
        assertEquals(bBefore, b.currentDocumentId)
        assertEquals(bState, b.navigation.value)
    }

    @Test
    fun `persistent metadata contains only ordinary tabs`() {
        val registry = TabRegistry(IdGenerator.sequential("id"))
        val normal = registry.create()
        normal.onTopLevelNavigationCommitted("https://example.com")
        normal.onTitleChanged("Example")

        val private = registry.create(PrivacyMode.PRIVATE)
        private.onTopLevelNavigationCommitted("https://private.example.com")

        val persisted = registry.persistentMetadata()
        assertEquals(1, persisted.size)
        val m = persisted.single()
        assertEquals(normal.tabId, m.tabId)
        assertEquals(normal.currentDocumentId, m.documentId)
        assertEquals("https://example.com", m.url)
        assertEquals("Example", m.title)
        assertEquals(PrivacyMode.NORMAL, m.privacyMode)
        assertFalse(m.isPrivate)
    }

    @Test
    fun `restore reuses stored tab and document identity`() {
        val registry = TabRegistry(IdGenerator.sequential("id"))
        val tab = registry.create()
        tab.onTopLevelNavigationCommitted("https://example.com")
        val metadata = tab.toMetadata()

        val other = TabRegistry(IdGenerator.sequential("id"))
        val restored = other.restore(metadata)

        assertNotNull(restored)
        assertEquals(tab.tabId, restored!!.tabId)
        assertEquals(tab.currentDocumentId, restored.currentDocumentId)
        assertEquals("https://example.com", restored.navigation.value.url)
    }

    @Test
    fun `restore refuses private metadata`() {
        val registry = TabRegistry(IdGenerator.sequential("id"))
        val privateMeta = TabMetadata(
            tabId = "tab-p",
            documentId = "doc-1",
            privacyMode = PrivacyMode.PRIVATE,
        )
        assertNull(registry.restore(privateMeta))
    }

    @Test
    fun `restore returns the open session when the tab already exists`() {
        val registry = TabRegistry(IdGenerator.sequential("id"))
        val tab = registry.create(tabId = "tab-1")
        assertSame(tab, registry.restore(tab.toMetadata()))
    }

    @Test
    fun `remove closes the engine and drops the tab`() {
        val registry = TabRegistry(IdGenerator.sequential("id"))
        val tab = registry.create()
        val engine = FakeEngine()
        tab.attachEngine(engine)

        assertTrue(registry.remove(tab.tabId))
        assertFalse(registry.remove(tab.tabId))
        assertNull(registry.get(tab.tabId))
        assertTrue(engine.closed)
    }

    @Test
    fun `durable downloads from private tabs require explicit user action`() {
        val registry = TabRegistry(IdGenerator.sequential("id"))
        val normal = registry.create()
        val private = registry.create(PrivacyMode.PRIVATE)

        assertTrue(registry.durableDownloadAllowed(normal.tabId, explicitUserAction = false))
        assertTrue(registry.durableDownloadAllowed(private.tabId, explicitUserAction = true))
        assertFalse(registry.durableDownloadAllowed(private.tabId, explicitUserAction = false))
        assertTrue(registry.durableDownloadAllowed("unknown-tab", explicitUserAction = false))
    }

    @Test
    fun `registry wires history recording for ordinary tabs only`() {
        val recorded = mutableListOf<String>()
        val registry = TabRegistry(IdGenerator.sequential("id")).apply {
            historyRecorder = HistoryRecorder { tab, _ -> recorded += tab.tabId }
        }
        val normal = registry.create()
        val private = registry.create(PrivacyMode.PRIVATE)

        normal.onTopLevelNavigationCommitted("https://example.com")
        private.onTopLevelNavigationCommitted("https://private.example.com")

        assertEquals(listOf(normal.tabId), recorded)
    }

    @Test
    fun `restoreOrdinaryTabs restores only persisted ordinary metadata`() = runTest {
        val store = object : TabStore {
            override suspend fun saveOrdinaryTabs(metadata: List<TabMetadata>) {}
            override suspend fun loadOrdinaryTabs(): List<TabMetadata> =
                listOf(TabMetadata(tabId = "tab-a", documentId = "doc-a", url = "https://a.example.com"))
        }
        val registry = TabRegistry(IdGenerator.sequential("id"))
        registry.restoreOrdinaryTabs(store)

        val restored = registry.get("tab-a")
        assertNotNull(restored)
        assertEquals("doc-a", restored!!.currentDocumentId)
        assertEquals("https://a.example.com", restored.navigation.value.url)
        assertEquals(1, registry.size())
    }

    private class FakeEngine : EngineSession {
        var closed = false
        override fun loadUrl(url: String) {}
        override fun goBack() {}
        override fun goForward() {}
        override fun reload() {}
        override fun close() { closed = true }
    }
}
