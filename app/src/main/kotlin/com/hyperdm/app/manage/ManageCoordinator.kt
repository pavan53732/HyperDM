package com.hyperdm.app.manage

import com.hyperdm.browser.manage.BatchSelection
import com.hyperdm.browser.manage.Bookmark
import com.hyperdm.browser.manage.BookmarkExport
import com.hyperdm.browser.manage.BookmarkStore
import com.hyperdm.browser.manage.BrowserHistory
import com.hyperdm.browser.manage.ConfirmedBatch
import com.hyperdm.browser.manage.ExplicitDownloadConsent
import com.hyperdm.browser.manage.HistoryEntry
import com.hyperdm.browser.manage.ImportedBookmark
import com.hyperdm.browser.manage.ImportedLink
import com.hyperdm.browser.manage.LinkImportSanitizer
import com.hyperdm.browser.manage.PrivateDownloadGate
import com.hyperdm.browser.manage.PrivateSessionController
import com.hyperdm.browser.manage.SiteControlState
import com.hyperdm.browser.manage.SiteControlStore
import com.hyperdm.browser.protection.SiteKey
import com.hyperdm.browser.session.TabRegistry
import com.hyperdm.browser.session.TabSession

/**
 * App-side aggregate of browser management state.
 *
 * Wires the tab registry to the history recorder and exposes the manage surface the UI consumes.
 * Pure JVM (no Android dependencies) so it is unit-testable.
 *
 * [registry] is the single source of truth for open tabs. Production passes the same instance
 * [com.hyperdm.browser.tabs.TabManager] is built with, so a tab opened by either side is visible
 * to the other; a test may pass its own registry to exercise the same sharing.
 */
class ManageCoordinator(
    private val registry: TabRegistry = TabRegistry(),
    private val history: BrowserHistory = BrowserHistory(),
    private val bookmarks: BookmarkStore = BookmarkStore(),
    private val siteControls: SiteControlStore = SiteControlStore(),
    private val privacy: PrivateSessionController = PrivateSessionController(registry),
    private val gate: PrivateDownloadGate = PrivateDownloadGate(registry),
    private val batch: BatchSelection = BatchSelection(),
) {

    init {
        // Attach exactly once per registry. Tabs capture the recorder when they are created, so
        // a second coordinator over the same registry (for example a recreated ViewModel) must
        // never replace the recorder that live tabs already hold.
        if (registry.historyRecorder == null) {
            registry.historyRecorder = history
        }
    }

    // --------------------------------------------------------------- tabs / private session

    fun openTab(tabId: String? = null): TabSession = registry.create(tabId = tabId)

    fun openPrivateTab(tabId: String? = null): TabSession = privacy.openPrivateTab(tabId)

    fun tab(tabId: String): TabSession? = registry.get(tabId)

    fun closeTab(tabId: String) {
        registry.remove(tabId)
    }

    val privateSessionActive: Boolean get() = privacy.isActive

    val privateTabIds: List<String> get() = privacy.activePrivateTabs.map { it.tabId }

    fun closePrivateSession() {
        gate.revokePrivateTabs(privacy.activePrivateTabs.map { it.tabId })
        privacy.closeAllPrivateTabs()
    }

    // --------------------------------------------------------------- bookmarks

    fun addBookmark(tabId: String): Bookmark? {
        val tab = registry.get(tabId) ?: return null
        val url = tab.navigation.value.url
        if (url.isBlank()) return null
        return bookmarks.add(tabId, url, tab.navigation.value.title)
    }

    fun bookmarks(query: String? = null): List<Bookmark> = bookmarks.list(query)

    fun removeBookmark(id: String): Boolean = bookmarks.remove(id)

    // --------------------------------------------------------------- history

    fun recentHistory(query: String? = null): List<HistoryEntry> = history.recent(query)

    fun removeHistoryEntry(id: String): Boolean = history.remove(id)

    fun clearHistory() {
        history.clear()
    }

    // --------------------------------------------------------------- import / export

    fun importLink(text: String?): ImportedLink? = LinkImportSanitizer.sanitize(text)

    fun exportBookmarks(): String = BookmarkExport.export(bookmarks.list())

    fun importBookmarks(text: String?): List<ImportedBookmark> = BookmarkExport.import(text)

    // --------------------------------------------------------------- private download gate

    fun requestDownloadConsent(): ExplicitDownloadConsent = gate.requestExplicitConsent()

    /**
     * Pre-approves one durable download for every active private tab.
     *
     * Returns true when at least one tab was approved; the approval is held by the shared
     * gate, so the browser's download flow sees it too.
     */
    fun approvePrivateDownload(): Boolean {
        val tabs = privacy.activePrivateTabs
        if (tabs.isEmpty()) return false
        return tabs.map { gate.approveForTab(it.tabId) }.any { it }
    }

    fun durableDownloadAllowed(tabId: String, consent: ExplicitDownloadConsent?): Boolean =
        gate.durableDownloadAllowed(tabId, consent)

    // --------------------------------------------------------------- site controls

    fun siteControlState(site: SiteKey): SiteControlState = siteControls.stateFor(site)

    fun siteControls(): SiteControlStore = siteControls

    fun toggleSiteProtection(site: SiteKey): SiteControlState = siteControls.toggleProtectionLevel(site)

    // --------------------------------------------------------------- bounded batch

    fun batchSelection(): BatchSelection = batch

    fun confirmBatch(): ConfirmedBatch = batch.confirm()
}
