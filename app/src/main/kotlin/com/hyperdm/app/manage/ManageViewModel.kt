package com.hyperdm.app.manage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.browser.manage.Bookmark
import com.hyperdm.browser.manage.BookmarkPersistence
import com.hyperdm.browser.manage.BookmarkStore
import com.hyperdm.browser.manage.BrowserHistory
import com.hyperdm.browser.manage.ConfirmedBatch
import com.hyperdm.browser.manage.HistoryEntry
import com.hyperdm.browser.manage.HistoryPersistence
import com.hyperdm.browser.manage.ImportedBookmark
import com.hyperdm.browser.manage.ImportedLink
import com.hyperdm.browser.manage.PrivateDownloadGate
import com.hyperdm.browser.manage.SiteControlState
import com.hyperdm.browser.manage.SiteControlStore
import com.hyperdm.browser.protection.SiteKey
import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.session.TabRegistry
import com.hyperdm.browser.tabs.TabManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * State adapter over [ManageCoordinator] for the manage screens.
 *
 * It runs on the app-wide [TabManager]'s registry rather than a private copy: tab lifecycle
 * goes through [TabManager] (limits, scheduler, renderers), while bookmarks, history, site
 * controls and the batch selection use [ManageCoordinator] over that same registry. All logic
 * stays in the JVM-testable coordinator; this class only adapts it to Compose state.
 */
