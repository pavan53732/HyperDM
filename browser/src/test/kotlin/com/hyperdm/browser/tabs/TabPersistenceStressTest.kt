package com.hyperdm.browser.tabs

import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.session.TabMetadata
import com.hyperdm.browser.session.TabStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM stress tests for [TabManager] persistence and restore at the 1,000-tab scale.
 *
 * The manager's scope is built from the test scheduler's [StandardTestDispatcher] (rather than
 * `backgroundScope`): with this coroutines-test version, loads launched on the background scope
 * are not drained by `advanceUntilIdle`. The fake factory completes every load immediately, and
 * the fake store records each save, so assertions can be made about persisted content and about
 * how many tabs were actually loaded, not merely requested.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TabPersistenceStressTest {

    // ------------------------------------------------------------------ save at scale

    @Test
    fun `opening 1000 tabs saves at most the tab cap and keeps every url and id`() = runTest {
        val store = PersistenceTabStore()
        val manager = newManager(ImmediateEngineFactory(), store)

        val urls = (1..1000).map { "https://stress.test/page/$it" }
        val opened = manager.openTabs(urls)
        advanceUntilIdle()

        assertEquals(1000, opened.accepted)
        assertEquals(0, opened.rejected)
        assertTrue("the debounced save must have run", store.saves.isNotEmpty())

        val saved = store.saves.last()
        assertTrue("a save must never exceed the tab cap", saved.size <= TabLimits().maxTabs)
        assertEquals("every accepted tab is persisted exactly once", 1000, saved.size)

        val urlByTabId = opened.acceptedIds.zip(urls).toMap()
        assertEquals(urlByTabId.keys, saved.map { it.tabId }.toSet())
        saved.forEach { metadata ->
            assertEquals(urlByTabId.getValue(metadata.tabId), metadata.url)
        }
        assertTrue(saved.all { it.privacyMode == PrivacyMode.NORMAL })
    }

    // ------------------------------------------------------------------ restore at scale

    @Test
    fun `restoring 1000 saved tabs recreates suspended entries and selects the first`() = runTest {
        val store = PersistenceTabStore()
        val writer = newManager(ImmediateEngineFactory(), store)
        val urls = (1..1000).map { "https://restore.test/page/$it" }
        writer.openTabs(urls)
        advanceUntilIdle()
        val saved = store.saves.last()
        assertEquals(1000, saved.size)

        val restored = newManager(ImmediateEngineFactory(), store)
        restored.restoreSaved()

        val entries = restored.entries.value
        assertEquals(1000, entries.size)
        assertTrue(
            "restored entries start suspended",
            entries.all { it.state == TabLoadState.SUSPENDED },
        )
        assertEquals(saved.map { it.tabId }.toSet(), entries.map { it.tabId }.toSet())
        assertEquals(
            saved.associate { it.tabId to it.url },
            entries.associate { it.tabId to it.url },
        )
        assertEquals(saved.first().tabId, restored.selected.value?.tabId)
    }

    @Test
    fun `private tabs are never saved and never restored`() = runTest {
        val store = PersistenceTabStore()
        // The cap has to fit both groups or the private burst would be rejected.
        val manager = newManager(ImmediateEngineFactory(), store, TabLimits(maxTabs = 1050))

        val ordinary = (1..1000).map { "https://ordinary.test/$it" }
        val private = (1..50).map { "https://private.test/$it" }
        manager.openTabs(ordinary)
        manager.openTabs(private, PrivacyMode.PRIVATE)
        advanceUntilIdle()

        assertEquals(1050, manager.entries.value.size)
        assertEquals(50, manager.entries.value.count { it.isPrivate })

        assertTrue(
            "no save may contain a private tab",
            store.saves.none { save -> save.any { it.isPrivate } },
        )
        val saved = store.saves.last()
        assertEquals(1000, saved.size)
        assertEquals(ordinary.toSet(), saved.map { it.url }.toSet())

        val restored = newManager(ImmediateEngineFactory(), store)
        restored.restoreSaved()
        val entries = restored.entries.value
        assertEquals(1000, entries.size)
        assertTrue(entries.none { it.isPrivate })
        assertEquals(ordinary.toSet(), entries.map { it.url }.toSet())
    }

    // ------------------------------------------------------------------ closings

    @Test
    fun `closed tabs do not reappear after restore`() = runTest {
        val store = PersistenceTabStore()
        val manager = newManager(ImmediateEngineFactory(), store)
        val opened = manager.openTabs((1..10).map { "https://closed.test/$it" })
        advanceUntilIdle()

        val closed = opened.acceptedIds.take(4)
        closed.forEach { manager.close(it) }
        advanceUntilIdle()

        val saved = store.saves.last()
        assertEquals(6, saved.size)
        assertTrue(saved.none { it.tabId in closed })

        val restored = newManager(ImmediateEngineFactory(), store)
        restored.restoreSaved()
        val entries = restored.entries.value
        assertEquals(6, entries.size)
        assertTrue(entries.none { it.tabId in closed })
    }

    @Test
    fun `closing all persists an empty list and restores nothing`() = runTest {
        val store = PersistenceTabStore()
        val manager = newManager(ImmediateEngineFactory(), store)
        manager.openTabs((1..10).map { "https://close-all.test/$it" })
        advanceUntilIdle()
        assertTrue(store.saves.last().isNotEmpty())

        manager.closeAll()
        advanceUntilIdle()
        assertTrue("close all must persist the empty tab set", store.saves.last().isEmpty())

        val restored = newManager(ImmediateEngineFactory(), store)
        restored.restoreSaved()
        advanceUntilIdle()
        assertEquals(0, restored.entries.value.size)
        assertNull(restored.selected.value)
    }

    // ------------------------------------------------------------------ bounded restore loading

    @Test
    fun `restore loads only the selected tab within the scheduler bounds`() = runTest {
        val store = PersistenceTabStore(
            initial = (1..1000).map {
                TabMetadata(
                    tabId = "saved-$it",
                    documentId = "doc-$it",
                    url = "https://suspended.test/$it",
                    title = "Saved $it",
                )
            },
        )
        val factory = ImmediateEngineFactory()
        val manager = newManager(factory, store)

        manager.restoreSaved()
        assertEquals("restore must not create renderers synchronously", 0, factory.all().size)

        advanceUntilIdle()

        val selectedId = manager.selected.value!!.tabId
        val loadedTabs = factory.all().filter { it.loadCount > 0 }
        assertTrue(
            "at most the scheduler's concurrent budget may load, got ${loadedTabs.size}",
            loadedTabs.size <= TabLimits().maxLoading,
        )
        assertEquals("only the selected tab is loaded eagerly", 1, loadedTabs.size)
        assertEquals(1, factory.created(selectedId).size)
        val selectedEngine = factory.created(selectedId).single()
        assertEquals(1, selectedEngine.loadCount)
        assertEquals(listOf(manager.selected.value!!.url), selectedEngine.loadedUrls)

        val entries = manager.entries.value
        assertEquals(TabLoadState.LOADED, entries.single { it.tabId == selectedId }.state)
        assertEquals(999, entries.count { it.state == TabLoadState.SUSPENDED })
    }

    // ------------------------------------------------------------------ helpers

    private fun TestScope.newManager(
        factory: TabEngineFactory,
        store: TabStore,
        limits: TabLimits = TabLimits(),
    ): TabManager {
        var now = 1_000L
        return TabManager(
            engineFactory = factory,
            tabStore = store,
            scope = CoroutineScope(StandardTestDispatcher(testScheduler)),
            limits = limits,
            clock = { now++ },
        )
    }
}

