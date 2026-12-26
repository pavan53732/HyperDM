package com.hyperdm.app.settings

import java.util.Locale

/** Plain-string search record so filtering is 100% JVM-testable without Android resources. */
data class SettingsSearchEntry(
    val id: String,
    val title: String,
    val subtitle: String,
    val group: String,
    val keywords: List<String> = emptyList(),
)

/**
 * Searches settings across all categories (2.22.1).
 *
 * - Locale-safe: lowercasing uses [Locale.ROOT], so Turkish (tr) or Azeri locales never turn
 *   ASCII `I` into dotless `ı` during keyword matching.
 * - Multi-token AND semantics: every whitespace-separated query token must match somewhere.
 * - Ranked: entries matching every token in their title come before entries that only match
 *   subtitle, group, or keywords; ties preserve input display order (stable sort).
 */
fun searchSettings(query: String, entries: List<SettingsSearchEntry>): List<SettingsSearchEntry> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return entries

    val tokens = trimmed.lowercase(Locale.ROOT).split(WHITESPACE).filter { it.isNotBlank() }
    if (tokens.isEmpty()) return entries

    val scored = ArrayList<Pair<Int, SettingsSearchEntry>>(entries.size)
    for (entry in entries) {
        val title = entry.title.lowercase(Locale.ROOT)
        val subtitle = entry.subtitle.lowercase(Locale.ROOT)
        val group = entry.group.lowercase(Locale.ROOT)
        val keywords = entry.keywords.map { it.lowercase(Locale.ROOT) }

        var score = 0
        var matchesAll = true
        for (token in tokens) {
            val inTitle = title.contains(token)
            val inOther = inTitle || subtitle.contains(token) || group.contains(token) ||
                keywords.any { it.contains(token) }
            if (!inOther) {
                matchesAll = false
                break
            }
            if (!inTitle) score += 1
        }
        if (matchesAll) scored.add(score to entry)
    }
    return scored.sortedBy { it.first }.map { it.second }
}

private val WHITESPACE = Regex("\\s+")
