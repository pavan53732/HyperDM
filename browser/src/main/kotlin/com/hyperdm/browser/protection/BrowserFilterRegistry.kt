package com.hyperdm.browser.protection

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.URI
import java.util.concurrent.atomic.AtomicReference

/** Browser-layer immutable rule compiled by the app from the media filter parser. */
data class BrowserFilterRule(
    val hostPattern: String,
    val pathPattern: String?,
    val allow: Boolean,
    val sourceName: String,
    val source: String?,
    val original: String,
    val thirdPartyOnly: Boolean = false,
    val requestType: String? = null,
    val domains: List<String> = emptyList(),
)

data class BrowserCosmeticRule(val host: String, val selector: String, val sourceName: String)

data class BrowserFilterSnapshot(
    val network: List<BrowserFilterRule> = emptyList(),
    val cosmetic: List<BrowserCosmeticRule> = emptyList(),
) {
    private val exactHostBlocks: Map<String, List<CompiledRule>>
    private val exactHostAllows: Map<String, List<CompiledRule>>
    private val wildcardRules: List<CompiledRule>

    init {
        val blocks = HashMap<String, MutableList<CompiledRule>>()
        val allows = HashMap<String, MutableList<CompiledRule>>()
        val wildcards = ArrayList<CompiledRule>()
        for (rule in network) {
            val compiled = CompiledRule.of(rule)
            if (rule.hostPattern.contains('*')) {
                wildcards.add(compiled)
            } else {
                val bare = rule.hostPattern.removePrefix("||").removeSuffix("^").lowercase().removeSuffix(".")
                val target = if (rule.allow) allows else blocks
                target.getOrPut(bare) { ArrayList(1) }.add(compiled)
            }
        }
        exactHostBlocks = blocks
        exactHostAllows = allows
        wildcardRules = wildcards
    }

    /**
     * A rule with its wildcard host and path expressions compiled once, when the snapshot is
     * built. The per-request hot path therefore never constructs a [Regex]: a large filter set
     * used to recompile every wildcard pattern on every single subresource request.
     */
    private class CompiledRule(
        val rule: BrowserFilterRule,
        private val hostRegex: Regex?,
        private val pathRegex: Regex?,
    ) {
        fun hostMatches(host: String): Boolean {
            val normalized = host.lowercase().removeSuffix(".")
            val regex = hostRegex ?: return false
            return regex.matches(normalized)
        }

        fun pathMatches(path: String): Boolean {
            if (rule.pathPattern.isNullOrEmpty()) return true
            // A pattern that failed to compile never matches, so a broken rule fails closed.
            val regex = pathRegex ?: return false
            return regex.matches(path)
        }

        companion object {
            fun of(rule: BrowserFilterRule): CompiledRule = CompiledRule(
                rule = rule,
                hostRegex = if (rule.hostPattern.contains('*')) compileHost(rule.hostPattern) else null,
                pathRegex = compilePath(rule.pathPattern),
            )

            private fun compileHost(pattern: String): Regex? = runCatching {
                Regex("\\A" + pattern.split('*').joinToString("[^.]+") { Regex.escape(it) } + "\\z")
            }.getOrNull()

            private fun compilePath(pattern: String?): Regex? {
                if (pattern.isNullOrEmpty()) return null
                val expression = buildString {
                    append("\\A")
                    pattern.split('*').forEachIndexed { partIndex, part ->
                        if (partIndex > 0) append(".*")
                        part.split('^').forEachIndexed { index, segment ->
                            if (index > 0) append("(?:$|[/?&=:])")
                            append(Regex.escape(segment))
                        }
                    }
                    append("\\z")
                }
                return runCatching { Regex(expression, RegexOption.IGNORE_CASE) }.getOrNull()
            }
        }
    }

    fun networkDecision(url: String, siteEnabled: Boolean): BrowserFilterRule? =
        networkDecision(url, siteEnabled, requestType = null, sourceHost = null)

    fun networkDecision(
        url: String,
        siteEnabled: Boolean,
        requestType: String? = null,
        sourceHost: String? = null,
    ): BrowserFilterRule? {
        if (!siteEnabled) return null
        val uri = try { URI(url) } catch (_: java.net.URISyntaxException) { return null }
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.host == null) return null
        val host = uri.host.lowercase().removeSuffix(".")
        val path = uri.rawPath.orEmpty()

        // O(label count) lookup for exact/suffix host rules, checking allow rules before block rules.
        var allowMatch: BrowserFilterRule? = null
        var blockMatch: BrowserFilterRule? = null
        var cursor: String? = host
        while (cursor != null && cursor.isNotEmpty()) {
            exactHostAllows[cursor]?.forEach { compiled ->
                if (compiled.pathMatches(path) && abpOptionsMatch(compiled.rule, host, requestType, sourceHost)) {
                    allowMatch = compiled.rule
                }
            }
            if (allowMatch == null) {
                exactHostBlocks[cursor]?.forEach { compiled ->
                    if (compiled.pathMatches(path) && abpOptionsMatch(compiled.rule, host, requestType, sourceHost)) {
                        blockMatch = compiled.rule
                    }
                }
            }
            val dot = cursor.indexOf('.')
            cursor = if (dot >= 0 && dot + 1 < cursor.length) cursor.substring(dot + 1) else null
        }

        if (wildcardRules.isNotEmpty()) {
            for (compiled in wildcardRules) {
                if (compiled.hostMatches(host) &&
                    compiled.pathMatches(path) &&
                    abpOptionsMatch(compiled.rule, host, requestType, sourceHost)
                ) {
                    if (compiled.rule.allow) allowMatch = compiled.rule else blockMatch = compiled.rule
                }
            }
        }

        return allowMatch ?: blockMatch
    }

    fun cssFor(host: String): String = cosmetic
        .filter { host == it.host || host.endsWith(".${it.host}") }
        .joinToString(",") { it.selector }
        .let { if (it.isEmpty()) "" else "$it { display: none !important; visibility: hidden !important; }" }

    private fun abpOptionsMatch(
        rule: BrowserFilterRule,
        destHost: String,
        reqType: String?,
        sourceHost: String?,
    ): Boolean {
        val src = sourceHost?.lowercase()?.removeSuffix(".")
        if (rule.thirdPartyOnly && src != null && src.isNotEmpty()) {
            val sameSite = destHost == src || destHost.endsWith(".$src") || src.endsWith(".$destHost")
            if (sameSite) return false
        }
        val expectedType = rule.requestType?.uppercase()
        if (expectedType != null && expectedType != "OTHER" && reqType != null) {
            val mapped = mapRequestType(reqType)
            if (mapped != null && mapped != expectedType) return false
        }
        if (rule.domains.isNotEmpty() && src != null && src.isNotEmpty()) {
            var hasPositive = false
            var matchedPositive = false
            for (entry in rule.domains) {
                val neg = entry.startsWith("~")
                val dom = (if (neg) entry.drop(1) else entry).lowercase().removeSuffix(".")
                if (dom.isEmpty()) continue
                val hit = src == dom || src.endsWith(".$dom")
                if (neg) {
                    if (hit) return false
                } else {
                    hasPositive = true
                    if (hit) matchedPositive = true
                }
            }
            if (hasPositive && !matchedPositive) return false
        }
        return true
    }

    private fun mapRequestType(raw: String): String? = when (raw.lowercase()) {
        "main_document", "main_frame", "sub_frame" -> "DOCUMENT"
        "script" -> "SCRIPT"
        "image", "imageset" -> "IMAGE"
        "media" -> "VIDEO"
        else -> null
    }

}

