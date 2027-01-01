package com.hyperdm.browser.manage

import com.hyperdm.browser.session.IdGenerator
import com.hyperdm.core.network.UrlRedaction
import java.util.concurrent.ConcurrentHashMap

/**
 * Durable backing store for [BookmarkStore].
 *
 * The port is synchronous because [BookmarkStore]'s public API is synchronous. Implementations
 * (the Room adapter lives in `:storage`) may perform disk I/O, so callers should invoke store
 * operations from a background thread rather than the main thread. Implementations must be
 * safe to call from whichever thread the store is used on.
 */
interface BookmarkPersistence {

    /** All persisted bookmarks, in any order. */
    fun loadAll(): List<Bookmark>

    /** Inserts [bookmark], replacing any row with the same id. */
    fun upsert(bookmark: Bookmark)

    /** Removes the bookmark with [id]; returns true when a row existed. */
    fun remove(id: String): Boolean

    /** Removes every persisted bookmark. */
    fun clear()

    /**
     * Non-blocking variant of [loadAll] for coroutine callers.
     *
     * The default delegates to the blocking method, so existing implementations and test fakes
     * keep working; adapters that can suspend (Room) override it to avoid blocking a thread.
     */
    suspend fun loadAllSuspend(): List<Bookmark> = loadAll()

    /** Non-blocking variant of [upsert]; defaults to the blocking method. */
    suspend fun upsertSuspend(bookmark: Bookmark) = upsert(bookmark)

    /** Non-blocking variant of [remove]; defaults to the blocking method. */
    suspend fun removeSuspend(id: String): Boolean = remove(id)

    /** Non-blocking variant of [clear]; defaults to the blocking method. */
    suspend fun clearSuspend() = clear()
}

/**
 * Bookmark store.
 *
 * Records are keyed by id and listed newest-first. The store is bounded: when
 * [MAX_BOOKMARKS] is reached the oldest record is dropped so memory stays bounded. Adding a
 * bookmark for the same tab and source page is idempotent (returns the existing record).
 *
 * When a [BookmarkPersistence] is supplied, existing records are loaded on construction and
 * every mutation (add, eviction, remove, clear) is mirrored to it, so a later store instance
 * over the same backing storage sees the same bookmarks. With `null` the store is memory-only.
 *
 * Labels are always redacted `host/…` values ([UrlRedaction]); a raw URL never appears in a
 * rendered, filtered, or exported result.
 */
class BookmarkStore(
    private val ids: IdGenerator = IdGenerator.random(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val persistence: BookmarkPersistence? = null,
) {

    private val byId = ConcurrentHashMap<String, Bookmark>()

    init {
        if (persistence != null) {
            persistence.loadAll().forEach { byId[it.id] = it }
            trimToBound()
        }
    }

    /** Adds a bookmark; returns null when the source is not a valid HTTP(S) page URL. */
    fun add(tabId: String?, sourceUrl: String, title: String): Bookmark? {
        val normalized = UrlSanitizer.normalizePageUrl(sourceUrl) ?: return null
        byId.values.firstOrNull { it.tabId == tabId && it.sourceUrl == normalized }?.let { return it }
        val bookmark = Bookmark(
            id = ids.next(),
            tabId = tabId,
            title = UrlSanitizer.sanitizeTitle(title),
            urlLabel = UrlRedaction.hostLabel(normalized),
            savedAtEpochMs = clock(),
            sourceUrl = normalized,
        )
        byId[bookmark.id] = bookmark
        persistence?.upsert(bookmark)
        trimToBound()
        return bookmark
    }

    fun get(id: String): Bookmark? = byId[id]

    fun remove(id: String): Boolean {
        val removed = byId.remove(id) != null
        if (removed) persistence?.remove(id)
        return removed
    }

    /** Newest first; optional case-insensitive substring filter over title and label. */
    fun list(query: String? = null): List<Bookmark> {
        val q = query?.trim()?.lowercase().orEmpty()
        return byId.values
            .filter { q.isEmpty() || it.title.lowercase().contains(q) || it.urlLabel.lowercase().contains(q) }
            .sortedWith(compareByDescending<Bookmark> { it.savedAtEpochMs }.thenByDescending { it.id })
    }

    fun size(): Int = byId.size

    fun clear() {
        byId.clear()
        persistence?.clear()
    }

    /** Drops the oldest records past [MAX_BOOKMARKS], removing them from persistence too. */
    private fun trimToBound() {
        while (byId.size > MAX_BOOKMARKS) {
            val oldest = byId.values.minByOrNull { it.savedAtEpochMs } ?: break
            if (byId.remove(oldest.id) != null) persistence?.remove(oldest.id)
        }
    }

    companion object {
        const val MAX_BOOKMARKS = 2000
    }
}
