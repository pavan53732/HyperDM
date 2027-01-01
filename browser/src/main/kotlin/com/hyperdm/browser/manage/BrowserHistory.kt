package com.hyperdm.browser.manage

import com.hyperdm.browser.session.HistoryRecorder
import com.hyperdm.browser.session.IdGenerator
import com.hyperdm.browser.session.TabSession
import com.hyperdm.core.network.UrlRedaction
import kotlin.collections.ArrayDeque

/**
 * Durable backing store for [BrowserHistory].
 *
 * The port is synchronous because [BrowserHistory]'s recorder API is synchronous. Implementations
 * (the Room adapter lives in `:storage`) may perform disk I/O, so callers should invoke store
 * operations from a background thread rather than the main thread.
 */
interface HistoryPersistence {

    /** All persisted entries, in any order. */
    fun loadAll(): List<HistoryEntry>

    /** Inserts [entry], replacing any row with the same id. */
    fun insert(entry: HistoryEntry)

    /** Removes the entry with [id]; returns true when a row existed. */
    fun remove(id: String): Boolean

    /** Removes every persisted entry. */
    fun clear()

    /**
     * Non-blocking variant of [loadAll] for coroutine callers.
     *
     * The default delegates to the blocking method, so existing implementations and test fakes
     * keep working; adapters that can suspend (Room) override it to avoid blocking a thread.
     */
    suspend fun loadAllSuspend(): List<HistoryEntry> = loadAll()

    /** Non-blocking variant of [insert]; defaults to the blocking method. */
    suspend fun insertSuspend(entry: HistoryEntry) = insert(entry)

    /** Non-blocking variant of [remove]; defaults to the blocking method. */
    suspend fun removeSuspend(id: String): Boolean = remove(id)

    /** Non-blocking variant of [clear]; defaults to the blocking method. */
    suspend fun clearSuspend() = clear()
}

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
 *
 * When a [HistoryPersistence] is supplied, existing entries are loaded on construction and every
 * mutation (record, eviction, remove, clear) is mirrored to it asynchronously (see
 * [PersistenceWrites]), so a later instance over the same backing storage sees the same history
 * without recording a visit ever blocking the caller on disk I/O. With `null` the recorder is
 * memory-only.
 */
class BrowserHistory(
    private val ids: IdGenerator = IdGenerator.random(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxEntries: Int = MAX_ENTRIES,
    private val persistence: HistoryPersistence? = null,
) : HistoryRecorder {

    private val entries = ArrayDeque<HistoryEntry>()

    /**
     * Mirrors a mutation to [persistence] without blocking the caller. The deque is already
     * updated, so recording a visit from the UI thread returns immediately; the write is queued on
     * the ordered [PersistenceWrites] scope and lands in the order the mutations were requested.
     */
    private fun persist(block: (HistoryPersistence) -> Unit) {
        val target = persistence ?: return
        PersistenceWrites.submit { block(target) }
    }

    init {
        if (persistence != null) {
            val loaded = persistence.loadAll()
                .sortedWith(compareByDescending<HistoryEntry> { it.visitedAtEpochMs }.thenByDescending { it.id })
            synchronized(entries) {
                // Oldest first, matching the deque invariant (newest at the tail).
                entries.addAll(loaded.asReversed())
                trimToBoundLocked()
            }
        }
    }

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
            persist { it.insert(entry) }
            trimToBoundLocked()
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
                persist { it.remove(id) }
                return@synchronized true
            }
        }
        false
    }

    fun clear() {
        synchronized(entries) {
            entries.clear()
            persist { it.clear() }
        }
    }

    fun size(): Int = synchronized(entries) { entries.size }

    /** Drops the oldest entries past [maxEntries], removing them from persistence too. */
    private fun trimToBoundLocked() {
        while (entries.size > maxEntries) {
            val evicted = entries.removeFirst()
            persist { it.remove(evicted.id) }
        }
    }

    companion object {
        const val MAX_ENTRIES = 100
    }
}
