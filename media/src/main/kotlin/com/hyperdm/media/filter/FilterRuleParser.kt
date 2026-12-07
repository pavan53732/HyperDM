package com.hyperdm.media.filter

/**
 * Parser for the minimal rule line syntax used by HyperDM's filter engine.
 *
 * One rule per line, lowercase tokens, `!` starts a comment, blank lines ignored:
 *  - `popup||host^path`  → [FilterRuleCategory.POPUP]
 *  - `document||host^path` → [FilterRuleCategory.DOCUMENT]
 *  - `||host^path`       → [FilterRuleCategory.SUBRESOURCE]
 *
 * `^` separates host from path; a line ending at `^` (no path) is a domain-only rule
 * ([FilterRule.pathPattern] == null). Lines that do not follow the syntax are skipped,
 * so a future real-list loader can feed this parser without failing on unknown syntax —
 * unsupported syntax lines are simply not loaded (the loading layer records the skip
 * count for diagnostics).
 */
object FilterRuleParser {

    /** Parses a whole list text; comments, blanks, and invalid lines are skipped. */
    fun parse(text: String): List<FilterRule> =
        text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("!") }
            .mapNotNull { parseLine(it) }
            .toList()

    /** Parses one rule line, or null when the line is not a supported rule. */
    fun parseLine(line: String): FilterRule? {
        var rest = line
        val category = when {
            rest.startsWith("popup||") -> {
                rest = rest.removePrefix("popup||")
                FilterRuleCategory.POPUP
            }
            rest.startsWith("document||") -> {
                rest = rest.removePrefix("document||")
                FilterRuleCategory.DOCUMENT
            }
            rest.startsWith("||") -> {
                rest = rest.removePrefix("||")
                FilterRuleCategory.SUBRESOURCE
            }
            else -> return null
        }

        val host = rest.substringBefore('^')
        val path = rest.substringAfter('^', "")
        if (host.isEmpty()) return null
        if (host.any { !it.isLetterOrDigit() && it !in "*.-" }) return null

        return FilterRule(
            category = category,
            hostPattern = host,
            pathPattern = path.ifEmpty { null },
            source = line,
        )
    }
}
