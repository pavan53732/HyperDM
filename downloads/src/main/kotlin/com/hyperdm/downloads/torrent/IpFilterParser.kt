package com.hyperdm.downloads.torrent

/**
 * Parser for IP filter blocklists (Wave 11 catalog item 2.10.8, "IPFilter import").
 *
 * Supported IPv4 text shapes, one entry per line:
 * - eMule / PeerGuardian `.p2p` / `.dat`: `description:start-end` (the description may contain
 *   colons; the address part after the last colon is parsed).
 * - Plain ranges: `start-end` (inclusive).
 * - CIDR: `a.b.c.d/nn` (normalized to the first and last address of the block; a non-network
 *   address such as `192.168.1.5/24` normalizes to `192.168.1.0-192.168.1.255`).
 * - Single addresses: `a.b.c.d`.
 *
 * Blank lines and whole-line comments starting with `#` are skipped. Malformed lines are
 * rejected with a typed [IpFilterLineError] and their 1-based line number; the offending text is
 * never retained or logged. IPv6 entries are rejected explicitly with
 * [IpFilterLineError.IPV6_UNSUPPORTED] (the engine adapter can extend this later; see the
 * handoff report).
 *
 * With `merge = true` (the default) the parsed rules are merged and sorted into normalized
 * inclusive ranges, coalescing duplicates, overlapping and adjacent ranges. The resulting
 * [IpFilterRule] list is exactly what the engine adapter feeds to its IP filter, where
 * `startIp == endIp` is a single address.
 */
object IpFilterParser {
    /** Maximum characters accepted per input line (longer lines are rejected, not parsed). */
    const val MAX_LINE_LENGTH: Int = 2048

    /** Default cap on accepted rules per parse call; further valid lines are rejected. */
    const val DEFAULT_MAX_RULES: Int = 1_000_000

    /**
     * Parses [text] into [IpFilterRule] entries with [defaultAction].
     *
     * @param merge when true (default), sort and coalesce duplicate/overlapping/adjacent ranges
     *   and report how many input rules were absorbed in [IpFilterParseResult.mergedRuleCount].
     * @param maxRules maximum accepted rules before merging; valid lines beyond it are rejected
     *   with [IpFilterLineError.RULE_LIMIT_REACHED].
     */
    fun parse(
        text: String,
        defaultAction: IpFilterAction = IpFilterAction.BLOCK,
        merge: Boolean = true,
        maxRules: Int = DEFAULT_MAX_RULES,
    ): IpFilterParseResult {
        require(maxRules >= 0) { "maxRules must not be negative" }
        val cleaned = text.removePrefix("\uFEFF")
        val split = if (cleaned.isEmpty()) emptyList() else cleaned.split('\n')
        val lines = if (split.isNotEmpty() && split.last().isEmpty()) split.dropLast(1) else split

        val parsed = ArrayList<IpFilterRule>()
        val rejected = ArrayList<IpFilterLineRejection>()
        var skipped = 0

        for ((index, rawLine) in lines.withIndex()) {
            val lineNumber = index + 1
            if (rawLine.length > MAX_LINE_LENGTH) {
                rejected.add(IpFilterLineRejection(lineNumber, IpFilterLineError.LINE_TOO_LONG))
                continue
            }
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) {
                skipped++
                continue
            }
            when (val outcome = parseLine(line, defaultAction)) {
                is LineOutcome.Valid -> {
                    if (parsed.size >= maxRules) {
                        rejected.add(IpFilterLineRejection(lineNumber, IpFilterLineError.RULE_LIMIT_REACHED))
                    } else {
                        parsed.add(outcome.rule)
                    }
                }
                is LineOutcome.Invalid -> rejected.add(IpFilterLineRejection(lineNumber, outcome.reason))
            }
        }

