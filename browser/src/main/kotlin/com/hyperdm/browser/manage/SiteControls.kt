package com.hyperdm.browser.manage

import com.hyperdm.browser.protection.ProtectionLevel
import com.hyperdm.browser.protection.SiteKey
import com.hyperdm.browser.protection.TabProtectionController
import java.util.concurrent.ConcurrentHashMap

/** JS policy knob. State only; enforcement lives in the engine integration. */
enum class JavascriptPolicy { ENABLED, DISABLED }

/** Cookie policy knob. State only; enforcement lives in the engine integration. */
enum class CookiesPolicy { ACCEPT_ALL, SITE_ONLY, REJECT_ALL }

/** Notification policy knob; the browser's separate permission policy blocks by default. */
enum class NotificationsPolicy { BLOCK, ALLOW }

/**
 * A saved popup exception: popups to [destinationOrigin] are allowed from [sourceSite].
 *
 * [destinationOrigin] is an exact origin (`scheme://host[:port]`, default port omitted) and
 * [sourceSite] is the registrable site key of the page that requested the popup. One-time
 * "Open anyway?" chip approvals are never stored here.
 */
data class SavedPopupException(
    val sourceSite: SiteKey,
    val destinationOrigin: String,
)

/**
 * Normalizes an HTTP(S) URL or origin to `scheme://host[:port]`, dropping credentials, path,
 * query, fragment, and the scheme's default port. Returns null for non-HTTP(S) input, a
 * missing host, or an invalid port.
 */
fun normalizeOrigin(raw: String): String? {
    val value = raw.trim()
    val schemeEnd = value.indexOf("://")
    if (schemeEnd <= 0) return null
    val scheme = value.substring(0, schemeEnd).lowercase()
    if (scheme != "http" && scheme != "https") return null

    var authority = value.substring(schemeEnd + 3)
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
    authority = authority.substringAfterLast('@')
    if (authority.isEmpty()) return null

    val host: String
    val portText: String
    if (authority.startsWith("[")) {
        val end = authority.indexOf(']')
        if (end <= 0) return null
        host = authority.substring(0, end + 1).lowercase()
        portText = authority.substring(end + 1).removePrefix(":")
    } else {
        host = authority.substringBefore(':').lowercase()
        portText = authority.substringAfter(':', "")
    }
    if (host.isEmpty()) return null

    val port = if (portText.isEmpty()) null else portText.toIntOrNull() ?: return null
    if (port != null && port !in 1..65535) return null
    val defaultPort = if (scheme == "https") 443 else 80
    val portSuffix = if (port == null || port == defaultPort) "" else ":$port"
    return "$scheme://$host$portSuffix"
}

/**
 * Durable per-site policy state.
 *
 * [protectionLevel] mirrors the shared protection model (Standard/Relaxed). The knob fields are
 * state only — they are not forced behavior here; navigation/protection consumers may consult
 * them through the hook interfaces.
 */
data class SiteControlState(
    val site: SiteKey,
    val protectionLevel: ProtectionLevel = ProtectionLevel.STANDARD,
    val networkFilteringEnabled: Boolean = true,
    val cosmeticRulesEnabled: Boolean = true,
    val overlayNeutralizationEnabled: Boolean = true,
    val saveDataEnabled: Boolean? = null,
    val webRtcBlocked: Boolean? = null,
    val permissionDefaults: com.hyperdm.browser.security.SitePermissionDefaults? = null,
    val javascript: JavascriptPolicy = JavascriptPolicy.ENABLED,
    val cookies: CookiesPolicy = CookiesPolicy.ACCEPT_ALL,
    val notifications: NotificationsPolicy = NotificationsPolicy.BLOCK,
    val darkModeEnabled: Boolean = false,
    val forceContextMenu: Boolean = false,
) {
    val relaxed: Boolean get() = protectionLevel == ProtectionLevel.RELAXED
}

/** Hook consumers (navigation/protection) use to resolve a site's effective protection level. */
fun interface SiteProtectionLevelSource {
    fun levelFor(site: SiteKey): ProtectionLevel
}

/**
 * Per-site control store. One record per registrable site key; missing keys fall back
 * to [SiteControlState] defaults. Removing a site restores defaults. Saved popup exceptions live
 * in the same store, keyed by source site and exact destination origin.
 *
 * When a [SiteControlPersistence] is supplied, [load] reads existing records and every mutation
 * is mirrored to it asynchronously (see [PersistenceWrites]), so a later store instance over the
 * same backing storage sees the same controls and exceptions without the caller ever blocking on
 * disk I/O. With `null` the store is memory-only.
 */
