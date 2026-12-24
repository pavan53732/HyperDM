package com.hyperdm.browser.search

import com.hyperdm.browser.manage.Bookmark
import com.hyperdm.browser.manage.HistoryEntry

enum class SuggestionKind {
    SEARCH,
    OPEN_URL,
    HISTORY,
    BOOKMARK,
    REMOTE,
}

sealed interface SuggestionAction {
    data class OpenUrl(val url: String) : SuggestionAction
    data class Search(val query: String, val engineId: String) : SuggestionAction
}

/**
 * One row in the address-bar suggestion list.
 *
 * [title] and [displayUrl] are display text only; [action] carries the full URL or query used
 * for navigation. URL-shaped display text is already stripped of scheme and `www.`.
 */
data class AddressSuggestion(
    val id: String,
    val kind: SuggestionKind,
    val title: String,
    val displayUrl: String,
    val action: SuggestionAction,
)

/** A local history or bookmark page that can be suggested for an address-bar query. */
data class LocalSuggestionEntry(
    val id: String,
    val kind: SuggestionKind,
    val title: String,
    val url: String,
    val displayUrl: String,
    val timestampMs: Long,
)

/**
 * In-memory index of pages eligible for local suggestions. Built from the browser's own
 * history and bookmark records; only HTTP(S) pages with a visible display address are kept.
 */
class LocalSuggestionIndex(
    private val entries: List<LocalSuggestionEntry> = emptyList(),
) {
    val all: List<LocalSuggestionEntry> get() = entries

    companion object {
        fun from(
            history: List<HistoryEntry>,
            bookmarks: List<Bookmark>,
        ): LocalSuggestionIndex {
            val historyEntries = history.mapNotNull { entry ->
                entry.sourceUrl.toEntry(
                    id = "history:${entry.id}",
                    kind = SuggestionKind.HISTORY,
                    title = entry.title,
                    timestampMs = entry.visitedAtEpochMs,
                )
            }
            val bookmarkEntries = bookmarks.mapNotNull { bookmark ->
                bookmark.sourceUrl.toEntry(
                    id = "bookmark:${bookmark.id}",
                    kind = SuggestionKind.BOOKMARK,
                    title = bookmark.title,
                    timestampMs = bookmark.savedAtEpochMs,
                )
            }
            return LocalSuggestionIndex(historyEntries + bookmarkEntries)
        }

        private fun String.toEntry(
            id: String,
            kind: SuggestionKind,
            title: String,
            timestampMs: Long,
        ): LocalSuggestionEntry? {
            if (!startsWith("http://", ignoreCase = true) &&
                !startsWith("https://", ignoreCase = true)
            ) {
                return null
            }
            val display = UrlDisplayFormatter.format(this)
            if (display.isEmpty()) return null
            return LocalSuggestionEntry(
                id = id,
                kind = kind,
                title = title.trim().ifBlank { display },
                url = this,
                displayUrl = display,
                timestampMs = timestampMs,
            )
        }
    }
}

/**
 * Builds ranked address-bar suggestions from the typed input: direct URL open, engine search,
 * remote auto-suggestions, and local history/bookmark matches.
 */
