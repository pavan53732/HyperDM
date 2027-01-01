package com.hyperdm.media.filter

/**
 * Imports the supported ABP/hosts subset without weakening explicit navigation categories.
 * Unknown options, scriptlets and URL-rewrite rules are skipped/rejected rather than faked.
 */
object FilterRuleParser {
    fun parse(text: String, sourceName: String = "Synthetic"): List<FilterRule> = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("!") }
        .mapNotNull { parseLine(it, sourceName) }
        .toList()

    fun parseLine(line: String, sourceName: String = "Synthetic"): FilterRule? {
        val original = line.trim()
        val exception = original.startsWith("@@")
        var rest = if (exception) original.drop(2) else original
        if (rest.contains("##") || rest.contains("#@#") || rest.contains("\$redirect") ||
            rest.contains("##+js")) return null
        val category = when {
            rest.startsWith("popup||") -> { rest = rest.drop(7); FilterRuleCategory.POPUP }
            rest.startsWith("document||") -> { rest = rest.drop(10); FilterRuleCategory.DOCUMENT }
            rest.startsWith("||") -> { rest = rest.drop(2); FilterRuleCategory.SUBRESOURCE }
            else -> return parseHostsLine(original, sourceName)
        }
        val ruleText = rest.substringBefore('$')
        val options = rest.substringAfter('$', "").split(',').map { it.trim().lowercase() }
        if (options.any { it in setOf("redirect", "rewrite", "csp") || it.startsWith("redirect=") }) return null
        val host = ruleText.substringBefore('^')
        val path = ruleText.substringAfter('^', "")
        if (host.isEmpty() || host.any { !it.isLetterOrDigit() && it !in "*.-" }) return null
        val domains = options.singleOrNull { it.startsWith("domain=") }
            ?.removePrefix("domain=")?.split('|')?.filter { it.isNotBlank() }.orEmpty()
        val requestType = options.firstNotNullOfOrNull { option ->
            ResourceType.entries.firstOrNull { it.name.equals(option, true) && it != ResourceType.HIDE_ELEMENT }
        } ?: ResourceType.OTHER
        return FilterRule(
            category = category, hostPattern = host, pathPattern = path.ifEmpty { null },
            source = original, exception = exception, sourceName = sourceName,
            requestType = requestType, thirdPartyOnly = "third-party" in options, domains = domains,
        )
    }

    private fun parseHostsLine(line: String, sourceName: String): FilterRule? =
        parseHostsEntries(line, sourceName).firstOrNull()

    /** Parses one or more hostnames from a hosts-file line (e.g. `0.0.0.0 ad1.com ad2.com # comment`). */
    fun parseHostsEntries(rawLine: String, sourceName: String = "Synthetic"): List<FilterRule> {
        val cleaned = rawLine.trim().substringBefore('#').trim()
        if (cleaned.isEmpty()) return emptyList()
        val tokens = cleaned.split(Regex("\\s+"))
        val hostTokens = when {
            tokens.size == 1 && tokens[0].contains('.') -> listOf(tokens[0])
            tokens.size >= 2 && tokens[0] in HOSTS_IP_PREFIXES -> tokens.drop(1)
            else -> return emptyList()
        }
        return hostTokens.mapNotNull { rawHost ->
            val host = rawHost.lowercase().removeSuffix(".")
            if (host in IGNORED_HOSTS || host.isEmpty() || '.' !in host ||
                host.any { !it.isLetterOrDigit() && it !in ".-" }
            ) {
                null
            } else {
                FilterRule(
                    category = FilterRuleCategory.SUBRESOURCE,
                    hostPattern = host,
                    source = cleaned,
                    sourceName = sourceName,
                    isHostsEntry = true,
                )
            }
        }
    }

    private val HOSTS_IP_PREFIXES = setOf("0.0.0.0", "127.0.0.1", "::", "::1")
    private val IGNORED_HOSTS = setOf(
        "localhost",
        "localhost.localdomain",
        "local",
        "broadcasthost",
        "ip6-localhost",
        "ip6-loopback",
        "0.0.0.0",
    )
}
