package com.hyperdm.app.browser

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.datasource.DataSource
import com.hyperdm.app.R
import com.hyperdm.app.settings.site.toBrowserFilterSnapshot
import com.hyperdm.app.downloads.DownloadDestinationStore
import com.hyperdm.app.downloads.DownloadForegroundService
import com.hyperdm.app.downloads.PreviewSource
import com.hyperdm.app.downloads.VideoReadyGate
import com.hyperdm.app.downloads.previewDataSourceFactory as corePreviewDataSourceFactory
import com.hyperdm.app.downloads.toSheetCandidate
import com.hyperdm.app.downloads.toSheetTally
import com.hyperdm.browser.chrome.BrowserPreferences
import com.hyperdm.browser.chrome.BrowserPreferencesEditor
import com.hyperdm.browser.chrome.BrowserPreferencesProvider
import com.hyperdm.browser.chrome.CloudflareDecision
import com.hyperdm.browser.chrome.CloudflareHelper
import com.hyperdm.browser.chrome.CloudflarePageInput
import com.hyperdm.browser.chrome.CloudflareRetryState
import com.hyperdm.browser.chrome.TabSwipeDirection
import com.hyperdm.browser.chrome.adjacentTabId
import com.hyperdm.browser.chrome.resolveDesktopMode
import com.hyperdm.browser.chrome.siteKeyForUrl
import com.hyperdm.browser.context.ContextMenuAction
import com.hyperdm.browser.context.ContextMenuActionId
import com.hyperdm.browser.context.ContextMenuTarget
import com.hyperdm.browser.geckoview.HandoffApproval
import com.hyperdm.browser.geckoview.PendingExternalLaunch
import com.hyperdm.browser.manage.BookmarkPersistence
import com.hyperdm.browser.manage.HistoryPersistence
import com.hyperdm.browser.manage.PrivateDownloadGate
import com.hyperdm.browser.navigation.popup.AdNoticeState
import com.hyperdm.browser.navigation.popup.ApprovalChipState
import com.hyperdm.browser.navigation.popup.RequestDisposition
import com.hyperdm.browser.permissions.PermissionPrompt
import com.hyperdm.browser.navigation.redirect.DefaultSiteKeyProvider
import com.hyperdm.browser.protection.SiteKey
import com.hyperdm.browser.protection.TabProtectionState
import com.hyperdm.browser.search.AddressInputResolver
import com.hyperdm.browser.search.AddressSuggestion
import com.hyperdm.browser.search.AddressSuggestionEngine
import com.hyperdm.browser.search.LocalSuggestionIndex
import com.hyperdm.browser.search.RemoteSuggestClient
import com.hyperdm.browser.search.ResolvedAddress
import com.hyperdm.browser.search.SearchEngineCatalog
import com.hyperdm.browser.search.SearchPreferences
import com.hyperdm.browser.search.SearchPreferencesEditor
import com.hyperdm.browser.search.SearchPreferencesProvider
import com.hyperdm.browser.search.SearchProfile
import com.hyperdm.browser.search.SuggestFetcher
import com.hyperdm.browser.search.SuggestionAction
import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.tabs.ClosedTab
import com.hyperdm.browser.tabs.GeckoTabEngine
import com.hyperdm.browser.tabs.OpenResult
import com.hyperdm.browser.tabs.TabEntry
import com.hyperdm.browser.tabs.TabEvent
import com.hyperdm.browser.tabs.TabLimits
import com.hyperdm.browser.tabs.TabManager
import com.hyperdm.browser.tabs.tabLinksText
import com.hyperdm.core.preferences.AiRankingPreferencesProvider
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.EditorLaunch
import com.hyperdm.downloads.EditorSkipPolicy
import com.hyperdm.downloads.TransferPreferencesProvider
import com.hyperdm.downloads.DownloadState
import com.hyperdm.downloads.sheet.DownloadSheetModel
import com.hyperdm.downloads.sheet.DownloadSheetState
import com.hyperdm.downloads.sheet.QualityOption
import com.hyperdm.downloads.sheet.SheetAvailability
import com.hyperdm.downloads.sheet.SheetSessionRequirement
import com.hyperdm.downloads.sheet.SheetSourceType
import com.hyperdm.downloads.sheet.VideoGroup
import com.hyperdm.downloads.sheet.matchesCaptureFilter
import com.hyperdm.downloads.sheet.MediaCaptureSettings
import com.hyperdm.media.MediaCandidate
import com.hyperdm.media.MediaCatalogRegistry
import com.hyperdm.media.detection.DetectionPreferencesProvider
import com.hyperdm.media.ranking.CandidateSnapshot
import com.hyperdm.media.ranking.LiveRankingConfig
import com.hyperdm.media.ranking.LiveRankingCoordinator
import com.hyperdm.media.ranking.LiveRankingOutcome
import com.hyperdm.media.ranking.OkHttpRankingTransport
import com.hyperdm.media.ranking.RankingClient
import com.hyperdm.media.ranking.RankingTarget
import com.hyperdm.media.ranking.RankingTransportFactory
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.mozilla.geckoview.GeckoView
import com.hyperdm.browser.security.ClearOnExitCoordinator
import com.hyperdm.browser.security.clearOnExitFlags
import com.hyperdm.browser.security.hasClearOnExitSelection
import javax.inject.Inject
import kotlin.coroutines.coroutineContext

