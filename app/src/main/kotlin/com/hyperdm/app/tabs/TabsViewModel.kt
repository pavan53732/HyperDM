package com.hyperdm.app.tabs

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.tabs.TabEntry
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
            )
            if (tabId != null) tabManager.select(tabId)
        }
    }

    /** Closes [tabId] and releases its renderer, listeners, and document. */
    fun closeTab(tabId: String) {
        viewModelScope.launch { tabManager.close(tabId) }
    }

    /** Closes each id in [tabIds]; the manager re-selects a surviving tab as needed. */
    fun closeTabs(tabIds: Collection<String>) {
        if (tabIds.isEmpty()) return
        val ids = tabIds.toList()
        viewModelScope.launch { ids.forEach { tabManager.close(it) } }
    }

    fun closeAllTabs() {
        viewModelScope.launch { tabManager.closeAll() }
    }

    /** Re-queues a FAILED tab. */
    fun retryTab(tabId: String) {
        viewModelScope.launch { tabManager.retry(tabId) }
    }

    /** Memory-pressure entry point: releases every renderer except the selected tab's. */
    fun releaseInactiveTabs() {
        viewModelScope.launch { tabManager.suspendInactive() }
    }
}

/**
 * Filters [tabs] by a case-insensitive [query] over title and URL, and moves the selected tab to
 * the front when [keepSelectedFirst] is true. A blank query matches everything.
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
    if (!keepSelectedFirst) return matches
    val (selected, rest) = matches.partition { it.selected }
    return selected + rest
}
