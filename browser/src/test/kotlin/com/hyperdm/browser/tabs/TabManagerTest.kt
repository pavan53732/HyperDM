package com.hyperdm.browser.tabs

import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.session.TabMetadata
import com.hyperdm.browser.session.TabRegistry
import com.hyperdm.browser.session.TabStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.milliseconds

/**
 * JVM tests for [TabManager] against a fake engine, engine factory, and tab store.
 *
 * Virtual-time note: tests that deliberately hold a load open must drive the scheduler with
 * [runCurrent] rather than [advanceUntilIdle]. Advancing until idle would also run the load
 * deadline timer and turn a held load into a timeout.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TabManagerTest {

    // ------------------------------------------------------------------ burst limits

    @Test
    fun `burst accepts up to maxTabs and rejects the rest explicitly`() = runTest {
        val factory = FakeEngineFactory()
        val manager = newManager(factory, FakeTabStore(), TabLimits(maxTabs = 3))
        val events = collectEvents(manager)
        val urls = listOf(
            "https://a.test", "https://b.test", "https://c.test", "https://d.test", "https://e.test",
        )

        val result = manager.openTabs(urls)
        runCurrent()

        assertEquals(3, result.accepted)
        assertEquals(2, result.rejected)
        assertTrue(result.limitReached)
        assertEquals(urls.take(3), result.acceptedIds.map { manager.entry(it).url })
        assertEquals(3, manager.entries.value.size)
        assertEquals(listOf(TabEvent.LimitReached(requested = 5, accepted = 3, limit = 3)), events.toList())

        // A further single request is refused too, and announced rather than silently dropped.
        assertNull(manager.openTab("https://f.test"))
        runCurrent()
        assertEquals(2, events.size)
        assertEquals(TabEvent.LimitReached(requested = 1, accepted = 0, limit = 3), events.last())

        // An empty burst is a no-op and announces nothing.
        val empty = manager.openTabs(emptyList())
        assertEquals(0, empty.accepted)
        assertEquals(0, empty.rejected)
        assertFalse(empty.limitReached)
        runCurrent()
        assertEquals(2, events.size)
    }

    @Test
    fun `repeat urls become distinct tabs with distinct ids`() = runTest {
        val factory = FakeEngineFactory()
        val manager = newManager(factory, FakeTabStore())
        val url = "https://same.test"

        val result = manager.openTabs(listOf(url, url, url))
        advanceUntilIdle()

        assertEquals(3, result.accepted)
        assertEquals(3, result.acceptedIds.toSet().size)
        assertEquals(listOf(url), manager.entries.value.map { it.url }.distinct())
        assertEquals(result.acceptedIds.toSet(), manager.entries.value.map { it.tabId }.toSet())
        result.acceptedIds.forEach { id ->
            val engines = factory.created(id)
            assertEquals(1, engines.size)
            assertEquals(1, engines.single().loadCount)
        }
    }

    // ------------------------------------------------------------------ loading

    @Test
    fun `each accepted tab loads exactly once and ends ready with its page title`() = runTest {
        val factory = FakeEngineFactory()
        val manager = newManager(
            factory,
            FakeTabStore(),
            TabLimits(maxTabs = 10, maxLoading = 2, maxLiveSessions = 10),
        )
        val urls = listOf(
            "https://one.test", "https://two.test", "https://three.test",
            "https://four.test", "https://five.test",
        )

        val result = manager.openTabs(urls)
        advanceUntilIdle()

        assertEquals(urls.size, result.accepted)
        result.acceptedIds.forEachIndexed { index, id ->
            val url = urls[index]
            val entry = manager.entry(id)
            // Readiness is the page-ready marker and title, not merely that a load was requested.
            assertEquals(TabLoadState.LOADED, entry.state)
            assertTrue("tab $id should be ready", entry.ready)
            assertTrue(entry.everLoaded)
            assertEquals(100, entry.progress)
            assertEquals(readyTitle(url), entry.title)
            assertEquals(url, entry.url)

            val engines = factory.created(id)
            assertEquals("one engine per tab", 1, engines.size)
            assertEquals("exactly one load per tab", 1, engines.single().loadCount)
            assertEquals(listOf(url), engines.single().loadedUrls)
        }
    }

    @Test
    fun `concurrent loads never exceed maxLoading`() = runTest {
        val tracker = LoadTracker()
        val factory = FakeEngineFactory(tracker)
        factory.defaultBehavior = LoadBehavior.HOLD_UNTIL_RELEASED
        val manager = newManager(
            factory,
            FakeTabStore(),
            TabLimits(maxTabs = 10, maxLoading = 2, maxLiveSessions = 10),
        )

        manager.openTabs((1..10).map { "https://tab$it.test" })
        runCurrent()
        assertEquals(2, tracker.started.size)
        assertEquals(2, tracker.active)

        repeat(5) { round ->
            val pending = factory.all().filter { it.hasPendingLoad }
            assertEquals("round $round should have the in-flight loads", 2, pending.size)
            pending.forEach { it.releasePendingLoad() }
            runCurrent()
            assertTrue("in-flight loads exceeded maxLoading", tracker.maxActive <= 2)
        }

        assertEquals(10, tracker.started.size)
        assertEquals(2, tracker.maxActive)
        assertEquals(0, tracker.active)
        assertEquals(10, manager.entries.value.count { it.everLoaded })
    }

    @Test
    fun `selecting a queued tab loads it before older queued tabs`() = runTest {
        val tracker = LoadTracker()
        val factory = FakeEngineFactory(tracker)
        factory.defaultBehavior = LoadBehavior.HOLD_UNTIL_RELEASED
        val manager = newManager(
            factory,
            FakeTabStore(),
            TabLimits(maxTabs = 10, maxLoading = 1, maxLiveSessions = 10),
        )

        val result = manager.openTabs(
            listOf("https://first.test", "https://second.test", "https://third.test"),
        )
        runCurrent()
        val (first, second, third) = result.acceptedIds
        assertEquals(listOf(first), tracker.started)

        manager.select(third)
        runCurrent()

        // The selected tab preempts the stalled background load instead of waiting for it,
        // and still starts ahead of the older queued second tab.
        assertEquals(TabLoadState.QUEUED, manager.entry(second).state)
        assertEquals(TabLoadState.LOADING, manager.entry(third).state)
        assertEquals(1, factory.created(third).sumOf { it.loadCount })
        assertEquals(0, factory.created(second).sumOf { it.loadCount })

        // The preempted tab is re-queued rather than lost.
        assertEquals(TabLoadState.QUEUED, manager.entry(first).state)
        assertEquals(listOf(first, third), tracker.started)
    }

    @Test
    fun `a load that never finishes times out and can be retried`() = runTest {
        val factory = FakeEngineFactory()
        factory.defaultBehavior = LoadBehavior.NEVER_FINISH
        val manager = newManager(
            factory,
            FakeTabStore(),
            TabLimits(maxTabs = 10, maxLoading = 2, loadTimeoutMs = 1_000),
        )

        val id = manager.openTab("https://slow.test")!!
        runCurrent()
        assertEquals(TabLoadState.LOADING, manager.entry(id).state)

        advanceTimeBy(999.milliseconds)
        runCurrent()
        assertEquals(TabLoadState.LOADING, manager.entry(id).state)

        advanceTimeBy(1.milliseconds)
        runCurrent()
        val failed = manager.entry(id)
        assertEquals(TabLoadState.FAILED, failed.state)
        assertEquals("Timed out", failed.lastError)
        assertEquals(1, failed.attempt)

        factory.latest(id)!!.behavior = LoadBehavior.COMPLETE
        manager.retry(id)
        runCurrent()

        val recovered = manager.entry(id)
        assertEquals(TabLoadState.LOADED, recovered.state)
        assertNull(recovered.lastError)
        assertEquals(2, recovered.attempt)
        assertTrue(recovered.ready)
        assertEquals(readyTitle("https://slow.test"), recovered.title)
    }

    @Test
    fun `closing a loading tab discards its eventual completion`() = runTest {
        val factory = FakeEngineFactory()
        factory.defaultBehavior = LoadBehavior.HOLD_UNTIL_RELEASED
        val manager = newManager(factory, FakeTabStore(), TabLimits(maxTabs = 10, maxLoading = 1))

        val id = manager.openTab("https://closing.test")!!
        runCurrent()
        assertEquals(TabLoadState.LOADING, manager.entry(id).state)
        val engine = factory.latest(id)!!

        manager.close(id)
        runCurrent()
        assertTrue(engine.closed)
        assertTrue(manager.entries.value.none { it.tabId == id })
        assertNull(manager.selected.value)

        engine.releasePendingLoad()
        runCurrent()
        assertTrue("a closed tab must not reappear", manager.entries.value.none { it.tabId == id })

        // The scheduler slot was freed, so a new tab can load immediately.
        factory.defaultBehavior = LoadBehavior.COMPLETE
        val next = manager.openTab("https://next.test")!!
        runCurrent()
        assertEquals(TabLoadState.LOADED, manager.entry(next).state)
    }

    // ------------------------------------------------------------------ live renderers

    @Test
    fun `live renderers stay bounded and evicted tabs are suspended`() = runTest {
        val factory = FakeEngineFactory()
        val manager = newManager(
            factory,
            FakeTabStore(),
            TabLimits(maxTabs = 10, maxLoading = 2, maxLiveSessions = 2),
        )

        val result = manager.openTabs((1..6).map { "https://live$it.test" })
        advanceUntilIdle()

        val entries = manager.entries.value
        assertEquals(6, entries.size)
        assertTrue(entries.all { it.everLoaded })

        val resident = entries.filter { manager.engineFor(it.tabId) != null }
        assertTrue("resident engines must stay within maxLiveSessions", resident.size <= 2)
        assertEquals(2, resident.size)
        val selectedId = result.acceptedIds.first()
        assertNotNull("the selected tab keeps its renderer", manager.engineFor(selectedId))
        assertEquals(TabLoadState.LOADED, manager.entry(selectedId).state)

        val evicted = entries.filter { manager.engineFor(it.tabId) == null }
        assertEquals(4, evicted.size)
        assertTrue(evicted.all { it.state == TabLoadState.SUSPENDED })
        assertTrue("a suspended tab still counts as ready", evicted.all { it.ready })

        assertEquals(2, factory.live().size)
    }

    @Test
    fun `suspendInactive keeps the selected tab live and suspends the rest`() = runTest {
        val factory = FakeEngineFactory()
        val manager = newManager(factory, FakeTabStore())

        val result = manager.openTabs(
            listOf("https://one.test", "https://two.test", "https://three.test"),
        )
        advanceUntilIdle()
        val selectedId = result.acceptedIds.first()
        assertTrue(manager.entries.value.all { it.state == TabLoadState.LOADED })

        manager.suspendInactive()
        runCurrent()

        assertEquals(TabLoadState.LOADED, manager.entry(selectedId).state)
        assertNotNull(manager.engineFor(selectedId))
        result.acceptedIds.drop(1).forEach { id ->
            assertEquals(TabLoadState.SUSPENDED, manager.entry(id).state)
            assertNull(manager.engineFor(id))
        }
        assertEquals(1, factory.live().size)
    }

    // ------------------------------------------------------------------ crashes

    @Test
    fun `a renderer crash fails the tab, closes the engine, and can be retried`() = runTest {
        val factory = FakeEngineFactory()
        val manager = newManager(factory, FakeTabStore())
        val events = collectEvents(manager)

        val result = manager.openTabs(listOf("https://kept.test", "https://crashed.test"))
        advanceUntilIdle()
        val crashedId = result.acceptedIds[1]
        val engine = factory.latest(crashedId)!!
        assertEquals(TabLoadState.LOADED, manager.entry(crashedId).state)

        engine.crash()
        advanceUntilIdle()

        val failed = manager.entry(crashedId)
        assertEquals(TabLoadState.FAILED, failed.state)
        assertEquals("Renderer crashed", failed.lastError)
        assertFalse(failed.live)
        assertTrue(engine.closed)
        assertNull(manager.engineFor(crashedId))
        assertEquals(
            listOf(TabEvent.TabCrashed(crashedId)),
            events.filterIsInstance<TabEvent.TabCrashed>(),
        )

        manager.retry(crashedId)
        advanceUntilIdle()

        val recovered = manager.entry(crashedId)
        assertEquals(TabLoadState.LOADED, recovered.state)
        assertNull(recovered.lastError)
        assertEquals("a retry uses a fresh renderer", 2, factory.created(crashedId).size)
        assertEquals(1, factory.latest(crashedId)!!.loadCount)
    }

    // ------------------------------------------------------------------ persistence

    @Test
    fun `ordinary tab mutations are saved only after the debounce window`() = runTest {
        val store = FakeTabStore()
        val manager = newManager(FakeEngineFactory(), store)

        manager.openTab("https://one.test")
        advanceTimeBy(300.milliseconds)
        manager.openTab("https://two.test")
        advanceTimeBy(400.milliseconds) // 700 ms after the first open, 400 ms after the second
        runCurrent()
        assertTrue("the save must wait for the debounce window", store.saves.isEmpty())

        advanceTimeBy(200.milliseconds) // past 500 ms after the second mutation
        runCurrent()

        assertEquals(1, store.saves.size)
        val saved = store.saves.single()
        assertEquals(listOf("https://one.test", "https://two.test"), saved.map { it.url })
        assertEquals(
            listOf(readyTitle("https://one.test"), readyTitle("https://two.test")),
            saved.map { it.title },
        )
        assertTrue(saved.all { it.privacyMode == PrivacyMode.NORMAL })
    }

    @Test
    fun `private tabs are never written to the store`() = runTest {
        val store = FakeTabStore()
        val registry = TabRegistry()
        val manager = newManager(FakeEngineFactory(), store, registry = registry)

        manager.openTabs(listOf("https://public.test"))
        manager.openTabs(listOf("https://private.test"), PrivacyMode.PRIVATE)
        advanceUntilIdle()

        assertEquals(2, manager.entries.value.size)
        assertTrue(manager.entries.value.single { it.url == "https://private.test" }.isPrivate)

        assertTrue(store.saves.isNotEmpty())
        assertEquals(listOf("https://public.test"), store.saves.last().map { it.url })
        assertTrue(store.saves.none { snapshot -> snapshot.any { it.url == "https://private.test" } })
        assertTrue(registry.persistentMetadata().none { it.url == "https://private.test" })
    }

    @Test
    fun `restoreSaved recreates suspended entries and selects the first`() = runTest {
        val store = FakeTabStore(
            initial = listOf(
                TabMetadata("saved-1", "doc-1", "https://restored-one.test", "One"),
                TabMetadata("saved-2", "doc-2", "https://restored-two.test", "Two"),
            ),
        )
        val manager = newManager(FakeEngineFactory(), store)

        manager.restoreSaved()

        val restored = manager.entries.value
        assertEquals(listOf("saved-1", "saved-2"), restored.map { it.tabId })
        assertEquals(
            listOf("https://restored-one.test", "https://restored-two.test"),
            restored.map { it.url },
        )
        assertTrue(restored.all { it.state == TabLoadState.SUSPENDED })
        assertTrue(restored.none { it.everLoaded })
        assertEquals("saved-1", manager.selected.value?.tabId)

        // Only the selected restored tab is reloaded; the rest stay suspended until selected.
        advanceUntilIdle()
        assertEquals(TabLoadState.LOADED, manager.entry("saved-1").state)
        assertEquals(TabLoadState.SUSPENDED, manager.entry("saved-2").state)
    }

    @Test
    fun `closeAll clears entries, closes engines, and persists an empty list`() = runTest {
        val factory = FakeEngineFactory()
        val store = FakeTabStore()
        val registry = TabRegistry()
        val manager = newManager(factory, store, registry = registry)

        manager.openTabs(listOf("https://one.test", "https://two.test", "https://three.test"))
        advanceUntilIdle()
        assertEquals(3, registry.size())
        assertTrue(store.saves.isNotEmpty())

        manager.closeAll()
        advanceUntilIdle()

        assertTrue(manager.entries.value.isEmpty())
        assertNull(manager.selected.value)
        assertEquals(3, factory.all().size)
        assertTrue(factory.all().all { it.closed })
        assertEquals(0, registry.size())
        assertTrue("the empty tab set must be persisted", store.saves.last().isEmpty())
    }

    // ------------------------------------------------------------------ privacy

    @Test
    fun `private tabs request private engines and ordinary tabs never do`() = runTest {
        val factory = FakeEngineFactory()
        val manager = newManager(factory, FakeTabStore())

        val ordinary = manager.openTab("https://ordinary.test")!!
        val private = manager.openTab("https://private.test", PrivacyMode.PRIVATE)!!
        advanceUntilIdle()

        val ordinaryEngines = factory.created(ordinary)
        val privateEngines = factory.created(private)
        assertTrue(
            "both tabs must have an engine",
            ordinaryEngines.isNotEmpty() && privateEngines.isNotEmpty(),
        )
        assertTrue(
            "ordinary tabs must never get a private engine",
            ordinaryEngines.none { it.isPrivate },
        )
        assertTrue(
            "a private tab must request a private engine",
            privateEngines.all { it.isPrivate },
        )
    }

    @Test
    fun `closing a private tab releases its renderer like any other tab`() = runTest {
        val factory = FakeEngineFactory()
        val manager = newManager(factory, FakeTabStore())

        val private = manager.openTab("https://private.test", PrivacyMode.PRIVATE)!!
        advanceUntilIdle()
        val engine = factory.latest(private)!!
        assertTrue(engine.isPrivate)
        assertFalse(engine.closed)

        manager.close(private)
        runCurrent()

        assertTrue("the private engine must be closed on tab close", engine.closed)
        assertNull(manager.engineFor(private))
        assertTrue(manager.entries.value.none { it.tabId == private })
    }

    @Test
    fun `private tabs with private engines still never reach persistence`() = runTest {
        val store = FakeTabStore()
        val manager = newManager(FakeEngineFactory(), store)

        manager.openTabs(listOf("https://public.test"))
        manager.openTabs(listOf("https://private.test"), PrivacyMode.PRIVATE)
        advanceUntilIdle()

        assertTrue(store.saves.isNotEmpty())
        assertTrue(store.saves.none { snapshot -> snapshot.any { it.isPrivate } })
        assertTrue(
            store.saves.none { snapshot -> snapshot.any { it.url == "https://private.test" } },
        )
    }

    // ------------------------------------------------------------------ ergonomics

    @Test
    fun `a new tab anchored to a parent is inserted directly after it`() = runTest {
        val manager = newManager(FakeEngineFactory(), FakeTabStore())
        manager.openTabs(listOf("https://a.test", "https://c.test"))
        advanceUntilIdle()
        val a = manager.entries.value[0].tabId
        val c = manager.entries.value[1].tabId

        val b = manager.openTab("https://b.test", afterTabId = a)
        advanceUntilIdle()

        assertNotNull(b)
        assertEquals(listOf(a, b, c), manager.entries.value.map { it.tabId })
    }

    @Test
    fun `a blank tab holds no renderer and submits no load`() = runTest {
        val factory = FakeEngineFactory()
        val manager = newManager(factory, FakeTabStore())
        manager.openTabs(listOf("https://a.test"))
        advanceUntilIdle()
        val a = manager.entries.value.single().tabId

        val blank = manager.openTab("")
        assertNotNull(blank)
        manager.select(blank!!)
        advanceUntilIdle()

        assertEquals(blank, manager.selected.value?.tabId)
        assertEquals(TabLoadState.QUEUED, manager.entry(blank).state)
        assertNull(manager.engineFor(blank))
        assertTrue(factory.created(blank).isEmpty())
        assertEquals(TabLoadState.LOADED, manager.entry(a).state)
    }

    @Test
    fun `moveTab reorders the strip and keeps the selected tab`() = runTest {
        val manager = newManager(FakeEngineFactory(), FakeTabStore())
        manager.openTabs(listOf("https://a.test", "https://b.test", "https://c.test"))
        advanceUntilIdle()
        val (a, b, c) = manager.entries.value.map { it.tabId }
        manager.select(b)
        runCurrent()

        manager.moveTab(a, 2)
        runCurrent()

        assertEquals(listOf(b, c, a), manager.entries.value.map { it.tabId })
        assertEquals(b, manager.selected.value?.tabId)
    }

    @Test
    fun `closeTabs records a batch and undo restores original positions`() = runTest {
        val manager = newManager(FakeEngineFactory(), FakeTabStore())
        val events = collectEvents(manager)
        manager.openTabs(listOf("https://a.test", "https://b.test", "https://c.test"))
        advanceUntilIdle()
        val (a, b, c) = manager.entries.value.map { it.tabId }

        manager.closeTabs(listOf(b, c))
        runCurrent()

        assertEquals(listOf(a), manager.entries.value.map { it.tabId })
        val closed = events.filterIsInstance<TabEvent.TabClosed>().single()
        assertEquals(listOf(b, c), closed.closed.map { it.tabId })
        assertEquals(listOf(c, b), manager.recentlyClosedTabs.value.map { it.tabId })

        val restored = manager.undoLastClose()
        advanceUntilIdle()

        assertEquals(listOf(b, c), restored)
        assertEquals(listOf(a, b, c), manager.entries.value.map { it.tabId })
        assertEquals(b, manager.selected.value?.tabId)
        assertTrue(manager.recentlyClosedTabs.value.isEmpty())
    }

    @Test
    fun `restoreClosed reopens one recently closed tab`() = runTest {
        val manager = newManager(FakeEngineFactory(), FakeTabStore())
        manager.openTabs(listOf("https://a.test", "https://b.test", "https://c.test"))
        advanceUntilIdle()
        val (a, b, c) = manager.entries.value.map { it.tabId }

        manager.close(b)
        runCurrent()
        val restored = manager.restoreClosed(b)
        advanceUntilIdle()

        assertEquals(b, restored)
        assertEquals(listOf(a, b, c), manager.entries.value.map { it.tabId })
        assertTrue(manager.recentlyClosedTabs.value.isEmpty())
    }

    @Test
    fun `setMuted updates the entry and the live engine`() = runTest {
        val factory = FakeEngineFactory()
        val manager = newManager(factory, FakeTabStore())
        manager.openTabs(listOf("https://a.test"))
        advanceUntilIdle()
        val a = manager.entries.value.single().tabId

        manager.setMuted(a, true)
        runCurrent()

        assertTrue(manager.entry(a).muted)
        assertTrue(factory.latest(a)?.muted == true)

        manager.setMuted(a, false)
        runCurrent()
        assertTrue(!manager.entry(a).muted)
        assertTrue(factory.latest(a)?.muted == false)
    }

    @Test
    fun `per tab desktop override is stored and applied to the engine`() = runTest {
        val factory = FakeEngineFactory()
        val manager = newManager(factory, FakeTabStore())
        manager.openTab("https://a.test", desktopMode = true)
        advanceUntilIdle()
        val a = manager.entries.value.single().tabId

        assertEquals(true, manager.entry(a).desktopMode)
        assertEquals(true, factory.latest(a)?.desktopOverride)
    }

    @Test
    fun `reload forwards to a live engine`() = runTest {
        val factory = FakeEngineFactory()
        val manager = newManager(factory, FakeTabStore())
        manager.openTabs(listOf("https://a.test"))
        advanceUntilIdle()
        val a = manager.entries.value.single().tabId

        manager.reload(a)
        runCurrent()

        assertEquals(1, factory.latest(a)?.reloadCount)
    }

    @Test
    fun `a new window request opens next to its parent tab`() = runTest {
        val factory = FakeEngineFactory()
        val manager = newManager(factory, FakeTabStore())
        manager.openTabs(listOf("https://a.test", "https://b.test"))
        advanceUntilIdle()
        val (a, b) = manager.entries.value.map { it.tabId }

        factory.latest(a)?.newTabRequestsFlow?.tryEmit("https://popup.test")
        advanceUntilIdle()

        assertEquals(3, manager.entries.value.size)
        assertEquals(a, manager.entries.value[0].tabId)
        assertEquals("https://popup.test", manager.entries.value[1].url)
        assertEquals(b, manager.entries.value[2].tabId)
    }

    // ------------------------------------------------------------------ helpers

    private fun readyTitle(url: String): String = "ready:$url"

    private fun TestScope.newManager(
        factory: FakeEngineFactory,
        store: TabStore,
        limits: TabLimits = TabLimits(),
        registry: TabRegistry = TabRegistry(),
    ): TabManager {
        var now = 1_000L
        return TabManager(
            engineFactory = factory,
            tabStore = store,
            scope = CoroutineScope(StandardTestDispatcher(testScheduler)),
            limits = limits,
            registry = registry,
            clock = { now++ },
        )
    }

    private fun TestScope.collectEvents(manager: TabManager): MutableList<TabEvent> {
        val events = mutableListOf<TabEvent>()
        backgroundScope.launch { manager.events.collect { events += it } }
        runCurrent()
        return events
    }

    private fun TabManager.entry(tabId: String): TabEntry =
        entries.value.single { it.tabId == tabId }
}

// ---------------------------------------------------------------------- test doubles

/** Counts loads across every engine ever created, so evictions do not hide concurrency. */
private class LoadTracker {
    var active = 0
        private set
    var maxActive = 0
        private set
    val started = mutableListOf<String>()

