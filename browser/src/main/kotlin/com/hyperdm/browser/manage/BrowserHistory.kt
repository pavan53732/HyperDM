package com.hyperdm.browser.manage

import com.hyperdm.browser.session.HistoryRecorder
import com.hyperdm.browser.session.IdGenerator
import com.hyperdm.browser.session.TabSession
import com.hyperdm.core.network.UrlRedaction
import kotlin.collections.ArrayDeque

/**
 * Bounded recent-history recorder for ordinary tabs.
 *
 * Implements [HistoryRecorder] so it can be registered on the tab registry. Private tabs are
 * excluded twice: [TabSession] already never invokes the recorder for private tabs, and this
 * class additionally ignores any private tab (defense in depth), so private browsing creates no
 * history entries.
 *
 * Only the most recent [maxEntries] visits are kept; older visits are dropped. Each entry holds
 * a redacted `host/…` label ([UrlRedaction]); the normalized source URL is kept internally for
 * reopening.
 */
class BrowserHistory(
    private val ids: IdGenerator = IdGenerator.random(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxEntries: Int = MAX_ENTRIES,
) : HistoryRecorder {

    private val entries = ArrayDeque<HistoryEntry>()

    override fun recordCommittedVisit(tab: TabSession, url: String) {
        if (tab.isPrivate) return
        val normalized = UrlSanitizer.normalizePageUrl(url) ?: return
        val entry = HistoryEntry(
            id = ids.next(),
            tabId = tab.tabId,
            urlLabel = UrlRedaction.hostLabel(normalized),
            title = UrlSanitizer.sanitizeTitle(tab.navigation.value.title),
            visitedAtEpochMs = clock(),
            sourceUrl = normalized,
        )
        synchronized(entries) {
            entries.addLast(entry)
            while (entries.size > maxEntries) entries.removeFirst()
        }
    }

    /** Newest first; optional case-insensitive substring filter over title and label. */
    fun recent(query: String? = null): List<HistoryEntry> {
        val q = query?.trim()?.lowercase().orEmpty()
        return synchronized(entries) {
            entries.toList()
                .filter { q.isEmpty() || it.title.lowercase().contains(q) || it.urlLabel.lowercase().contains(q) }
                .asReversed()
        }
    }

    fun remove(id: String): Boolean = synchronized(entries) {
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().id == id) {
                iterator.remove()
                return@synchronized true
            }
        }
        false
    }

    fun clear() {
        synchronized(entries) { entries.clear() }
    }

    fun size(): Int = synchronized(entries) { entries.size }

    companion object {
        const val MAX_ENTRIES = 100
    }
}
