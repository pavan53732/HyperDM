package com.hyperdm.browser.protection

import com.hyperdm.browser.manage.SiteControlStore
import com.hyperdm.browser.navigation.redirect.DefaultSiteKeyProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.WebExtension
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Native endpoint for privacy/filter operations. Request URLs are evaluated, never logged.
 *
 * A runtime control port is intentionally global, but document operations require the exact
 * Port.sender GeckoSession. HyperDMBrowser resolves that session through its installed-session
 * lease, not numeric Gecko tab ids or the selected HyperDM tab.
 */
object BrowserExtensionPort {
    private val ports = LinkedHashSet<WebExtension.Port>()
    private val connections = HashMap<WebExtension.Port, () -> PageConnection?>()
    private val activeRequests = AtomicInteger()
    private const val MAX_ACTIVE_REQUESTS = 128
    private val cosmeticByHost = ConcurrentHashMap<String, List<Pair<String, String>>>()

    @Volatile var saveData = false
    @Volatile var globalFilteringEnabled = true
    @Volatile var hideRuleCreator: (SiteKey, String) -> Unit = { _, _ -> }
    @Volatile var siteControls: SiteControlStore? = null
    @Volatile var filterRegistry = BrowserFilterRegistry()
    /** Optional hook for the native shell's mute bridge to clear its cached port. */
    @Volatile var onPortDisconnected: (WebExtension.Port) -> Unit = {}

    data class PageConnection(val site: () -> SiteKey, val controller: TabProtectionController)

    @Synchronized fun onConnect(
        port: WebExtension.Port,
        scope: CoroutineScope,
        connectionResolver: (WebExtension.Port) -> PageConnection? = { null },
    ) {
        if (port in ports) disconnect(port)
        ports += port
        connections[port] = { connectionResolver(port) }
        port.setDelegate(object : WebExtension.PortDelegate {
            override fun onPortMessage(message: Any, port: WebExtension.Port) {
                val json = message as? JSONObject ?: return
                // Return from Gecko's blocking bridge immediately; its JS request is bounded
                // and fails open after its timeout. Native work is bounded independently.
                if (activeRequests.incrementAndGet() > MAX_ACTIVE_REQUESTS) {
                    activeRequests.decrementAndGet()
                    if (operation(json) == "filter") {
                        reply(port, JSONObject().put("type", "filter-result")
                            .put("requestId", json.optString("requestId")).put("cancel", false))
                    }
                    return
                }
                scope.launch {
                    try {
                        when (operation(json)) {
                            // The element picker posts `cosmetic-create`; the legacy `hide-rule`
                            // operation is the same request and must persist identically.
                            "hide-rule", "cosmetic-create" -> onHideRule(json, port)
                            "filter" -> onFilterRequest(json, port)
                            "cosmetic" -> onCosmeticRequest(json, port)
                        }
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: RuntimeException) {
                        if (operation(json) == "filter") {
                            reply(port, filterResult(json, cancel = false))
                        }
                    } finally {
                        activeRequests.decrementAndGet()
                    }
                }
            }

            override fun onDisconnect(port: WebExtension.Port) = disconnect(port)
        })
        // Only the connecting port needs the current state. Broadcasting the whole cosmetic
        // rule set to every other frame on each connect is pure overhead.
        postTo(port, privacyMessage())
        postTo(port, cosmeticRulesMessage())
    }

    @Synchronized fun disconnect(port: WebExtension.Port) {
        ports -= port
        connections.remove(port)
        runCatching { onPortDisconnected(port) }
    }

    @Synchronized fun clear() {
        ports.toList().forEach { runCatching { it.disconnect() } }
        ports.clear()
        connections.clear()
        hideRuleCreator = { _, _ -> }
        siteControls = null
        publishPrivacy()
    }

    @Synchronized fun publishPrivacy() = publish(privacyMessage())

    private fun privacyMessage(): JSONObject = JSONObject().put("type", "privacy")
        .put("saveData", saveData).put("filteringEnabled", globalFilteringEnabled)

    @Synchronized fun publish(message: JSONObject) {
        ports.toList().forEach { candidate ->
            runCatching { candidate.postMessage(message) }.onFailure { disconnect(candidate) }
        }
    }