class SiteControlStore(
    private val persistence: SiteControlPersistence? = null,
) {

    private val controls = ConcurrentHashMap<SiteKey, SiteControlState>()
    private val popupExceptions = ConcurrentHashMap<SavedPopupException, Boolean>()

    /**
     * Mirrors a mutation to [persistence] without blocking the caller. The in-memory maps are
     * already updated, so a UI toggle returns immediately; the write is queued on the ordered
     * [PersistenceWrites] scope and lands in the order the mutations were requested.
     */
    private fun persist(block: (SiteControlPersistence) -> Unit) {
        val target = persistence ?: return
        PersistenceWrites.submit { block(target) }
    }

    /**
     * Loads persisted records. The caller runs this from a background thread at startup (the
     * Room adapter does disk I/O); it is safe to call again and merges into memory.
     */
    fun load() {
        persistence?.loadControls()?.forEach { controls[it.site] = it }
        persistence?.loadPopupExceptions()?.forEach { popupExceptions[it] = true }
    }

    fun stateFor(site: SiteKey): SiteControlState = controls[site] ?: SiteControlState(site)

    fun update(site: SiteKey, transform: (SiteControlState) -> SiteControlState): SiteControlState {
        val next = transform(stateFor(site))
        controls[site] = next
        persist { it.upsertControl(next) }
        return next
    }

    fun setProtectionLevel(site: SiteKey, level: ProtectionLevel): SiteControlState =
        update(site) { it.copy(protectionLevel = level) }

    /** Flips Standard/Relaxed under the shared protection model. */
    fun toggleProtectionLevel(site: SiteKey): SiteControlState =
        update(site) {
            it.copy(
                protectionLevel = if (it.protectionLevel == ProtectionLevel.STANDARD) {
                    ProtectionLevel.RELAXED
                } else {
                    ProtectionLevel.STANDARD
                },
            )
        }

    fun setNetworkFiltering(site: SiteKey, enabled: Boolean): SiteControlState =
        update(site) { it.copy(networkFilteringEnabled = enabled) }

    fun setCosmeticRules(site: SiteKey, enabled: Boolean): SiteControlState =
        update(site) { it.copy(cosmeticRulesEnabled = enabled) }

    fun setOverlayNeutralization(site: SiteKey, enabled: Boolean): SiteControlState =
        update(site) { it.copy(overlayNeutralizationEnabled = enabled) }

    fun setSaveData(site: SiteKey, enabled: Boolean?): SiteControlState =
        update(site) { it.copy(saveDataEnabled = enabled) }

    fun setWebRtcBlocked(site: SiteKey, blocked: Boolean?): SiteControlState =
        update(site) { it.copy(webRtcBlocked = blocked) }

    fun setPermissionDefaults(
        site: SiteKey,
        defaults: com.hyperdm.browser.security.SitePermissionDefaults,
    ): SiteControlState = update(site) { it.copy(permissionDefaults = defaults) }

    fun setJavascript(site: SiteKey, policy: JavascriptPolicy): SiteControlState =
        update(site) { it.copy(javascript = policy) }

    fun setDarkMode(site: SiteKey, enabled: Boolean): SiteControlState =
        update(site) { it.copy(darkModeEnabled = enabled) }

    fun setForceContextMenu(site: SiteKey, enabled: Boolean): SiteControlState =
        update(site) { it.copy(forceContextMenu = enabled) }

    fun setCookies(site: SiteKey, policy: CookiesPolicy): SiteControlState =
        update(site) { it.copy(cookies = policy) }

    fun setNotifications(site: SiteKey, policy: NotificationsPolicy): SiteControlState =
        update(site) { it.copy(notifications = policy) }

    fun remove(site: SiteKey): Boolean {
        val removed = controls.remove(site) != null
        if (removed) persist { it.removeControl(site.value) }
        return removed
    }

    fun snapshotAll(): List<SiteControlState> = controls.values.sortedBy { it.site.value }

    /** Saved popup exceptions, sorted by source site, then destination origin. */
    fun savedPopupExceptions(): List<SavedPopupException> =
        popupExceptions.keys.sortedWith(compareBy({ it.sourceSite.value }, { it.destinationOrigin }))

    /**
     * Saves a trusted-activation exception for [sourceSite] -> [destinationOrigin].
     *
     * Returns the stored exception, or null when [destinationOrigin] is not a valid HTTP(S)
     * origin. Saving the same pair twice keeps one record.
     */
    fun savePopupException(sourceSite: SiteKey, destinationOrigin: String): SavedPopupException? {
        if (sourceSite.value.isBlank()) return null
        val origin = normalizeOrigin(destinationOrigin) ?: return null
        val exception = SavedPopupException(sourceSite, origin)
        popupExceptions[exception] = true
        persist { it.upsertPopupException(exception) }
        return exception
    }

    /** Revokes one saved exception. Returns true when it existed. */
    fun revokePopupException(sourceSite: SiteKey, destinationOrigin: String): Boolean {
        val origin = normalizeOrigin(destinationOrigin) ?: return false
        val removed = popupExceptions.remove(SavedPopupException(sourceSite, origin)) != null
        if (removed) persist { it.removePopupException(sourceSite.value, origin) }
        return removed
    }

    /**
     * Consults saved exceptions before blocking: true when popups from [sourceSite] to
     * [destinationOrigin] are allowed by a saved exception. The popup policy calls this before
     * blocking an unsolicited popup. Only hosts/origins are compared; full URLs are never
     * rendered or logged here.
     */
    fun isPopupExceptionAllowed(sourceSite: SiteKey, destinationOrigin: String): Boolean {
        val origin = normalizeOrigin(destinationOrigin) ?: return false
        return popupExceptions.containsKey(SavedPopupException(sourceSite, origin))
    }
}

