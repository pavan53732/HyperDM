package com.hyperdm.app.settings.torrent

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.hyperdm.downloads.torrent.IpFilterRule
import com.hyperdm.downloads.torrent.TorrentEngine
import com.hyperdm.downloads.torrent.TorrentError
import com.hyperdm.downloads.torrent.TorrentErrorCode
import com.hyperdm.downloads.torrent.TrackerAnnouncePolicy
import com.hyperdm.downloads.torrent.TrackerConfig
import com.hyperdm.downloads.torrent.TrackerFetchResult
import com.hyperdm.downloads.torrent.TrackerLineError
import com.hyperdm.downloads.torrent.TrackerListFetcher
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Persistence port for the torrent settings screen. The storage layer supplies the real
 * implementation; unit tests use an in-memory fake. A store may throw on I/O failure, which
 * the ViewModel maps to [TorrentSettingsError.SETTINGS_LOAD_FAILED] / [TorrentSettingsError.SETTINGS_SAVE_FAILED].
 */
interface TorrentSettingsStore {
    suspend fun load(): TorrentSettingsSnapshot
    suspend fun save(snapshot: TorrentSettingsSnapshot)
}

/** Supplies the built-in default tracker list (one URL per entry; comments are skipped). */
fun interface TorrentDefaultTrackers {
    suspend fun load(): List<String>
}

/** One typed settings/form issue surfaced to the screen. Never carries raw user text. */
sealed interface TorrentSettingsIssue {
    /** Tracker URL or tracker line rejected with the frozen W11-03 reason. */
    data class TrackerLine(val reason: TrackerLineError) : TorrentSettingsIssue

    /** Settings-level validation failure from [TorrentSettingsError]. */
    data class Settings(val error: TorrentSettingsError) : TorrentSettingsIssue
}

/** Load state of the screen: saved settings are read once on start and can be retried. */
sealed interface TorrentSettingsLoadState {
    data object Loading : TorrentSettingsLoadState

    data object Ready : TorrentSettingsLoadState

    data class Failed(val error: TorrentSettingsError) : TorrentSettingsLoadState
}

/** Outcome of the single-URL add form, rendered next to the field. */
sealed interface TrackerInputFeedback {
    data class Added(val tracker: TrackerConfig) : TrackerInputFeedback

    data class Duplicate(val existing: TrackerConfig) : TrackerInputFeedback
}

/** Immutable state rendered by [TorrentSettingsScreen]. */
data class TorrentSettingsUiState(
    val loadState: TorrentSettingsLoadState = TorrentSettingsLoadState.Loading,
    val trackers: List<TrackerConfig> = emptyList(),
    val announcePolicy: TrackerAnnouncePolicy = TrackerAnnouncePolicy.DEFAULT,
    val trackerUrlInput: String = "",
    val trackerTierInput: Int = 0,
    val trackerInputError: TorrentSettingsIssue? = null,
    val trackerInputFeedback: TrackerInputFeedback? = null,
    val trackersImportText: String = "",
    val lastTrackerImport: TrackerImportSummary? = null,
    val trackerListUrl: String = "",
    val fetchingTrackers: Boolean = false,
    val trackerFetchError: TorrentError? = null,
    val ipFilterText: String = "",
    val ipFilterEnabled: Boolean = false,
    val ipFilterRules: List<IpFilterRule> = emptyList(),
    val lastIpFilterImport: IpFilterImportSummary? = null,
    val moveOnCompleteEnabled: Boolean = false,
    val moveDestination: String = "",
    val moveDestinationError: TorrentSettingsError? = null,
    val isSaving: Boolean = false,
    val saveError: TorrentSettingsError? = null,
) {
    val trackerCount: Int get() = trackers.size
    val enabledTrackerCount: Int get() = trackers.count { it.enabled }
    val ipFilterRuleCount: Int get() = ipFilterRules.size
    val contactsAllTrackers: Boolean get() = announcePolicy.contactsAllTrackers
    val moveEnabled: Boolean get() = moveOnCompleteEnabled
}

/**
 * State holder for the torrent settings screen (2.10.8 tracker management and IP filter,
 * 2.10.10 independent move-on-complete destination).
 *
 * All validation lives in the pure-Kotlin [TorrentSettingsSession] / [TorrentSettingsValidator];
 * this class only sequences intents, exposes [ui], and persists the resulting snapshot through
 * [TorrentSettingsStore]. Every mutation saves automatically; an invalid move destination is
 * never persisted as enabled (see [TorrentSettingsSession.snapshot]).
 */