    /** Triggers the interactive cosmetic element picker on connected ports for [site]. */
    @Synchronized fun startCosmeticPicker(site: SiteKey) {
        val msg = JSONObject().put("type", "start-cosmetic-picker")
        ports.toList().forEach { candidate ->
            val conn = connections[candidate]?.invoke() ?: return@forEach
            if (conn.site() == site) {
                runCatching { candidate.postMessage(msg) }.onFailure { disconnect(candidate) }
            }
        }
    }

    /** Pushes per-site dark mode state to connected document ports for [site]. */
    @Synchronized fun setSiteDarkMode(site: SiteKey, enabled: Boolean) {
        val msg = JSONObject().put("type", "dark-mode").put("enabled", enabled)
        ports.toList().forEach { candidate ->
            val conn = connections[candidate]?.invoke() ?: return@forEach
            if (conn.site() == site) {
                runCatching { candidate.postMessage(msg) }.onFailure { disconnect(candidate) }
            }
        }
    }

    /** Pushes per-site long-press context menu state to connected document ports for [site]. */
    @Synchronized fun setForceContextMenu(site: SiteKey, enabled: Boolean) {
        val msg = JSONObject().put("type", "force-context-menu").put("enabled", enabled)
        ports.toList().forEach { candidate ->
            val conn = connections[candidate]?.invoke() ?: return@forEach
            if (conn.site() == site) {
                runCatching { candidate.postMessage(msg) }.onFailure { disconnect(candidate) }
            }
        }
    }

    /** Asks connected document ports for [site] to fullscreen the active video element. */
    @Synchronized fun forceVideoFullscreen(site: SiteKey) {
        val msg = JSONObject().put("type", "force-video-fullscreen")
        ports.toList().forEach { candidate ->
            val conn = connections[candidate]?.invoke() ?: return@forEach
            if (conn.site() == site) {
                runCatching { candidate.postMessage(msg) }.onFailure { disconnect(candidate) }
            }
        }
    }

    /** Sends a cookie header / cookies.txt payload to connected document ports for [site]. */
    @Synchronized fun importCookies(site: SiteKey, cookieLine: String) {
        val msg = JSONObject().put("type", "import-cookies").put("cookie", cookieLine)
        ports.toList().forEach { candidate ->
            val conn = connections[candidate]?.invoke() ?: return@forEach
            if (conn.site() == site) {
                runCatching { candidate.postMessage(msg) }.onFailure { disconnect(candidate) }
            }
        }
    }

    private fun onHideRule(message: JSONObject, port: WebExtension.Port) {
        val connection = connectionFor(port)?.takeIf { port.sender.session != null } ?: return
        // Rules may not be created through a global control port or assigned to another page.
        applyCosmeticHideRule(
            host = message.optString("host"),
            selector = message.optString("selector"),
            site = connection.site(),
            create = hideRuleCreator,
        )
    }

    private fun request(message: JSONObject): JSONObject? {
        val request = message.optJSONObject("request")
            ?: runCatching { JSONObject(message.toString()) }.getOrNull()
            ?: return null
        // Native correlation ids belong to the port, not Gecko's numeric request/tab id.
        if (request.opt("id") == null) request.put("id", message.opt("id"))
        return request.takeIf { it.optString("id").length in 1..160 }
    }

    private fun operation(message: JSONObject) = message.optString("operation")
        .ifBlank { message.optString("kind") }

    private fun filterResult(
        message: JSONObject,
        cancel: Boolean,
        saveData: Boolean = false,
    ): JSONObject = JSONObject().put("type", "filter-result")
        .put("requestId", message.optString("requestId"))
        .put("id", message.opt("id"))
        .put("saveData", saveData)
        .put("cancel", cancel)

    /** Writes one message to a single port; a failed write drops that port only. */
    private fun postTo(port: WebExtension.Port, message: JSONObject) {
        try {
            port.postMessage(message)
        } catch (_: RuntimeException) {
            disconnect(port)
        }
    }