/** Independent of the UI lifecycle; publication is atomic and the last good rules remain available. */
class BrowserFilterRegistry(initial: BrowserFilterSnapshot = BrowserFilterSnapshot()) {
    private val compiled = AtomicReference(initial)
    val snapshot: BrowserFilterSnapshot get() = compiled.get()
    fun publish(snapshot: BrowserFilterSnapshot) { compiled.set(snapshot) }
}

fun interface SiteProtectionPolicy {
    fun enabled(host: String): Boolean
}

/** Never stores full URLs; app implementation reads its synchronous durable site-control store. */
interface BrowserProtectionCallbacks {
    fun networkEnabled(host: String): Boolean
    fun cosmeticEnabled(host: String): Boolean
    fun onBlocked(tabId: String, match: BrowserFilterMatch)
}

data class BrowserFilterMatch(val host: String, val rule: String, val source: String)

object NeutralBrowserProtectionCallbacks : BrowserProtectionCallbacks {
    override fun networkEnabled(host: String) = false
    override fun cosmeticEnabled(host: String) = false
    override fun onBlocked(tabId: String, match: BrowserFilterMatch) = Unit
}

/** Reads only a bounded, validated native event. Media observer messages are kept separate. */
class BrowserFilterMessageHandler(
    private val registry: BrowserFilterRegistry,
    private val callbacks: BrowserProtectionCallbacks,
    private val siteKey: (url: String) -> String?,
) {
    fun onFilterRequest(tabId: String?, candidateUrl: String?, tabUrl: String?): BrowserFilterMatch? {
        val url = candidateUrl?.takeIf { it.length <= 8192 } ?: return null
        val source = tabUrl?.takeIf { it.length <= 8192 } ?: return null
        val site = siteKey(source) ?: return null
        val match = registry.snapshot.networkDecision(url, callbacks.networkEnabled(site)) ?: return null
        val host = try { URI(url).host } catch (_: java.net.URISyntaxException) { null } ?: return null
        val result = BrowserFilterMatch(host, match.original.take(500), match.sourceName.take(100))
        if (!match.allow) {
            tabId?.let { callbacks.onBlocked(it, result) }
            return result
        }
        return null
    }

    fun cosmeticCss(tabUrl: String?): String {
        val host = tabUrl?.let(siteKey) ?: return ""
        if (!callbacks.cosmeticEnabled(host)) return ""
        return registry.snapshot.cssFor(host)
    }
}

fun browserPolicyLabel(url: String): String? = try {
    val uri = URI(url)
    if (uri.scheme in setOf("http", "https")) uri.host?.lowercase() else null
} catch (_: java.net.URISyntaxException) { null }

/** Source provenance replaces URL-only block records; all existing constructors remain source-compatible. */
fun BlockReason.resourceKind(): String = when (this) {
    BlockReason.AD_RULE -> "Filter rule"
    BlockReason.DRIVE_BY_DOWNLOAD -> "Download protection"
    else -> "Navigation protection"
}
