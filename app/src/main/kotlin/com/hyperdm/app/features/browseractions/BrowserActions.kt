package com.hyperdm.app.features.browseractions

import com.hyperdm.browser.tabs.TabManager

/**
 * Browser overflow actions that operate on the currently selected tab.
 */
object BrowserActions {

    /**
     * Clones the selected tab: opens a new tab with the same URL and privacy mode.
     *
     * Returns the new tab id, or null when no tab is selected or the tab limit was reached.
     * The URL is read from metadata only and is never logged.
     */
    suspend fun cloneTab(tabManager: TabManager): String? {
        val selected = tabManager.selected.value ?: return null
        return tabManager.openTab(url = selected.url, privacyMode = selected.privacyMode)
    }
}
