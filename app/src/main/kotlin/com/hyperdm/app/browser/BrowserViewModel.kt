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
import com.hyperdm.app.downloads.DownloadDestinationStore
import com.hyperdm.app.downloads.DownloadForegroundService
import com.hyperdm.app.downloads.PreviewSource
import com.hyperdm.app.downloads.VideoReadyGate
import com.hyperdm.app.downloads.previewDataSourceFactory as corePreviewDataSourceFactory
import com.hyperdm.app.downloads.toSheetCandidate
import com.hyperdm.browser.context.ContextMenuAction
import com.hyperdm.browser.context.ContextMenuActionId
import com.hyperdm.browser.context.ContextMenuTarget
import com.hyperdm.browser.geckoview.HandoffApproval
import com.hyperdm.browser.geckoview.PendingExternalLaunch
import com.hyperdm.browser.manage.PrivateDownloadGate
import com.hyperdm.browser.navigation.popup.AdNoticeState
import com.hyperdm.browser.navigation.popup.ApprovalChipState
import com.hyperdm.browser.navigation.popup.RequestDisposition
import com.hyperdm.browser.permissions.PermissionPrompt
import com.hyperdm.browser.navigation.redirect.DefaultSiteKeyProvider
import com.hyperdm.browser.protection.SiteKey
import com.hyperdm.browser.protection.TabProtectionState
import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.tabs.GeckoTabEngine
import com.hyperdm.browser.tabs.OpenResult
import com.hyperdm.browser.tabs.TabEntry
import com.hyperdm.browser.tabs.TabEvent
import com.hyperdm.browser.tabs.TabLimits
import com.hyperdm.browser.tabs.TabManager
import com.hyperdm.core.preferences.AiRankingPreferencesProvider
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.DownloadState
import com.hyperdm.downloads.sheet.DownloadSheetModel
import com.hyperdm.downloads.sheet.DownloadSheetState
import com.hyperdm.downloads.sheet.QualityOption
import com.hyperdm.downloads.sheet.SheetAvailability
import com.hyperdm.downloads.sheet.SheetSessionRequirement
import com.hyperdm.downloads.sheet.SheetSourceType
import com.hyperdm.downloads.sheet.VideoGroup
import com.hyperdm.media.MediaCandidate
import com.hyperdm.media.MediaCatalogRegistry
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.mozilla.geckoview.GeckoView
import java.util.UUID
import javax.inject.Inject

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
) : AndroidViewModel(application) {

    private val discovery = com.hyperdm.media.discovery.DiscoveryStore()

    /** Confirms inferred candidates once each, through the shared :core client. */
    private val prober = com.hyperdm.media.discovery.MediaProber(
        catalogFor = { tabId -> tabId?.let { catalogs.active(it) } },
        discovery = discovery,
        http = http,
    )

    private val enricher = com.hyperdm.media.manifest.ManifestEnricher(
        com.hyperdm.media.manifest.ManifestResolver.using(http),
    )

    /** HLS/DASH manifest details by candidate id, merged into the sheet. */
    private data class Enrichment(
        val tabId: String,
        val manifest: com.hyperdm.media.manifest.EnrichedManifest,
    )

    private val enrichments = HashMap<String, Enrichment>()
    private val enrichJobs = mutableMapOf<String, Job>()

    private val lastDocumentByTab = HashMap<String, String?>()
    private val probeJobs = mutableMapOf<String, Job>()

    /** Every tab record (virtualized by the UI; at most [TabLimits.maxTabs]). */
    val tabs: StateFlow<List<TabEntry>> = tabManager.entries

    /** The tab the browser is showing. */
    val selectedTab: StateFlow<TabEntry?> = tabManager.selected

    /** Limit and crash notifications for the UI. */
    val tabEvents: SharedFlow<TabEvent> = tabManager.events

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
        // Memory-pressure callbacks reach the manager only once the browser exists.
        TabMemoryPressure.attach(tabManager)
        // Restore persisted ordinary tabs (metadata only) now that an Activity owns Gecko.
        viewModelScope.launch { tabManager.restoreSaved() }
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
                launch { engine.session.policy.pendingHandoff.collect { _pendingHandoff.value = it } }
                launch { engine.session.policy.pendingExternalLaunch.collect { _pendingExternalLaunch.value = it } }
                launch { engine.session.policy.popupApproval.collect { _popupApproval.value = it } }
                launch { engine.session.policy.popupAdNotice.collect { _adNotice.value = it } }
            }
        }
        viewModelScope.launch {
            // Every tab keeps its own catalog: switching tabs never discards media.
            browser.observations.collect { observation ->
                // Background-script messages can arrive without a sender session; attribute
                // those to the tab the user is looking at rather than dropping the media.
                val selectedId = tabManager.selected.value?.tabId
                val tabId = observation.tabId ?: selectedId ?: return@collect
                catalogs.observe(observation.copy(tabId = tabId))
                val documentId = observation.documentId
                if (documentId != null && lastDocumentByTab[tabId] != documentId) {
                    // A new document: discard probe and manifest state for the old one.
                    lastDocumentByTab[tabId] = documentId
                    discovery.beginDocument(tabId, documentId)
                    probeJobs.remove(tabId)?.cancel()
                    enrichJobs.remove(tabId)?.cancel()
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
                val selectedId = tabManager.selected.value?.tabId
                val tabId = observation.tabId ?: selectedId ?: return@collect
                catalogs.catalogFor(tabId).observeDeclared(observation.copy(tabId = tabId))
                if (tabId == selectedId) refreshSheet()
            }
        }
        viewModelScope.launch {
            tabManager.selected
                .map { it?.tabId }
                .distinctUntilChanged()
                .collect {
                    // A preview belongs to the tab that opened it.
                    _contextPreview.value = null
                    refreshSheet()
                }
        }
        viewModelScope.launch {
            // Bounded catalogs: drop media and job state of tabs that no longer exist.
            var previous = emptySet<String>()
            tabManager.entries
                .map { list -> list.map { it.tabId }.toSet() }
                .distinctUntilChanged()
                .collect { ids ->
                    (previous - ids).forEach { gone ->
                        probeJobs.remove(gone)?.cancel()
                        enrichJobs.remove(gone)?.cancel()
                        lastDocumentByTab.remove(gone)
                        enrichments.entries.removeAll { it.value.tabId == gone }
                    }
                    previous = ids
                    catalogs.prune(ids)
                }
        }
    }

    // ------------------------------------------------------------------------------- tabs

    /** Opens a new tab for [url] (the address bar never replaces what the user is reading). */
    fun openUrl(url: String) {
        viewModelScope.launch {
            // A URL entered by the user is what they want to see: switch to the new tab.
            tabManager.openTab(url)?.let { tabManager.select(it) }
        }
    }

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

    /** Duplicates the selected tab into a new one with the same URL and privacy mode. */
    fun cloneSelectedTab() {
        viewModelScope.launch {
            val current = tabManager.selected.value ?: return@launch
            tabManager.openTab(current.url, current.privacyMode)
        }
    }

    /** Opens a blank tab and selects it — the browser overflow's New tab actions. */
    fun newTab(privateTab: Boolean = false) {
        viewModelScope.launch {
            val mode = if (privateTab) PrivacyMode.PRIVATE else PrivacyMode.NORMAL
            val tabId = tabManager.openTab("", mode) ?: return@launch
            tabManager.select(tabId)
        }
    }

    fun selectTab(tabId: String) {
        viewModelScope.launch { tabManager.select(tabId) }
    }

    fun closeTab(tabId: String) {
        viewModelScope.launch { tabManager.close(tabId) }
    }

    fun closeAllTabs() {
        viewModelScope.launch { tabManager.closeAll() }
    }

    fun retryTab(tabId: String) {
        viewModelScope.launch { tabManager.retry(tabId) }
    }

    /** Memory pressure entry point: releases renderers of every tab except the selected one. */
    fun releaseInactiveTabs() {
        viewModelScope.launch { tabManager.suspendInactive() }
    }

    fun goBack() = selectedEngine.value?.goBack()
    fun goForward() = selectedEngine.value?.goForward()
    fun reload() = selectedEngine.value?.reload()

    // ---------------------------------------------------------------------------- downloads

    fun openSheet() { _sheetOpen.value = true }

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
            ContextMenuActionId.DOWNLOAD -> openDownloadSheetFor(action.uri)
            ContextMenuActionId.DOWNLOAD_IMAGE -> openDownloadSheetFor(action.uri, "image/*")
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
            val tabId = tabManager.openTab(url, privacy) ?: return@launch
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
        val job = buildJob(
            group,
            quality,
            if (saveForLater) DownloadState.HELD else DownloadState.QUEUED,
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
            catalog.candidates.value
                .filter { !it.confirmed }
                .take(MAX_PROBES_PER_BATCH)
                .forEach { candidate -> prober.consider(candidate, base.copy(url = candidate.url)) }
            refreshSheet()
        }
    }

    /**
     * Resolves HLS/DASH manifests for the tab's candidates so the sheet can offer their
     * renditions and tracks. Bounded to the newest four candidates, re-run on change.
     */
    private fun scheduleEnrichment(tabId: String, documentId: String?) {
        enrichJobs[tabId]?.cancel()
        enrichJobs[tabId] = viewModelScope.launch {
            val catalog = catalogs.active(tabId) ?: return@launch
            catalog.candidates.value
                .filter { it.sourceType == com.hyperdm.media.SourceType.HLS || it.sourceType == com.hyperdm.media.SourceType.DASH }
                .take(MAX_ENRICHMENTS_PER_BATCH)
                .forEach { candidate ->
                    val context = com.hyperdm.core.network.RequestContext(
                        url = candidate.url,
                        tabId = tabId,
                        documentId = documentId,
                    )
                    enricher.enrich(candidate, context)?.let {
                        enrichments[candidate.id] = Enrichment(tabId, it)
                    }
                }
            refreshSheet()
        }
    }

    /**
     * Rebuilds the sheet from the selected tab's own catalog. Tab switches therefore keep
     * each tab's media, and one tab's document change never clears another tab's list.
     */
    private fun refreshSheet(scheduleRanking: Boolean = true) {
        val catalogList = tabManager.selected.value?.tabId
            ?.let { catalogs.active(it)?.candidates?.value }
            ?: emptyList()
        val catalogCandidates = catalogList.map { candidate ->
                val sheet = candidate.toSheetCandidate()
                val enriched = enrichments[candidate.id]?.manifest
                if (enriched != null && sheet.variants.isEmpty()) {
                    sheet.copy(
                        variants = enriched.variants.mapIndexed { index, variant ->
                            com.hyperdm.downloads.sheet.SheetVariant(
                                // Distinct urls keep the sheet from merging renditions.
                                url = variant.url + "#r" + (variant.resolution ?: index),
                                resolution = variant.resolution,
                                codecs = variant.codecs,
                                bandwidth = variant.bandwidth,
                            )
                        },
                        tracks = enriched.tracks.map { track ->
                            com.hyperdm.downloads.sheet.SheetTrack(
                                url = track.url,
                                kind = track.kind,
                                label = track.label,
                                language = track.language,
                            )
                        },
                        availability = when (enriched.availability) {
                            com.hyperdm.media.Availability.AVAILABLE -> com.hyperdm.downloads.sheet.SheetAvailability.AVAILABLE
                            com.hyperdm.media.Availability.LIVE -> com.hyperdm.downloads.sheet.SheetAvailability.LIVE
                            com.hyperdm.media.Availability.DRM -> com.hyperdm.downloads.sheet.SheetAvailability.DRM
                            com.hyperdm.media.Availability.UNSUPPORTED -> com.hyperdm.downloads.sheet.SheetAvailability.UNSUPPORTED
                        },
                    )
                } else {
                    sheet
                }
        }
        val fromCatalog = sheetModel.build(catalogCandidates)
        // A long-pressed URL is offered beside the page's own candidates, never instead of them.
        val built = contextSheetGroup?.let { group ->
            fromCatalog.copy(
                videos = listOf(group) + fromCatalog.videos,
                confirmedVideoCount = fromCatalog.confirmedVideoCount + 1,
            )
        } ?: fromCatalog
        // Keep selections for videos that still exist; drop stale ones.
        val kept = _sheetState.value.selectedQualities.filterKeys { id ->
            built.videos.any { it.id == id }
        }
        _sheetState.value = built.copy(selectedQualities = kept)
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
                OkHttpRankingTransport(cfg.baseUrl, credential)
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

    // ---------------------------------------------------------------------------- job build

    private fun buildJob(group: VideoGroup, quality: QualityOption, state: DownloadState): DownloadJob {
        val now = System.currentTimeMillis()
        return DownloadJob(
            id = UUID.randomUUID().toString(),
            url = quality.url,
            hostLabel = group.hostLabel,
            fileName = ensureExtension(group.displayName, quality.contentType),
            state = state,
            totalBytes = group.contentLength ?: 0L,
            downloadedBytes = 0L,
            tempPath = null,
            publishedUri = null,
            // Snapshot the chosen destination so a later change never moves an in-flight job.
            destination = destinationStore.current(),
            errorReason = null,
            createdAt = now,
            updatedAt = now,
            tabId = group.tabId,
            documentId = group.documentId,
            // Cookies and request headers are not readable from GeckoView, so the only
            // safe request context we can carry is the page URL as Referer. The Room
            // adapter redacts headers/referrer when persisting, so it never reaches disk.
            referrer = selectedEngine.value?.session?.state?.value?.url,
        )
    }

    private fun ensureExtension(displayName: String?, contentType: String?): String {
        val base = displayName?.takeIf { it.isNotBlank() } ?: "video-${now()}"
        val ext = when {
            contentType?.contains("webm") == true -> "webm"
            contentType?.contains("ogg") == true -> "ogg"
            contentType?.contains("quicktime") == true -> "mov"
            contentType?.startsWith("image/") == true ->
                contentType?.substringAfter('/')?.substringBefore(';')
                    ?.takeIf { it.isNotBlank() && it != "*" } ?: "jpg"
            else -> "mp4"
        }
        return if (base.contains('.')) base else "$base.$ext"
    }

    private fun now(): Long = System.currentTimeMillis()

    private companion object {
        /** Quiet period before an optional ranking request, so a page's bursts coalesce. */
        const val RANKING_DEBOUNCE_MS = 700L

        /** Bounded probes per observation batch; duplicates are suppressed by the store. */
        const val MAX_PROBES_PER_BATCH = 8

        /** Manifest resolutions per observation batch (each is one bounded fetch). */
        const val MAX_ENRICHMENTS_PER_BATCH = 4
    }
}