    fun onStart(tabId: String) {
        started += tabId
        active++
        if (active > maxActive) maxActive = active
    }

    fun onEnd() {
        active--
    }
}

/** How [FakeTabEngine.load] behaves. */
private enum class LoadBehavior {
    /** The page is ready as soon as load is called. */
    COMPLETE,

    /** load suspends until [FakeTabEngine.releasePendingLoad] is called. */
    HOLD_UNTIL_RELEASED,

    /** load returns without ever reporting a page-ready state. */
    NEVER_FINISH,
}

private class FakeTabEngine(
    private val tabId: String,
    var behavior: LoadBehavior = LoadBehavior.COMPLETE,
    private val tracker: LoadTracker? = null,
    val isPrivate: Boolean = false,
) : TabEngine {

    val stateFlow = MutableStateFlow(TabEngineState())
    override val state: Flow<TabEngineState> get() = stateFlow

    val newTabRequestsFlow = MutableSharedFlow<String>(extraBufferCapacity = 4)
    override val newTabRequests: Flow<String> get() = newTabRequestsFlow

    var loadCount = 0
        private set
    val loadedUrls = mutableListOf<String>()
    var closed = false
        private set
    var muted = false
        private set
    var desktopOverride: Boolean? = null
        private set
    var reloadCount = 0
        private set

    private var pendingGate: CompletableDeferred<Unit>? = null

    val hasPendingLoad: Boolean get() = pendingGate?.isActive == true

    val lastUrl: String get() = loadedUrls.lastOrNull().orEmpty()

    override suspend fun load(url: String) {
        loadCount++
        loadedUrls += url
        tracker?.onStart(tabId)
        try {
            when (behavior) {
                LoadBehavior.COMPLETE -> finish()
                LoadBehavior.HOLD_UNTIL_RELEASED -> {
                    val gate = CompletableDeferred<Unit>()
                    pendingGate = gate
                    gate.await()
                    finish()
                }
                LoadBehavior.NEVER_FINISH -> Unit
            }
        } finally {
            pendingGate = null
            tracker?.onEnd()
        }
    }

    /** Lets a load suspended by [LoadBehavior.HOLD_UNTIL_RELEASED] run to completion. */
    fun releasePendingLoad() {
        pendingGate?.complete(Unit)
    }

    /** Reports the page-ready marker for the last requested url. */
    fun finish(title: String = "ready:$lastUrl") {
        stateFlow.value = stateFlow.value.copy(
            url = lastUrl,
            title = title,
            progress = 100,
            loading = false,
            finished = true,
            crashed = false,
        )
    }

    fun crash() {
        stateFlow.value = stateFlow.value.copy(crashed = true, finished = false, loading = false)
    }

    override fun goBack() = Unit

    override fun goForward() = Unit

    override fun reload() {
        reloadCount++
    }

    override fun setMuted(muted: Boolean) {
        this.muted = muted
    }

    override fun setDesktopMode(desktop: Boolean?) {
        desktopOverride = desktop
    }

    override fun close() {
        closed = true
    }
}

