package com.hyperdm.browser.tabs

import com.hyperdm.browser.session.PrivacyMode

/** A closed tab record kept in memory so it can be restored or listed as recently closed. */
data class ClosedTab(
    val tabId: String,
    val url: String,
    val title: String = "",
    val privacyMode: PrivacyMode = PrivacyMode.NORMAL,
    val muted: Boolean = false,
    val desktopMode: Boolean? = null,
    /** Position in the tab strip when it was closed, used to restore it in place. */
    val index: Int = 0,
)

/**
 * Bounded in-memory list of recently closed tabs plus the last close batch for Undo.
 *
 * Newest entries come first. Recording a batch (a multi-close or Close all) replaces the Undo
 * target with that batch; [undoLast] returns it once and removes those entries from the list.
 * Nothing here is persisted: private tabs never reach durable storage and ordinary closed tabs
 * are only kept for the current process.
 */
class RecentlyClosedTabs(private val maxEntries: Int = DEFAULT_MAX_ENTRIES) {

    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    private val entries = ArrayDeque<ClosedTab>()
    private var lastBatch: List<ClosedTab> = emptyList()

    /** Records [batch] as both recently closed entries and the current Undo target. */
    fun record(batch: List<ClosedTab>) {
        if (batch.isEmpty()) return
        lastBatch = batch.toList()
        for (tab in batch) {
            removeEntry(tab.tabId)
            entries.addFirst(tab)
        }
        while (entries.size > maxEntries) entries.removeLast()
    }

    /** Recently closed tabs, newest first. */
    fun all(): List<ClosedTab> = entries.toList()

    /** The batch the Undo action would restore, newest first. */
    fun undoBatch(): List<ClosedTab> = lastBatch

    val canUndo: Boolean get() = lastBatch.isNotEmpty()

    /**
     * Pops the last close batch for Undo and drops its entries from the recently-closed list.
     * Returns null when there is nothing to undo.
     */
    fun undoLast(): List<ClosedTab>? {
        val batch = lastBatch
        if (batch.isEmpty()) return null
        lastBatch = emptyList()
        batch.forEach { removeEntry(it.tabId) }
        return batch
    }

    /** Removes and returns the most recent entry for [tabId], or null when it is not listed. */
    fun take(tabId: String): ClosedTab? {
        val entry = entries.firstOrNull { it.tabId == tabId } ?: return null
        removeEntry(tabId)
        if (lastBatch.any { it.tabId == tabId }) {
            lastBatch = lastBatch.filterNot { it.tabId == tabId }
        }
        return entry
    }

    fun clear() {
        entries.clear()
        lastBatch = emptyList()
    }

    private fun removeEntry(tabId: String) {
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().tabId == tabId) iterator.remove()
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 20
    }
}