@HiltViewModel
class ManageViewModel @Inject constructor(
    private val tabManager: TabManager,
    registry: TabRegistry,
    history: BrowserHistory,
    bookmarks: BookmarkStore,
    siteControls: SiteControlStore,
    gate: PrivateDownloadGate,
) : ViewModel() {

    private val coordinator = ManageCoordinator(
        registry = registry,
        siteControls = siteControls,
        history = history,
        bookmarks = bookmarks,
        gate = gate,
    )

    private val _bookmarks = MutableStateFlow<List<Bookmark>>(emptyList())
    val bookmarks: StateFlow<List<Bookmark>> = _bookmarks.asStateFlow()

    private val _history = MutableStateFlow<List<HistoryEntry>>(emptyList())
    val history: StateFlow<List<HistoryEntry>> = _history.asStateFlow()

    private val _bookmarkQuery = MutableStateFlow("")
    val bookmarkQuery: StateFlow<String> = _bookmarkQuery.asStateFlow()

    private val _historyQuery = MutableStateFlow("")
    val historyQuery: StateFlow<String> = _historyQuery.asStateFlow()

    private val _privateActive = MutableStateFlow(false)
    val privateActive: StateFlow<Boolean> = _privateActive.asStateFlow()

    private val _consentGranted = MutableStateFlow(false)
    val consentGranted: StateFlow<Boolean> = _consentGranted.asStateFlow()

    private val _importResult = MutableStateFlow<ImportedLink?>(null)
    val importResult: StateFlow<ImportedLink?> = _importResult.asStateFlow()

    private val _lastExport = MutableStateFlow<String?>(null)
    val lastExport: StateFlow<String?> = _lastExport.asStateFlow()

    private val _importedBookmarks = MutableStateFlow<List<ImportedBookmark>>(emptyList())
    val importedBookmarks: StateFlow<List<ImportedBookmark>> = _importedBookmarks.asStateFlow()

    private val _selectedCount = MutableStateFlow(0)
    val selectedCount: StateFlow<Int> = _selectedCount.asStateFlow()

    private val _selectedIds = MutableStateFlow<Set<String>>(emptySet())
    val selectedIds: StateFlow<Set<String>> = _selectedIds.asStateFlow()

    private val _batchConfirmed = MutableStateFlow<ConfirmedBatch?>(null)
    val batchConfirmed: StateFlow<ConfirmedBatch?> = _batchConfirmed.asStateFlow()

    private val _siteControls = MutableStateFlow<List<SiteControlState>>(emptyList())
    val siteControls: StateFlow<List<SiteControlState>> = _siteControls.asStateFlow()

    init {
        refresh()
        viewModelScope.launch {
            // Private-session state can also change from the tab switcher or browser.
            tabManager.entries
                .map { entries -> entries.any { it.isPrivate } }
                .distinctUntilChanged()
                .collect { refresh() }
        }
    }

    fun refresh() {
        _bookmarks.value = coordinator.bookmarks(_bookmarkQuery.value)
        _history.value = coordinator.recentHistory(_historyQuery.value)
        _privateActive.value =
            coordinator.privateSessionActive || tabManager.entries.value.any { it.isPrivate }
        _siteControls.value = coordinator.siteControls().snapshotAll()
        _selectedCount.value = coordinator.batchSelection().count
        _selectedIds.value = coordinator.batchSelection().selectedIds
    }

    fun onBookmarkQueryChange(value: String) {
        _bookmarkQuery.value = value
        refresh()
    }

    fun onHistoryQueryChange(value: String) {
        _historyQuery.value = value
        refresh()
    }

    /** Applies one query to both lists; kept for callers that still share a search box. */
    fun onQueryChange(value: String) {
        _bookmarkQuery.value = value
        _historyQuery.value = value
        refresh()
    }

    // --------------------------------------------------------------- tabs / private session

    fun openNewTab() {
        viewModelScope.launch {
            val tabId = tabManager.openTab(NEW_TAB_URL)
            if (tabId != null) tabManager.select(tabId)
            refresh()
        }
    }

    fun openNewPrivateTab() {
        viewModelScope.launch {
            val tabId = tabManager.openTab(NEW_TAB_URL, PrivacyMode.PRIVATE)
            if (tabId != null) tabManager.select(tabId)
            refresh()
        }
    }

    fun closePrivateSession() {
        _consentGranted.value = false
        val managerPrivateIds = tabManager.entries.value.filter { it.isPrivate }.map { it.tabId }
        viewModelScope.launch {
            // Close manager-owned private tabs first: the manager releases their renderers and
            // removes their registry entries, so the coordinator only has to revoke consents
            // and drop any registry-only private tabs left behind.
            managerPrivateIds.forEach { tabManager.close(it) }
            coordinator.closePrivateSession()
            refresh()
        }
    }

    // --------------------------------------------------------------- bookmarks / history
    //
    // Every mutation below can reach Room through the persistence adapters, so it runs on
    // Dispatchers.IO and refreshes the visible state back on the main thread.

    fun addBookmarkFromTab(tabId: String) {
        mutate { coordinator.addBookmark(tabId) }
    }

    fun deleteBookmark(id: String) {
        mutate { coordinator.removeBookmark(id) }
    }

    fun deleteHistory(id: String) {
        mutate { coordinator.removeHistoryEntry(id) }
    }

    fun clearHistory() {
        mutate { coordinator.clearHistory() }
    }

    private fun mutate(block: () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            block()
            withContext(Dispatchers.Main) { refresh() }
        }
    }

    // --------------------------------------------------------------- import / export

    fun handleImport(text: String) {
        _importResult.value = coordinator.importLink(text)
    }

    fun exportBookmarks() {
        _lastExport.value = coordinator.exportBookmarks()
    }

    fun importBookmarks(text: String) {
        _importedBookmarks.value = coordinator.importBookmarks(text)
    }

    // --------------------------------------------------------------- private download gate

    fun requestDownloadConsent() {
        // The gate holds the one-shot approval, so the browser's download flow can use it.
        _consentGranted.value = coordinator.approvePrivateDownload()
        refresh()
    }

    // --------------------------------------------------------------- bounded batch

    fun toggleSelect(id: String) {
        coordinator.batchSelection().toggle(id)
        refresh()
    }

    fun confirmBatch() {
        _batchConfirmed.value = coordinator.confirmBatch()
        refresh()
    }

    fun clearSelection() {
        coordinator.batchSelection().clear()
        refresh()
    }

    fun retainSelected(ids: Set<String>) {
        coordinator.batchSelection().retainOnly(ids)
        refresh()
    }

    // --------------------------------------------------------------- site controls

    fun toggleSiteProtection(site: SiteKey) {
        // The store write may hit Room; keep it off the main thread.
        viewModelScope.launch(Dispatchers.IO) {
            coordinator.toggleSiteProtection(site)
            withContext(Dispatchers.Main) { refresh() }
        }
    }

    private companion object {
        /** Blank target for a tab opened from the manage screen; the user navigates from there. */
        const val NEW_TAB_URL = "about:blank"
    }
}

/**
 * App-wide manage dependencies.
 *
 * [tabRegistry] is the single registry: [com.hyperdm.app.di.AppModule] must pass this instance
 * into [TabManager] so the browser and the manage screens see one tab set. The recorder is
 * attached here, when the registry is created, so tabs restored at startup are recorded too.
 */
@Module
@InstallIn(SingletonComponent::class)
object ManageModule {

    @Provides
    @Singleton
    fun tabRegistry(history: BrowserHistory): TabRegistry =
        TabRegistry().apply { historyRecorder = history }

    @Provides
    @Singleton
    fun browserHistory(persistence: HistoryPersistence): BrowserHistory =
        BrowserHistory(persistence = persistence)

    @Provides
    @Singleton
    fun bookmarkStore(persistence: BookmarkPersistence): BookmarkStore =
        BookmarkStore(persistence = persistence)
}