@HiltViewModel
class TorrentSettingsViewModel private constructor(
    private val store: TorrentSettingsStore,
    private val fetcher: TrackerListFetcher,
    private val defaultTrackers: TorrentDefaultTrackers,
    private val engine: TorrentEngine?,
) : ViewModel() {

    @Inject
    constructor(
        store: TorrentSettingsStore,
        fetcher: TrackerListFetcher,
        defaultTrackers: TorrentDefaultTrackers,
        engine: TorrentEngine,
    ) : this(store, fetcher, defaultTrackers, engine as TorrentEngine?)

    constructor(
        store: TorrentSettingsStore,
        fetcher: TrackerListFetcher,
        defaultTrackers: TorrentDefaultTrackers,
    ) : this(store, fetcher, defaultTrackers, null)

    private val _ui = MutableStateFlow(TorrentSettingsUiState())
    val ui: StateFlow<TorrentSettingsUiState> = _ui.asStateFlow()

    private var session = TorrentSettingsSession()
    private var saveJob: Job? = null
    private var fetchJob: Job? = null
    private var loadJob: Job? = null

    init {
        load()
    }

    // ---- Loading and saving ---------------------------------------------------------------

    /** Reads the saved settings; also used by the retry action after a load failure. */
    fun load() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _ui.update { it.copy(loadState = TorrentSettingsLoadState.Loading) }
            try {
                val snapshot = store.load()
                session = TorrentSettingsSession(snapshot)
                engine?.applyIpFilter(
                    if (snapshot.ipFilterEnabled) snapshot.ipFilterRules else emptyList(),
                )
                _ui.update {
                    it.copy(
                        loadState = TorrentSettingsLoadState.Ready,
                        trackerInputError = null,
                        trackerInputFeedback = null,
                        lastTrackerImport = null,
                        trackerFetchError = null,
                        lastIpFilterImport = null,
                        saveError = null,
                    ).withSession()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _ui.update {
                    it.copy(
                        loadState = TorrentSettingsLoadState.Failed(TorrentSettingsError.SETTINGS_LOAD_FAILED),
                    )
                }
            }
        }
    }

    /** Retries saving the current snapshot after a [TorrentSettingsError.SETTINGS_SAVE_FAILED]. */
    fun retrySave() = persist()

    private fun persist() {
        val snapshot = session.snapshot()
        _ui.update { it.copy(isSaving = true, saveError = null) }
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            try {
                store.save(snapshot)
                engine?.applyIpFilter(
                    if (snapshot.ipFilterEnabled) snapshot.ipFilterRules else emptyList(),
                )
                _ui.update { it.copy(isSaving = false, saveError = null) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _ui.update {
                    it.copy(isSaving = false, saveError = TorrentSettingsError.SETTINGS_SAVE_FAILED)
                }
            }
        }
    }

    private fun TorrentSettingsUiState.withSession(): TorrentSettingsUiState = copy(
        trackers = session.trackers,
        announcePolicy = session.announcePolicy,
        ipFilterEnabled = session.ipFilterEnabled,
        ipFilterRules = session.ipFilterRules,
        moveOnCompleteEnabled = session.moveOnCompleteEnabled,
        moveDestination = session.moveDestination,
        moveDestinationError = session.moveDestinationError(),
    )

    private fun publish(transform: TorrentSettingsUiState.() -> TorrentSettingsUiState = { this }) {
        _ui.update { it.transform().withSession() }
    }

    // ---- Add-tracker form -----------------------------------------------------------------

    fun onTrackerUrlInputChange(value: String) {
        _ui.update { it.copy(trackerUrlInput = value, trackerInputError = null, trackerInputFeedback = null) }
    }

    fun onTrackerTierInputChange(tier: Int) {
        _ui.update { it.copy(trackerTierInput = tier, trackerInputError = null) }
    }

    /** Validates and adds the URL in the form; reports the typed outcome in state. */
    fun addTracker() {
        val state = _ui.value
        if (state.loadState !is TorrentSettingsLoadState.Ready) return
        val outcome = session.addTracker(state.trackerUrlInput, tier = state.trackerTierInput)
        val accepted = outcome is TrackerAddFeedback.Added
        val duplicate = outcome is TrackerAddFeedback.AlreadyPresent
        _ui.update { current ->
            val error = when (outcome) {
                is TrackerAddFeedback.Added -> null
                is TrackerAddFeedback.AlreadyPresent -> null
                is TrackerAddFeedback.Invalid -> TorrentSettingsIssue.TrackerLine(outcome.reason)
                is TrackerAddFeedback.Rejected -> TorrentSettingsIssue.Settings(outcome.error)
            }
            val feedback = when (outcome) {
                is TrackerAddFeedback.Added -> TrackerInputFeedback.Added(outcome.tracker)
                is TrackerAddFeedback.AlreadyPresent -> TrackerInputFeedback.Duplicate(outcome.existing)
                else -> null
            }
            current.copy(
                trackerUrlInput = if (accepted || duplicate) "" else current.trackerUrlInput,
                trackerInputError = error,
                trackerInputFeedback = feedback,
            )
        }
        publish()
        if (accepted) persist()
    }

    // ---- Tracker list operations ----------------------------------------------------------

    fun removeTracker(url: String) {
        if (_ui.value.loadState !is TorrentSettingsLoadState.Ready) return
        if (session.removeTracker(url)) {
            publish()
            persist()
        }
    }

    fun setTrackerEnabled(url: String, enabled: Boolean) {
        if (_ui.value.loadState !is TorrentSettingsLoadState.Ready) return
        if (session.setTrackerEnabled(url, enabled)) {
            publish()
            persist()
        }
    }

    /** Moves [url] to [tier]; an out-of-range tier surfaces [TorrentSettingsError.TRACKER_TIER_OUT_OF_RANGE]. */
    fun moveTrackerToTier(url: String, tier: Int) {
        if (_ui.value.loadState !is TorrentSettingsLoadState.Ready) return
        TorrentSettingsValidator.validateTrackerTier(tier)?.let { error ->
            _ui.update { it.copy(trackerInputError = TorrentSettingsIssue.Settings(error)) }
            return
        }
        if (session.moveTrackerToTier(url, tier)) {
            publish()
            persist()
        }
    }

    fun clearTrackers() {
        if (_ui.value.loadState !is TorrentSettingsLoadState.Ready) return
        if (session.trackers.isEmpty()) return
        session.clearTrackers()
        publish()
        persist()
    }

    fun onTrackerImportTextChange(value: String) {
        _ui.update { it.copy(trackersImportText = value) }
    }

    /** Parses the pasted tracker-list text and merges the new entries at the form tier. */
    fun importTrackerText() {
        val state = _ui.value
        if (state.loadState !is TorrentSettingsLoadState.Ready) return
        val summary = session.importTrackerText(state.trackersImportText, tier = state.trackerTierInput)
        _ui.update {
            it.copy(
                lastTrackerImport = summary,
                trackersImportText = if (summary.error == null) "" else it.trackersImportText,
            )
        }
        publish()
        if (summary.error == null && summary.added > 0) persist()
    }

    /** Merges the built-in default tracker list at the form tier (existing entries are kept). */
    fun mergeDefaultTrackers() {
        val state = _ui.value
        if (state.loadState !is TorrentSettingsLoadState.Ready) return
        val tier = state.trackerTierInput
        viewModelScope.launch {
            val urls = try {
                defaultTrackers.load()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _ui.update {
                    it.copy(
                        lastTrackerImport = TrackerImportSummary(
                            origin = TrackerImportOrigin.DEFAULT_LIST,
                            added = 0,
                            duplicates = 0,
                            skippedLines = 0,
                            rejected = emptyList(),
                            error = TorrentSettingsError.DEFAULT_TRACKERS_UNAVAILABLE,
                        ),
                    )
                }
                return@launch
            }
            val summary = session.mergeDefaultTrackers(urls, tier = tier)
            _ui.update { it.copy(lastTrackerImport = summary) }
            publish()
            if (summary.error == null && summary.added > 0) persist()
        }
    }

    fun onTrackerListUrlChange(value: String) {
        _ui.update { it.copy(trackerListUrl = value, trackerFetchError = null) }
    }

    /**
     * Fetches the tracker list at the entered URL through the injected [TrackerListFetcher]
     * port and merges new entries. Blank input is refused before any network call.
     */
    fun fetchTrackers() {
        val state = _ui.value
        if (state.loadState !is TorrentSettingsLoadState.Ready) return
        if (state.fetchingTrackers) return
        val listUrl = state.trackerListUrl.trim()
        if (listUrl.isEmpty()) {
            _ui.update {
                it.copy(
                    trackerFetchError = TorrentError(
                        TorrentErrorCode.INVALID_TRACKER_URL,
                        "The tracker list URL is not supported.",
                    ),
                )
            }
            return
        }
        fetchJob?.cancel()
        fetchJob = viewModelScope.launch {
            _ui.update { it.copy(fetchingTrackers = true, trackerFetchError = null) }
            val result = try {
                session.fetchTrackers(listUrl, fetcher)
            } catch (cancelled: CancellationException) {
                _ui.update { it.copy(fetchingTrackers = false) }
                throw cancelled
            } catch (_: Exception) {
                TrackerFetchResult.Failure(trackerFetchFallbackError())
            }
            when (result) {
                is TrackerFetchResult.Success -> {
                    val summary = TrackerImportSummary(
                        origin = TrackerImportOrigin.FETCHED,
                        added = result.added.size,
                        duplicates = result.skippedDuplicates,
                        skippedLines = 0,
                        rejected = result.rejectedLines,
                    )
                    _ui.update {
                        it.copy(
                            fetchingTrackers = false,
                            trackerFetchError = null,
                            lastTrackerImport = summary,
                            trackerListUrl = "",
                        )
                    }
                    publish()
                    if (result.added.isNotEmpty()) persist()
                }
                is TrackerFetchResult.Failure -> {
                    _ui.update {
                        it.copy(
                            fetchingTrackers = false,
                            trackerFetchError = result.error,
                        )
                    }
                }
            }
        }
    }

    // ---- Announce and PeX policy ----------------------------------------------------------

    fun setContactAllTrackers(enabled: Boolean) {
        if (_ui.value.loadState !is TorrentSettingsLoadState.Ready) return
        session.setContactAllTrackers(enabled)
        publish()
        persist()
    }

    fun setPexIncoming(enabled: Boolean) {
        if (_ui.value.loadState !is TorrentSettingsLoadState.Ready) return
        session.setPexIncoming(enabled)
        publish()
        persist()
    }

    fun setPexOutgoing(enabled: Boolean) {
        if (_ui.value.loadState !is TorrentSettingsLoadState.Ready) return
        session.setPexOutgoing(enabled)
        publish()
        persist()
    }

    // ---- IP filter ------------------------------------------------------------------------

    fun onIpFilterTextChange(value: String) {
        _ui.update { it.copy(ipFilterText = value) }
    }

    fun importIpFilterText() {
        val state = _ui.value
        if (state.loadState !is TorrentSettingsLoadState.Ready) return
        val summary = session.importIpFilterText(state.ipFilterText)
        _ui.update {
            it.copy(
                lastIpFilterImport = summary,
                ipFilterText = if (summary.error == null) "" else it.ipFilterText,
            )
        }
        publish()
        if (summary.error == null) persist()
    }

    fun setIpFilterEnabled(enabled: Boolean) {
        if (_ui.value.loadState !is TorrentSettingsLoadState.Ready) return
        session.setIpFilterEnabled(enabled)
        publish()
        persist()
    }

    fun clearIpFilter() {
        if (_ui.value.loadState !is TorrentSettingsLoadState.Ready) return
        if (!session.clearIpFilter()) return
        _ui.update { it.copy(lastIpFilterImport = null) }
        publish()
        persist()
    }

    // ---- Independent move-on-complete destination -----------------------------------------

    fun setMoveOnCompleteEnabled(enabled: Boolean) {
        if (_ui.value.loadState !is TorrentSettingsLoadState.Ready) return
        session.setMoveOnCompleteEnabled(enabled)
        publish()
        persist()
    }

    fun onMoveDestinationChange(value: String) {
        if (_ui.value.loadState !is TorrentSettingsLoadState.Ready) return
        session.setMoveDestination(value)
        publish()
        persist()
    }

    companion object {
        /** Builds a [ViewModelProvider.Factory] so the screen can be wired without Hilt edits. */
        fun factory(
            store: TorrentSettingsStore,
            fetcher: TrackerListFetcher,
            defaultTrackers: TorrentDefaultTrackers,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { TorrentSettingsViewModel(store, fetcher, defaultTrackers) }
        }
    }
}