// ---------------------------------------------------------------------- test doubles

/** A tab engine whose loads complete immediately, like a fast local page. */
private class ImmediateTabEngine(
    val isPrivate: Boolean = false,
) : TabEngine {

    private val stateFlow = MutableStateFlow(TabEngineState())
    override val state: Flow<TabEngineState> get() = stateFlow

    var loadCount = 0
        private set
    val loadedUrls = mutableListOf<String>()
    var closed = false
        private set

    override suspend fun load(url: String) {
        loadCount++
        loadedUrls += url
        stateFlow.value = TabEngineState(
            url = url,
            title = "ready:$url",
            progress = 100,
            loading = false,
            finished = true,
        )
    }

    override fun goBack() = Unit

    override fun goForward() = Unit

    override fun reload() = Unit

    override fun close() {
        closed = true
    }
}

private class ImmediateEngineFactory : TabEngineFactory {

    private val enginesByTab = LinkedHashMap<String, MutableList<ImmediateTabEngine>>()

    override fun create(tabId: String, isPrivate: Boolean): TabEngine {
        val engine = ImmediateTabEngine(isPrivate)
        enginesByTab.getOrPut(tabId) { mutableListOf() } += engine
        return engine
    }

    fun created(tabId: String): List<ImmediateTabEngine> = enginesByTab[tabId].orEmpty()

    fun all(): List<ImmediateTabEngine> = enginesByTab.values.flatten()
}

/** Remembers every save so tests can inspect exactly what would reach disk. */
private class PersistenceTabStore(initial: List<TabMetadata> = emptyList()) : TabStore {

    private var current: List<TabMetadata> = initial.toList()
    val saves = mutableListOf<List<TabMetadata>>()

    override suspend fun saveOrdinaryTabs(metadata: List<TabMetadata>) {
        current = metadata.toList()
        saves += metadata.toList()
    }

    override suspend fun loadOrdinaryTabs(): List<TabMetadata> = current
}
