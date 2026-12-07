package com.hyperdm.media.filter

import com.hyperdm.media.filter.FilterUrl.Target

/**
 * Compiled rule store. Patterns are converted to anchored regexes once at construction,
 * so every match call is a cheap, side-effect-free scan. Instances are immutable and
 * thread-safe after construction.
 *
 * This is deliberately not an index: the synthetic ruleset is a handful of rules, and
 * match cost is microseconds. A real list loader (see [FilterRuleSource]) will need a
 * bucket-by-host or trie index over the compiled patterns; the matching semantics stay
 * the same.
 */
internal class FilterRuleMatcher(rules: List<FilterRule>) {

    private val byCategory: Map<FilterRuleCategory, List<Compiled>> =
        rules.groupBy { it.category }.mapValues { (_, categoryRules) ->
            categoryRules.map { Compiled(it) }
        }

    /** True when [url] matches any compiled rule in one of [categories]. */
    fun matches(url: String, vararg categories: FilterRuleCategory): Boolean {
        val target = FilterUrl.target(url) ?: return false
        return categories.any { category ->
            byCategory[category].orEmpty().any { it.matches(target) }
        }
    }

    private class Compiled(rule: FilterRule) {
        private val hostRegex = globToRegex(rule.hostPattern)
        private val pathRegex = rule.pathPattern?.let { globToRegex(it) }

        fun matches(target: Target): Boolean =
            hostRegex.matches(target.host) && (pathRegex == null || pathRegex.matches(target.path))
    }
}

/**
 * Converts the minimal wildcard syntax to an anchored, case-insensitive regex.
 * `*` → any run of characters; `^` → one URL separator or end-of-string.
 */
private fun globToRegex(glob: String): Regex {
    val sb = StringBuilder("^")
    for (ch in glob) {
        when (ch) {
            '*' -> sb.append(".*")
            '^' -> sb.append("(?:[^a-z0-9._%-]|$)")
            else -> sb.append(Regex.escape(ch.toString()))
        }
    }
    sb.append('$')
    return Regex(sb.toString(), RegexOption.IGNORE_CASE)
}
