package com.hyperdm.browser.tabs

import com.hyperdm.browser.session.TabMetadata
import com.hyperdm.browser.session.TabStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the renderer-admission invariants of [TabManager].
 *
 * The contract under test: a renderer is created only while the number of resident renderers is
 * below [TabLimits.maxLiveSessions], a tab marked `live` always has an open renderer, and a tab
 * whose renderer was reclaimed is `SUSPENDED` with that renderer closed.
 *
 * Known defect these tests characterize: `TabManager.ensureEngineLocked` only evicts idle
 * `LOADED` renderers. When every resident renderer is `LOADING` (more concurrent loads than live
 * sessions) it gives up evicting and creates another engine anyway, exceeding the cap (measured
 * on-device: 7 live renderers with a cap of 6). [AdmissionEngineFactory.maxOpen] samples every
 * create/close, so the tests catch a transient overshoot, not just the final count.
 *
 * Virtual-time note: held loads are driven with [runCurrent]; [advanceUntilIdle] would also fire
 * the per-load deadline and turn a deliberately held load into a timeout.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TabAdmissionTest {

    // --------------------------------------------------------------- 1. engine admission cap

    @Test
    fun `held loads never open more engines than maxLiveSessions`() = runTest {
        val factory = AdmissionEngineFactory().apply {
            defaultBehavior = AdmissionLoadBehavior.HOLD_UNTIL_RELEASED
        }
        val manager = newManager(
            factory,
            TabLimits(maxTabs = 10, maxLoading = 4, maxLiveSessions = 3),
        )

        manager.openTabs((1..5).map { "https://held$it.test" })
        runCurrent()

        // Several loads are held open, so admission is under pressure.
        val peak = factory.maxOpen
        val pending = factory.all().count { it.hasPendingLoad }
        factory.all().filter { it.hasPendingLoad }.forEach { it.releasePendingLoad() }
        runCurrent()

        assertTrue("the scenario must hold several loads open, held $pending", pending >= 2)
        assertEquals(
            "admission opened $peak engines with maxLiveSessions=3 " +
                "(ensureEngineLocked evicts only LOADED renderers, so held LOADING renderers never yield)",
            3,
            peak,
        )
    }

    // ------------------------------------------------------------ 2. live entries / eviction

    @Test
    fun `live entries stay within the cap and evicted tabs are suspended with closed engines`() = runTest {
        val factory = AdmissionEngineFactory()
        val manager = newManager(factory, TabLimits(maxTabs = 10, maxLoading = 2, maxLiveSessions = 2))

        manager.openTabs((1..6).map { "https://live$it.test" })
        advanceUntilIdle()

        val entries = manager.entries.value
        assertEquals(6, entries.size)
        assertTrue("engine samples ${factory.maxOpen} exceeded maxLiveSessions=2", factory.maxOpen <= 2)
        assertTrue(
            "live entries ${entries.count { it.live }} exceeded maxLiveSessions=2",
            entries.count { it.live } <= 2,
        )
        assertEquals(2, factory.open)

        val evicted = entries.filter { manager.engineFor(it.tabId) == null }
        assertTrue("some tabs should have been evicted", evicted.isNotEmpty())
        evicted.forEach { entry ->
            assertEquals("evicted tab ${entry.tabId} must be suspended", TabLoadState.SUSPENDED, entry.state)
            assertFalse("evicted tab ${entry.tabId} must not be live", entry.live)
            assertTrue(
                "every engine of evicted tab ${entry.tabId} must be closed",
                factory.created(entry.tabId).all { it.closed },
            )
        }

        // The same live-entry cap while every resident renderer is still loading.
        val heldFactory = AdmissionEngineFactory().apply {
            defaultBehavior = AdmissionLoadBehavior.HOLD_UNTIL_RELEASED
        }
        val heldManager = newManager(
            heldFactory,
            TabLimits(maxTabs = 10, maxLoading = 4, maxLiveSessions = 3),
        )
        heldManager.openTabs((1..6).map { "https://held$it.test" })
        runCurrent()
        val heldLive = heldManager.entries.value.count { it.live }
        heldFactory.all().filter { it.hasPendingLoad }.forEach { it.releasePendingLoad() }
        runCurrent()

        assertTrue(
            "live entries $heldLive exceeded maxLiveSessions=3 while every resident renderer was LOADING",
            heldLive <= 3,
        )
    }

    // ------------------------------------------------------------ 3. close during loading

    @Test
    fun `closing a loading tab releases its engine and discards its completion`() = runTest {
        val factory = AdmissionEngineFactory().apply {
            defaultBehavior = AdmissionLoadBehavior.HOLD_UNTIL_RELEASED
        }
        val manager = newManager(factory, TabLimits(maxTabs = 10, maxLoading = 1, maxLiveSessions = 3))

        val id = manager.openTab("https://closing.test")!!
        runCurrent()
        assertEquals(TabLoadState.LOADING, manager.entry(id).state)
        val engine = factory.latest(id)!!
        assertTrue(engine.hasPendingLoad)

        manager.close(id)
        runCurrent()

        assertTrue("closing the tab must close its renderer", engine.closed)
        assertEquals(0, factory.open)
        assertTrue(manager.entries.value.isEmpty())

        engine.releasePendingLoad()
        runCurrent()

        assertTrue("a closed tab must not reappear", manager.entries.value.none { it.tabId == id })
        assertEquals("the closed tab's completion must not create a renderer", 0, factory.open)
        assertEquals("no replacement renderer may be created", 1, factory.all().size)
    }

    // ------------------------------------------------------------ 4. retry after timeout/crash

    @Test
    fun `retrying after a timeout or a crash stays within the engine cap`() = runTest {
        val factory = AdmissionEngineFactory().apply {
            defaultBehavior = AdmissionLoadBehavior.NEVER_FINISH
        }
        val manager = newManager(
            factory,
            TabLimits(maxTabs = 10, maxLoading = 2, maxLiveSessions = 2, loadTimeoutMs = 1_000),
        )

        val first = manager.openTab("https://one.test")!!
        val second = manager.openTab("https://two.test")!!
        runCurrent()
        assertEquals(2, factory.open)

        // Both loads time out; their renderers stay resident for inspection and retry.
        advanceUntilIdle()
        assertEquals(TabLoadState.FAILED, manager.entry(first).state)
        assertEquals(TabLoadState.FAILED, manager.entry(second).state)
        assertEquals("timed-out renderers must stay within the cap", 2, factory.open)

        manager.retry(first)
        manager.retry(second)
        runCurrent()
        assertEquals("retrying must reuse the resident renderer", 2, factory.all().size)
        assertEquals(2, factory.open)

        // A crash releases one renderer; the retry after it may create exactly one replacement.
        factory.latest(second)!!.crash()
        advanceUntilIdle()
        assertTrue(factory.latest(second)!!.closed)
        assertNull(manager.engineFor(second))

        manager.retry(second)
        runCurrent()
        assertNotNull(manager.engineFor(second))

        advanceUntilIdle() // let the retried load time out so no deadline is left pending
        assertTrue(
            "peak open engines ${factory.maxOpen} exceeded maxLiveSessions=2 across retries",
            factory.maxOpen <= 2,
        )
    }

    // ------------------------------------------------------------ 5. memory pressure

    @Test
    fun `suspendInactive leaves only the selected engine open`() = runTest {
        val factory = AdmissionEngineFactory()
        val manager = newManager(factory, TabLimits(maxTabs = 10, maxLoading = 2, maxLiveSessions = 10))

        val result = manager.openTabs(
            listOf("https://one.test", "https://two.test", "https://three.test"),
        )
        advanceUntilIdle()
        assertEquals(3, factory.open)
        val selectedId = result.acceptedIds.first()

        manager.suspendInactive()
        runCurrent()

        assertEquals("only the selected renderer may stay open", 1, factory.open)
        assertNotNull(manager.engineFor(selectedId))
        assertEquals(TabLoadState.LOADED, manager.entry(selectedId).state)
        result.acceptedIds.drop(1).forEach { id ->
            assertNull(manager.engineFor(id))
            assertEquals(TabLoadState.SUSPENDED, manager.entry(id).state)
        }
    }

    // ------------------------------------------------------------ 6. crash on a live tab

    @Test
    fun `a crash on a live tab frees its engine and the cap holds afterwards`() = runTest {
        val factory = AdmissionEngineFactory()
        val manager = newManager(factory, TabLimits(maxTabs = 10, maxLoading = 2, maxLiveSessions = 2))

        val result = manager.openTabs((1..3).map { "https://crash$it.test" })
        advanceUntilIdle()
        assertEquals(2, factory.open)

        val selectedId = result.acceptedIds.first()
        val victimId = result.acceptedIds.last {
            it != selectedId && manager.engineFor(it) != null
        }
        val victim = factory.latest(victimId)!!
        victim.crash()
        advanceUntilIdle()

        assertTrue("a crashed renderer must be closed", victim.closed)
        assertNull(manager.engineFor(victimId))
        assertEquals(TabLoadState.FAILED, manager.entry(victimId).state)
        assertFalse(manager.entry(victimId).live)

        manager.openTab("https://after-crash.test")
        advanceUntilIdle()
        assertTrue(
            "peak open engines ${factory.maxOpen} exceeded maxLiveSessions=2 after a crash",
            factory.maxOpen <= 2,
        )
    }

    // ------------------------------------------------------------ 7. thousand-tab burst

    @Test
    fun `a thousand-tab burst ends within maxLiveSessions open engines`() = runTest {
        val factory = AdmissionEngineFactory()
        val manager = newManager(factory, TabLimits(maxTabs = 1_000, maxLoading = 4, maxLiveSessions = 6))

        val result = manager.openTabs((1..1_000).map { "https://burst$it.test" })
        advanceUntilIdle()

        assertEquals(1_000, result.accepted)
        assertEquals(0, result.rejected)
        assertEquals(1_000, manager.entries.value.size)
        assertEquals(1_000, manager.entries.value.count { it.everLoaded })
        assertTrue(
            "peak open engines ${factory.maxOpen} exceeded maxLiveSessions=6 during the burst",
            factory.maxOpen <= 6,
        )
        assertTrue(
            "open engines ${factory.open} exceeded maxLiveSessions=6 after the burst",
            factory.open <= 6,
        )
    }

    // ------------------------------------------------------------------------------- helpers

    private fun TestScope.newManager(
        factory: AdmissionEngineFactory,
        limits: TabLimits = TabLimits(),
        store: TabStore = AdmissionTabStore(),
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

    private fun TabManager.entry(tabId: String): TabEntry =
        entries.value.single { it.tabId == tabId }
}

// -------------------------------------------------------------------------- test doubles

/** How [AdmissionEngine.load] behaves. */
private enum class AdmissionLoadBehavior {
    /** The page is ready as soon as load is called. */
    COMPLETE,

    /** load suspends until [AdmissionEngine.releasePendingLoad] is called. */
    HOLD_UNTIL_RELEASED,

    /** load returns without ever reporting a page-ready state. */
    NEVER_FINISH,
}

/** An engine that reports its own close, so the factory can track resident renderers. */
private class AdmissionEngine(
    private val tabId: String,
    var behavior: AdmissionLoadBehavior,
    private val onClosed: () -> Unit,
    val isPrivate: Boolean = false,
) : TabEngine {

    private val stateFlow = MutableStateFlow(TabEngineState())
    override val state: Flow<TabEngineState> get() = stateFlow

    var loadCount = 0
        private set
    val loadedUrls = mutableListOf<String>()
    var closed = false
        private set

    private var pendingGate: CompletableDeferred<Unit>? = null
    val hasPendingLoad: Boolean get() = pendingGate?.isActive == true

    private val lastUrl: String get() = loadedUrls.lastOrNull().orEmpty()

    override suspend fun load(url: String) {
        loadCount++
        loadedUrls += url
        when (behavior) {
            AdmissionLoadBehavior.COMPLETE -> finish()
            AdmissionLoadBehavior.HOLD_UNTIL_RELEASED -> {
                val gate = CompletableDeferred<Unit>()
                pendingGate = gate
                gate.await()
                finish()
            }
            AdmissionLoadBehavior.NEVER_FINISH -> Unit
        }
    }

    /** Lets a load suspended by [AdmissionLoadBehavior.HOLD_UNTIL_RELEASED] run to completion. */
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

    override fun reload() = Unit

    override fun close() {
        if (!closed) {
            closed = true
            onClosed()
        }
    }
}

/**
 * Creates [AdmissionEngine]s and samples the resident count at every create and close, so
 * [maxOpen] is the true peak rather than a point-in-time snapshot.
 */
private class AdmissionEngineFactory : TabEngineFactory {

    var defaultBehavior: AdmissionLoadBehavior = AdmissionLoadBehavior.COMPLETE

    private val enginesByTab = LinkedHashMap<String, MutableList<AdmissionEngine>>()

    var open = 0
        private set
    var maxOpen = 0
        private set

    override fun create(tabId: String, isPrivate: Boolean): TabEngine {
        val engine = AdmissionEngine(tabId, defaultBehavior, { open-- }, isPrivate)
        enginesByTab.getOrPut(tabId) { mutableListOf() } += engine
        open++
        if (open > maxOpen) maxOpen = open
        return engine
    }

    fun created(tabId: String): List<AdmissionEngine> = enginesByTab[tabId].orEmpty()

    fun latest(tabId: String): AdmissionEngine? = enginesByTab[tabId]?.lastOrNull()

    fun all(): List<AdmissionEngine> = enginesByTab.values.flatten()
}

/** In-memory [TabStore] that keeps every saved snapshot for inspection. */
private class AdmissionTabStore(initial: List<TabMetadata> = emptyList()) : TabStore {

    private var current: List<TabMetadata> = initial.toList()
    val saves = mutableListOf<List<TabMetadata>>()

    override suspend fun saveOrdinaryTabs(metadata: List<TabMetadata>) {
        current = metadata.toList()
        saves += metadata.toList()
    }

    override suspend fun loadOrdinaryTabs(): List<TabMetadata> = current
}
