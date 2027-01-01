package com.hyperdm.media.filter

/** Compiled navigation/subresource policy. It retains no request URLs. */
class FilterRuleMatcher(rules: List<FilterRule>) {
    private val byCategory: Map<FilterRuleCategory, RuleIndex> =
        rules.groupBy { it.category }.mapValues { (_, categoryRules) -> RuleIndex(categoryRules) }

    fun matches(url: String, vararg categories: FilterRuleCategory): Boolean {
        val target = FilterUrl.target(url) ?: return false
        return categories.any { category ->
            val index = byCategory[category] ?: return@any false
            index.block.anyMatch(target) || index.exception.anyMatch(target)
        }
    }

    fun matchSubresource(url: String, sourceHost: String? = null): FilterMatch? {
        val target = FilterUrl.target(url) ?: return null
        val index = byCategory[FilterRuleCategory.SUBRESOURCE] ?: return null
        // Block rules are evaluated first: without a blocking match there is nothing to except from.
        val blocked = index.block.matching(target, sourceHost)
        if (blocked.isEmpty()) return null
        // Last match wins on both sides, so a later block rule overrides an earlier one.
        return index.exception.matching(target, sourceHost).lastOrNull()?.toMatch(MatchAction.ALLOW)
            ?: blocked.last().toMatch(MatchAction.BLOCK)
    }

    private class Compiled(val rule: FilterRule, val order: Int) {
        // Compiled on first use so host-suffix rules never pay for a regex. PUBLICATION keeps
        // concurrent subresource threads off a per-rule monitor; a duplicate compile is harmless
        // because the result is immutable.
        private val hostRegex by lazy(LazyThreadSafetyMode.PUBLICATION) { globToRegex(rule.hostPattern) }
        private val pathRegex by lazy(LazyThreadSafetyMode.PUBLICATION) {
            rule.pathPattern?.let { globToRegex(it) }
        }
        fun matches(target: FilterUrl.Target): Boolean = hostRegex.matches(target.host) &&
            (pathRegex == null || pathRegex.matches(target.path))
        fun toMatch(action: MatchAction) = FilterMatch(rule, action, rule.sourceName, rule.source.orEmpty())
    }

    private class HostEntry(val compiled: Compiled, val exact: Boolean)

    /** Block and exception rules of one category, each with its own host-suffix and token indexes. */
    private class RuleIndex(rules: List<FilterRule>) {
        val block = CategoryIndex(rules.filterNot { it.exception })
        val exception = CategoryIndex(rules.filter { it.exception })
    }

    private class CategoryIndex(rules: List<FilterRule>) {
        private val hostIndex = HashMap<String, MutableList<HostEntry>>()
        private val tokenIndex = HashMap<String, MutableList<Compiled>>()
        private val fallback = ArrayList<Compiled>()

        init {
            rules.forEachIndexed { order, rule ->
                val compiled = Compiled(rule, order)
                val suffix = hostSuffixKey(rule.hostPattern)
                if (rule.pathPattern == null && suffix != null) {
                    val exact = !rule.hostPattern.startsWith("*.")
                    hostIndex.getOrPut(suffix) { ArrayList() } += HostEntry(compiled, exact)
                } else {
                    val token = safeToken(rule.hostPattern, rule.pathPattern)
                    if (token == null) fallback += compiled
                    else tokenIndex.getOrPut(token) { ArrayList() } += compiled
                }
            }
        }

        fun anyMatch(target: FilterUrl.Target): Boolean = candidates(target).any { it.matches(target) }

        fun matching(target: FilterUrl.Target, sourceHost: String?): List<Compiled> = candidates(target)
            .filter { it.rule.appliesToSource(sourceHost) && it.matches(target) }
            .sortedBy { it.order }