@HiltViewModel
class BrowserViewModel @Inject constructor(
    application: Application,
    private val browser: com.hyperdm.browser.HyperDMBrowser,
    private val catalogs: MediaCatalogRegistry,
    private val queue: DownloadQueue,
    private val aiPrefs: AiRankingPreferencesProvider,
    private val destinationStore: DownloadDestinationStore,
    private val tabManager: TabManager,
    private val http: com.hyperdm.core.network.HttpClient,
    private val downloadGate: PrivateDownloadGate,
    private val siteControls: com.hyperdm.browser.manage.SiteControlStore,
    private val searchPrefs: SearchPreferencesProvider,
    private val searchPrefsEditor: SearchPreferencesEditor,
    private val historyPersistence: HistoryPersistence,
    private val bookmarkPersistence: BookmarkPersistence,
    private val suggestFetcher: SuggestFetcher,
    private val browserPreferences: BrowserPreferencesProvider,
    private val browserPreferencesEditor: BrowserPreferencesEditor,
    private val transferPreferences: TransferPreferencesProvider,
    private val detectionPrefs: DetectionPreferencesProvider,
    private val history: com.hyperdm.browser.manage.BrowserHistory,
    private val autofillPromptVaultPort: com.hyperdm.app.features.vault.AutofillPromptVaultPort,
    private val autofillNeverPromptStore: com.hyperdm.app.features.vault.AutofillNeverPromptStore,
    private val filters: com.hyperdm.app.settings.site.FilterManagementController,
    private val tabMediaCache: com.hyperdm.storage.tabs.RoomTabMediaCache,
) : AndroidViewModel(application) {

    /**
     * Per-tab discovery state. A background tab's `beginDocument` must never wipe the
     * foreground tab's candidates or probe bookkeeping, so every tab owns its own store.
     */
    private val discoveries =
        java.util.concurrent.ConcurrentHashMap<String, com.hyperdm.media.discovery.DiscoveryStore>()

    private fun discoveryFor(tabId: String): com.hyperdm.media.discovery.DiscoveryStore =
        discoveries.getOrPut(tabId) { com.hyperdm.media.discovery.DiscoveryStore() }

    private val privacy = com.hyperdm.browser.security.BrowserPrivacyPreferencesStore(application)
    private val hideRuleCallback: (SiteKey, String) -> Unit = { site, selector ->
        filters.saveCosmetic(host = site.value, selector = selector)
    }

    init {
        com.hyperdm.browser.protection.BrowserExtensionPort.filterRegistry = filters.registry
        com.hyperdm.browser.protection.BrowserExtensionPort.hideRuleCreator = hideRuleCallback
        com.hyperdm.browser.protection.BrowserExtensionPort.siteControls = siteControls
    }

    private val exitCoordinator = ClearOnExitCoordinator()

    suspend fun clearDataOnExit(): Result<Unit> {
        val flags = privacy.state.value.clearOnExitFlags()
        val clearHistory = privacy.state.value.clearHistoryOnExit
        return exitCoordinator.run(clearData = {
            if (clearHistory) {
                // BrowserHistory mirrors commits to Room. Do not mask persistence failure.
                withContext(Dispatchers.Default) { history.clear() }
            }
            if (flags != 0L) browser.awaitStorageClear(flags)
        }, closeTabs = {
            tabManager.closeAll()
            tabManager.awaitMetadataSave()
            browser.closeAllSessionsForExit()
        })
    }

    fun hasClearOnExitSelection(): Boolean = privacy.state.value.hasClearOnExitSelection()

    /**
     * Wave 13 save/update prompt (W13-08): a credential captured from a submitted login form
     * (W13-07 bridge + form-submission capture) is offered here. The pending plaintext lives
     * only in this state machine; no prompt state, log or `toString()` carries it.
     */
    private val autofillPromptMachine = com.hyperdm.app.features.vault.AutofillPromptStateMachine(
        vault = autofillPromptVaultPort,
        neverPromptStore = autofillNeverPromptStore,
    )

    /** Observable prompt state rendered by `AutofillPromptSheet` over the browser screen. */
    val autofillPromptState: StateFlow<com.hyperdm.app.features.vault.AutofillPromptState> =
        autofillPromptMachine.state

    /** Save / Update / Try again on the prompt. */
    fun confirmAutofillPrompt() {
        viewModelScope.launch { autofillPromptMachine.confirm() }
    }

    /** Not now / Close / Done on the prompt; nothing is saved by a dismissal. */
    fun dismissAutofillPrompt() {
        autofillPromptMachine.dismiss()
    }

    /** Toggle inside the prompt: remember "never prompt for this site" with the save. */
    fun setAutofillNeverPromptSelected(selected: Boolean) {
        autofillPromptMachine.setNeverPromptSelected(selected)
    }

    /** "Never for this site": persist suppression for the exact origin without saving. */
    fun neverPromptAutofillForSite() {
        viewModelScope.launch { autofillPromptMachine.neverPromptForSite() }
    }

    override fun onCleared() {
        if (com.hyperdm.browser.protection.BrowserExtensionPort.hideRuleCreator === hideRuleCallback) {
            com.hyperdm.browser.protection.BrowserExtensionPort.hideRuleCreator = { _, _ -> }
        }
        super.onCleared()
    }

    /**
     * Per-tab prober, bound to that tab's own discovery store. Confirms inferred candidates
     * once each, through the shared :core client.
     */
    private val probers =
        java.util.concurrent.ConcurrentHashMap<String, com.hyperdm.media.discovery.MediaProber>()

    private fun proberFor(tabId: String): com.hyperdm.media.discovery.MediaProber =
        probers.getOrPut(tabId) {
            com.hyperdm.media.discovery.MediaProber(
                catalogFor = { id -> id?.let { catalogs.active(it) } },
                discovery = discoveryFor(tabId),
                http = http,
            )
        }

    private val enricher = com.hyperdm.media.manifest.ManifestEnricher(
        com.hyperdm.media.manifest.ManifestResolver.using(http),
    )

    /** HLS/DASH manifest details by candidate id, merged into the sheet. */
    private data class Enrichment(
        val tabId: String,
        val documentId: String?,
        val manifest: com.hyperdm.media.manifest.EnrichedManifest,
    )

    private val enrichments = HashMap<String, Enrichment>()
    private val enrichJobs = mutableMapOf<String, Job>()
    private val enrichingTabs = mutableSetOf<String>()

    private val lastDocumentByTab = HashMap<String, String?>()
    private val probeJobs = mutableMapOf<String, Job>()

    /**
     * Media rows restored from Room per tab, filled only when a tab's live catalog was evicted.
     *
     * Holds [com.hyperdm.downloads.sheet.SheetCandidate]s (not just a count) so an evicted
     * background tab can still populate the download sheet and the badge without reloading.
     */
    private val hydratedMediaCache =
        java.util.concurrent.ConcurrentHashMap<String, List<com.hyperdm.downloads.sheet.SheetCandidate>>()

    private val _cachedMediaCount = MutableStateFlow(0)

    /** Media rows restored from Room for the selected tab when its live catalog is empty. */
    val cachedMediaCount: StateFlow<Int> = _cachedMediaCount.asStateFlow()

    /**
     * Per-tab count of media rows persisted in Room, keyed by tab id.
     *
     * One grouped query drives every badge, so the tab switcher and the tabs drawer never issue
     * a per-row lookup. Only counts are exposed; no URL, cookie or token leaves the cache.
     */
    val tabMediaCounts: StateFlow<Map<String, Int>> = tabMediaCache.observeAllTabMediaCounts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** Every tab record (virtualized by the UI; at most [TabLimits.maxTabs]). */
    val tabs: StateFlow<List<TabEntry>> = tabManager.entries

    /** The tab the browser is showing. */
    val selectedTab: StateFlow<TabEntry?> = tabManager.selected

    /** Recently closed tabs kept in memory for Undo and the recently-closed menu. */
    val recentlyClosed: StateFlow<List<ClosedTab>> = tabManager.recentlyClosedTabs

    /** Browser shell preferences (address bar position, one-hand mode, desktop mode). */
    val shellPreferences: StateFlow<BrowserPreferences> = browserPreferences.changes
        .stateIn(viewModelScope, SharingStarted.Eagerly, browserPreferences.current())

    /** Search engine and suggestion settings, kept separate for normal and incognito tabs. */
    val searchPreferences: StateFlow<SearchPreferences> = searchPrefs.changes
        .stateIn(viewModelScope, SharingStarted.Eagerly, searchPrefs.current())

    /** Profile whose search settings apply to the selected tab. */
    val activeSearchProfile: StateFlow<SearchProfile> = selectedTab
        .map { tab ->
            if (tab?.privacyMode == PrivacyMode.PRIVATE) {
                SearchProfile.INCOGNITO
            } else {
                SearchProfile.NORMAL
            }
        }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, SearchProfile.NORMAL)

    private val _addressSuggestions = MutableStateFlow<List<AddressSuggestion>>(emptyList())

    /** Ranked address-bar rows for the current input; empty when the bar is not editing. */
    val addressSuggestions: StateFlow<List<AddressSuggestion>> = _addressSuggestions.asStateFlow()

    private var addressQuery: String = ""
    private var localIndex = LocalSuggestionIndex()
    private var lastRemoteSuggestions: List<String> = emptyList()
    private var suggestJob: Job? = null
    private val suggestionEngine = AddressSuggestionEngine()
    private val suggestClient = RemoteSuggestClient(suggestFetcher)
    private val addressResolver = AddressInputResolver()

    /**
     * Bounded LRU of remote auto-suggest responses keyed by (engineId, trimmed query).
     *
     * Backspacing or repeating a query reuses the previous response instead of issuing another
     * request. Access order is maintained by the map itself; every access is guarded by
     * [remoteSuggestCacheLock] because suggestions are read and written from coroutines.
     */
    private val remoteSuggestCacheLock = Any()
    private val remoteSuggestCache =
        LinkedHashMap<Pair<String, String>, List<String>>(32, 0.75f, true)

    private fun cachedRemoteSuggestions(engineId: String, query: String): List<String>? =
        synchronized(remoteSuggestCacheLock) { remoteSuggestCache[engineId to query] }

    private fun cacheRemoteSuggestions(engineId: String, query: String, suggestions: List<String>) {
        synchronized(remoteSuggestCacheLock) {
            remoteSuggestCache[engineId to query] = suggestions
            while (remoteSuggestCache.size > REMOTE_SUGGEST_CACHE_SIZE) {
                val eldest = remoteSuggestCache.keys.firstOrNull() ?: break
                remoteSuggestCache.remove(eldest)
            }
        }
    }

    /** Limit and crash notifications for the UI. */
    val tabEvents: SharedFlow<TabEvent> = tabManager.events

    /** One-shot requests to open the shared add-link editor from browser/capture origins. */
    private val _editorRequests = MutableSharedFlow<BrowserEditorRequest>(
        extraBufferCapacity = 4,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )
    val editorRequests: SharedFlow<BrowserEditorRequest> = _editorRequests.asSharedFlow()

    private val _selectedEngine = MutableStateFlow<GeckoTabEngine?>(null)

    /** Live engine of the selected tab, or null while its renderer is being created. */
    val selectedEngine: StateFlow<GeckoTabEngine?> = _selectedEngine.asStateFlow()

    /** Navigation state of the selected tab's page (back/forward availability, title). */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val selectedPage: StateFlow<com.hyperdm.browser.BrowserTabState?> = _selectedEngine
        .flatMapLatest { engine -> engine?.session?.state ?: flowOf(null) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * The long-press target of the selected tab, or null when no menu is open.
     *
     * The engine reports it to the tab ([com.hyperdm.browser.session.ContextMenuEventSink]);
     * the view model only holds it until a row is chosen or the sheet is dismissed.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val contextMenuTarget: StateFlow<ContextMenuTarget?> = _selectedEngine
        .flatMapLatest { engine -> engine?.session?.contextMenuTarget ?: flowOf(null) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Media preview opened from a context-menu Preview row, or null. */
    private val _contextPreview = MutableStateFlow<PreviewSource?>(null)
    val contextPreview: StateFlow<PreviewSource?> = _contextPreview.asStateFlow()

    private val _pendingHandoff = MutableStateFlow<HandoffApproval?>(null)

    /** Same-tab hand-off the guard policy is holding for an explicit user decision. */
    val pendingHandoff: StateFlow<HandoffApproval?> = _pendingHandoff.asStateFlow()

    private val _pendingExternalLaunch = MutableStateFlow<PendingExternalLaunch?>(null)

    /** External-app hand-off awaiting confirmation; nothing is launched before it. */
    val pendingExternalLaunch: StateFlow<PendingExternalLaunch?> = _pendingExternalLaunch.asStateFlow()

    private val _permissionPrompt = MutableStateFlow<PermissionPrompt?>(null)

    /** A content permission waiting for the user's answer, or null. */
    val permissionPrompt: StateFlow<PermissionPrompt?> = _permissionPrompt.asStateFlow()

    private val _popupApproval = MutableStateFlow<ApprovalChipState?>(null)

    /** Popup the guard policy blocked and is offering to open once. */
    val popupApproval: StateFlow<ApprovalChipState?> = _popupApproval.asStateFlow()

    private val _adNotice = MutableStateFlow<AdNoticeState?>(null)

    /** Quiet ad-protection notice with its one-time Proceed action. */
    val adNotice: StateFlow<AdNoticeState?> = _adNotice.asStateFlow()

    private val _protectionPanelOpen = MutableStateFlow(false)
    val protectionPanelOpen: StateFlow<Boolean> = _protectionPanelOpen.asStateFlow()

    /** Protection state (blocks, approvals, relaxation) of the selected tab. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val protectionState: StateFlow<TabProtectionState?> = _selectedEngine
        .flatMapLatest { engine -> engine?.session?.protection?.state ?: flowOf(null) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val capturePreferences = MediaCapturePreferencesStore(application)
    private val _captureSettings = MutableStateFlow(capturePreferences.read())
    val captureSettings: StateFlow<MediaCaptureSettings> = _captureSettings.asStateFlow()
    private val _captureSearch = MutableStateFlow("")
    val captureSearch: StateFlow<String> = _captureSearch.asStateFlow()
    private val sheetModel = DownloadSheetModel()
    private val videoReadyGate = VideoReadyGate()

    /**
     * A long-pressed URL offered through the native download sheet as its own row. It is a
     * candidate only: no transfer exists until the sheet's own Download action submits one, so
     * the chosen destination, the candidate snapshot and the transfer validation all apply.
     */
    private var contextSheetGroup: VideoGroup? = null
    private var rankingJob: Job? = null

    private val _sheetState = MutableStateFlow(DownloadSheetState.EMPTY)
    val sheetState: StateFlow<DownloadSheetState> = _sheetState.asStateFlow()

    private val _videoReady = MutableStateFlow(false)
    val videoReady: StateFlow<Boolean> = _videoReady.asStateFlow()

    private val _revealed = MutableStateFlow<Pair<String, String>?>(null)
    val revealed: StateFlow<Pair<String, String>?> = _revealed.asStateFlow()

    private val _sheetOpen = MutableStateFlow(false)
    val sheetOpen: StateFlow<Boolean> = _sheetOpen.asStateFlow()

    /** Bounded multi-selection of Possible links in the sheet (selecting sends no request). */
    private val batchSelection = com.hyperdm.browser.manage.BatchSelection()
    private val _batchSelected = MutableStateFlow<Set<String>>(emptySet())
    val batchSelected: StateFlow<Set<String>> = _batchSelected.asStateFlow()
    private var batchJob: Job? = null

    /** Short, redacted status of the last optional AI ranking attempt, or null when never run. */
    private val _aiRankingStatus = MutableStateFlow<String?>(null)
    val aiRankingStatus: StateFlow<String?> = _aiRankingStatus.asStateFlow()

    init {
        // Wave 13 save/update prompt (W13-08): offer credentials the bridge captured from a
        // submitted login form. The bridge validates the HTTPS top-level form before emitting.
        viewModelScope.launch {
            browser.autofillCaptures.collect { capture ->
                autofillPromptMachine.offer(
                    com.hyperdm.app.features.vault.AutofillPromptCredential(
                        tabId = capture.tabId,
                        origin = capture.origin,
                        username = capture.username,
                        password = capture.revealPassword(),
                    ),
                )
            }
        }
        // A prompt belongs to the page that captured it; switching tabs drops it.
        viewModelScope.launch {
            selectedTab.map { it?.tabId }.distinctUntilChanged().collect {
                autofillPromptMachine.reset()
            }
        }
        // Cloudflare helper (2.1.24): drop back-off progress once a normal page is shown.
        viewModelScope.launch {
            selectedPage.collect { page ->
                if (page != null) resetCloudflareFixIfNormal(page.title, page.url)
            }
        }
        // Wave 7 privacy/filter publication. Declared after every field it touches:
        // _selectedEngine and privacy are only readable from this point onward.
        viewModelScope.launch {
            filters.rebuilt.snapshot.collect {
                com.hyperdm.browser.protection.BrowserExtensionPort.publishFilters(
                    filters.rebuilt.snapshot.value.toBrowserFilterSnapshot(),
                )
            }
        }
        viewModelScope.launch {
            privacy.state.collect { preferences ->
                com.hyperdm.browser.protection.BrowserExtensionPort.saveData = preferences.saveData
                com.hyperdm.browser.protection.BrowserExtensionPort.globalFilteringEnabled = preferences.adBlocking
                com.hyperdm.browser.protection.BrowserExtensionPort.publishPrivacy()
                _selectedEngine.value?.session?.permissions?.configure(preferences.permissions, siteControls)
            }
        }
        browser.setCaptureEnabled(_captureSettings.value.captureEnabled)
        browser.setSnifferSkip(
            _captureSettings.value.skippedExtensions,
            _captureSettings.value.skippedContentTypes,
        )
        catalogs.configureSkip(_captureSettings.value.snifferSkip())
        // Memory-pressure callbacks reach the manager only once the browser exists.
        TabMemoryPressure.attach(tabManager)
        // Restore persisted ordinary tabs (metadata only) now that an Activity owns Gecko.
        viewModelScope.launch { tabManager.restoreSaved() }
        // Skip rules and the page-title toggle apply to the next capture/sheet refresh.
        viewModelScope.launch {
            detectionPrefs.changes.drop(1).collect { refreshSheet(scheduleRanking = false) }
        }
        // Re-rank suggestions when the selected profile or its search settings change.
        viewModelScope.launch {
            combine(activeSearchProfile, searchPreferences) { profile, prefs ->
                prefs.forProfile(profile)
            }
                .distinctUntilChanged()
                .collect { settings ->
                    if (addressQuery.isNotBlank()) {
                        _addressSuggestions.value = suggestionEngine.suggestions(
                            query = addressQuery,
                            settings = settings,
                            index = localIndex,
                            remoteSuggestions = lastRemoteSuggestions,
                        )
                    }
                }
        }
        // The tab switcher drives which engine is attached; a selected tab that has to
        // reload gets a fresh engine, so key on both identity and residency.
        viewModelScope.launch {
            combine(
                tabManager.selected,
                tabManager.entries,
                tabManager.rendererGeneration,
            ) { selected, list, generation ->
                Triple(selected?.tabId, list.firstOrNull { it.tabId == selected?.tabId }?.live == true, generation)
            }
                .distinctUntilChanged()
                .collect { (tabId, _, _) ->
                    _selectedEngine.value = tabId?.let { tabManager.engineFor(it) as? GeckoTabEngine }
                }
        }
        viewModelScope.launch {
            // Guard decisions belong to the selected tab's policy; follow the engine.
            _selectedEngine.collectLatest { engine ->
                if (engine == null) {
                    _pendingHandoff.value = null
                    _pendingExternalLaunch.value = null
                    _popupApproval.value = null
                    _adNotice.value = null
                    _permissionPrompt.value = null
                    return@collectLatest
                }
                launch { engine.session.permissions.heldRequest.collect { _permissionPrompt.value = it } }
                engine.session.permissions.configure(privacy.state.value.permissions, siteControls)
                launch { engine.session.policy.pendingHandoff.collect { _pendingHandoff.value = it } }
                launch { engine.session.policy.pendingExternalLaunch.collect { _pendingExternalLaunch.value = it } }
                launch { engine.session.policy.popupApproval.collect { _popupApproval.value = it } }
                launch { engine.session.policy.popupAdNotice.collect { _adNotice.value = it } }
            }
        }
        viewModelScope.launch {
            // Every tab keeps its own catalog: switching tabs never discards media.
            browser.observations.collect { observation ->
                if (!_captureSettings.value.captureEnabled) return@collect
                // Background-script messages can arrive without a sender session; attribute
                // those to the tab the user is looking at rather than dropping the media.
                val selectedTab = tabManager.selected.value
                val selectedId = selectedTab?.tabId
                val tabId = observation.tabId ?: selectedId ?: return@collect
                val tabUrl = tabManager.entries.value.firstOrNull { it.tabId == tabId }?.url ?: selectedTab?.url.orEmpty()
                if (isSiteCapturePaused(tabUrl)) return@collect
                if (snifferShouldSkip(detectionPrefs, observation.url, observation.contentType)) return@collect
                catalogs.observe(observation.copy(tabId = tabId))
                // Wave 2 (part B): every tab, foreground or background, is cached in Room.
                persistTabMedia(tabId, observation)
                val documentId = observation.documentId
                if (documentId != null && lastDocumentByTab[tabId] != documentId) {
                    // A new document: discard probe and manifest state for the old one.
                    lastDocumentByTab[tabId] = documentId
                    discoveryFor(tabId).beginDocument(tabId, documentId)
                    probeJobs.remove(tabId)?.cancel()
                    enrichJobs.remove(tabId)?.cancel()
                    enrichingTabs.remove(tabId)
                    enrichments.entries.removeAll { it.value.tabId == tabId }
                    // The selected rows belong to the old document; drop them. A background
                    // tab's navigation must not clear the sheet the user is looking at.
                    if (tabId == selectedId) {
                        batchJob?.cancel()
                        batchSelection.clear()
                        _batchSelected.value = emptySet()
                    }
                }
                scheduleProbe(tabId, documentId)
                scheduleEnrichment(tabId, documentId)
                if (tabId == selectedId) refreshSheet()
            }
        }
        viewModelScope.launch {
            // Page-declared media (cached or inline) has no network response of its own; it is
            // catalogued as unconfirmed for the same tab.
            browser.declaredMedia.collect { observation ->
                if (!_captureSettings.value.captureEnabled) return@collect
                val selectedTab = tabManager.selected.value
                val selectedId = selectedTab?.tabId
                val tabId = observation.tabId ?: selectedId ?: return@collect
                val tabUrl = tabManager.entries.value.firstOrNull { it.tabId == tabId }?.url ?: selectedTab?.url.orEmpty()
                if (isSiteCapturePaused(tabUrl)) return@collect
                if (snifferShouldSkip(detectionPrefs, observation.url, observation.contentType)) return@collect
                catalogs.catalogFor(tabId).observeDeclared(observation.copy(tabId = tabId))
                // Wave 2 (part B): declared media is cached for any tab, not just the selected one.
                persistTabMedia(tabId, observation)
                if (tabId == selectedId) refreshSheet()
            }
        }
        viewModelScope.launch {
            tabManager.selected
                .map { it?.tabId }
                .distinctUntilChanged()
                .collect { tabId ->
                    // A preview belongs to the tab that opened it.
                    _contextPreview.value = null
                    _cachedMediaCount.value = 0
                    // Wave 2 (part B): a recycled renderer leaves an empty catalog behind.
                    if (tabId != null) hydrateTabMediaIfEvicted(tabId)
                    refreshSheet()
                }
        }
        viewModelScope.launch {
            // The page title names the main video and the downloaded file, so a late title
            // update refreshes the sheet's labels without re-running ranking.
            tabManager.selected
                .map { it?.title.orEmpty() }
                .distinctUntilChanged()
                .collect { refreshSheet(scheduleRanking = false) }
        }
        viewModelScope.launch {
            // Bounded catalogs: drop media and job state of tabs that no longer exist.
            var previous = emptySet<String>()
            tabManager.entries
                // The live flag is part of the key: a tab that is suspended must re-run this
                // collector so its in-memory state can be dropped.
                .map { list -> list.map { it.tabId to it.live } }
                .distinctUntilChanged()
                .collect { snapshot ->
                    val ids = snapshot.map { it.first }.toSet()
                    (previous - ids).forEach { gone ->
                        probeJobs.remove(gone)?.cancel()
                        enrichJobs.remove(gone)?.cancel()
                        enrichingTabs.remove(gone)
                        lastDocumentByTab.remove(gone)
                        enrichments.entries.removeAll { it.value.tabId == gone }
                        // Per-tab discovery state dies with the tab.
                        discoveries.remove(gone)
                        probers.remove(gone)
                    }
                    // A suspended tab keeps only its metadata: its MediaProber and DiscoveryStore
                    // are dropped so a 200+ tab strip cannot hold one of each per tab. Both are
                    // recreated lazily by proberFor()/discoveryFor() when the tab is selected
                    // again, and the Room-backed media cache is left untouched.
                    val selectedId = tabManager.selected.value?.tabId
                    snapshot.forEach { (tabId, live) ->
                        if (live || tabId == selectedId) return@forEach
                        probeJobs.remove(tabId)?.cancel()
                        enrichJobs.remove(tabId)?.cancel()
                        enrichingTabs.remove(tabId)
                        discoveries.remove(tabId)
                        probers.remove(tabId)
                    }
                    previous = ids
                    catalogs.prune(ids)
                }
        }
    }

    // ------------------------------------------------------------------ tab media cache

    /**
     * Wave 2 (part B): mirrors one captured media item into the Room-backed per-tab cache so a
     * tab's media survives a restart or a renderer recycle.
     *
     * Best effort: a failed write never interrupts capture, and nothing here logs the URL,
     * cookies or tokens. [com.hyperdm.storage.tabs.CachedTabMedia] redacts its own toString().
     */
    /** The tab's own page URL, used as the referrer for its cached media rows. */
    private fun pageUrlFor(tabId: String): String? =
        tabManager.entries.value.firstOrNull { it.tabId == tabId }?.url?.takeIf { it.isNotBlank() }

    private fun persistTabMedia(tabId: String, observation: com.hyperdm.media.MediaObservation) {
        val url = observation.url
        if (url.isBlank()) return
        val title = tabManager.entries.value.firstOrNull { it.tabId == tabId }?.title
            ?.takeIf { it.isNotBlank() }
            ?: com.hyperdm.core.network.UrlRedaction.hostLabel(url).ifBlank { "Media" }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                tabMediaCache.put(
                    com.hyperdm.storage.tabs.CachedTabMedia(
                        id = "$tabId:${url.hashCode()}",
                        tabId = tabId,
                        url = url,
                        title = title,
                        mimeType = observation.contentType,
                        qualityLabel = null,
                        referrer = pageUrlFor(tabId),
                    ),
                )
                // The restored snapshot is now stale: the next refresh must re-read Room so the
                // new row (and its badge count) is visible instead of the previous hydration.
                hydratedMediaCache.remove(tabId)
            } catch (cancellation: kotlinx.coroutines.CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                // Cache writes are best effort; the failure payload is never logged.
            }
        }
    }

    /**
     * Wave 2 (part B): mirrors a resolved HLS/DASH manifest into the Room-backed per-tab cache
     * so an evicted tab keeps its renditions, tracks and size estimate.
     *
     * Best effort: a failed write never interrupts enrichment, and nothing here logs the
     * manifest, variant or track URLs. [com.hyperdm.storage.tabs.CachedTabMedia] redacts its
     * own toString().
     */
    private fun persistEnrichedTabMedia(
        tabId: String,
        candidate: com.hyperdm.media.MediaCandidate,
        enriched: com.hyperdm.media.manifest.EnrichedManifest,
    ) {
        val url = candidate.url
        if (url.isBlank()) return
        val title = tabManager.entries.value.firstOrNull { it.tabId == tabId }?.title
            ?.takeIf { it.isNotBlank() }
            ?: com.hyperdm.core.network.UrlRedaction.hostLabel(url).ifBlank { "Media" }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                tabMediaCache.put(
                    com.hyperdm.storage.tabs.CachedTabMedia(
                        id = "$tabId:${url.hashCode()}",
                        tabId = tabId,
                        url = url,
                        title = title,
                        mimeType = candidate.contentType,
                        qualityLabel = null,
                        referrer = pageUrlFor(tabId),
                        variants = enriched.variants.mapIndexed { index, variant ->
                            com.hyperdm.storage.tabs.CachedTabMediaVariant(
                                url = variant.url + "#r" + index,
                                resolution = variant.resolution,
                                codecs = variant.codecs,
                                bandwidth = variant.bandwidth,
                                width = variant.width,
                                height = variant.height,
                            )
                        },
                        tracks = enriched.tracks.map { track ->
                            com.hyperdm.storage.tabs.CachedTabMediaTrack(
                                url = track.url,
                                kind = track.kind,
                                label = track.label,
                                language = track.language,
                            )
                        },
                        durationMs = enriched.durationMs,
                        estimatedSizeBytes = enriched.estimatedSizeBytes,
                        segmentCount = enriched.segmentCount,
                    ),
                )
                // Drop the pre-enrichment snapshot so a later hydrate picks up the renditions,
                // tracks and size estimate that were just written.
                hydratedMediaCache.remove(tabId)
            } catch (cancellation: kotlinx.coroutines.CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                // Cache writes are best effort; the failure payload is never logged.
            }
        }
    }

    /**
     * Wave 2 (part B): restores the per-tab media from Room when the tab's live catalog was
     * evicted or its renderer was recycled.
     *
     * The restored rows are mapped to [com.hyperdm.downloads.sheet.SheetCandidate]s so an
     * evicted background tab still fills the sheet and the badge without reloading the page.
     * Nothing here logs a URL, cookie or token.
     */
    private fun hydrateTabMediaIfEvicted(tabId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val live = catalogs.active(tabId)?.candidates?.value
                if (!live.isNullOrEmpty()) {
                    hydratedMediaCache.remove(tabId)
                    publishCachedMediaCount(tabId, 0)
                    return@launch
                }
                val known = hydratedMediaCache[tabId]
                if (known != null) {
                    publishCachedMediaCount(tabId, known.size)
                    withContext(Dispatchers.Main) {
                        if (tabManager.selected.value?.tabId == tabId) {
                            refreshSheet(scheduleRanking = false)
                        }
                    }
                    return@launch
                }
                val cached = tabMediaCache.getForTab(tabId)
                val mapped = cached.map { item ->
                    com.hyperdm.downloads.sheet.SheetCandidate(
                        id = item.id,
                        url = item.url,
                        sourceType = when {
                            item.mimeType?.contains("mpegurl", ignoreCase = true) == true ||
                                item.url.contains(".m3u8", ignoreCase = true) ->
                                com.hyperdm.downloads.sheet.SheetSourceType.HLS
                            item.mimeType?.contains("dash", ignoreCase = true) == true ||
                                item.url.contains(".mpd", ignoreCase = true) ->
                                com.hyperdm.downloads.sheet.SheetSourceType.DASH
                            else -> com.hyperdm.downloads.sheet.SheetSourceType.DIRECT
                        },
                        confirmed = true,
                        tabId = item.tabId,
                        documentId = null,
                        contentType = item.mimeType,
                        contentLength = null,
                        durationMs = null,
                        displayName = item.title,
                        pageTitle = item.title,
                        variants = item.variants.map { variant ->
                            com.hyperdm.downloads.sheet.SheetVariant(
                                url = variant.url,
                                resolution = variant.resolution,
                                codecs = variant.codecs,
                                bandwidth = variant.bandwidth,
                                width = variant.width,
                                height = variant.height,
                            )
                        },
                        tracks = item.tracks.map { track ->
                            com.hyperdm.downloads.sheet.SheetTrack(
                                url = track.url,
                                kind = track.kind,
                                label = track.label,
                                language = track.language,
                            )
                        },
                        durationMs = item.durationMs,
                        estimatedSizeBytes = item.estimatedSizeBytes,
                        segmentCount = item.segmentCount,
                    )
                }
                hydratedMediaCache[tabId] = mapped
                publishCachedMediaCount(tabId, mapped.size)
                withContext(Dispatchers.Main) {
                    if (tabManager.selected.value?.tabId == tabId) {
                        refreshSheet(scheduleRanking = false)
                    }
                }
            } catch (cancellation: kotlinx.coroutines.CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                // Hydration is best effort; never surface or log cached media URLs.
            }
        }
    }

    private fun publishCachedMediaCount(tabId: String, count: Int) {
        if (tabManager.selected.value?.tabId == tabId) _cachedMediaCount.value = count
    }

    /** Drops the Room-backed media rows of tabs that no longer exist. */
    private suspend fun deleteCachedMedia(tabIds: Collection<String>) {
        if (tabIds.isEmpty()) return
        withContext(Dispatchers.IO) {
            tabIds.forEach { id ->
                try {
                    tabMediaCache.deleteForTab(id)
                } catch (cancellation: kotlinx.coroutines.CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    // Best effort: a failed delete must not block closing the tab.
                }
                hydratedMediaCache.remove(id)
            }
        }
    }

    // ------------------------------------------------------------------------------- tabs

    /** Opens a new tab for [url] next to the current tab and selects it. */
    fun openUrl(url: String) {
        viewModelScope.launch {
            val parent = tabManager.selected.value?.tabId
            // A URL entered by the user is what they want to see: switch to the new tab.
            tabManager.openTab(url, afterTabId = parent)?.let { tabManager.select(it) }
        }
    }

    // ------------------------------------------------------------------ address & search

    /**
     * Updates the address-bar suggestion list for [query]. Local history/bookmark matches
     * publish immediately; remote engine suggestions arrive after a short debounce when the
     * active profile has auto-suggest enabled.
     */
    fun onAddressQueryChanged(query: String) {
        addressQuery = query
        lastRemoteSuggestions = emptyList()
        suggestJob?.cancel()
        val settings = currentSearchSettings()
        _addressSuggestions.value = suggestionEngine.suggestions(
            query = query,
            settings = settings,
            index = localIndex,
        )
        val trimmed = query.trim()
        if (!settings.autoSuggest || trimmed.length < MIN_AUTO_SUGGEST_CHARS) return
        val profile = activeSearchProfile.value
        val engineId = settings.engineId
        // A repeated or backspaced query is answered from the cache without a new request.
        cachedRemoteSuggestions(engineId, trimmed)?.let { cached ->
            lastRemoteSuggestions = cached
            _addressSuggestions.value = suggestionEngine.suggestions(
                query = query,
                settings = settings,
                index = localIndex,
                remoteSuggestions = cached,
            )
            return
        }
        suggestJob = viewModelScope.launch {
            delay(REMOTE_SUGGEST_DEBOUNCE_MS)
            val remote = suggestClient.suggest(engineId, trimmed)
            if (addressQuery != query || activeSearchProfile.value != profile) return@launch
            val latest = currentSearchSettings()
            if (!latest.autoSuggest || latest.engineId != engineId) return@launch
            cacheRemoteSuggestions(engineId, trimmed, remote)
            lastRemoteSuggestions = remote
            _addressSuggestions.value = suggestionEngine.suggestions(
                query = query,
                settings = latest,
                index = localIndex,
                remoteSuggestions = remote,
            )
        }
    }

    /** Loads history and bookmarks off the main thread for address-bar suggestions. */
    fun refreshLocalSuggestions() {
        viewModelScope.launch {
            // Suspend variants: the Room adapters query without blocking a thread. The
            // Dispatchers.IO context is kept so a fake that only implements the blocking
            // methods still never touches disk on Main.
            val (history, bookmarks) = withContext(Dispatchers.IO) {
                val loadedHistory = runCatching { historyPersistence.loadAllSuspend() }
                    .getOrDefault(emptyList())
                val loadedBookmarks = runCatching { bookmarkPersistence.loadAllSuspend() }
                    .getOrDefault(emptyList())
                loadedHistory to loadedBookmarks
            }
            localIndex = LocalSuggestionIndex.from(history, bookmarks)
            _addressSuggestions.value = suggestionEngine.suggestions(
                query = addressQuery,
                settings = currentSearchSettings(),
                index = localIndex,
                remoteSuggestions = lastRemoteSuggestions,
            )
        }
    }

    /** Clears editing state after the address bar submits or loses focus. */
    fun clearAddressSuggestions() {
        addressQuery = ""
        lastRemoteSuggestions = emptyList()
        suggestJob?.cancel()
        _addressSuggestions.value = emptyList()
    }

    /** Resolves address-bar text into a URL or engine search and opens it in a new tab. */
    fun submitAddress(input: String) {
        val settings = currentSearchSettings()
        when (val resolved = addressResolver.resolve(input, settings.engineId)) {
            is ResolvedAddress.Url -> openUrl(resolved.url)
            is ResolvedAddress.Search -> openUrl(resolved.url)
            null -> Unit
        }
        clearAddressSuggestions()
    }

    /** Opens the page or runs the search attached to a suggestion row. */
    fun applySuggestion(suggestion: AddressSuggestion) {
        when (val action = suggestion.action) {
            is SuggestionAction.OpenUrl -> openUrl(action.url)
            is SuggestionAction.Search -> openUrl(
                SearchEngineCatalog.searchUrl(action.engineId, action.query),
            )
        }
        clearAddressSuggestions()
    }

    /** Switches the active profile's search engine and refreshes suggestions in place. */
    fun selectSearchEngine(engineId: String) {
        val profile = activeSearchProfile.value
        viewModelScope.launch {
            searchPrefsEditor.setEngine(profile, engineId)
            if (addressQuery.isNotBlank()) {
                _addressSuggestions.value = suggestionEngine.suggestions(
                    query = addressQuery,
                    settings = currentSearchSettings(),
                    index = localIndex,
                    remoteSuggestions = lastRemoteSuggestions,
                )
            }
        }
    }

    private fun currentSearchSettings() =
        searchPreferences.value.forProfile(activeSearchProfile.value)

    /** Opens [count] copies of [url] in one burst (used by the debug stress harness). */
    suspend fun openBurst(urls: List<String>): OpenResult = tabManager.openTabs(urls)

    /** Fire-and-forget wrapper for UI callbacks that cannot suspend. */
    fun openBurstFromUi(urls: List<String>) {
        viewModelScope.launch { openBurst(urls) }
    }

    fun openTabHere(url: String, privateTab: Boolean = false) {
        viewModelScope.launch {
            tabManager.openTab(url, if (privateTab) PrivacyMode.PRIVATE else PrivacyMode.NORMAL)
        }
    }

    /**
     * Duplicates the selected tab into a new one next to it with the same URL and privacy mode.
     *
     * [desktopMode] is the clone dialog's desktop/mobile choice: true or false pins the new
     * tab's viewport; null follows the per-site/global preference like the original tab.
     */
    fun cloneSelectedTab(desktopMode: Boolean? = null) {
        viewModelScope.launch {
            val current = tabManager.selected.value ?: return@launch
            val cloneId = tabManager.openTab(
                url = current.url,
                privacyMode = current.privacyMode,
                afterTabId = current.tabId,
                desktopMode = desktopMode,
            ) ?: return@launch
            tabManager.select(cloneId)
        }
    }

    /** Opens a blank tab (the start page) and selects it — Home and the New tab actions. */
    fun newTab(privateTab: Boolean = false) {
        viewModelScope.launch {
            val mode = if (privateTab) PrivacyMode.PRIVATE else PrivacyMode.NORMAL
            val parent = tabManager.selected.value?.tabId
            val tabId = tabManager.openTab("", mode, afterTabId = parent) ?: return@launch
            tabManager.select(tabId)
        }
    }

    /** Home toolbar action: a fresh start-page tab. */
    fun goHome() = newTab(privateTab = false)

    fun selectTab(tabId: String) {
        viewModelScope.launch { tabManager.select(tabId) }
    }

    /** Address-bar swipe: selects the next/previous tab, wrapping around the strip. */
    fun swipeTab(direction: TabSwipeDirection) {
        val target = adjacentTabId(tabs.value, selectedTab.value?.tabId, direction) ?: return
        selectTab(target)
    }

    fun closeTab(tabId: String) {
        viewModelScope.launch {
            tabManager.closeTabs(listOf(tabId))
            deleteCachedMedia(listOf(tabId))
        }
    }

    fun closeTabs(tabIds: Collection<String>) {
        if (tabIds.isEmpty()) return
        val ids = tabIds.toList()
        viewModelScope.launch {
            tabManager.closeTabs(ids)
            deleteCachedMedia(ids)
        }
    }

    fun closeAllTabs() {
        viewModelScope.launch {
            // Capture the ids before closing: the entries flow is empty afterwards.
            val ids = tabManager.entries.value.map { it.tabId }
            tabManager.closeAll()
            deleteCachedMedia(ids)
        }
    }

    /** Restores the last closed tab batch (Undo snackbar action). */
    fun undoCloseTabs() {
        viewModelScope.launch { tabManager.undoLastClose() }
    }

    /** Restores one recently closed tab by id and selects it. */
    fun restoreClosedTab(tabId: String) {
        viewModelScope.launch { tabManager.restoreClosed(tabId) }
    }

    fun clearRecentlyClosed() {
        tabManager.clearRecentlyClosed()
    }

    fun retryTab(tabId: String) {
        viewModelScope.launch { tabManager.retry(tabId) }
    }

    /** Reloads each tab in [tabIds] (multi-select refresh in the tab drawer). */
    fun reloadTabs(tabIds: Collection<String>) {
        if (tabIds.isEmpty()) return
        val ids = tabIds.toList()
        viewModelScope.launch { ids.forEach { tabManager.reload(it) } }
    }

    /** Mutes or unmutes one tab's audio. */
    fun setTabMuted(tabId: String, muted: Boolean) {
        viewModelScope.launch { tabManager.setMuted(tabId, muted) }
    }

    /** Toggles the selected tab's mute state. */
    fun toggleSelectedTabMuted() {
        val tab = tabManager.selected.value ?: return
        setTabMuted(tab.tabId, !tab.muted)
    }

    /** Copies every non-blank open tab URL to the clipboard, one per line. */
    fun copyAllTabLinks() {
        val text = tabLinksText(tabManager.entries.value)
        if (text.isEmpty()) return
        val clipboard = getApplication<Application>()
            .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("tab links", text))
        Toast.makeText(getApplication(), R.string.browser_all_tab_links_copied, Toast.LENGTH_SHORT)
            .show()
    }

    /**
     * Toggles the desktop/mobile override for the selected tab's site and reloads the page so
     * the new viewport and user agent take effect.
     */
    fun toggleSiteDesktopMode() {
        val url = selectedTab.value?.url?.takeIf { it.isNotBlank() } ?: return
        val siteKey = siteKeyForUrl(url) ?: return
        val prefs = browserPreferences.current()
        val tabOverride = selectedTab.value?.desktopMode
        val currentDesktop = resolveDesktopMode(url, prefs, tabOverride)
        viewModelScope.launch {
            browserPreferencesEditor.setSiteDesktopMode(siteKey, !currentDesktop)
            selectedEngine.value?.session?.loadUrl(url)
        }
    }

    /** True when the selected page's site currently resolves to desktop mode. */
    fun isCurrentSiteDesktop(): Boolean {
        val tab = selectedTab.value ?: return false
        val url = tab.url.takeIf { it.isNotBlank() } ?: return false
        return resolveDesktopMode(url, browserPreferences.current(), tab.desktopMode)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val findResults: StateFlow<com.hyperdm.browser.tabs.FindInPageState> = _selectedEngine
        .flatMapLatest { engine ->
            engine?.session?.findResults ?: flowOf(com.hyperdm.browser.tabs.FindInPageState())
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, com.hyperdm.browser.tabs.FindInPageState())

    fun findInPage(query: String) {
        _selectedEngine.value?.session?.findInPage(query)
    }

    fun findNext() {
        _selectedEngine.value?.session?.findNext()
    }

    fun findPrevious() {
        _selectedEngine.value?.session?.findPrevious()
    }

    fun clearFind() {
        _selectedEngine.value?.session?.clearFind()
    }

    fun isCurrentSiteDarkMode(url: String): Boolean {
        if (url.isBlank()) return false
        val site = SiteKey(DefaultSiteKeyProvider.siteKey(url))
        return siteControls.stateFor(site).darkModeEnabled
    }

    fun toggleSiteDarkMode(): Boolean {
        val url = _selectedEngine.value?.session?.state?.value?.url.orEmpty()
        if (url.isBlank()) return false
        val site = SiteKey(DefaultSiteKeyProvider.siteKey(url))
        val next = !siteControls.stateFor(site).darkModeEnabled
        siteControls.setDarkMode(site, next)
        com.hyperdm.browser.protection.BrowserExtensionPort.setSiteDarkMode(site, next)
        return next
    }

    fun isCurrentSiteJavascriptEnabled(url: String): Boolean {
        if (url.isBlank()) return true
        val site = SiteKey(DefaultSiteKeyProvider.siteKey(url))
        return siteControls.stateFor(site).javascript == com.hyperdm.browser.manage.JavascriptPolicy.ENABLED
    }

    fun toggleSiteJavascript(): Boolean {
        val engine = _selectedEngine.value ?: return true
        val url = engine.session.state.value.url
        if (url.isBlank()) return true
        val site = SiteKey(DefaultSiteKeyProvider.siteKey(url))
        val currentlyEnabled = siteControls.stateFor(site).javascript == com.hyperdm.browser.manage.JavascriptPolicy.ENABLED
        val nextEnabled = !currentlyEnabled
        val nextPolicy = if (nextEnabled) {
            com.hyperdm.browser.manage.JavascriptPolicy.ENABLED
        } else {
            com.hyperdm.browser.manage.JavascriptPolicy.DISABLED
        }
        siteControls.setJavascript(site, nextPolicy)
        engine.session.setJavascriptEnabled(nextEnabled)
        engine.session.reload()
        return nextEnabled
    }

    fun isCurrentSiteForceContextMenu(url: String): Boolean {
        if (url.isBlank()) return false
        val site = SiteKey(DefaultSiteKeyProvider.siteKey(url))
        return siteControls.stateFor(site).forceContextMenu
    }

    fun toggleSiteForceContextMenu(): Boolean {
        val url = _selectedEngine.value?.session?.state?.value?.url.orEmpty()
        if (url.isBlank()) return false
        val site = SiteKey(DefaultSiteKeyProvider.siteKey(url))
        val next = !siteControls.stateFor(site).forceContextMenu
        siteControls.setForceContextMenu(site, next)
        com.hyperdm.browser.protection.BrowserExtensionPort.setForceContextMenu(site, next)
        return next
    }

    fun forceVideoFullscreen() {
        val url = _selectedEngine.value?.session?.state?.value?.url.orEmpty()
        if (url.isBlank()) return
        val site = SiteKey(DefaultSiteKeyProvider.siteKey(url))
        com.hyperdm.browser.protection.BrowserExtensionPort.forceVideoFullscreen(site)
    }

    fun importCookiesForCurrentSite(rawPayload: String): Int {
        val url = _selectedEngine.value?.session?.state?.value?.url.orEmpty()
        if (url.isBlank() || rawPayload.isBlank()) return 0
        val site = SiteKey(DefaultSiteKeyProvider.siteKey(url))
        val pairs = rawPayload.lineSequence()
            .flatMap { line ->
                val trimmed = line.trim()
                when {
                    trimmed.isEmpty() || trimmed.startsWith("#") -> emptySequence()
                    '\t' in trimmed -> {
                        val cols = trimmed.split('\t')
                        if (cols.size >= 7 && cols[5].isNotBlank()) sequenceOf("${cols[5]}=${cols[6]}")
                        else emptySequence()
                    }
                    else -> trimmed.split(';').asSequence().map { it.trim() }
                }
            }
            .filter { '=' in it && it.substringBefore('=').isNotBlank() }
            .toList()
        if (pairs.isEmpty()) return 0
        com.hyperdm.browser.protection.BrowserExtensionPort.importCookies(site, pairs.joinToString("; "))
        return pairs.size
    }

    fun addBookmarkForCurrentTab(folder: String) {
        val tab = selectedTab.value ?: return
        val url = tab.url.takeIf { it.isNotBlank() } ?: return
        val now = System.currentTimeMillis()
        val label = com.hyperdm.core.network.UrlRedaction.hostLabel(url)
        val title = tab.title.ifBlank { label }
        val bookmark = com.hyperdm.browser.manage.Bookmark(
            id = "${tab.tabId}:${url.hashCode()}",
            tabId = tab.tabId,
            title = if (folder.isNotBlank()) "[$folder] $title" else title,
            urlLabel = label,
            savedAtEpochMs = now,
            sourceUrl = url,
        )
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { bookmarkPersistence.upsert(bookmark) }
        }
    }

    fun bookmarkAllTabs(folder: String): Int {
        val openTabs = tabs.value.filter { it.url.isNotBlank() }
        if (openTabs.isEmpty()) return 0
        val now = System.currentTimeMillis()
        viewModelScope.launch(Dispatchers.IO) {
            openTabs.forEach { tab ->
                val label = com.hyperdm.core.network.UrlRedaction.hostLabel(tab.url)
                val title = tab.title.ifBlank { label }
                val bookmark = com.hyperdm.browser.manage.Bookmark(
                    id = "${tab.tabId}:${tab.url.hashCode()}",
                    tabId = tab.tabId,
                    title = if (folder.isNotBlank()) "[$folder] $title" else title,
                    urlLabel = label,
                    savedAtEpochMs = now,
                    sourceUrl = tab.url,
                )
                runCatching { bookmarkPersistence.upsert(bookmark) }
            }
        }
        return openTabs.size
    }

    fun isCustomDnsEnabled(): Boolean =
        privacy.dnsConfiguration().preset != com.hyperdm.browser.security.DnsPreset.SYSTEM

    fun saveCustomDns(enabled: Boolean, ipv4: String, ipv6: String) {
        val config = when {
            !enabled -> com.hyperdm.browser.security.DnsConfiguration(
                com.hyperdm.browser.security.DnsPreset.SYSTEM,
            )
            ipv4.startsWith("https://", ignoreCase = true) ->
                com.hyperdm.browser.security.DnsConfiguration(
                    com.hyperdm.browser.security.DnsPreset.CUSTOM,
                    ipv4,
                )
            else -> com.hyperdm.browser.security.DnsConfiguration(
                com.hyperdm.browser.security.DnsPreset.CLOUDFLARE,
            )
        }
        privacy.setDns(config)
    }

    /** Loads one entry from the Back long-press URL stack in the selected tab. */
    fun goToHistoryUrl(url: String) {
        if (url.isBlank()) return
        selectedEngine.value?.session?.loadUrl(url)
    }

    /** Memory pressure entry point: releases renderers of every tab except the selected one. */
    fun releaseInactiveTabs() {
        viewModelScope.launch { tabManager.suspendInactive() }
    }

    fun goBack() = selectedEngine.value?.goBack()
    fun goForward() = selectedEngine.value?.goForward()
    fun reload() = selectedEngine.value?.reload()
    fun stopLoading() = selectedEngine.value?.stop()

    // ---------------------------------------------------------------- Cloudflare helper

    private val _cloudflareFix = MutableStateFlow(CloudflareFixState())

    /** Bounded "Fix Cloudflare issue" back-off state for the browser overflow menu (2.1.24). */
    val cloudflareFix: StateFlow<CloudflareFixState> = _cloudflareFix.asStateFlow()
    private var cloudflareRetryState = CloudflareRetryState()
    private var cloudflareJob: Job? = null

    /**
     * User-requested "Fix Cloudflare issue": reloads the page after the helper's bounded back-off
     * (5 s, 10 s, 20 s, capped at 60 s total). It never solves or bypasses the challenge; the user
     * still completes any interactive check in the page.
     */
    fun fixCloudflare(title: String, url: String) {
        cloudflareJob?.cancel()
        when (
            val decision = CloudflareHelper.decide(
                CloudflarePageInput(title, url),
                cloudflareRetryState,
            )
        ) {
            is CloudflareDecision.WaitThenReload -> {
                cloudflareRetryState = decision.nextState
                val delayMs = decision.delayMs
                _cloudflareFix.value = CloudflareFixState(
                    waiting = true,
                    secondsRemaining = ((delayMs + 999L) / 1000L).toInt(),
                )
                cloudflareJob = viewModelScope.launch {
                    var remaining = delayMs
                    while (remaining > 0L) {
                        _cloudflareFix.value = CloudflareFixState(
                            waiting = true,
                            secondsRemaining = ((remaining + 999L) / 1000L).toInt(),
                        )
                        val step = minOf(1_000L, remaining)
                        delay(step)
                        remaining -= step
                    }
                    _cloudflareFix.value = CloudflareFixState(waiting = false)
                    reload()
                }
            }
            is CloudflareDecision.Stop -> {
                cloudflareRetryState = decision.state
                _cloudflareFix.value = CloudflareFixState(giveUp = true)
            }
            is CloudflareDecision.NoAction -> {
                cloudflareRetryState = CloudflareRetryState()
                _cloudflareFix.value = CloudflareFixState(notDetected = true)
            }
        }
    }

    /** Clears back-off progress once the selected page is no longer a Cloudflare check. */
    fun resetCloudflareFixIfNormal(title: String, url: String) {
        if (!CloudflareHelper.isCloudflareChallenge(CloudflarePageInput(title, url))) {
            cloudflareJob?.cancel()
            cloudflareRetryState = CloudflareRetryState()
            if (_cloudflareFix.value != CloudflareFixState()) {
                _cloudflareFix.value = CloudflareFixState()
            }
        }
    }

    // ---------------------------------------------------------------------------- downloads

    fun openSheet() {
        _sheetOpen.value = true
        // Wave 2 (part B): the sheet may open on a tab whose catalog was evicted.
        tabManager.selected.value?.tabId?.let { hydrateTabMediaIfEvicted(it) }
    }

    fun closeSheet() = hideSheet()

    /** Closes the sheet and drops the long-pressed URL that belonged to this presentation. */
    private fun hideSheet() {
        _sheetOpen.value = false
        if (contextSheetGroup != null) {
            contextSheetGroup = null
            refreshSheet(scheduleRanking = false)
        }
    }

    // ------------------------------------------------------------------------ context menu

    /** Closes the long-press menu for the selected tab. */
    fun dismissContextMenu() {
        _selectedEngine.value?.session?.dismissContextMenu()
    }

    /**
     * Dispatches one context-menu row and closes the menu.
     *
     * Rows are identified by their stable [ContextMenuAction.id]; the URI travels with the
     * action and is never logged, written to a diagnostic or included in a crash report.
     */
    fun performContextMenuAction(action: ContextMenuAction) {
        dismissContextMenu()
        when (action.id) {
            ContextMenuActionId.DOWNLOAD -> openOrSkipDownload(action.uri, EditorLaunch.WEBSITE)
            ContextMenuActionId.DOWNLOAD_IMAGE -> openOrSkipDownload(action.uri, EditorLaunch.IMAGE)
            ContextMenuActionId.OPEN_IN_EDITOR -> openLinkEditor(action.uri)
            ContextMenuActionId.OPEN_IN_NEW_TAB -> openContextUri(action.uri, select = true)
            ContextMenuActionId.OPEN_IN_BACKGROUND_TAB -> openContextUri(action.uri, select = false)
            ContextMenuActionId.OPEN_IN_INCOGNITO_TAB -> openContextUri(
                action.uri,
                select = true,
                forcePrivate = true,
            )
            ContextMenuActionId.COPY_LINK -> copyContextUri(action.uri)
            ContextMenuActionId.SHARE_LINK -> shareContextUri(action.uri)
            ContextMenuActionId.PREVIEW -> _contextPreview.value = previewSourceForUrl(action.uri)
        }
    }

    /** Closes the context-menu media preview. */
    fun closeContextPreview() {
        _contextPreview.value = null
    }

    fun setCaptureSettings(settings: MediaCaptureSettings) {
        if (!settings.filter.isValid) return
        _captureSettings.value = settings.copy(
            skippedExtensions = settings.skippedExtensions.map { it.trim().lowercase().removePrefix(".") }.filter { it.isNotEmpty() }.toSet(),
            skippedContentTypes = settings.skippedContentTypes.map { it.trim().lowercase().removeSuffix("*").removeSuffix("/") }.filter { it.isNotEmpty() }.toSet(),
        )
        capturePreferences.write(_captureSettings.value)
        browser.setCaptureEnabled(_captureSettings.value.captureEnabled)
        browser.setSnifferSkip(
            _captureSettings.value.skippedExtensions,
            _captureSettings.value.skippedContentTypes,
        )
        catalogs.configureSkip(_captureSettings.value.snifferSkip())
        refreshSheet(scheduleRanking = false)
    }

    /** Toggles global audio/video sniffing from the browser 3-dot menu and persists the choice. */
    fun toggleCaptureAudioVideo(): Boolean {
        val next = !_captureSettings.value.captureEnabled
        _captureSettings.value = _captureSettings.value.copy(captureEnabled = next)
        capturePreferences.write(_captureSettings.value)
        browser.setCaptureEnabled(next)
        if (next) {
            browser.rescanActiveMedia()
            refreshSheet(scheduleRanking = false)
        }
        return next
    }

    fun isSiteCapturePaused(url: String): Boolean {
        if (url.isBlank()) return false
        val host = DefaultSiteKeyProvider.siteKey(url).lowercase().removeSuffix(".")
        return host.isNotEmpty() && host in _captureSettings.value.pausedCaptureHosts
    }

    fun toggleSiteCapturePaused(): Boolean {
        val url = _selectedEngine.value?.session?.state?.value?.url.orEmpty()
        if (url.isBlank()) return false
        val host = DefaultSiteKeyProvider.siteKey(url).lowercase().removeSuffix(".")
        if (host.isEmpty()) return false
        val current = _captureSettings.value.pausedCaptureHosts
        val paused = host !in current
        val nextHosts = if (paused) current + host else current - host
        _captureSettings.value = _captureSettings.value.copy(pausedCaptureHosts = nextHosts)
        capturePreferences.write(_captureSettings.value)
        if (!paused && _captureSettings.value.captureEnabled) {
            browser.rescanActiveMedia()
            refreshSheet(scheduleRanking = false)
        }
        return paused
    }

    fun searchCaptures(query: String) {
        _captureSearch.value = query.take(200)
        refreshSheet(scheduleRanking = false)
    }

    /**
     * Opens the native download sheet with [url] as one more candidate.
     *
     * Nothing is enqueued here: the sheet still requires its Download action, which snapshots
     * the destination and runs the ordinary transfer validation.
     */
    private fun openDownloadSheetFor(url: String, contentType: String? = null) {
        if (url.isBlank()) return
        contextSheetGroup = contextSheetGroupFor(url, contentType)
        _sheetOpen.value = true
        // The long-pressed row is not ranked: only the page's own catalog is.
        refreshSheet(scheduleRanking = false)
    }

    /**
     * Skip-editor gate (2.9.8): when the matching option is on, queue the link at once and show
     * a short toast; when silent mode is on, no toast is shown. Otherwise open the editor sheet.
     */
    private fun openOrSkipDownload(url: String, launch: EditorLaunch) {
        if (url.isBlank()) return
        val prefs = transferPreferences.current()
        if (EditorSkipPolicy.shouldSkip(prefs, launch)) {
            val contentType = if (launch == EditorLaunch.IMAGE) "image/*" else null
            val group = contextSheetGroupFor(url, contentType)
            val quality = group.qualities.firstOrNull() ?: return
            val job = buildDownloadJob(
                group = group,
                quality = quality,
                state = DownloadState.QUEUED,
                sheetModel = sheetModel,
                destinationStore = destinationStore,
                referrer = selectedEngine.value?.session?.state?.value?.url,
            )
            val app = getApplication<Application>()
            viewModelScope.launch {
                val queued = runCatching {
                    queue.enqueue(job)
                    DownloadForegroundService.start(app)
                    true
                }.getOrDefault(false)
                if (!EditorSkipPolicy.isSilent(prefs, launch)) {
                    val messageRes = when (launch) {
                        EditorLaunch.WEBSITE -> R.string.skip_toast_website
                        EditorLaunch.IMAGE -> R.string.skip_toast_image
                        EditorLaunch.CAPTURED_LIST -> R.string.skip_toast_captured
                    }
                    val message = if (queued) {
                        app.getString(messageRes, job.fileName)
                    } else {
                        app.getString(R.string.downloads_add_failed)
                    }
                    Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            openDownloadSheetFor(url, if (launch == EditorLaunch.IMAGE) "image/*" else null)
        }
    }

    /** Opens the shared add-link editor with the browser origin and tab/document attribution. */
    private fun openLinkEditor(url: String) {
        if (url.isBlank()) return
        val tabId = tabManager.selected.value?.tabId
        val origin = if (contextMenuTarget.value?.kind == com.hyperdm.browser.context.ContextMenuTargetKind.IMAGE) {
            com.hyperdm.app.features.downloadeditor.DownloadEditorOrigin.IMAGE
        } else {
            com.hyperdm.app.features.downloadeditor.DownloadEditorOrigin.BROWSER
        }
        _editorRequests.tryEmit(
            BrowserEditorRequest(url, origin, tabId, tabId?.let { lastDocumentByTab[it] }),
        )
    }

    /**
     * The long-pressed URL as its own sheet row.
     *
     * It is built as a group rather than fed through the catalog so the pressed URL is exactly
     * the row's quality - a page candidate with a similar filename can never be merged into it
     * and downloaded instead.
     */
    private fun contextSheetGroupFor(url: String, contentType: String?): VideoGroup {
        val tab = tabManager.selected.value
        val host = com.hyperdm.core.network.UrlRedaction.hostLabel(url)
        val name = url.substringBefore('#').substringBefore('?')
            .substringAfterLast('/').takeIf { it.isNotBlank() }
        return VideoGroup(
            id = "context:" + Integer.toHexString(url.hashCode()),
            displayName = name,
            hostLabel = host,
            isMain = true,
            sourceType = SheetSourceType.DIRECT,
            durationMs = null,
            contentLength = null,
            availability = SheetAvailability.AVAILABLE,
            sessionRequirement = SheetSessionRequirement.UNKNOWN,
            qualities = listOf(
                QualityOption(
                    id = "context-q:" + Integer.toHexString(url.hashCode()),
                    label = host,
                    url = url,
                    contentType = contentType,
                    sourceType = SheetSourceType.DIRECT,
                    sessionRequirement = SheetSessionRequirement.UNKNOWN,
                    availability = SheetAvailability.AVAILABLE,
                ),
            ),
            tracks = emptyList(),
            candidateIds = emptyList(),
            tabId = tab?.tabId,
            documentId = _selectedEngine.value?.session?.state?.value?.documentId,
        )
    }

    /**
     * Opens [url] in a tab that inherits the current tab's privacy mode.
     *
     * [forcePrivate] is set by the incognito context-menu row: that row always creates a
     * private tab, even from a normal one. A press inside a private tab cannot opt back out.
     */
    private fun openContextUri(url: String, select: Boolean, forcePrivate: Boolean = false) {
        if (url.isBlank()) return
        val privacy = if (forcePrivate || tabManager.selected.value?.privacyMode == PrivacyMode.PRIVATE) {
            PrivacyMode.PRIVATE
        } else {
            PrivacyMode.NORMAL
        }
        viewModelScope.launch {
            val parent = tabManager.selected.value?.tabId
            val tabId = tabManager.openTab(url, privacy, afterTabId = parent) ?: return@launch
            if (select) tabManager.select(tabId)
        }
    }

    private fun copyContextUri(url: String) {
        val clipboard = getApplication<Application>()
            .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("link", url))
        Toast.makeText(getApplication(), R.string.downloads_selection_copied, Toast.LENGTH_SHORT)
            .show()
    }

    private fun shareContextUri(url: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
        }
        val chooser = Intent.createChooser(
            send,
            getApplication<Application>().getString(R.string.sheet_share_chooser),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { getApplication<Application>().startActivity(chooser) }
    }

    /** Adds or removes one Possible link from the bounded batch selection. Sends no request. */
    fun toggleBatchLink(id: String) {
        batchSelection.toggle(id)
        _batchSelected.value = batchSelection.selectedIds
    }

    fun clearBatchLinks() {
        batchSelection.clear()
        _batchSelected.value = emptySet()
    }

    /**
     * Probes the selected Possible links through [prober], which runs at most two probes at a
     * time and skips ineligible (signed/session-bound) URLs. Confirmed rows move into the Ready
     * section when the sheet rebuilds; the selection is cleared afterwards.
     */
    fun confirmBatchLinks() {
        val ids = batchSelection.selectedIds
        if (ids.isEmpty()) return
        batchJob?.cancel()
        batchJob = viewModelScope.launch {
            val tabId = selectedTab.value?.tabId
            val catalog = tabId?.let { catalogs.active(it) }
            if (tabId == null || catalog == null) {
                // Nothing can be probed; do not leave the counter stuck at a non-zero value.
                batchSelection.clear()
                _batchSelected.value = emptySet()
                return@launch
            }
            val base = com.hyperdm.core.network.RequestContext(
                url = "",
                tabId = tabId,
                documentId = selectedEngine.value?.session?.state?.value?.documentId,
            )
            // Selected rows are sheet groups; each group may cover several candidates.
            val candidateIds = _sheetState.value.possibleLinks
                .filter { it.id in ids }
                .flatMap { it.candidateIds }
                .toSet()
            val targets = catalog.candidates.value.filter { it.id in candidateIds && !it.confirmed }
            val prober = proberFor(tabId)
            kotlinx.coroutines.coroutineScope {
                targets.forEach { candidate ->
                    launch { prober.consider(candidate, base.copy(url = candidate.url)) }
                }
            }
            batchSelection.clear()
            _batchSelected.value = emptySet()
            refreshSheet()
        }
    }
    fun dismissVideoReady() { _videoReady.value = false }

    /** Approves the pending hand-off and re-issues navigation to its exact destination. */
    fun approveHandoff() {
        val engine = selectedEngine.value?.session ?: return
        val pending = engine.policy.pendingHandoff.value ?: return
        if (engine.policy.approvePendingHandoff()) {
            viewModelScope.launch { engine.loadUrl(pending.destinationUrl) }
        }
    }

    fun dismissHandoff() = selectedEngine.value?.session?.policy?.dismissPendingHandoff()

    /** Opens the approved popup once: a new tab for a new-tab request, else the current tab. */
    fun approvePopup() {
        val engine = selectedEngine.value?.session ?: return
        val chip = engine.policy.popupApproval.value ?: return
        when (engine.policy.approvePendingPopup()) {
            RequestDisposition.NEW_TAB -> openUrl(chip.destination)
            RequestDisposition.SAME_TAB -> viewModelScope.launch { engine.loadUrl(chip.destination) }
            null -> Unit
        }
    }

    fun dismissPopup() = selectedEngine.value?.session?.policy?.dismissPendingPopup()

    /**
     * Saves an exact popup exception (current site -> pending popup origin) and opens the
     * popup once. The Room-backed write runs off the main thread.
     */
    fun rememberPopup() {
        val engine = selectedEngine.value?.session ?: return
        val chip = engine.policy.popupApproval.value ?: return
        val pageUrl = engine.state.value.url
        approvePopup()
        if (pageUrl.isBlank()) return
        val sourceSite = SiteKey(DefaultSiteKeyProvider.siteKey(pageUrl))
        viewModelScope.launch(Dispatchers.IO) {
            siteControls.savePopupException(sourceSite, chip.destination)
        }
    }

    fun proceedAdNotice() {
        val engine = selectedEngine.value?.session ?: return
        val notice = engine.policy.popupAdNotice.value ?: return
        val destination = notice.destination
        // Never consume the notice for a destination the engine could not load.
        if (destination.isBlank()) return
        when (engine.policy.proceedAdNotice()) {
            RequestDisposition.NEW_TAB -> openUrl(destination)
            RequestDisposition.SAME_TAB -> viewModelScope.launch { engine.loadUrl(destination) }
            null -> Unit
        }
    }

    fun dismissAdNotice() = selectedEngine.value?.session?.policy?.dismissAdNotice()

    /** Grants the held content permission [id]. */
    fun allowPermission(id: Long) {
        _selectedEngine.value?.session?.permissions?.answer(id, allow = true)
        _permissionPrompt.value = null
    }

    /** Denies (dismisses) the held content permission [id]. */
    fun denyPermission(id: Long) {
        _selectedEngine.value?.session?.permissions?.dismiss(id)
        _permissionPrompt.value = null
    }

    // --------------------------------------------------------------------------- protection

    fun openProtectionPanel() { _protectionPanelOpen.value = true }

    fun closeProtectionPanel() { _protectionPanelOpen.value = false }

    /** Temporarily relaxes protection for the selected tab's current site. */
    fun relaxProtection() {
        val engine = _selectedEngine.value ?: return
        val url = engine.session.state.value.url
        if (url.isBlank()) return
        engine.session.protection.relaxForSite(SiteKey(DefaultSiteKeyProvider.siteKey(url)))
    }

    fun undoRelaxation() {
        _selectedEngine.value?.session?.protection?.undoRelaxation()
    }

    /** Re-evaluates expiry so an elapsed relaxation restores the previous level. */
    fun refreshProtection() {
        _selectedEngine.value?.session?.protection?.snapshot()
    }

    val blockAdsEnabled: StateFlow<Boolean> = privacy.state
        .map { it.adBlocking }
        .stateIn(viewModelScope, SharingStarted.Eagerly, privacy.state.value.adBlocking)

    val activeFilterSourceCount: StateFlow<Int> = filters.store.sources
        .map { list -> list.count { it.enabled } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, filters.store.sources.value.count { it.enabled })

    fun isAdblockerDisabledOnSite(url: String): Boolean {
        if (url.isBlank()) return false
        val site = SiteKey(DefaultSiteKeyProvider.siteKey(url))
        val level = siteControls.stateFor(site)?.protectionLevel
        return level == com.hyperdm.browser.protection.ProtectionLevel.RELAXED
    }

    fun toggleBlockAds(): Boolean {
        var nextValue = true
        privacy.update { prefs ->
            nextValue = !prefs.adBlocking
            prefs.copy(adBlocking = nextValue)
        }
        com.hyperdm.browser.protection.BrowserExtensionPort.globalFilteringEnabled = nextValue
        com.hyperdm.browser.protection.BrowserExtensionPort.publishPrivacy()
        return nextValue
    }

    fun toggleDisableAdblockerOnSite(): Boolean {
        val url = _selectedEngine.value?.session?.state?.value?.url.orEmpty()
        if (url.isBlank()) return false
        val site = SiteKey(DefaultSiteKeyProvider.siteKey(url))
        val currentlyDisabled = isAdblockerDisabledOnSite(url)
        val nextLevel = if (currentlyDisabled) {
            com.hyperdm.browser.protection.ProtectionLevel.STANDARD
        } else {
            com.hyperdm.browser.protection.ProtectionLevel.RELAXED
        }
        siteControls.setProtectionLevel(site, nextLevel)
        _selectedEngine.value?.session?.protection?.snapshot()
        return !currentlyDisabled
    }

    fun startHideElementPicker() {
        val url = _selectedEngine.value?.session?.state?.value?.url.orEmpty()
        if (url.isBlank()) return
        com.hyperdm.browser.protection.BrowserExtensionPort.startCosmeticPicker(
            SiteKey(DefaultSiteKeyProvider.siteKey(url)),
        )
    }

    /** Launches the confirmed external destination exactly once. */
    fun confirmExternalLaunch() {
        val url = selectedEngine.value?.session?.policy?.confirmExternalLaunch() ?: return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        runCatching { getApplication<Application>().startActivity(intent) }
            .onFailure {
                Toast.makeText(getApplication(), R.string.browser_no_app_for_link, Toast.LENGTH_SHORT)
                    .show()
            }
    }

    fun dismissExternalLaunch() = selectedEngine.value?.session?.policy?.dismissExternalLaunch()

    fun selectQuality(videoId: String, qualityId: String) {
        _sheetState.value = sheetModel.withSelectedQuality(_sheetState.value, videoId, qualityId)
    }

    /** A download from a private tab that waits for the user's explicit confirmation. */
    data class PendingPrivateDownload(
        val videoId: String,
        val qualityId: String,
        val saveForLater: Boolean,
    )

    private val _pendingPrivateDownload = MutableStateFlow<PendingPrivateDownload?>(null)

    /** Confirmation the UI must show before a private-tab download becomes durable. */
    val pendingPrivateDownload: StateFlow<PendingPrivateDownload?> =
        _pendingPrivateDownload.asStateFlow()

    /** Download the selected quality of a video now (next eligible transfer slot). */
    fun downloadNow(videoId: String) = requestDownload(videoId, saveForLater = false)

    /**
     * Save the selected quality for later. The job is persisted in HELD state and starts only
     * when the user promotes it from the downloads screen.
     */
    fun saveForLater(videoId: String) = requestDownload(videoId, saveForLater = true)

    // enrichments/enrichJobs are per-tab: every tab keeps its own manifest job and entries
    // are pruned when its document changes or the tab closes.

    /**
     * Starts a download, or asks for confirmation first when it comes from a private tab.
     *
     * Ordinary and unknown tabs are always allowed. A private tab's durable download needs a
     * one-time explicit consent ([PendingPrivateDownload]); nothing is enqueued before it.
     */
    private fun requestDownload(videoId: String, saveForLater: Boolean) {
        val group = _sheetState.value.videos.firstOrNull { it.id == videoId } ?: return
        val quality = sheetModel.selectedQuality(_sheetState.value, group)
        val tabId = group.tabId
        if (tabId != null && !downloadGate.durableDownloadAllowed(tabId, consent = null)) {
            _pendingPrivateDownload.value = PendingPrivateDownload(videoId, quality.id, saveForLater)
            return
        }
        submitDownload(group, quality, saveForLater)
    }

    /** Explicit confirmation: mints the one-time consent and starts the waiting download. */
    fun confirmPrivateDownload() {
        val pending = _pendingPrivateDownload.value ?: return
        _pendingPrivateDownload.value = null
        val group = _sheetState.value.videos.firstOrNull { it.id == pending.videoId } ?: return
        val quality = group.qualities.firstOrNull { it.id == pending.qualityId } ?: return
        val tabId = group.tabId ?: return
        // The gate mints and consumes the consent; a revoked private session still refuses.
        val consent = downloadGate.requestExplicitConsent()
        if (!downloadGate.durableDownloadAllowed(tabId, consent)) return
        submitDownload(group, quality, pending.saveForLater)
    }

    /** Declines the private-tab download; nothing was enqueued. */
    fun cancelPrivateDownload() {
        _pendingPrivateDownload.value = null
    }

    private fun submitDownload(group: VideoGroup, quality: QualityOption, saveForLater: Boolean) {
        val job = buildDownloadJob(
            group = group,
            quality = quality,
            state = if (saveForLater) DownloadState.HELD else DownloadState.QUEUED,
            sheetModel = sheetModel,
            destinationStore = destinationStore,
            referrer = selectedEngine.value?.session?.state?.value?.url,
        )
        hideSheet()
        viewModelScope.launch {
            if (saveForLater) {
                queue.saveForLater(job)
            } else {
                queue.enqueue(job)
                DownloadForegroundService.start(getApplication())
            }
        }
    }

    /** Explicit user action: reveal the full media URL for the selected quality. */
    fun revealUrl(videoId: String, qualityId: String) {
        resolveQuality(videoId, qualityId) ?: return
        _revealed.value = if (_revealed.value == (videoId to qualityId)) null else (videoId to qualityId)
    }

    fun clearReveal() { _revealed.value = null }

    /** Resets the sheet: clears quality choices, revealed URLs and possible-link checks. */
    fun resetSheetSelection() {
        _revealed.value = null
        batchSelection.clear()
        _batchSelected.value = emptySet()
        _sheetState.value = sheetModel.withSelectionsCleared(_sheetState.value)
    }

    /** Explicit user action: copy the full media URL to the clipboard. */
    fun copyUrl(videoId: String, qualityId: String) {
        val quality = resolveQuality(videoId, qualityId) ?: return
        val clipboard = getApplication<Application>().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("media url", quality.url))
        Toast.makeText(getApplication(), R.string.browser_media_link_copied, Toast.LENGTH_SHORT)
            .show()
    }

    /**
     * In-memory preview description for the selected quality [qualityId] of [videoId], or null
     * when that quality no longer exists in the sheet.
     *
     * Headers stay empty because GeckoView cookies are not readable from the app. The URL is
     * marked reusable only when it carries no query string: signed links may be single-use, so
     * anything ambiguous is conservatively not previewable.
     */
    fun previewSourceFor(videoId: String, qualityId: String): PreviewSource? {
        val quality = resolveQuality(videoId, qualityId) ?: return null
        return previewSourceForUrl(quality.url)
    }

    /**
     * In-memory preview description for [url], or null when it is not an HTTP(S) URL.
     *
     * Same policy as [previewSourceFor]: cookies are not readable from GeckoView, so headers
     * stay empty, and a URL with a query string is treated as possibly single-use and is not
     * previewable.
     */
    fun previewSourceForUrl(url: String): PreviewSource? {
        if (url.isBlank()) return null
        val parsed = url.toHttpUrlOrNull() ?: return null
        return PreviewSource(
            url = url,
            headers = emptyMap(),
            reusable = parsed.query == null,
        )
    }

    /**
     * Media3 data source for [source], resolved through the injected shared :core HTTP client
     * so redirects and credential scoping match probes and transfers. No cache is attached.
     */
    fun previewDataSourceFactory(source: PreviewSource): DataSource.Factory =
        corePreviewDataSourceFactory(http, source)

    private fun resolveQuality(videoId: String, qualityId: String): QualityOption? {
        val group = _sheetState.value.videos.firstOrNull { it.id == videoId } ?: return null
        return group.qualities.firstOrNull { it.id == qualityId }
    }

    /**
     * Probes the selected tab's unconfirmed candidates with the authorized-context fields we
     * have. Headers and cookies are not readable from GeckoView, so probes run unauthenticated;
     * session-required candidates are skipped by ProbeEligibility.
     */
    private fun scheduleProbe(tabId: String, documentId: String?) {
        probeJobs[tabId]?.cancel()
        probeJobs[tabId] = viewModelScope.launch {
            val catalog = catalogs.active(tabId) ?: return@launch
            val base = com.hyperdm.core.network.RequestContext(
                url = "",
                tabId = tabId,
                documentId = documentId,
            )
            val prober = proberFor(tabId)
            catalog.candidates.value
                .filter { !it.confirmed }
                .take(MAX_PROBES_PER_BATCH)
                .forEach { candidate -> prober.consider(candidate, base.copy(url = candidate.url)) }
            refreshSheet()
        }
    }

    /**
     * Resolves HLS/DASH manifests for the tab's candidates so the sheet can offer their
     * renditions and tracks. Bounded to [MAX_ENRICHMENTS_PER_BATCH], re-run on change; already
     * enriched candidates for the current document are not fetched again. A resolved VOD manifest
     * promotes its catalog candidate to confirmed/available so it leaves Possible links.
     */
    private fun scheduleEnrichment(tabId: String, documentId: String?) {
        // A burst of segment observations must not cancel an in-flight manifest enrichment on
        // every message; the running job loops until no new manifest remains for this document.
        if (!enrichingTabs.add(tabId)) return
        val job = viewModelScope.launch {
            try {
                val catalog = catalogs.active(tabId) ?: return@launch
                var rounds = 0
                while (isActive && rounds < MAX_ENRICHMENT_ROUNDS) {
                    rounds++
                    val pending = catalog.candidates.value
                        .filter { it.sourceType == com.hyperdm.media.SourceType.HLS || it.sourceType == com.hyperdm.media.SourceType.DASH }
                        .filter { candidate ->
                            val stored = enrichments[candidate.id]
                            stored == null || stored.tabId != tabId ||
                                (documentId != null && stored.documentId != documentId)
                        }
                        .take(MAX_ENRICHMENTS_PER_BATCH)
                    if (pending.isEmpty()) break
                    for (candidate in pending) {
                        if (!isActive) return@launch
                        // The referrer must be the enriched tab's own page, not whichever tab
                        // happens to be selected while a background tab is enriched.
                        val pageRef = pageUrlFor(tabId)
                        val context = com.hyperdm.core.network.RequestContext(
                            url = candidate.url,
                            referrer = pageRef,
                            tabId = tabId,
                            documentId = documentId,
                        )
                        val enriched = enricher.enrich(candidate, context) ?: continue
                        // Stale-document cleanup: never apply an enrichment after a navigation.
                        if (catalog.candidates.value.none { current ->
                                current.id == candidate.id &&
                                    (documentId == null || current.documentId == documentId)
                            }
                        ) continue
                        enrichments[candidate.id] = Enrichment(tabId, documentId, enriched)
                        catalog.applyEnrichment(candidate.id, enriched)
                        persistEnrichedTabMedia(tabId, candidate, enriched)
                    }
                    refreshSheet()
                }
            } finally {
                if (enrichJobs[tabId] == coroutineContext[Job]) enrichingTabs.remove(tabId)
            }
        }
        enrichJobs[tabId] = job
    }

    /**
     * Rebuilds the sheet from the selected tab's own catalog. Tab switches therefore keep
     * each tab's media, and one tab's document change never clears another tab's list.
     */
    private fun refreshSheet(scheduleRanking: Boolean = true) {
        val selectedTabId = tabManager.selected.value?.tabId
        val catalogList = selectedTabId
            ?.let { catalogs.active(it)?.candidates?.value }
            ?: emptyList()
        // The tally is read from the same catalog as the candidates, so the header's explanation
        // and the rows below it describe one snapshot of one tab.
        val catalogTally = selectedTabId
            ?.let { catalogs.active(it)?.tally?.value }
            ?: com.hyperdm.media.MediaTally.EMPTY
        val catalogCandidates = catalogList.map { candidate ->
                val sheet = candidate.toSheetCandidate()
                val enriched = enrichments[candidate.id]?.takeIf { it.tabId == selectedTabId }?.manifest
                if (enriched == null) {
                    sheet
                } else {
                    val availability = enriched.availability.toSheetAvailability()
                    val canDownload = availability == SheetAvailability.AVAILABLE &&
                        enriched.variants.isNotEmpty()
                    sheet.copy(
                        confirmed = sheet.confirmed || canDownload,
                        // Enriched variants all carry the manifest URL as their internal source;
                        // give each a distinct synthetic key so the sheet keeps every rendition
                        // instead of deduplicating them into one.
                        variants = if (enriched.variants.isNotEmpty()) {
                            enriched.variants.mapIndexed { index, variant ->
                                com.hyperdm.downloads.sheet.SheetVariant(
                                    url = variant.url + "#r" + index,
                                    resolution = variant.resolution,
                                    codecs = variant.codecs,
                                    bandwidth = variant.bandwidth,
                                    width = variant.width,
                                    height = variant.height,
                                )
                            }
                        } else {
                            sheet.variants
                        },
                        tracks = enriched.tracks.map { track ->
                            com.hyperdm.downloads.sheet.SheetTrack(
                                url = track.url,
                                kind = track.kind,
                                label = track.label,
                                language = track.language,
                            )
                        },
                        durationMs = enriched.durationMs ?: sheet.durationMs,
                        estimatedSizeBytes = enriched.estimatedSizeBytes ?: sheet.estimatedSizeBytes,
                        segmentCount = enriched.segmentCount ?: sheet.segmentCount,
                        firstSegmentFileName = enriched.firstSegmentFileName ?: sheet.firstSegmentFileName,
                        availability = availability,
                    )
                }
        }
        // The selected tab's document title is the main video's human name when the media
        // response carried no Content-Disposition name of its own.
        val activeFilter = _captureSettings.value.filter.copy(query = _captureSearch.value)
        val showPageTitle = _captureSettings.value.showPageTitle && detectionPrefs.current().showPageTitle
        val pageTitle = if (showPageTitle) {
            selectedPage.value?.title?.takeIf { it.isNotBlank() }
                ?: tabManager.selected.value?.title?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val pageUrl = selectedPage.value?.url?.takeIf { it.isNotBlank() }
            ?: tabManager.selected.value?.url?.takeIf { it.isNotBlank() }
        val pageHostLabel = pageUrl?.let { com.hyperdm.core.network.UrlRedaction.hostLabel(it) }
        // An evicted tab has no live catalog; fall back to the rows restored from Room so the
        // sheet and the badge still describe the tab's media without reloading the page.
        val effectiveCandidates = if (catalogCandidates.isNotEmpty()) {
            catalogCandidates
        } else {
            selectedTabId?.let { hydratedMediaCache[it] } ?: emptyList()
        }
        val preparedCandidates = effectiveCandidates.map { it.copy(pageTitle = pageTitle ?: it.pageTitle) }
        val fromCatalog = sheetModel.build(
            preparedCandidates,
            pageTitle = pageTitle,
            pageHostLabel = pageHostLabel,
            filter = activeFilter,
            showPageTitle = showPageTitle,
        )
        // A long-pressed URL is offered beside the page's own candidates, never instead of them.
        val built = contextSheetGroup?.let { group ->
            fromCatalog.copy(
                videos = listOfNotNull(group.takeIf { it.matchesCaptureFilter(activeFilter) }) + fromCatalog.videos,
                confirmedVideoCount = fromCatalog.confirmedVideoCount + if (group.matchesCaptureFilter(activeFilter)) 1 else 0,
            )
        } ?: fromCatalog
        // Keep selections for videos that still exist; drop stale ones.
        val kept = _sheetState.value.selectedQualities.filterKeys { id ->
            built.videos.any { it.id == id }
        }
        // The explanation is measured against the same row count the header shows, so the two
        // numbers can never disagree.
        val detectedRows = sheetModel.detectedFileCount(built)
        _sheetState.value = built.copy(
            selectedQualities = kept,
            tally = catalogTally.toSheetTally(downloadable = detectedRows),
        )
        // The batch selection follows the visible Possible rows: a tab switch, a confirmed row,
        // or a document change drops ids that no longer exist instead of showing a phantom
        // "N of 20 selected" or blocking new selections at the cap.
        val possibleIds = built.possibleLinks.map { it.id }.toSet()
        if (batchSelection.selectedIds.any { it !in possibleIds }) {
            batchSelection.retainOnly(possibleIds)
            _batchSelected.value = batchSelection.selectedIds
        }

        // A long-pressed URL must not raise the "Video ready" banner: that announcement belongs
        // to media the page itself delivered.
        if (contextSheetGroup == null) {
            val documentId = built.videos.firstOrNull()?.documentId
            if (videoReadyGate.evaluate(documentId, built.confirmedVideoCount)) {
                _videoReady.value = true
            }
        }
        if (scheduleRanking) scheduleRanking()
    }

    /**
     * Debounced optional ranking of the selected tab's catalog. Every refresh restarts the
     * quiet period, so a burst of observations produces at most one model request, and a
     * request for an older candidate set is cancelled.
     */
    private fun scheduleRanking() {
        rankingJob?.cancel()
        rankingJob = viewModelScope.launch {
            delay(RANKING_DEBOUNCE_MS)
            val tabId = tabManager.selected.value?.tabId ?: return@launch
            val catalog = catalogs.active(tabId) ?: return@launch
            rankWithAi(catalog.candidates.value)
        }
    }

    // ------------------------------------------------------------------------------ ranking

    /**
     * Asks the configured model to reorder [candidates], then applies the order to the catalog.
     *
     * Best effort: the request carries only opaque IDs and fixed metadata fields (never URLs,
     * page text, cookies, or the API key in any status), and any failure leaves local ranking
     * in effect without surfacing an error to the browser.
     */
    /**
     * True when [baseUrl] points at the device itself (a local Ollama server and similar).
     *
     * Only these endpoints may use [localAiHttpClient]; every remote AI endpoint keeps the
     * fail-closed client so a model URL can never be used to reach the local network.
     */
    private fun isLoopbackAiEndpoint(baseUrl: String): Boolean {
        val host = baseUrl.toHttpUrlOrNull()?.host?.lowercase() ?: return false
        return host == "localhost" ||
            host == "127.0.0.1" ||
            host == "::1" ||
            host == "[::1]" ||
            host.endsWith(".localhost")
    }

    private suspend fun rankWithAi(candidates: List<MediaCandidate>) {
        if (candidates.isEmpty()) {
            _aiRankingStatus.value = null
            return
        }
        val saved = aiPrefs.current()
        val config = LiveRankingConfig(
            enabled = saved.config.enabled,
            baseUrl = saved.config.baseUrl,
            modelId = saved.config.modelId.ifBlank { RankingClient.DEFAULT_MODEL_ID },
            hasCredential = !saved.credential.isNullOrBlank(),
        )
        if (!config.enabled) {
            _aiRankingStatus.value = null
            return
        }
        val tabId = selectedTab.value?.tabId
        val catalog = tabId?.let { catalogs.active(it) } ?: return
        val documentId = selectedEngine.value?.session?.state?.value?.documentId
        // The credential is captured here for this attempt only; LiveRankingConfig never holds it.
        val credential = saved.credential
        val coordinator = LiveRankingCoordinator(
            transportFactory = RankingTransportFactory { cfg ->
                val okClient = okhttp3.OkHttpClient.Builder()
                    .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                    .followRedirects(true)
                    .apply {
                        if (!isLoopbackAiEndpoint(cfg.baseUrl)) {
                            dns(com.hyperdm.core.network.PublicOnlyDns)
                        }
                    }
                    .build()
                OkHttpRankingTransport(cfg.baseUrl, credential, okClient)
            },
        )
        val result = coordinator.rank(
            target = RankingTarget(tabId, documentId),
            candidates = candidates,
            config = config,
            currentSnapshot = {
                CandidateSnapshot.of(catalog.candidates.value, tabId, documentId)
            },
        )
        when (val outcome = result.outcome) {
            is LiveRankingOutcome.ModelApplied -> {
                catalog.rankWithModel(outcome.order)
                // Re-render the new order, but do not schedule another ranking request: the
                // refreshed sheet would otherwise re-rank itself every debounce interval.
                refreshSheet(scheduleRanking = false)
            }
            is LiveRankingOutcome.LocalFallback -> Unit
        }
        _aiRankingStatus.value = result.status
    }

    private fun now(): Long = System.currentTimeMillis()

    private companion object {
        /** Quiet period before an optional ranking request, so a page's bursts coalesce. */
        const val RANKING_DEBOUNCE_MS = 700L

        /** Quiet period before asking the engine for auto-suggestions while typing. */
        const val REMOTE_SUGGEST_DEBOUNCE_MS = 180L

        /** Shortest address-bar query sent to engine auto-suggest. */
        const val MIN_AUTO_SUGGEST_CHARS = 2

        /** Entries kept in the in-memory remote auto-suggest LRU. */
        const val REMOTE_SUGGEST_CACHE_SIZE = 32

        /** Bounded probes per observation batch; duplicates are suppressed by the store. */
        const val MAX_PROBES_PER_BATCH = 8

        /** Manifest resolutions per observation batch (each is one bounded fetch). */
        const val MAX_ENRICHMENTS_PER_BATCH = 4

        /** Upper bound on enrichment rounds per job so a burst cannot loop forever. */
        const val MAX_ENRICHMENT_ROUNDS = 8
    }
}
