package com.hyperdm.app.tabs

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.browser.chrome.BrowserPreferencesProvider
import com.hyperdm.browser.chrome.reverseTabDrawerOrder
import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.tabs.ClosedTab
import com.hyperdm.browser.tabs.TabEntry
import com.hyperdm.browser.tabs.TabEvent
import com.hyperdm.browser.tabs.TabManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Thin UI facade over the app-wide [TabManager]. It holds no tab list of its own: the switcher
 * renders [TabManager.entries] directly, so a 1,000-tab session costs one source of truth and
 * the composable virtualizes the rows.
 */
@HiltViewModel
class TabsViewModel @Inject constructor(
    private val tabManager: TabManager,
    browserPreferences: BrowserPreferencesProvider,
    tabMediaCache: com.hyperdm.storage.tabs.RoomTabMediaCache,
) : ViewModel() {

    /** Every tab record (at most [com.hyperdm.browser.tabs.TabLimits.maxTabs]). */
    val tabs: StateFlow<List<TabEntry>> = tabManager.entries

    /** Id of the tab the browser is showing, or null when no tab is open. */
    val selectedTabId: StateFlow<String?> = tabManager.selected
        .map { it?.tabId }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = tabManager.selected.value?.tabId,
        )

    /** True when the bottom address bar reverses the drawer order. */
    val reverseOrder: StateFlow<Boolean> = browserPreferences.changes
        .map { reverseTabDrawerOrder(it.addressBarPosition) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = reverseTabDrawerOrder(browserPreferences.current().addressBarPosition),
        )

    /** Recently closed tabs kept in memory, newest first. */
    val recentlyClosed: StateFlow<List<ClosedTab>> = tabManager.recentlyClosedTabs

    /**
     * Per-tab count of media rows persisted in Room, keyed by tab id.
     *
     * One grouped query feeds every row's badge, so a 1,000-tab session costs a single
     * observation. Only counts are exposed; no URL, cookie or token leaves the cache.
     */
    val tabMediaCounts: StateFlow<Map<String, Int>> = tabMediaCache.observeAllTabMediaCounts()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyMap(),
        )

    /** Tab lifecycle events (close batches feed the Undo snackbar). */
    val tabEvents = tabManager.events

    /** Shows [tabId] in the browser; a suspended tab reloads its URL. */
    fun selectTab(tabId: String) {
        viewModelScope.launch { tabManager.select(tabId) }
    }

    /**
     * Opens [url] as a new tab, private when [privateTab] is set. Blank input is ignored.
     *
     * [TabManager.openTab] only auto-selects the very first tab in a session, so the returned
     * id is selected explicitly whenever one already exists (and harmlessly on the first tab).
     * The id is null only when the tab limit rejected the request.
     */
    fun openTab(url: String, privateTab: Boolean) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            val tabId = tabManager.openTab(
                url = trimmed,
                privacyMode = if (privateTab) PrivacyMode.PRIVATE else PrivacyMode.NORMAL,
                afterTabId = tabManager.selected.value?.tabId,
            )
            if (tabId != null) tabManager.select(tabId)
        }
    }

    /** Closes [tabId] and releases its renderer, listeners, and document. */
    fun closeTab(tabId: String) {
        viewModelScope.launch { tabManager.closeTabs(listOf(tabId)) }
    }

    /** Closes each id in [tabIds] as one undoable batch. */
    fun closeTabs(tabIds: Collection<String>) {
        if (tabIds.isEmpty()) return
        val ids = tabIds.toList()
        viewModelScope.launch { tabManager.closeTabs(ids) }
    }

    fun closeAllTabs() {
        viewModelScope.launch { tabManager.closeAll() }
    }

    /** Restores the last closed batch (Undo snackbar). */
    fun undoCloseTabs() {
        viewModelScope.launch { tabManager.undoLastClose() }
    }

    /** Restores one recently closed tab and selects it. */
    fun restoreClosedTab(tabId: String) {
        viewModelScope.launch { tabManager.restoreClosed(tabId) }
    }

    fun clearRecentlyClosed() {
        tabManager.clearRecentlyClosed()
    }

    /** Re-queues a FAILED tab. */
    fun retryTab(tabId: String) {
        viewModelScope.launch { tabManager.retry(tabId) }
    }

    /** Reloads each selected tab. */
    fun reloadTabs(tabIds: Collection<String>) {
        if (tabIds.isEmpty()) return
        val ids = tabIds.toList()
        viewModelScope.launch { ids.forEach { tabManager.reload(it) } }
    }

    /** Mutes or unmutes one tab. */
    fun setTabMuted(tabId: String, muted: Boolean) {
        viewModelScope.launch { tabManager.setMuted(tabId, muted) }
    }

    /** Moves [tabId] to [toIndex] in the manager's tab order. */
    fun moveTab(tabId: String, toIndex: Int) {
        viewModelScope.launch { tabManager.moveTab(tabId, toIndex) }
    }

    /** Memory-pressure entry point: releases every renderer except the selected tab's. */
    fun releaseInactiveTabs() {
        viewModelScope.launch { tabManager.suspendInactive() }
    }
}

/**
 * Filters [tabs] by a case-insensitive [query] over title and URL, optionally reverses the
 * result for bottom-bar mode, and moves the selected tab to the front when [keepSelectedFirst]
 * is true. A blank query matches everything.
 *
 * Nothing is capped here on purpose: the LazyColumn is the virtualization boundary, so a result
 * of a thousand entries is expected and cheap (each entry is a handful of strings).
 *
 * This is top-level rather than a companion member so the JVM unit test can exercise it without
 * loading the Hilt/ViewModel class.
 */
fun filterAndSort(
    tabs: List<TabEntry>,
    query: String,
    keepSelectedFirst: Boolean,
    reverse: Boolean = false,
): List<TabEntry> {
    val needle = query.trim()
    val matches = if (needle.isEmpty()) {
        tabs
    } else {
        tabs.filter { tab ->
            tab.title.contains(needle, ignoreCase = true) ||
                tab.url.contains(needle, ignoreCase = true)
        }
    }
    val ordered = if (reverse) matches.reversed() else matches
    if (!keepSelectedFirst) return ordered
    val (selected, rest) = ordered.partition { it.selected }
    return selected + rest
}

/**
 * Maps a visual drawer index to the manager's tab-strip index. In bottom-bar mode the drawer
 * is reversed, so the last manager tab is shown first.
 */
fun displayIndexToManagerIndex(displayIndex: Int, total: Int, reversed: Boolean): Int =
    if (!reversed) displayIndex else (total - 1 - displayIndex).coerceAtLeast(0)

/** Inverse of [displayIndexToManagerIndex]. */
fun managerIndexToDisplayIndex(managerIndex: Int, total: Int, reversed: Boolean): Int =
    if (!reversed) managerIndex else (total - 1 - managerIndex).coerceAtLeast(0)