class AddressSuggestionEngine(
    private val resolver: AddressInputResolver = AddressInputResolver(),
) {
    fun suggestions(
        query: String,
        settings: SearchProfileSettings,
        index: LocalSuggestionIndex,
        remoteSuggestions: List<String> = emptyList(),
        limit: Int = MAX_SUGGESTIONS,
    ): List<AddressSuggestion> {
        if (limit <= 0) return emptyList()
        val trimmed = query.trim()
        val engine = SearchEngineCatalog.find(settings.engineId)
        if (trimmed.isEmpty()) return recent(settings, index, limit)

        val resolved = resolver.resolve(trimmed, engine.id)
        val rows = mutableListOf<AddressSuggestion>()

        if (resolved is ResolvedAddress.Url) {
            val display = UrlDisplayFormatter.format(resolved.url)
            rows += AddressSuggestion(
                id = "open:${resolved.url}",
                kind = SuggestionKind.OPEN_URL,
                title = display.ifBlank { resolved.url },
                displayUrl = "",
                action = SuggestionAction.OpenUrl(resolved.url),
            )
        } else {
            rows += searchRow(trimmed, engine)
            remoteSuggestions.asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach { suggestion ->
                    rows += AddressSuggestion(
                        id = "remote:$suggestion",
                        kind = SuggestionKind.REMOTE,
                        title = suggestion,
                        displayUrl = engine.displayName,
                        action = SuggestionAction.Search(suggestion, engine.id),
                    )
                }
        }

        rows += localMatches(trimmed, settings, index)

        if (resolved is ResolvedAddress.Url) {
            rows += searchRow(trimmed, engine)
        }

        return rows.distinctBy { it.id }.take(limit)
    }

    private fun searchRow(query: String, engine: SearchEngine): AddressSuggestion =
        AddressSuggestion(
            id = "search:$query",
            kind = SuggestionKind.SEARCH,
            title = query,
            displayUrl = engine.displayName,
            action = SuggestionAction.Search(query, engine.id),
        )

    private fun recent(
        settings: SearchProfileSettings,
        index: LocalSuggestionIndex,
        limit: Int,
    ): List<AddressSuggestion> =
        index.all.asSequence()
            .filter { it.isEnabled(settings) }
            .sortedByDescending { it.timestampMs }
            .distinctBy { it.url.lowercase() }
            .take(limit)
            .map { it.toSuggestion() }
            .toList()

    private fun localMatches(
        query: String,
        settings: SearchProfileSettings,
        index: LocalSuggestionIndex,
    ): List<AddressSuggestion> {
        val needle = query.lowercase()
        val tokens = needle.split(WHITESPACE).filter { it.isNotEmpty() }
        val seenUrls = HashSet<String>()
        return index.all.asSequence()
            .filter { it.isEnabled(settings) }
            .mapNotNull { entry ->
                val score = score(entry, needle, tokens) ?: return@mapNotNull null
                entry to score
            }
            .sortedWith(
                compareByDescending<Pair<LocalSuggestionEntry, Int>> { it.second }
                    .thenByDescending { it.first.timestampMs },
            )
            .filter { (entry, _) -> seenUrls.add(entry.displayUrl.lowercase()) }
            .take(MAX_LOCAL_SUGGESTIONS)
            .map { (entry, _) -> entry.toSuggestion() }
            .toList()
    }

    private fun score(
        entry: LocalSuggestionEntry,
        needle: String,
        tokens: List<String>,
    ): Int? {
        val title = entry.title.lowercase()
        val url = entry.url.lowercase()
        val display = entry.displayUrl.lowercase()
        if (tokens.any { token -> token !in title && token !in url && token !in display }) {
            return null
        }

        var score = 10
        if (title.startsWith(needle)) {
            score += 60
        } else if (display.startsWith(needle)) {
            score += 55
        } else if (title.contains(needle)) {
            score += 40
        } else if (display.contains(needle) || url.contains(needle)) {
            score += 30
        }

        val host = display.substringBefore('/').substringBefore('?').substringBefore('#')
        if (host.startsWith(needle)) score += 50
        if (title.contains(needle) && display.contains(needle)) score += 5
        if (entry.kind == SuggestionKind.BOOKMARK) score += 3
        return score
    }

    private fun LocalSuggestionEntry.isEnabled(settings: SearchProfileSettings): Boolean =
        when (kind) {
            SuggestionKind.HISTORY -> settings.includeHistory
            SuggestionKind.BOOKMARK -> settings.includeBookmarks
            else -> false
        }

    private fun LocalSuggestionEntry.toSuggestion(): AddressSuggestion =
        AddressSuggestion(
            id = id,
            kind = kind,
            title = title,
            displayUrl = displayUrl,
            action = SuggestionAction.OpenUrl(url),
        )

    private companion object {
        const val MAX_SUGGESTIONS = 8
        const val MAX_LOCAL_SUGGESTIONS = 6
        val WHITESPACE = Regex("\\s+")
    }
}
