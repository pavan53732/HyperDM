package com.hyperdm.app.settings.torrent

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.torrent.IpFilterAction
import com.hyperdm.downloads.torrent.IpFilterLineError
import com.hyperdm.downloads.torrent.IpFilterLineRejection
import com.hyperdm.downloads.torrent.IpFilterRule
import com.hyperdm.downloads.torrent.TorrentErrorCode
import com.hyperdm.downloads.torrent.TrackerAnnouncePolicy
import com.hyperdm.downloads.torrent.TrackerConfig
import com.hyperdm.downloads.torrent.TrackerLineError
import com.hyperdm.downloads.torrent.TrackerLineRejection
import com.hyperdm.downloads.torrent.TrackerListFetcher
import com.hyperdm.downloads.torrent.TrackerSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TorrentSettingsViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    private val trackerA = "udp://tracker-a.example:80/announce"
    private val trackerB = "udp://tracker-b.example:80/announce"

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeStore(
        var snapshot: TorrentSettingsSnapshot = TorrentSettingsSnapshot.DEFAULT,
    ) : TorrentSettingsStore {
        val saved = ArrayList<TorrentSettingsSnapshot>()
        var loadCalls = 0
        var loadFailure: Exception? = null
        var saveFailure: Exception? = null

        override suspend fun load(): TorrentSettingsSnapshot {
            loadCalls++
            loadFailure?.let { throw it }
            return snapshot
        }

        override suspend fun save(snapshot: TorrentSettingsSnapshot) {
            saveFailure?.let { throw it }
            saved += snapshot
            this.snapshot = snapshot
        }
    }

    private class FakeFetcher(
        var body: String = "",
        var failure: Exception? = null,
    ) : TrackerListFetcher {
        val requestedUrls = ArrayList<String>()

        override suspend fun fetch(url: String): String {
            requestedUrls += url
            failure?.let { throw it }
            return body
        }
    }

    private fun viewModel(
        store: FakeStore = FakeStore(),
        fetcher: FakeFetcher = FakeFetcher(),
        defaults: List<String> = emptyList(),
    ) = TorrentSettingsViewModel(store, fetcher, TorrentDefaultTrackers { defaults })

    // ---- Loading --------------------------------------------------------------------------

    @Test
    fun `loads saved settings into ready state`() = runTest(dispatcher) {
        val store = FakeStore(
            TorrentSettingsSnapshot(
                trackers = listOf(TrackerConfig.parse(trackerA, tier = 1, enabled = true, source = TrackerSource.USER)!!),
                announcePolicy = TrackerAnnouncePolicy.DEFAULT.withContactAllTrackers(true).withPex(false),
                ipFilterEnabled = true,
                ipFilterRules = listOf(IpFilterRule("10.0.0.0", "10.0.0.255", IpFilterAction.BLOCK)),
                moveOnCompleteEnabled = true,
                moveDestination = "/storage/emulated/0/Movies",
            ),
        )
        val vm = viewModel(store)
        assertThat(vm.ui.value.loadState).isEqualTo(TorrentSettingsLoadState.Loading)
        advanceUntilIdle()

        val state = vm.ui.value
        assertThat(state.loadState).isEqualTo(TorrentSettingsLoadState.Ready)
        assertThat(state.trackers).hasSize(1)
        assertThat(state.trackers.single().url).isEqualTo(trackerA)
        assertThat(state.contactsAllTrackers).isTrue()
        assertThat(state.announcePolicy.enableIncomingPex).isFalse()
        assertThat(state.announcePolicy.enableOutgoingPex).isFalse()
        assertThat(state.ipFilterEnabled).isTrue()
        assertThat(state.ipFilterRuleCount).isEqualTo(1)
        assertThat(state.moveOnCompleteEnabled).isTrue()
        assertThat(state.moveDestination).isEqualTo("/storage/emulated/0/Movies")
        assertThat(state.moveDestinationError).isNull()
        assertThat(store.loadCalls).isEqualTo(1)
        assertThat(store.saved).isEmpty()
    }

    @Test
    fun `default store yields ready empty state with engine default policy`() = runTest(dispatcher) {
        val store = FakeStore()
        val vm = viewModel(store)
        advanceUntilIdle()

        val state = vm.ui.value
        assertThat(state.loadState).isEqualTo(TorrentSettingsLoadState.Ready)
        assertThat(state.trackers).isEmpty()
        assertThat(state.announcePolicy).isEqualTo(TrackerAnnouncePolicy.DEFAULT)
        assertThat(state.contactsAllTrackers).isFalse()
        assertThat(state.announcePolicy.enableIncomingPex).isTrue()
        assertThat(state.announcePolicy.enableOutgoingPex).isTrue()
        assertThat(state.ipFilterEnabled).isFalse()
        assertThat(state.ipFilterRuleCount).isEqualTo(0)
        assertThat(state.moveOnCompleteEnabled).isFalse()
        assertThat(state.moveDestination).isEmpty()
        assertThat(state.saveError).isNull()
        assertThat(state.isSaving).isFalse()
    }

    @Test
    fun `load failure surfaces a typed error and retry recovers`() = runTest(dispatcher) {
        val store = FakeStore()
        store.loadFailure = IllegalStateException("corrupt")
        val vm = viewModel(store)
        advanceUntilIdle()

        assertThat(vm.ui.value.loadState)
            .isEqualTo(TorrentSettingsLoadState.Failed(TorrentSettingsError.SETTINGS_LOAD_FAILED))

        store.loadFailure = null
        vm.load()
        advanceUntilIdle()
        assertThat(vm.ui.value.loadState).isEqualTo(TorrentSettingsLoadState.Ready)
        assertThat(store.loadCalls).isEqualTo(2)
    }

    @Test
    fun `mutating intents are ignored while loading`() = runTest(dispatcher) {
        val store = FakeStore()
        val vm = viewModel(store)
        vm.onTrackerUrlInputChange(trackerA)
        vm.addTracker()
        vm.setContactAllTrackers(true)
        advanceUntilIdle()

        val state = vm.ui.value
        assertThat(state.loadState).isEqualTo(TorrentSettingsLoadState.Ready)
        assertThat(state.trackers).isEmpty()
        assertThat(state.contactsAllTrackers).isFalse()
        assertThat(store.saved).isEmpty()
    }

    // ---- Add-tracker form -----------------------------------------------------------------

    @Test
    fun `addTracker adds a valid tracker, clears the input and persists`() = runTest(dispatcher) {
        val store = FakeStore()
        val vm = viewModel(store)
        advanceUntilIdle()

        vm.onTrackerTierInputChange(2)
        vm.onTrackerUrlInputChange(trackerA)
        vm.addTracker()
        advanceUntilIdle()

        val state = vm.ui.value
        assertThat(state.trackers).hasSize(1)
        assertThat(state.trackers.single().url).isEqualTo(trackerA)
        assertThat(state.trackers.single().tier).isEqualTo(2)
        assertThat(state.trackerUrlInput).isEmpty()
        assertThat(state.trackerInputError).isNull()
        assertThat(state.trackerInputFeedback).isEqualTo(TrackerInputFeedback.Added(state.trackers.single()))
        assertThat(store.saved).hasSize(1)
        assertThat(store.saved.last().trackers).isEqualTo(state.trackers)
        assertThat(state.isSaving).isFalse()
    }

    @Test
    fun `addTracker reports typed invalid reasons without persisting`() = runTest(dispatcher) {
        val store = FakeStore()
        val vm = viewModel(store)
        advanceUntilIdle()

        vm.onTrackerUrlInputChange("ftp://tracker.example/announce")
        vm.addTracker()
        advanceUntilIdle()
        assertThat(vm.ui.value.trackerInputError)
            .isEqualTo(TorrentSettingsIssue.TrackerLine(TrackerLineError.UNSUPPORTED_SCHEME))
        assertThat(vm.ui.value.trackerInputFeedback).isNull()
        assertThat(vm.ui.value.trackers).isEmpty()
        assertThat(store.saved).isEmpty()

        vm.onTrackerUrlInputChange("http://user:pass@tracker.example/announce")
        vm.addTracker()
        advanceUntilIdle()
        assertThat(vm.ui.value.trackerInputError)
            .isEqualTo(TorrentSettingsIssue.TrackerLine(TrackerLineError.EMBEDDED_CREDENTIALS))
        assertThat(store.saved).isEmpty()

        vm.onTrackerUrlInputChange("")
        vm.addTracker()
        advanceUntilIdle()
        assertThat(vm.ui.value.trackerInputError)
            .isEqualTo(TorrentSettingsIssue.TrackerLine(TrackerLineError.EMPTY))
    }

    @Test
    fun `addTracker reports duplicates as feedback without saving twice`() = runTest(dispatcher) {
        val store = FakeStore()
        val vm = viewModel(store)
        advanceUntilIdle()

        vm.onTrackerUrlInputChange(trackerA)
        vm.addTracker()
        advanceUntilIdle()
        assertThat(store.saved).hasSize(1)

        vm.onTrackerUrlInputChange("UDP://TRACKER-A.EXAMPLE:80/announce")
        vm.addTracker()
        advanceUntilIdle()
        val state = vm.ui.value
        assertThat(state.trackers).hasSize(1)
        assertThat(state.trackerInputError).isNull()
        assertThat(state.trackerInputFeedback)
            .isEqualTo(TrackerInputFeedback.Duplicate(state.trackers.single()))
        assertThat(store.saved).hasSize(1)
    }

    @Test
    fun `addTracker rejects an out of range tier`() = runTest(dispatcher) {
        val store = FakeStore()
        val vm = viewModel(store)
        advanceUntilIdle()

        vm.onTrackerTierInputChange(MAX_TRACKER_TIER + 1)
        vm.onTrackerUrlInputChange(trackerA)
        vm.addTracker()
        advanceUntilIdle()

        assertThat(vm.ui.value.trackerInputError)
            .isEqualTo(TorrentSettingsIssue.Settings(TorrentSettingsError.TRACKER_TIER_OUT_OF_RANGE))
        assertThat(vm.ui.value.trackers).isEmpty()
        assertThat(store.saved).isEmpty()
    }

    // ---- Tracker list operations ----------------------------------------------------------

    @Test
    fun `toggling a tracker persists the enabled flag`() = runTest(dispatcher) {
        val store = FakeStore(
            TorrentSettingsSnapshot(trackers = listOf(TrackerConfig.parse(trackerA, source = TrackerSource.USER)!!)),
        )
        val vm = viewModel(store)
        advanceUntilIdle()

        vm.setTrackerEnabled(trackerA, false)
        advanceUntilIdle()

        assertThat(vm.ui.value.trackers.single().enabled).isFalse()
        assertThat(vm.ui.value.enabledTrackerCount).isEqualTo(0)
        assertThat(store.saved).hasSize(1)
        assertThat(store.saved.last().trackers.single().enabled).isFalse()

        vm.setTrackerEnabled("udp://missing.example:80/announce", false)
        advanceUntilIdle()
        assertThat(store.saved).hasSize(1)
    }

    @Test
    fun `moveTrackerToTier updates the tier and rejects out of range tiers`() = runTest(dispatcher) {
        val store = FakeStore(
            TorrentSettingsSnapshot(trackers = listOf(TrackerConfig.parse(trackerA, source = TrackerSource.USER)!!)),
        )
        val vm = viewModel(store)
        advanceUntilIdle()

        vm.moveTrackerToTier(trackerA, 3)
        advanceUntilIdle()
        assertThat(vm.ui.value.trackers.single().tier).isEqualTo(3)
        assertThat(store.saved.last().trackers.single().tier).isEqualTo(3)
        assertThat(store.saved).hasSize(1)

        vm.moveTrackerToTier(trackerA, MAX_TRACKER_TIER + 1)
        advanceUntilIdle()
        assertThat(vm.ui.value.trackerInputError)
            .isEqualTo(TorrentSettingsIssue.Settings(TorrentSettingsError.TRACKER_TIER_OUT_OF_RANGE))
        assertThat(vm.ui.value.trackers.single().tier).isEqualTo(3)
        assertThat(store.saved).hasSize(1)

        vm.moveTrackerToTier(trackerA, -1)
        advanceUntilIdle()
        assertThat(vm.ui.value.trackers.single().tier).isEqualTo(3)
        assertThat(store.saved).hasSize(1)
    }

    @Test
    fun `removeTracker and clearTrackers persist and clear keeps the policy`() = runTest(dispatcher) {
        val store = FakeStore(
            TorrentSettingsSnapshot(
                trackers = listOf(
                    TrackerConfig.parse(trackerA, source = TrackerSource.USER)!!,
                    TrackerConfig.parse(trackerB, tier = 1, source = TrackerSource.USER)!!,
                ),
                announcePolicy = TrackerAnnouncePolicy.CONTACT_ALL_TRACKERS,
            ),
        )
        val vm = viewModel(store)
        advanceUntilIdle()

        vm.removeTracker(trackerA)
        advanceUntilIdle()
        assertThat(vm.ui.value.trackers.map { it.url }).containsExactly(trackerB)
        assertThat(store.saved.last().trackers.map { it.url }).containsExactly(trackerB)

        vm.clearTrackers()
        advanceUntilIdle()
        assertThat(vm.ui.value.trackers).isEmpty()
        assertThat(vm.ui.value.contactsAllTrackers).isTrue()
        assertThat(store.saved.last().trackers).isEmpty()
        assertThat(store.saved.last().announcePolicy).isEqualTo(TrackerAnnouncePolicy.CONTACT_ALL_TRACKERS)
    }

    @Test
    fun `importTrackerText merges lines and surfaces typed rejections`() = runTest(dispatcher) {
        val store = FakeStore()
        val vm = viewModel(store)
        advanceUntilIdle()

        vm.onTrackerImportTextChange("$trackerA\nftp://bad.example/announce\n")
        vm.importTrackerText()
        advanceUntilIdle()

        val state = vm.ui.value
        assertThat(state.trackers.map { it.url }).containsExactly(trackerA)
        assertThat(state.trackers.single().source).isEqualTo(TrackerSource.USER)
        val summary = state.lastTrackerImport
        assertThat(summary).isNotNull()
        assertThat(summary!!.origin).isEqualTo(TrackerImportOrigin.PASTED)
        assertThat(summary.added).isEqualTo(1)
        assertThat(summary.rejected)
            .containsExactly(TrackerLineRejection(2, TrackerLineError.UNSUPPORTED_SCHEME))
        assertThat(state.trackersImportText).isEmpty()
        assertThat(store.saved).hasSize(1)
        assertThat(store.saved.last().trackers.map { it.url }).containsExactly(trackerA)
    }

    @Test
    fun `importTrackerText surfaces an oversized paste error and keeps the text`() = runTest(dispatcher) {
        val store = FakeStore()
        val vm = viewModel(store)
        advanceUntilIdle()

        val huge = "x".repeat(MAX_PASTED_TRACKER_TEXT_CHARS + 1)
        vm.onTrackerImportTextChange(huge)
        vm.importTrackerText()
        advanceUntilIdle()

        assertThat(vm.ui.value.lastTrackerImport!!.error)
            .isEqualTo(TorrentSettingsError.TRACKER_TEXT_TOO_LARGE)
        assertThat(vm.ui.value.trackersImportText).isEqualTo(huge)
        assertThat(store.saved).isEmpty()
    }

    @Test
    fun `mergeDefaultTrackers merges the injected default list and persists`() = runTest(dispatcher) {
        val store = FakeStore()
        val vm = viewModel(store, defaults = listOf(trackerA, trackerB, "ftp://bad.example/announce"))
        advanceUntilIdle()

        vm.mergeDefaultTrackers()
        advanceUntilIdle()

        val state = vm.ui.value
        val summary = state.lastTrackerImport!!
        assertThat(summary.origin).isEqualTo(TrackerImportOrigin.DEFAULT_LIST)
        assertThat(summary.added).isEqualTo(2)
        assertThat(summary.rejected)
            .containsExactly(TrackerLineRejection(3, TrackerLineError.UNSUPPORTED_SCHEME))
        assertThat(state.trackers).hasSize(2)
        assertThat(state.trackers.all { it.source == TrackerSource.DEFAULT_LIST }).isTrue()
        assertThat(store.saved).hasSize(1)
        assertThat(store.saved.last().trackers).hasSize(2)
    }

    @Test
    fun `mergeDefaultTrackers reports unavailable defaults without saving`() = runTest(dispatcher) {
        val store = FakeStore()
        val vm = TorrentSettingsViewModel(
            store,
            FakeFetcher(),
            TorrentDefaultTrackers { throw IllegalStateException("missing") },
        )
        advanceUntilIdle()

        vm.mergeDefaultTrackers()
        advanceUntilIdle()

        assertThat(vm.ui.value.lastTrackerImport!!.error)
            .isEqualTo(TorrentSettingsError.DEFAULT_TRACKERS_UNAVAILABLE)
        assertThat(vm.ui.value.trackers).isEmpty()
        assertThat(store.saved).isEmpty()
    }

    // ---- Fetch trackers -------------------------------------------------------------------

    @Test
    fun `fetchTrackers rejects a blank list url before calling the fetcher`() = runTest(dispatcher) {
        val fetcher = FakeFetcher(body = trackerA)
        val store = FakeStore()
        val vm = viewModel(store, fetcher = fetcher)
        advanceUntilIdle()

        vm.onTrackerListUrlChange("   ")
        vm.fetchTrackers()
        advanceUntilIdle()

        val state = vm.ui.value
        assertThat(state.fetchingTrackers).isFalse()
        assertThat(state.trackerFetchError).isNotNull()
        assertThat(state.trackerFetchError!!.code).isEqualTo(TorrentErrorCode.INVALID_TRACKER_URL)
        assertThat(fetcher.requestedUrls).isEmpty()
        assertThat(store.saved).isEmpty()
    }

    @Test
    fun `fetchTrackers merges a fetched list and persists new entries`() = runTest(dispatcher) {
        val fetcher = FakeFetcher(body = "$trackerA\nftp://bad.example/announce\n")
        val store = FakeStore()
        val vm = viewModel(store, fetcher = fetcher)
        advanceUntilIdle()

        vm.onTrackerListUrlChange("https://list.example/trackers.txt")
        vm.fetchTrackers()
        advanceUntilIdle()

        val state = vm.ui.value
        assertThat(fetcher.requestedUrls).containsExactly("https://list.example/trackers.txt")
        assertThat(state.fetchingTrackers).isFalse()
        assertThat(state.trackerFetchError).isNull()
        assertThat(state.trackerListUrl).isEmpty()
        assertThat(state.trackers.map { it.url }).containsExactly(trackerA)
        assertThat(state.trackers.single().source).isEqualTo(TrackerSource.FETCHED)
        val summary = state.lastTrackerImport!!
        assertThat(summary.origin).isEqualTo(TrackerImportOrigin.FETCHED)
        assertThat(summary.added).isEqualTo(1)
        assertThat(summary.rejected)
            .containsExactly(TrackerLineRejection(2, TrackerLineError.UNSUPPORTED_SCHEME))
        assertThat(store.saved).hasSize(1)
        assertThat(store.saved.last().trackers.map { it.url }).containsExactly(trackerA)
    }

    @Test
    fun `fetchTrackers failure maps to a typed error without changing trackers`() = runTest(dispatcher) {
        val fetcher = FakeFetcher(failure = IllegalStateException("offline"))
        val store = FakeStore()
        val vm = viewModel(store, fetcher = fetcher)
        advanceUntilIdle()

        vm.onTrackerListUrlChange("https://list.example/trackers.txt")
        vm.fetchTrackers()
        advanceUntilIdle()

        val state = vm.ui.value
        assertThat(state.fetchingTrackers).isFalse()
        assertThat(state.trackerFetchError!!.code).isEqualTo(TorrentErrorCode.NETWORK_UNAVAILABLE)
        assertThat(state.trackerFetchError!!.message).doesNotContain("list.example")
        assertThat(state.trackers).isEmpty()
        assertThat(store.saved).isEmpty()
        // The URL stays in the field so the user can retry.
        assertThat(state.trackerListUrl).isEqualTo("https://list.example/trackers.txt")
    }

    // ---- Announce and PeX toggles ---------------------------------------------------------

    @Test
    fun `contact all and PeX toggles map to the announce policy and persist`() = runTest(dispatcher) {
        val store = FakeStore()
        val vm = viewModel(store)
        advanceUntilIdle()

        vm.setContactAllTrackers(true)
        advanceUntilIdle()
        assertThat(vm.ui.value.announcePolicy.announceToAllTrackers).isTrue()
        assertThat(vm.ui.value.announcePolicy.announceToAllTiers).isTrue()
        assertThat(vm.ui.value.contactsAllTrackers).isTrue()
        assertThat(store.saved.last().announcePolicy.contactsAllTrackers).isTrue()
        val savedSettings = store.saved.last().announcePolicy.engineSettings()
        assertThat(savedSettings).containsEntry("announce_to_all_trackers", true)
        assertThat(savedSettings).containsEntry("announce_to_all_tiers", true)

        vm.setPexIncoming(false)
        advanceUntilIdle()
        assertThat(vm.ui.value.announcePolicy.enableIncomingPex).isFalse()
        assertThat(vm.ui.value.announcePolicy.enableOutgoingPex).isTrue()
        assertThat(store.saved.last().announcePolicy.enableIncomingPex).isFalse()

        vm.setPexOutgoing(false)
        advanceUntilIdle()
        assertThat(vm.ui.value.announcePolicy.isPexEnabled).isFalse()
        assertThat(store.saved.last().announcePolicy).isEqualTo(
            TrackerAnnouncePolicy.CONTACT_ALL_TRACKERS.withPex(false),
        )
        assertThat(store.saved).hasSize(3)
    }

    // ---- IP filter ------------------------------------------------------------------------

    @Test
    fun `importIpFilterText stores parsed rules and reports typed rejections`() = runTest(dispatcher) {
        val store = FakeStore()
        val vm = viewModel(store)
        advanceUntilIdle()

        vm.onIpFilterTextChange("10.0.0.0/24\nnot-an-ip\n2001:db8::1\n")
        vm.importIpFilterText()
        advanceUntilIdle()

        val state = vm.ui.value
        assertThat(state.ipFilterRuleCount).isEqualTo(1)
        assertThat(state.ipFilterRules).containsExactly(
            IpFilterRule("10.0.0.0", "10.0.0.255", IpFilterAction.BLOCK),
        )
        val summary = state.lastIpFilterImport!!
        assertThat(summary.error).isNull()
        assertThat(summary.importedRuleCount).isEqualTo(1)
        assertThat(summary.totalRuleCount).isEqualTo(1)
        assertThat(summary.rejected).containsExactly(
            IpFilterLineRejection(2, IpFilterLineError.INVALID_ADDRESS),
            IpFilterLineRejection(3, IpFilterLineError.IPV6_UNSUPPORTED),
        ).inOrder()
        assertThat(state.ipFilterText).isEmpty()
        assertThat(store.saved).hasSize(1)
        assertThat(store.saved.last().ipFilterRules).hasSize(1)
    }

    @Test
    fun `importIpFilterText surfaces blank and no-rule errors keeping stored rules and text`() =
        runTest(dispatcher) {
            val store = FakeStore()
            val vm = viewModel(store)
            advanceUntilIdle()

            vm.onIpFilterTextChange("1.2.3.4")
            vm.importIpFilterText()
            advanceUntilIdle()
            assertThat(store.saved).hasSize(1)

            vm.onIpFilterTextChange("   \n ")
            vm.importIpFilterText()
            advanceUntilIdle()
            assertThat(vm.ui.value.lastIpFilterImport!!.error)
                .isEqualTo(TorrentSettingsError.IP_FILTER_TEXT_BLANK)
            assertThat(vm.ui.value.ipFilterRuleCount).isEqualTo(1)
            assertThat(vm.ui.value.ipFilterText).isEqualTo("   \n ")
            assertThat(store.saved).hasSize(1)

            vm.onIpFilterTextChange("# comment\n# another\n")
            vm.importIpFilterText()
            advanceUntilIdle()
            val summary = vm.ui.value.lastIpFilterImport!!
            assertThat(summary.error).isEqualTo(TorrentSettingsError.IP_FILTER_NO_VALID_RULES)
            assertThat(summary.skippedLines).isEqualTo(2)
            assertThat(vm.ui.value.ipFilterRuleCount).isEqualTo(1)
            assertThat(store.saved).hasSize(1)
        }

    @Test
    fun `ip filter enable toggle and clear persist`() = runTest(dispatcher) {
        val store = FakeStore()
        val vm = viewModel(store)
        advanceUntilIdle()

        vm.onIpFilterTextChange("1.2.3.4\n")
        vm.importIpFilterText()
        advanceUntilIdle()

        vm.setIpFilterEnabled(true)
        advanceUntilIdle()
        assertThat(vm.ui.value.ipFilterEnabled).isTrue()
        assertThat(store.saved.last().ipFilterEnabled).isTrue()

        vm.clearIpFilter()
        advanceUntilIdle()
        assertThat(vm.ui.value.ipFilterRules).isEmpty()
        assertThat(vm.ui.value.lastIpFilterImport).isNull()
        assertThat(store.saved.last().ipFilterRules).isEmpty()
        assertThat(store.saved.last().ipFilterEnabled).isTrue()

        val savesBefore = store.saved.size
        vm.clearIpFilter()
        advanceUntilIdle()
        assertThat(store.saved).hasSize(savesBefore)
    }

    // ---- Move on complete -----------------------------------------------------------------

    @Test
    fun `enabling move with a blank destination surfaces an error and persists disabled`() =
        runTest(dispatcher) {
            val store = FakeStore()
            val vm = viewModel(store)
            advanceUntilIdle()

            vm.setMoveOnCompleteEnabled(true)
            advanceUntilIdle()

            val state = vm.ui.value
            assertThat(state.moveOnCompleteEnabled).isTrue()
            assertThat(state.moveDestinationError).isEqualTo(TorrentSettingsError.MOVE_DESTINATION_BLANK)
            assertThat(store.saved).hasSize(1)
            assertThat(store.saved.last().moveOnCompleteEnabled).isFalse()
            assertThat(store.saved.last().moveDestination).isEmpty()
        }

    @Test
    fun `valid move destination makes the independent policy active and persists`() = runTest(dispatcher) {
        val store = FakeStore()
        val vm = viewModel(store)
        advanceUntilIdle()

        vm.setMoveOnCompleteEnabled(true)
        vm.onMoveDestinationChange("/storage/emulated/0/Movies")
        advanceUntilIdle()

        val state = vm.ui.value
        assertThat(state.moveOnCompleteEnabled).isTrue()
        assertThat(state.moveDestinationError).isNull()
        assertThat(store.saved).isNotEmpty()
        assertThat(store.saved.last().moveOnCompleteEnabled).isTrue()
        assertThat(store.saved.last().moveDestination).isEqualTo("/storage/emulated/0/Movies")
        // Independent of every other section.
        assertThat(store.saved.last().trackers).isEmpty()
        assertThat(store.saved.last().ipFilterEnabled).isFalse()
    }

    @Test
    fun `traversal and invalid move destinations are surfaced and persisted disabled`() =
        runTest(dispatcher) {
            val store = FakeStore()
            val vm = viewModel(store)
            advanceUntilIdle()

            vm.setMoveOnCompleteEnabled(true)
            vm.onMoveDestinationChange("/storage/../etc")
            advanceUntilIdle()
            assertThat(vm.ui.value.moveDestinationError)
                .isEqualTo(TorrentSettingsError.MOVE_DESTINATION_TRAVERSAL)
            assertThat(store.saved.last().moveOnCompleteEnabled).isFalse()
            assertThat(store.saved.last().moveDestination).isEqualTo("/storage/../etc")

            vm.onMoveDestinationChange("Movies/HyperDM")
            advanceUntilIdle()
            assertThat(vm.ui.value.moveDestinationError)
                .isEqualTo(TorrentSettingsError.MOVE_DESTINATION_NOT_ABSOLUTE)
            assertThat(store.saved.last().moveOnCompleteEnabled).isFalse()

            vm.onMoveDestinationChange("https://example.com/movies")
            advanceUntilIdle()
            assertThat(vm.ui.value.moveDestinationError)
                .isEqualTo(TorrentSettingsError.MOVE_DESTINATION_UNSUPPORTED_SCHEME)

            vm.onMoveDestinationChange("file:///storage/emulated/0/Movies")
            advanceUntilIdle()
            assertThat(vm.ui.value.moveDestinationError).isNull()
            assertThat(store.saved.last().moveOnCompleteEnabled).isTrue()
            assertThat(store.saved.last().moveDestination).isEqualTo("file:///storage/emulated/0/Movies")
        }

    @Test
    fun `restoring a snapshot with move enabled and blank destination surfaces the error`() =
        runTest(dispatcher) {
            val store = FakeStore(
                TorrentSettingsSnapshot(moveOnCompleteEnabled = true, moveDestination = ""),
            )
            val vm = viewModel(store)
            advanceUntilIdle()

            val state = vm.ui.value
            assertThat(state.loadState).isEqualTo(TorrentSettingsLoadState.Ready)
            assertThat(state.moveOnCompleteEnabled).isTrue()
            assertThat(state.moveDestinationError).isEqualTo(TorrentSettingsError.MOVE_DESTINATION_BLANK)
        }

    // ---- Save failures --------------------------------------------------------------------

    @Test
    fun `save failure surfaces a typed error and retrySave recovers`() = runTest(dispatcher) {
        val store = FakeStore()
        val vm = viewModel(store)
        advanceUntilIdle()

        store.saveFailure = IllegalStateException("disk full")
        vm.setContactAllTrackers(true)
        advanceUntilIdle()
        assertThat(vm.ui.value.saveError).isEqualTo(TorrentSettingsError.SETTINGS_SAVE_FAILED)
        assertThat(vm.ui.value.isSaving).isFalse()
        assertThat(vm.ui.value.contactsAllTrackers).isTrue()
        assertThat(store.saved).isEmpty()

        store.saveFailure = null
        vm.retrySave()
        advanceUntilIdle()
        assertThat(vm.ui.value.saveError).isNull()
        assertThat(store.saved).hasSize(1)
        assertThat(store.saved.last().announcePolicy.contactsAllTrackers).isTrue()
    }

    @Test
    fun `factory builds a working view model`() = runTest(dispatcher) {
        val store = FakeStore()
        val factory = TorrentSettingsViewModel.factory(store, FakeFetcher(), TorrentDefaultTrackers { emptyList() })
        assertThat(factory).isNotNull()
    }
}
