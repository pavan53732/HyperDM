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
)

data class BrowserCosmeticRule(val host: String, val selector: String, val sourceName: String)

data class BrowserFilterSnapshot(
    val network: List<BrowserFilterRule> = emptyList(),
    val cosmetic: List<BrowserCosmeticRule> = emptyList(),
) {
    fun networkDecision(url: String, siteEnabled: Boolean): BrowserFilterRule? {
        if (!siteEnabled) return null
        val uri = try { URI(url) } catch (_: java.net.URISyntaxException) { return null }
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.host == null) return null
        val rules = network.filter { hostMatches(uri.host, it.hostPattern) && pathMatches(uri.rawPath.orEmpty(), it.pathPattern) }
        return rules.lastOrNull { it.allow } ?: rules.lastOrNull { !it.allow }
    }

    fun cssFor(host: String): String = cosmetic
        .filter { host == it.host || host.endsWith(".${it.host}") }
        .joinToString(",") { it.selector }
        .let { if (it.isEmpty()) "" else "$it { display: none !important; visibility: hidden !important; }" }

    private fun hostMatches(host: String, pattern: String): Boolean {
        val normalized = host.lowercase().removeSuffix(".")
        if (pattern.contains('*')) return Regex("\\A" + pattern.split('*').joinToString("[^.]+") { Regex.escape(it) } + "\\z").matches(normalized)
        val bare = pattern.removePrefix("||").removeSuffix("^").lowercase()
        return normalized == bare || normalized.endsWith(".$bare")
    }

    private fun pathMatches(path: String, pattern: String?): Boolean {
        if (pattern.isNullOrEmpty()) return true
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
        return Regex(expression, RegexOption.IGNORE_CASE).matches(path)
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
