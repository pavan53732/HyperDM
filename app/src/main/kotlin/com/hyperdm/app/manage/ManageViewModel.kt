package com.hyperdm.app.manage

import androidx.lifecycle.ViewModel
import com.hyperdm.browser.manage.Bookmark
import com.hyperdm.browser.manage.ConfirmedBatch
import com.hyperdm.browser.manage.HistoryEntry
import com.hyperdm.browser.manage.ImportedBookmark
import com.hyperdm.browser.manage.ImportedLink
import com.hyperdm.browser.manage.SiteControlState
import com.hyperdm.browser.protection.SiteKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * State adapter over [ManageCoordinator] for the manage screens. No Android-specific state is
 * held here; all logic lives in the JVM-testable coordinator.
 */
class ManageViewModel(
    private val coordinator: ManageCoordinator = ManageCoordinator(),
) : ViewModel() {

    private val _bookmarks = MutableStateFlow<List<Bookmark>>(emptyList())
    val bookmarks: StateFlow<List<Bookmark>> = _bookmarks.asStateFlow()

    private val _history = MutableStateFlow<List<HistoryEntry>>(emptyList())
    val history: StateFlow<List<HistoryEntry>> = _history.asStateFlow()

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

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
    }

    fun refresh() {
        _bookmarks.value = coordinator.bookmarks(_query.value)
        _history.value = coordinator.recentHistory(_query.value)
        _privateActive.value = coordinator.privateSessionActive
        _siteControls.value = coordinator.siteControls().snapshotAll()
        _selectedCount.value = coordinator.batchSelection().count
        _selectedIds.value = coordinator.batchSelection().selectedIds
    }

    fun onQueryChange(value: String) {
        _query.value = value
        refresh()
    }

    // --------------------------------------------------------------- tabs / private session

    fun openNewTab() {
        coordinator.openTab()
        refresh()
    }

    fun openNewPrivateTab() {
        coordinator.openPrivateTab()
        refresh()
    }

    fun closePrivateSession() {
        coordinator.closePrivateSession()
        _consentGranted.value = false
        refresh()
    }

    // --------------------------------------------------------------- bookmarks / history

    fun addBookmarkFromTab(tabId: String) {
        coordinator.addBookmark(tabId)
        refresh()
    }

    fun deleteBookmark(id: String) {
        coordinator.removeBookmark(id)
        refresh()
    }

    fun deleteHistory(id: String) {
        coordinator.removeHistoryEntry(id)
        refresh()
    }

    fun clearHistory() {
        coordinator.clearHistory()
        refresh()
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
        coordinator.requestDownloadConsent()
        _consentGranted.value = true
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
        coordinator.toggleSiteProtection(site)
        refresh()
    }
}
