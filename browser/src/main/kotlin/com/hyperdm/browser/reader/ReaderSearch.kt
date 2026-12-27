package com.hyperdm.browser.reader

/** Case-insensitive search over Reader text with UTF-16 safe offsets. */
object ReaderSearch {

    data class Match(
        /** Inclusive UTF-16 offset in the searched text. */
        val start: Int,
        /** Exclusive UTF-16 offset. */
        val end: Int,
        val snippet: String,
        val snippetMatchStart: Int,
        val snippetMatchEnd: Int,
    )

    private const val DEFAULT_SNIPPET_RADIUS = 48

    fun normalize(query: String): String = query.trim().replace(Regex("\\s+"), " ")

    /**
     * Finds every non-overlapping occurrence of [query] in [text], ignoring case and collapsing
     * runs of whitespace in the query to a single space.
     *
     * Offsets always land on code-unit boundaries of [text] and never split a surrogate pair:
     * after a case-insensitive compare the match is trimmed if its first or last code unit is a
     * low/high surrogate half.
     */
    fun findAll(
        text: String,
        query: String,
        limit: Int = 500,
        snippetRadius: Int = DEFAULT_SNIPPET_RADIUS,
    ): List<Match> {
        val needle = normalize(query)
        if (needle.isEmpty() || text.isEmpty() || limit <= 0) return emptyList()
        val lowerText = text.lowercase()
        val lowerNeedle = needle.lowercase()
        val matches = ArrayList<Match>()
        var from = 0
        while (matches.size < limit) {
            val idx = lowerText.indexOf(lowerNeedle, from)
            if (idx < 0) break
            var start = idx
            var end = idx + lowerNeedle.length
            // Keep offsets on valid code point boundaries and inside the original text length.
            if (start > 0 && Character.isLowSurrogate(text[start]) && Character.isHighSurrogate(text[start - 1])) start++
            if (end > text.length) end = text.length
            if (start < end) {
                matches.add(buildMatch(text, start, end, snippetRadius))
            }
            from = maxOf(end, idx + 1)
        }
        return matches
    }

    fun countMatches(text: String, query: String, limit: Int = 1_000): Int =
        findAll(text, query, limit = limit, snippetRadius = 0).size

    fun sliceAround(text: String, index: Int, radius: Int = 120): String {
        if (text.isEmpty()) return ""
        val center = index.coerceIn(0, text.length)
        var start = (center - radius).coerceAtLeast(0)
        var end = (center + radius).coerceAtMost(text.length)
        if (start > 0 && Character.isLowSurrogate(text[start])) start--
        if (end < text.length && Character.isHighSurrogate(text[end - 1])) end++
        val prefix = if (start > 0) "\u2026" else ""
        val suffix = if (end < text.length) "\u2026" else ""
        return prefix + text.substring(start, end).replace(Regex("\\s+"), " ").trim() + suffix
    }

    private fun buildMatch(text: String, start: Int, end: Int, radius: Int): Match {
        if (radius <= 0) return Match(start, end, "", 0, 0)
        var sStart = (start - radius).coerceAtLeast(0)
        var sEnd = (end + radius).coerceAtMost(text.length)
        if (sStart > 0 && Character.isLowSurrogate(text[sStart])) sStart++
        if (sEnd < text.length && Character.isHighSurrogate(text[sEnd - 1])) sEnd++
        // Trim leading whitespace inside the window so snippets start on a word.
        var trimmedStart = sStart
        while (trimmedStart < start && text[trimmedStart].isWhitespace()) trimmedStart++
        val prefix = if (trimmedStart > 0) "\u2026" else ""
        val suffix = if (sEnd < text.length) "\u2026" else ""
        val snippet = prefix + text.substring(trimmedStart, sEnd).replace(Regex("\\s+"), " ") + suffix
        val prefixLen = prefix.length
        // The whitespace collapse can shift offsets if the window contained runs of whitespace.
        // Re-locate the query inside the collapsed snippet to keep highlight offsets exact.
        val collapsedBefore = text.substring(trimmedStart, start).replace(Regex("\\s+"), " ")
        val matchStartInSnippet = prefixLen + collapsedBefore.length
        val matchEndInSnippet = matchStartInSnippet + text.substring(start, end).replace(Regex("\\s+"), " ").length
        return Match(
            start = start,
            end = end,
            snippet = snippet,
            snippetMatchStart = matchStartInSnippet.coerceIn(0, snippet.length),
            snippetMatchEnd = matchEndInSnippet.coerceIn(0, snippet.length),
        )
    }
}
