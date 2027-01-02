package com.hyperdm.browser.tabs

import com.hyperdm.browser.session.TabMetadata
import com.hyperdm.browser.session.TabStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * JVM tests for the RAM-adaptive tab limits, the pool drain used by memory trimming, and the
 * single-active-video guard.
 *
 * The manager is driven on the test dispatcher's background scope: its renderer watchers
 * collect engine state forever, so they must not keep the test from completing.
 */
class TabLimitsAndPoolTest {

    // ------------------------------------------------------------------ RAM-adaptive limits

    @Test
    fun lowRamDeviceGetsTheSmallestBudget() {
        val limits = TabLimits.forDeviceRamMb(totalRamMb = 16_384L, isLowRam = true)
        assertEquals(1000, limits.maxTabs)
        assertEquals(2, limits.maxLiveSessions)
        assertEquals(2, limits.maxLoading)
    }

    @Test
    fun threeGigabyteDeviceGetsTheSmallestBudget() {
        val limits = TabLimits.forDeviceRamMb(totalRamMb = 3_072L)
        assertEquals(1000, limits.maxTabs)
        assertEquals(2, limits.maxLiveSessions)
        assertEquals(2, limits.maxLoading)
    }

    @Test
    fun fourGigabyteDeviceStaysInTheSmallestTier() {
        val limits = TabLimits.forDeviceRamMb(totalRamMb = 4_096L)
        assertEquals(1000, limits.maxTabs)
        assertEquals(2, limits.maxLiveSessions)
        assertEquals(2, limits.maxLoading)
    }

    @Test
    fun sixGigabyteDeviceGetsTheSecondTier() {
        val limits = TabLimits.forDeviceRamMb(totalRamMb = 6_144L)
        assertEquals(2500, limits.maxTabs)
        assertEquals(4, limits.maxLiveSessions)
        assertEquals(3, limits.maxLoading)
    }

    @Test
    fun eightGigabyteDeviceStaysInTheSecondTier() {
        val limits = TabLimits.forDeviceRamMb(totalRamMb = 8_192L)
        assertEquals(2500, limits.maxTabs)
        assertEquals(4, limits.maxLiveSessions)
        assertEquals(3, limits.maxLoading)
    }

    @Test
    fun twelveGigabyteDeviceGetsTheThirdTier() {
        val limits = TabLimits.forDeviceRamMb(totalRamMb = 12_288L)
        assertEquals(3500, limits.maxTabs)
        assertEquals(6, limits.maxLiveSessions)
        assertEquals(4, limits.maxLoading)
    }

    @Test
    fun sixteenGigabyteDeviceGetsTheFourthTier() {
        val limits = TabLimits.forDeviceRamMb(totalRamMb = 16_384L)
        assertEquals(5000, limits.maxTabs)
        assertEquals(8, limits.maxLiveSessions)
        assertEquals(4, limits.maxLoading)
    }

    @Test
    fun twentyFourGigabyteDeviceGetsTheLargestTier() {
        val limits = TabLimits.forDeviceRamMb(totalRamMb = 24_576L)
        assertEquals(5000, limits.maxTabs)
        assertEquals(10, limits.maxLiveSessions)
        assertEquals(5, limits.maxLoading)
    }

    @Test
    fun everyRamTierStaysWithinTheGeckoSessionBudget() {
        val samples = listOf(2_048L, 3_072L, 4_096L, 6_144L, 8_192L, 12_288L, 16_384L, 24_576L, 32_768L)
        for (ram in samples) {
            val limits = TabLimits.forDeviceRamMb(totalRamMb = ram)
            assertTrue(limits.maxLiveSessions <= 10, "live sessions at ${ram}MB")
            assertTrue(limits.maxLoading <= 5, "loading slots at ${ram}MB")
            assertTrue(
                limits.maxLoading <= limits.maxLiveSessions,
                "loading slots must fit the renderer pool at ${ram}MB",
            )
        }
    }

    @Test
    fun ramTiersKeepTheNonMemoryDefaults() {
        val limits = TabLimits.forDeviceRamMb(totalRamMb = 6_144L)
        assertEquals(TabLimits().loadTimeoutMs, limits.loadTimeoutMs)
        assertEquals(TabLimits().maxQueued, limits.maxQueued)
    }

    // ------------------------------------------------------------------------- pool draining

    @Test
    fun trimMemoryDrainsThePoolAccordingToSeverity() = runTest {
        val factory = RecordingEngineFactory()
        val manager = TabManager(
            engineFactory = factory,
            tabStore = FakeTabStore(),
            scope = backgroundScope,
        )
        manager.openTabs(listOf("https://example.test/a", "https://example.test/b"))
        advanceUntilIdle()

        val suspended = manager.trimMemory(critical = true)
        assertEquals(listOf(0), factory.drainKeepAtMost)
        // One non-selected live tab suspended; the fake pool reports nothing drained.
        assertEquals(1, suspended)

        manager.trimMemory(critical = false)
        assertEquals(listOf(0, 1), factory.drainKeepAtMost)
    }

    @Test
    fun trimMemoryKeepsTheSelectedTabLive() = runTest {
        val factory = RecordingEngineFactory()
        val manager = TabManager(
            engineFactory = factory,
            tabStore = FakeTabStore(),
            scope = backgroundScope,
        )
        val ids = manager.openTabs(listOf("https://example.test/a", "https://example.test/b"))
            .acceptedIds
        advanceUntilIdle()

        manager.trimMemory(critical = true)
        advanceUntilIdle()

        val selected = manager.selected.value
        assertEquals(ids[0], selected?.tabId)
        assertTrue(selected?.live == true)
        assertFalse(manager.entries.value.first { it.tabId == ids[1] }.live)
    }