/**
 * Connects the live per-tab protection controller with the durable per-site controls.
 *
 * Effective level: RELAXED whenever the tab is currently temporarily relaxed ("Page broken?" /
 * Undo), otherwise the durable per-site control preference. This is the interface hook the
 * protection and navigation layers consult.
 *
 * Reads: [levelFor] resolves the effective level (temporary tab relaxation wins, then the
 * durable store preference). Writes: [applyProtectionLevel] applies a user-chosen Standard /
 * Relaxed level to the bound tab controller and persists it via [SiteControlStore].
 * Durable cross-tab enforcement requires the navigation-policy layer to consult [levelFor];
 * that navigation-policy integration is not present in this repository and is out of scope
 * here (see NavigationPolicyOutcome).
 */
class ProtectionLevelHook(
    private val tabProtection: () -> TabProtectionController?,
    private val siteControls: SiteControlStore,
) : SiteProtectionLevelSource {

    override fun levelFor(site: SiteKey): ProtectionLevel {
        val tabLevel = tabProtection()?.state?.value?.level
        return if (tabLevel == ProtectionLevel.RELAXED) {
            ProtectionLevel.RELAXED
        } else {
            siteControls.stateFor(site).protectionLevel
        }
    }

    /**
     * Applies a user-chosen per-site protection level to the live tab controller and persists it.
     *
     * [ProtectionLevel.RELAXED] relaxes the bound tab for [site] through
     * [TabProtectionController.relaxForSite]; [ProtectionLevel.STANDARD] clears any temporary
     * relaxation for the tab through [TabProtectionController.undoRelaxation] so the durable
     * standard level takes effect. The durable preference is always persisted via
     * [SiteControlStore.setProtectionLevel] and re-consulted by [levelFor] on every tab and
     * reload, so it survives process death.
     *
     * The per-tab controller application is scoped to the tab this hook is bound to and is
     * temporary by the controller's own invariants (expires after 10 minutes, Undo, or
     * navigation away). It is not a substitute for navigation-policy enforcement of the durable
     * level, which is out of scope here.
     *
     * @return the effective level for [site] after applying (same as [levelFor]).
     */
    fun applyProtectionLevel(site: SiteKey, level: ProtectionLevel): ProtectionLevel {
        require(site.value.isNotBlank()) { "site must not be blank" }
        val tab = tabProtection()
        when (level) {
            ProtectionLevel.RELAXED -> tab?.relaxForSite(site)
            ProtectionLevel.STANDARD -> tab?.undoRelaxation()
        }
        siteControls.setProtectionLevel(site, level)
        return levelFor(site)
    }
}