    private fun reply(port: WebExtension.Port, message: JSONObject) {
        // A disconnected native sender must not receive a late result into a replacement.
        if (!isConnected(port)) return
        try {
            port.postMessage(message)
        } catch (_: RuntimeException) {
            disconnect(port)
        }
    }

    @Synchronized private fun isConnected(port: WebExtension.Port): Boolean = port in ports

    private fun connectionFor(port: WebExtension.Port): PageConnection? =
        synchronized(this) { connections[port]?.invoke() }

    /**
     * Evaluates one filter request off the main thread.
     *
     * Rule matching walks the whole filter set, so it runs on [Dispatchers.Default]; the port
     * reply is posted back on the caller's dispatcher because a port is only written from the
     * thread that owns it.
     */
    private suspend fun onFilterRequest(message: JSONObject, port: WebExtension.Port) {
        val result = withContext(Dispatchers.Default) { evaluateFilterRequest(message, port) }
        reply(port, result)
    }

    private fun evaluateFilterRequest(message: JSONObject, port: WebExtension.Port): JSONObject {
        val request = request(message) ?: return filterResult(message, cancel = false)
        val topDocument = request.optInt("frameId", -1) == 0 &&
            request.optString("type") == "main_document"
        val connection = connectionFor(port)?.takeIf { port.sender.session != null }
            ?: return filterResult(message, cancel = false)
        // request.tabId is Gecko-internal and never becomes a HyperDM tab identity.
        val source = connection.site().let { sessionSource(it, BrowserRequestProvenance.from(request)) }
        val cancel = source?.let {
            FilterRequestRecorder.evaluate(request, it, filterRegistry, connection.controller, siteControls)
        } ?: false
        val saveData = topDocument && saveData && source != null
        return filterResult(message, cancel = cancel, saveData = saveData)
    }

    private fun onCosmeticRequest(message: JSONObject, port: WebExtension.Port) {
        val request = request(message) ?: return
        val connection = connectionFor(port)?.takeIf { port.sender.session != null } ?: return
        val site = browserSiteKey(request.optString("url").take(8192)) ?: return
        val enabled = BrowserExtensionPort.filterPolicyFor(connection.controller, site, siteControls).enabled &&
            siteControls?.stateFor(site)?.let { it.cosmeticRulesEnabled && !it.relaxed } != false
        val selectors = JSONArray()
        if (enabled) cosmeticsForHost(site.value).forEach { (selector, _) -> selectors.put(selector) }
        val darkMode = siteControls?.stateFor(site)?.darkModeEnabled == true
        val forceContextMenu = siteControls?.stateFor(site)?.forceContextMenu == true
        reply(port, JSONObject().put("type", "cosmetic-result")
            .put("requestId", message.optString("requestId"))
            .put("darkMode", darkMode)
            .put("forceContextMenu", forceContextMenu)
            .put("selectors", selectors))
    }

    fun publishFilters(snapshot: BrowserFilterSnapshot) {
        val next = ConcurrentHashMap<String, List<Pair<String, String>>>()
        snapshot.cosmetic.forEach { rule ->
            val host = rule.host.lowercase().removeSuffix(".")
            if (host.isNotBlank()) next.compute(host) { _, previous ->
                (previous.orEmpty() + (rule.selector to rule.sourceName)).takeLast(200)
            }
        }
        cosmeticByHost.keys.forEach(cosmeticByHost::remove)
        cosmeticByHost.putAll(next)
        publish(cosmeticRulesMessage())
    }

    /** The current cosmetic rule set as one message; built on demand, never cached. */
    private fun cosmeticRulesMessage(): JSONObject {
        val hosts = JSONArray()
        cosmeticByHost.forEach { (host, rules) ->
            val hidden = JSONArray()
            rules.forEach { (selector, source) ->
                hidden.put(JSONObject().put("selector", selector).put("source", source))
            }
            hosts.put(JSONObject().put("host", host).put("rules", hidden))
        }
        return JSONObject().put("type", "cosmetic-rules").put("hosts", hosts)
    }

    internal fun filterPolicyFor(controller: TabProtectionController, site: SiteKey, stores: SiteControlStore?): FilterPolicy =
        FilterPolicy(globalFilteringEnabled && controller.snapshot().level == ProtectionLevel.STANDARD && stores?.stateFor(site)?.let {
            it.networkFilteringEnabled && !it.relaxed
        } != false)