        val rules = if (merge) mergeOverlapping(parsed) else parsed
        return IpFilterParseResult(
            rules = rules,
            rejected = rejected,
            skippedLines = skipped,
            mergedRuleCount = parsed.size - rules.size,
        )
    }

    /**
     * Sorts IPv4 rules by start address and coalesces identical-action rules that overlap or are
     * adjacent (`next.start <= current.end + 1`). If any rule holds a non-IPv4 or reversed
     * range, the input list is returned unchanged. Rules with different actions are never merged
     * with each other.
     */
    fun mergeOverlapping(rules: List<IpFilterRule>): List<IpFilterRule> {
        if (rules.size < 2) return rules
        val parsed = ArrayList<LongRange>(rules.size)
        val actions = ArrayList<IpFilterAction>(rules.size)
        for (rule in rules) {
            val start = parseIpv4(rule.startIp) ?: return rules
            val end = parseIpv4(rule.endIp) ?: return rules
            if (start > end) return rules
            parsed.add(start..end)
            actions.add(rule.action)
        }
        val order = (0 until parsed.size).sortedWith(
            compareBy({ parsed[it].first }, { parsed[it].last }, { actions[it].ordinal }),
        )
        val merged = ArrayList<IpFilterRule>(rules.size)
        var currentStart = parsed[order[0]].first
        var currentEnd = parsed[order[0]].last
        var currentAction = actions[order[0]]
        for (position in 1 until order.size) {
            val index = order[position]
            val start = parsed[index].first
            val end = parsed[index].last
            val action = actions[index]
            if (action == currentAction && start <= currentEnd + 1) {
                if (end > currentEnd) currentEnd = end
            } else {
                merged.add(IpFilterRule(formatIpv4(currentStart), formatIpv4(currentEnd), currentAction))
                currentStart = start
                currentEnd = end
                currentAction = action
            }
        }
        merged.add(IpFilterRule(formatIpv4(currentStart), formatIpv4(currentEnd), currentAction))
        return merged
    }

    private sealed interface LineOutcome {
        data class Valid(val rule: IpFilterRule) : LineOutcome
        data class Invalid(val reason: IpFilterLineError) : LineOutcome
    }

    private fun parseLine(line: String, action: IpFilterAction): LineOutcome {
        if (!line.contains(':')) return parseIpv4Spec(line, action)

        // Whole-line IPv6 forms (e.g. "2001:db8::1", "2001:db8::/32", "fe80::1-fe80::2").
        if (line.contains("::")) return invalid(IpFilterLineError.IPV6_UNSUPPORTED)

        val firstColon = line.indexOf(':')
        val lastColon = line.lastIndexOf(':')
        val afterLast = line.substring(lastColon + 1).trim()

        if (firstColon == lastColon) {
            // An IPv4 specification never contains a colon, so this is "description:spec".
            if (afterLast.isEmpty()) return invalid(IpFilterLineError.EMPTY_ADDRESS)
            if (afterLast.contains(':')) return invalid(IpFilterLineError.IPV6_UNSUPPORTED)
            return parseIpv4Spec(afterLast, action)
        }

        // Several colons without "::": either an expanded IPv6 literal or a description that
        // contains colons followed by an IPv4 specification.
        if (afterLast.contains('.')) return parseIpv4Spec(afterLast, action)
        if (looksLikeExpandedIpv6(line)) return invalid(IpFilterLineError.IPV6_UNSUPPORTED)
        return invalid(IpFilterLineError.INVALID_ADDRESS)
    }

    private fun parseIpv4Spec(spec: String, action: IpFilterAction): LineOutcome {
        val trimmed = spec.trim()
        if (trimmed.isEmpty()) return invalid(IpFilterLineError.EMPTY_ADDRESS)
        if (trimmed.contains(':')) return invalid(IpFilterLineError.IPV6_UNSUPPORTED)
        return when {
            trimmed.contains('/') -> parseCidr(trimmed, action)
            trimmed.contains('-') -> parseRange(trimmed, action)
            else -> parseSingle(trimmed, action)
        }
    }

    private fun parseSingle(spec: String, action: IpFilterAction): LineOutcome {
        val ip = parseIpv4(spec) ?: return invalid(IpFilterLineError.INVALID_ADDRESS)
        val literal = formatIpv4(ip)
        return LineOutcome.Valid(IpFilterRule(literal, literal, action))
    }

    private fun parseRange(spec: String, action: IpFilterAction): LineOutcome {
        val parts = spec.split('-')
        if (parts.size != 2) return invalid(IpFilterLineError.INVALID_ADDRESS)
        val startText = parts[0].trim()
        val endText = parts[1].trim()
        if (startText.isEmpty() || endText.isEmpty()) return invalid(IpFilterLineError.EMPTY_ADDRESS)
        val start = parseIpv4(startText) ?: return invalid(IpFilterLineError.INVALID_ADDRESS)
        val end = parseIpv4(endText) ?: return invalid(IpFilterLineError.INVALID_ADDRESS)
        if (start > end) return invalid(IpFilterLineError.REVERSED_RANGE)
        return LineOutcome.Valid(IpFilterRule(formatIpv4(start), formatIpv4(end), action))
    }

    private fun parseCidr(spec: String, action: IpFilterAction): LineOutcome {
        val parts = spec.split('/')
        if (parts.size != 2) return invalid(IpFilterLineError.INVALID_CIDR_PREFIX)
        val addressText = parts[0].trim()
        val prefixText = parts[1].trim()
        if (addressText.isEmpty()) return invalid(IpFilterLineError.EMPTY_ADDRESS)
        val address = parseIpv4(addressText) ?: return invalid(IpFilterLineError.INVALID_ADDRESS)
        if (prefixText.isEmpty() || prefixText.length > 2 || prefixText.any { it !in '0'..'9' }) {
            return invalid(IpFilterLineError.INVALID_CIDR_PREFIX)
        }
        val prefix = prefixText.toInt()
        if (prefix !in 0..32) return invalid(IpFilterLineError.INVALID_CIDR_PREFIX)
        val mask = (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        val start = address and mask
        val end = start or (0xFFFFFFFFL xor mask)
        return LineOutcome.Valid(IpFilterRule(formatIpv4(start), formatIpv4(end), action))
    }

    private fun looksLikeExpandedIpv6(line: String): Boolean =
        line.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' || it == '-' || it == '/' }

    private fun parseIpv4(raw: String): Long? {
        val parts = raw.split('.')
        if (parts.size != 4) return null
        var value = 0L
        for (part in parts) {
            if (part.isEmpty() || part.length > 3) return null
            if (part.length > 1 && part[0] == '0') return null
            var octet = 0
            for (ch in part) {
                if (ch !in '0'..'9') return null
                octet = octet * 10 + (ch - '0')
            }
            if (octet > 255) return null
            value = (value shl 8) or octet.toLong()
        }
        return value
    }

    private fun formatIpv4(value: Long): String =
        "${(value ushr 24) and 0xFF}.${(value ushr 16) and 0xFF}.${(value ushr 8) and 0xFF}.${value and 0xFF}"

    private fun invalid(reason: IpFilterLineError): LineOutcome.Invalid = LineOutcome.Invalid(reason)
}