private class FakeEngineFactory(
    private val tracker: LoadTracker? = null,
) : TabEngineFactory {

    var defaultBehavior: LoadBehavior = LoadBehavior.COMPLETE

    private val enginesByTab = LinkedHashMap<String, MutableList<FakeTabEngine>>()

    override fun create(tabId: String, isPrivate: Boolean): TabEngine {
        val engine = FakeTabEngine(tabId, defaultBehavior, tracker, isPrivate)
        enginesByTab.getOrPut(tabId) { mutableListOf() } += engine
        return engine
    }

    fun created(tabId: String): List<FakeTabEngine> = enginesByTab[tabId].orEmpty()

    fun latest(tabId: String): FakeTabEngine? = enginesByTab[tabId]?.lastOrNull()

    fun all(): List<FakeTabEngine> = enginesByTab.values.flatten()

    fun live(): List<FakeTabEngine> = all().filter { !it.closed }
}

private class FakeTabStore(initial: List<TabMetadata> = emptyList()) : TabStore {

    private var current: List<TabMetadata> = initial.toList()
    val saves = mutableListOf<List<TabMetadata>>()

    override suspend fun saveOrdinaryTabs(metadata: List<TabMetadata>) {
        current = metadata.toList()
        saves += metadata.toList()
    }

    override suspend fun loadOrdinaryTabs(): List<TabMetadata> = current
}
