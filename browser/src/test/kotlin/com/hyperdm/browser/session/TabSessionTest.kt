package com.hyperdm.browser.session

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TabSessionTest {

    private fun tab(
        tabId: String = "tab-1",
        privacyMode: PrivacyMode = PrivacyMode.NORMAL,
        historyRecorder: HistoryRecorder? = null,
        clock: () -> Long = { 0L },
    ): TabSession = TabSession.create(
        tabId = tabId,
        privacyMode = privacyMode,
        documentIds = IdGenerator.sequential("doc"),
        historyRecorder = historyRecorder,
        clock = clock,
    )

    @Test
    fun `tab id stays stable across engine release, reattach and restore`() {
        val session = tab()
        val originalDocumentId = session.currentDocumentId
        val engine = FakeEngine()

        session.attachEngine(engine)
        assertEquals("tab-1", session.tabId)

        session.releaseEngine()
        assertEquals(null, session.engine.value)
        assertEquals("tab-1", session.tabId)
        assertEquals(originalDocumentId, session.currentDocumentId)

        session.attachEngine(FakeEngine())
        assertEquals("tab-1", session.tabId)

        val restored = TabSession.restore(session.toMetadata())
        assertEquals("tab-1", restored.tabId)
        assertEquals(originalDocumentId, restored.currentDocumentId)
    }

    @Test
    fun `a new document id is minted for every committed top-level navigation`() {
        val session = tab()
        val d0 = session.currentDocumentId

        session.onTopLevelNavigationCommitted("https://example.com/a")
        val d1 = session.currentDocumentId

        session.onTopLevelNavigationCommitted("https://example.com/b")
        val d2 = session.currentDocumentId

        assertFalse(d1 == d0)
        assertFalse(d2 == d1)
        assertFalse(d2 == d0)
        assertEquals("https://example.com/b", session.navigation.value.url)
        assertFalse(session.navigation.value.loading)
    }

    @Test
    fun `loadUrl forwards to the attached engine and is a no-op while released`() {
        val session = tab()
        val engine = FakeEngine()
        session.attachEngine(engine)

        session.loadUrl("https://example.com")
        assertEquals(listOf("https://example.com"), engine.loads)

        session.releaseEngine()
        session.loadUrl("https://example.com/again")
        assertEquals(listOf("https://example.com"), engine.loads)
    }

    @Test
    fun `navigation state follows engine events`() {
        val session = tab()

        session.onTopLevelNavigationStarted("https://example.com")
        assertTrue(session.navigation.value.loading)
        assertEquals("https://example.com", session.navigation.value.url)

        session.onProgressChanged(50)
        assertEquals(50, session.navigation.value.progress)
        assertTrue(session.navigation.value.loading)

        session.onTitleChanged("Example")
        assertEquals("Example", session.navigation.value.title)

        session.onCanGoBackChanged(true)
        assertTrue(session.navigation.value.canGoBack)

        session.onProgressChanged(100)
        assertFalse(session.navigation.value.loading)

        session.onLoadError("https://example.com", -1)
        assertFalse(session.navigation.value.loading)
    }

    @Test
    fun `committedDocuments emits each new document id and listeners see old and new`() = runTest {
        val session = tab()
        val emitted = mutableListOf<String>()
        val job = launch { session.committedDocuments.collect { emitted += it } }
        testScheduler.runCurrent() // let the collector subscribe before emissions

        val changes = mutableListOf<Pair<String, String>>()
        session.addDocumentListener { old, new -> changes += old to new }

        val d0 = session.currentDocumentId
        session.onTopLevelNavigationCommitted("https://example.com")
        val d1 = session.currentDocumentId
        session.onTopLevelNavigationCommitted("https://example.com/x")
        val d2 = session.currentDocumentId

        testScheduler.runCurrent() // let the shared-flow collector process buffered emissions
        job.cancel()
        assertEquals(listOf(d1, d2), emitted)
        assertEquals(listOf(d0 to d1, d1 to d2), changes)
    }

    @Test
    fun `last activity timestamp advances on navigation events`() {
        var now = 1_000L
        val session = tab(clock = { now })
        val initial = session.toMetadata().lastActivityAtEpochMs

        now = 5_000L
        session.onTopLevelNavigationCommitted("https://example.com")

        assertEquals(5_000L, session.toMetadata().lastActivityAtEpochMs)
        assertTrue(session.toMetadata().lastActivityAtEpochMs > initial)
    }

    @Test
    fun `private tabs never record history while ordinary tabs do`() {
        val recorded = mutableListOf<Pair<String, String>>()
        val recorder = HistoryRecorder { tab, url -> recorded += tab.tabId to url }

        val regular = tab("tab-normal", historyRecorder = recorder)
        val priv = tab("tab-private", PrivacyMode.PRIVATE, historyRecorder = recorder)

        regular.onTopLevelNavigationCommitted("https://example.com")
        priv.onTopLevelNavigationCommitted("https://private.example.com")

        assertEquals(listOf("tab-normal" to "https://example.com"), recorded)
    }

    private class FakeEngine : EngineSession {
        val loads = mutableListOf<String>()
        var closed = false
        override fun loadUrl(url: String) { loads += url }
        override fun goBack() {}
        override fun goForward() {}
        override fun reload() {}
        override fun close() { closed = true }
    }
}