/** Typed reason an IP filter line was rejected. Never carries the raw line text. */
enum class IpFilterLineError {
    /** The line is longer than [IpFilterParser.MAX_LINE_LENGTH]. */
    LINE_TOO_LONG,

    /** No address text on either side of the separator or range. */
    EMPTY_ADDRESS,

    /** Not a valid dotted-quad IPv4 address (octet range, leading zeros, shape). */
    INVALID_ADDRESS,

    /** IPv6 entries are not supported by this parser. */
    IPV6_UNSUPPORTED,

    /** CIDR prefix is missing, non-numeric, or outside 0..32. */
    INVALID_CIDR_PREFIX,

    /** Range start address is greater than its end address. */
    REVERSED_RANGE,

    /** The per-parse rule cap ([IpFilterParser.DEFAULT_MAX_RULES] or `maxRules`) was reached. */
    RULE_LIMIT_REACHED,
}

/** One rejected line: 1-based [lineNumber] and typed [reason], without the raw text. */
data class IpFilterLineRejection(
    val lineNumber: Int,
    val reason: IpFilterLineError,
) {
    init {
        require(lineNumber >= 1) { "Line number must be 1-based" }
    }
}

/**
 * Result of [IpFilterParser.parse]: normalized [rules] in engine-ready order, typed [rejected]
 * lines, [skippedLines] (blank and comment lines), and [mergedRuleCount] - how many valid input
 * rules were absorbed by deduplication/overlap merging.
 */
data class IpFilterParseResult(
    val rules: List<IpFilterRule>,
    val rejected: List<IpFilterLineRejection>,
    val skippedLines: Int,
    val mergedRuleCount: Int,
) {
    init {
        require(skippedLines >= 0) { "skippedLines must not be negative" }
        require(mergedRuleCount >= 0) { "mergedRuleCount must not be negative" }
    }
}