    // ------------------------------------------------------------- single-active-video guard

    @Test
    fun switchingTabsDeactivatesAndPausesThePreviousTab() = runTest {
        val factory = RecordingEngineFactory()
        val manager = TabManager(
            engineFactory = factory,
            tabStore = FakeTabStore(),
            scope = backgroundScope,
        )
        val ids = manager.openTabs(listOf("https://example.test/a", "https://example.test/b"))
            .acceptedIds
        advanceUntilIdle()
        val first = factory.engineFor(ids[0])
        val second = factory.engineFor(ids[1])

        manager.select(ids[1])
        advanceUntilIdle()

        assertTrue(first.calls.contains("active=false"))
        assertTrue(first.calls.contains("pause"))
        assertTrue(second.calls.contains("active=true"))
    }

    @Test
    fun backgroundPlayTabKeepsPlayingWhenFocusMoves() = runTest {
        val factory = RecordingEngineFactory()
        val manager = TabManager(
            engineFactory = factory,
            tabStore = FakeTabStore(),
            scope = backgroundScope,
        )
        val ids = manager.openTabs(listOf("https://example.test/a", "https://example.test/b"))
            .acceptedIds
        advanceUntilIdle()
        val first = factory.engineFor(ids[0])

        manager.setBackgroundPlayActive(ids[0], true)
        manager.select(ids[1])
        advanceUntilIdle()

        assertFalse(first.calls.contains("active=false"))
        assertFalse(first.calls.contains("pause"))
    }

    @Test
    fun backgroundPlayTabSurvivesMemoryTrim() = runTest {
        val factory = RecordingEngineFactory()
        val manager = TabManager(
            engineFactory = factory,
            tabStore = FakeTabStore(),
            scope = backgroundScope,
        )
        val ids = manager.openTabs(listOf("https://example.test/a", "https://example.test/b"))
            .acceptedIds
        advanceUntilIdle()

        manager.setBackgroundPlayActive(ids[1], true)
        manager.trimMemory(critical = true)
        advanceUntilIdle()

        assertTrue(manager.entries.value.first { it.tabId == ids[1] }.live)
    }

    // ------------------------------------------------------- incremental (single-row) saves

    @Test
    fun incrementalStoreWritesSingleRowsInsteadOfTheWholeStrip() = runTest {
        val factory = RecordingEngineFactory()
        val store = IncrementalFakeTabStore()
        val manager = TabManager(
            engineFactory = factory,
            tabStore = store,
            scope = backgroundScope,
        )

        val tabId = requireNotNull(manager.openTab("https://example.test/a"))
        advanceUntilIdle()
        assertEquals(setOf(tabId), store.upserted.map { it.tabId }.toSet())
        assertTrue(store.fullSaves.isEmpty())

        manager.setMuted(tabId, true)
        advanceUntilIdle()
        assertTrue(store.upserted.any { it.tabId == tabId && it.muted })
        assertTrue(store.fullSaves.isEmpty())

        manager.close(tabId)
        advanceUntilIdle()
        assertEquals(listOf(tabId), store.deleted)
        assertTrue(store.fullSaves.isEmpty())
    }
}

/** Engine that records the guard calls the manager makes. */
private class RecordingEngine : TabEngine {
    private val _state = MutableStateFlow(TabEngineState(finished = true, progress = 100))
    override val state: Flow<TabEngineState> = _state

    val calls = mutableListOf<String>()

    override suspend fun load(url: String) {
        calls += "load"
    }

    override fun goBack() = Unit

    override fun goForward() = Unit

    override fun reload() = Unit

    override fun close() {
        calls += "close"
    }

    override fun setSessionActive(active: Boolean) {
        calls += "active=$active"
    }

    override fun pauseMediaPlayback() {
        calls += "pause"
    }
}

/** Factory that hands out [RecordingEngine]s and records pool drains. */
private class RecordingEngineFactory : TabEngineFactory {
    private val byTab = LinkedHashMap<String, RecordingEngine>()

    /** `keepAtMost` of every [drainPool] call, in order. */
    val drainKeepAtMost = mutableListOf<Int>()

    override fun create(tabId: String, isPrivate: Boolean): TabEngine =
        RecordingEngine().also { byTab[tabId] = it }

    override fun sessionCount(): Int = byTab.size

    override fun drainPool(keepAtMost: Int): Int {
        drainKeepAtMost += keepAtMost
        return 0
    }

    fun engineFor(tabId: String): RecordingEngine = byTab.getValue(tabId)
}

/** In-memory [TabStore]; the manager only needs the two persistence calls. */
private class FakeTabStore : TabStore {
    val saved = mutableListOf<List<TabMetadata>>()

    override suspend fun loadOrdinaryTabs(): List<TabMetadata> = emptyList()

    override suspend fun saveOrdinaryTabs(tabs: List<TabMetadata>) {
        saved += tabs
    }
}

/** [TabStore] that advertises single-row writes and records every call. */
private class IncrementalFakeTabStore : TabStore {

    data class Upsert(val tabId: String, val position: Int, val muted: Boolean)

    val upserted = mutableListOf<Upsert>()
    val deleted = mutableListOf<String>()
    val fullSaves = mutableListOf<List<TabMetadata>>()

    override val supportsIncrementalUpdates: Boolean = true

    override suspend fun loadOrdinaryTabs(): List<TabMetadata> = emptyList()

    override suspend fun saveOrdinaryTabs(tabs: List<TabMetadata>) {
        fullSaves += tabs
    }

    override suspend fun upsertTab(metadata: TabMetadata, position: Int, muted: Boolean) {
        upserted += Upsert(metadata.tabId, position, muted)
    }

    override suspend fun deleteTab(tabId: String) {
        deleted += tabId
    }
}
