package com.hyperdm.media.filter

import java.util.Locale

/** A scoped CSS hide rule. CSS is never interpreted as a network rule or page URL. */
data class CosmeticRule(
    val domains: List<String>,
    val selector: String,
    val source: String = "local",
) {
    fun appliesTo(host: String): Boolean {
        val hostname = host.lowercase(Locale.US)
        if (domains.any { it.startsWith('~') && it.drop(1).matchesDomain(hostname) }) return false
        val included = domains.filterNot { it.startsWith('~') }
        return included.isEmpty() || included.any { it.matchesDomain(hostname) }
    }

    private fun String.matchesDomain(host: String) = host == this || host.endsWith(".$this")
}

object CosmeticRuleParser {
    /** Rejects active CSS constructs and non-ASCII control characters instead of executing them. */
    fun parse(text: String): List<CosmeticRule> = text.lineSequence().mapNotNull { line ->
        val rule = line.trim()
        if (rule.isEmpty() || rule.startsWith('!')) return@mapNotNull null
        val marker = rule.indexOf("##")
        if (marker < 0) return@mapNotNull null
        val domains = rule.substring(0, marker).split(',').map { it.trim().lowercase(Locale.US) }
            .filter { it.isNotEmpty() }
        if (domains.any { it.any { char -> !(char.isLetterOrDigit() || char == '-' || char == '.' || char == '~') } }) {
            return@mapNotNull null
        }
        val selector = rule.substring(marker + 2).trim()
        if (selector.isEmpty() || selector.length > 512 || selector.any { it.isISOControl() } ||
            ACTIVE_CSS.any { selector.contains(it, ignoreCase = true) }) return@mapNotNull null
        CosmeticRule(domains, selector)
    }.toList()

    /** JS-isolated text; every selector is encoded without raw page URL/cookie data. */
    fun script(rules: List<CosmeticRule>): String {
        val rulesJson = rules.joinToString(",") { rule ->
            "{\"source\":${quote(rule.source)},\"selector\":${quote(rule.selector)}}"
        }
        return "[$rulesJson].forEach(function(rule){" +
            "try{var style=document.createElement('style');" +
            "style.textContent=rule.selector+'{display:none !important;visibility:hidden !important;}';" +
            "(document.head||document.documentElement).appendChild(style);}catch(e){}});"
    }

    private fun quote(value: String): String = buildString {
        append('"')
        value.forEach { char -> if (char == '\\' || char == '"') append('\\'); append(char) }
        append('"')
    }

    private val ACTIVE_CSS = listOf("<", ">", "url(", "expression(", "javascript:", "behavior:", "-moz-binding")
}
