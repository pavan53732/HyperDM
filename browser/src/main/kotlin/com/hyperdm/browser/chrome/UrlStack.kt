package com.hyperdm.browser.chrome

/** One committed URL in a tab's back/forward stack. */
data class UrlStackEntry(
    val url: String,
    val title: String = "",
)

/**
 * Bounded per-tab URL stack backing the Back long-press history menu.
 *
 * Committing a new URL drops any forward entries and appends the URL. Committing the current
 * URL (a reload) keeps the position and only refreshes the title. Entries are capped at
 * [MAX_ENTRIES] by dropping the oldest.
 */
data class UrlStack(
    val entries: List<UrlStackEntry> = emptyList(),
    val currentIndex: Int = -1,
) {
    val current: UrlStackEntry? get() = entries.getOrNull(currentIndex)

    val canGoBack: Boolean get() = currentIndex > 0

    val canGoForward: Boolean get() = currentIndex in 0 until entries.lastIndex

    /** Entries from oldest to newest; the current entry is at [currentIndex]. */
    fun commit(url: String, title: String = ""): UrlStack {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return this
        val existing = entries.getOrNull(currentIndex)
        if (existing != null && existing.url == trimmed) {
            if (title == existing.title) return this
            val updated = entries.toMutableList()
            updated[currentIndex] = existing.copy(title = title)
            return copy(entries = updated)
        }
        val kept = entries.take(currentIndex + 1)
        val next = (kept + UrlStackEntry(trimmed, title)).takeLast(MAX_ENTRIES)
        return UrlStack(entries = next, currentIndex = next.lastIndex)
    }

    /** Refreshes the current entry's title, ignoring updates with no current entry. */
    fun updateTitle(title: String): UrlStack {
        val existing = entries.getOrNull(currentIndex) ?: return this
        if (existing.title == title) return this
        val updated = entries.toMutableList()
        updated[currentIndex] = existing.copy(title = title)
        return copy(entries = updated)
    }

    /** Moves the current marker without changing entries; out-of-range indexes are ignored. */
    fun jump(index: Int): UrlStack =
        if (index in entries.indices) copy(currentIndex = index) else this

    /** Entries with newer pages first, for a most-recent-first history menu. */
    fun newestFirst(): List<UrlStackEntry> = entries.asReversed()

    companion object {
        const val MAX_ENTRIES: Int = 100
    }
}
