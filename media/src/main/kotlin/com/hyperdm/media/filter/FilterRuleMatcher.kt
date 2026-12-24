package com.hyperdm.media.filter

/** Compiled navigation/subresource policy. It retains no request URLs. */
class FilterRuleMatcher(rules: List<FilterRule>) {
    private val byCategory = rules.groupBy { it.category }.mapValues { (_, rules) -> rules.map { Compiled(it) } }

    fun matches(url: String, vararg categories: FilterRuleCategory): Boolean {
        val target = FilterUrl.target(url) ?: return false
        return categories.any { category -> byCategory[category].orEmpty().any { it.matches(target) } }
    }

    fun matchSubresource(url: String, sourceHost: String? = null): FilterMatch? {
        val target = FilterUrl.target(url) ?: return null
        val candidates = byCategory[FilterRuleCategory.SUBRESOURCE].orEmpty().filter { candidate ->
            candidate.rule.appliesToSource(sourceHost) && candidate.matches(target)
        }
        return candidates.lastOrNull { it.rule.exception }?.toMatch(MatchAction.ALLOW)
            ?: candidates.firstOrNull()?.toMatch(MatchAction.BLOCK)
    }

    private class Compiled(val rule: FilterRule) {
        private val hostRegex = globToRegex(rule.hostPattern)
        private val pathRegex = rule.pathPattern?.let { globToRegex(it) }
        fun matches(target: FilterUrl.Target): Boolean = hostRegex.matches(target.host) &&
            (pathRegex == null || pathRegex.matches(target.path))
        fun toMatch(action: MatchAction) = FilterMatch(rule, action, rule.sourceName, rule.source.orEmpty())
    }
}

private fun FilterRule.appliesToSource(sourceHost: String?): Boolean {
    if (domains.isEmpty()) return true
    if (sourceHost == null) return false
    if (domains.any { it.startsWith("~") && sourceHost.endsWith(it.drop(1), true) }) return false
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