        private fun candidates(target: FilterUrl.Target): List<Compiled> {
            val out = ArrayList<Compiled>()
            collectHostMatches(target.host, out)
            if (tokenIndex.isNotEmpty() || fallback.isNotEmpty()) {
                val tokens = LinkedHashSet<String>()
                tokens += tokensOf(target.host)
                tokens += tokensOf(target.path)
                for (token in tokens) tokenIndex[token]?.let { out += it }
                out += fallback
            }
            return out
        }

        /** Walks the host labels from the full host up to the TLD, so no regex is needed. */
        private fun collectHostMatches(host: String, out: MutableList<Compiled>) {
            if (hostIndex.isEmpty()) return
            var level = host.lowercase()
            var full = true
            while (true) {
                hostIndex[level]?.forEach { entry -> if (full || !entry.exact) out += entry.compiled }
                val dot = level.indexOf('.')
                if (dot < 0) return
                level = level.substring(dot + 1)
                full = false
            }
        }
    }
}

private fun FilterRule.appliesToSource(sourceHost: String?): Boolean {
    if (domains.isEmpty()) return true
    if (sourceHost == null) return false
    // Exclusions need a label boundary: "~example.com" must not exclude "notexample.com".
    val excluded = domains.any { domain ->
        if (!domain.startsWith("~")) return@any false
        val host = domain.drop(1)
        host.isNotEmpty() &&
            (sourceHost.equals(host, ignoreCase = true) || sourceHost.endsWith(".$host", ignoreCase = true))
    }
    if (excluded) return false
    val includes = domains.filterNot { it.startsWith("~") }
    return includes.isEmpty() || includes.any { sourceHost == it || sourceHost.endsWith(".$it", true) }
}

data class FilterMatch(val rule: FilterRule, val action: MatchAction, val sourceName: String, val sourceRule: String)
enum class MatchAction { ALLOW, BLOCK }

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

/**
 * Lowercase host suffix for patterns that can be matched by plain string comparison, or null when
 * the pattern needs a regex. Only an exact host or a single leading "*." is accepted.
 */
private fun hostSuffixKey(hostPattern: String): String? {
    val pattern = hostPattern.lowercase()
    val suffix = if (pattern.startsWith("*.")) pattern.substring(2) else pattern
    if (suffix.isEmpty() || suffix.any { it == '*' || it == '^' }) return null
    return suffix
}

/**
 * Longest alphanumeric run (3+ chars) that is guaranteed to appear as a whole token in any URL the
 * rule matches. Runs touching a '*' are skipped: the wildcard may extend them ("video*" also
 * matches "videos"), which would make the token an unsound index key.
 */
private fun safeToken(hostPattern: String, pathPattern: String?): String? {
    var best: String? = null
    for (pattern in listOfNotNull(hostPattern, pathPattern)) {
        for (token in safeTokens(pattern)) {
            if (best == null || token.length > best.length) best = token
        }
    }
    return best
}

private fun safeTokens(pattern: String): List<String> {
    val out = ArrayList<String>()
    var start = -1
    for (index in 0..pattern.length) {
        if (index < pattern.length && isAsciiAlnum(pattern[index])) {
            if (start < 0) start = index
            continue
        }
        if (start >= 0) {
            val before = if (start == 0) null else pattern[start - 1]
            val after = if (index == pattern.length) null else pattern[index]
            if (index - start >= 3 && before != '*' && after != '*') {
                out += pattern.substring(start, index).lowercase()
            }
            start = -1
        }
    }
    return out
}

/** Maximal ASCII alphanumeric runs of [value], lowercased; mirrors the token boundaries above. */
private fun tokensOf(value: String): Set<String> {
    val out = LinkedHashSet<String>()
    var start = -1
    for (index in 0..value.length) {
        if (index < value.length && isAsciiAlnum(value[index])) {
            if (start < 0) start = index
            continue
        }
        if (start >= 0) {
            if (index - start >= 3) out += value.substring(start, index).lowercase()
            start = -1
        }
    }
    return out
}

private fun isAsciiAlnum(ch: Char): Boolean = ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9'