    fun cosmeticsFor(site: SiteKey): List<Pair<String, String>> = cosmeticsForHost(site.value)

    private fun cosmeticsForHost(host: String): List<Pair<String, String>> {
        val normalized = host.lowercase().removeSuffix(".")
        return cosmeticByHost.filterKeys { normalized == it || normalized.endsWith(".$it") }
            .values.flatten()
    }
}

/**
 * Validates one element-picker hide request and forwards it to [create].
 *
 * The picker posts `cosmetic-create` and the legacy path posts `hide-rule`; both land here, and
 * a rule may only be created for the page that sent it.
 */
internal fun applyCosmeticHideRule(
    host: String?,
    selector: String?,
    site: SiteKey,
    create: (SiteKey, String) -> Unit,
): Boolean {
    val normalized = host?.trim()?.lowercase()?.removeSuffix(".").orEmpty()
    val trimmedSelector = selector?.trim().orEmpty()
    if (normalized != site.value || trimmedSelector.isBlank()) return false
    if (normalized.length > 253 || trimmedSelector.length > 512 || '/' in normalized) return false
    create(SiteKey(normalized), trimmedSelector)
    return true
}

data class FilterPolicy(val enabled: Boolean)

object FilterRequestRecorder {
    fun evaluate(
        message: JSONObject,
        site: SiteKey,
        registry: BrowserFilterRegistry,
        controller: TabProtectionController,
        stores: SiteControlStore? = null,
    ): Boolean {
        val rawUrl = message.optString("url")
        if (rawUrl.isBlank() || rawUrl.length > 8192) return false
        val host = browserPolicyLabel(rawUrl) ?: return false
        val enabled = BrowserExtensionPort.filterPolicyFor(controller, site, stores).enabled
        val reqType = message.optString("type").takeIf { it.isNotBlank() }
        val typeLabel = reqType ?: "resource"
        val rule = registry.snapshot.networkDecision(
            url = rawUrl,
            siteEnabled = enabled,
            requestType = reqType,
            sourceHost = site.value,
        )
        if (rule != null && !rule.allow) {
            val safeHost = host.take(253)
            controller.recordResource(
                host = safeHost,
                resourceType = typeLabel,
                allowed = false,
                reason = BlockReason.NETWORK_REQUEST,
            )
            controller.recordBlock(
                BlockReason.NETWORK_REQUEST, safeHost,
                matchedRule = MatchedFilterRule(rule.sourceName, rule.original),
            )
            return true
        }
        controller.recordResource(
            host = host.take(253),
            resourceType = typeLabel,
            allowed = true,
            reason = null,
        )
        return false
    }
}

internal fun browserSiteKey(url: String): SiteKey? = try {
    if (browserPolicyLabel(url) == null) null
    else SiteKey(DefaultSiteKeyProvider.siteKey(url)).takeIf { it.value.isNotBlank() }
} catch (_: RuntimeException) {
    null
}

/** Immutable request fields only; no purported page URL is written back into a subresource URL. */
internal data class BrowserRequestProvenance(
    val url: String,
    val sourceUrl: String,
    val frameId: Int,
    val type: String,
) {
    companion object {
        fun from(request: JSONObject) = BrowserRequestProvenance(
            url = request.optString("url").take(8192),
            sourceUrl = request.optString("sourceUrl").take(8192),
            frameId = request.optInt("frameId", -1),
            type = request.optString("type"),
        )
    }
}

/**
 * A main frame is its own top document; subresources keep Gecko's source top-document origin.
 * If a main-frame source disagrees, the destination is the safer first-party/top-navigation site.
 */
internal fun sessionSource(sessionSite: SiteKey, request: BrowserRequestProvenance): SiteKey? {
    val destination = browserSiteKey(request.url) ?: return null
    if (request.frameId == 0 && request.type == "main_document") {
        return destination
    }
    val suppliedSource = request.sourceUrl.take(8192)
    if (suppliedSource.isBlank()) return sessionSite
    return browserSiteKey(suppliedSource)
}
