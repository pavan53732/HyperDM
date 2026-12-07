package com.hyperdm.browser.manage

import com.hyperdm.browser.session.IdGenerator
import com.hyperdm.core.network.UrlRedaction
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory bookmark store.
 *
 * Records are keyed by id and listed newest-first. The store is bounded: when
 * [MAX_BOOKMARKS] is reached the oldest record is dropped so memory stays bounded. Adding a
 * bookmark for the same tab and source page is idempotent (returns the existing record).
 *
 * Labels are always redacted `host/…` values ([UrlRedaction]); a raw URL never appears in a
 * rendered, filtered, or exported result.
 */
class BookmarkStore(
    private val ids: IdGenerator = IdGenerator.random(),
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private val byId = ConcurrentHashMap<String, Bookmark>()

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
        while (byId.size > MAX_BOOKMARKS) {
            val oldest = byId.values.minByOrNull { it.savedAtEpochMs } ?: break
            byId.remove(oldest.id)
        }
        return bookmark
    }

    fun get(id: String): Bookmark? = byId[id]

    fun remove(id: String): Boolean = byId.remove(id) != null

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
    }

    companion object {
        const val MAX_BOOKMARKS = 2000
    }
}
