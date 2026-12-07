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
    val javascript: JavascriptPolicy = JavascriptPolicy.ENABLED,
    val cookies: CookiesPolicy = CookiesPolicy.ACCEPT_ALL,
    val notifications: NotificationsPolicy = NotificationsPolicy.BLOCK,
) {
    val relaxed: Boolean get() = protectionLevel == ProtectionLevel.RELAXED
}

/** Hook consumers (navigation/protection) use to resolve a site's effective protection level. */
fun interface SiteProtectionLevelSource {
    fun levelFor(site: SiteKey): ProtectionLevel
}

/**
 * In-memory per-site control store. One record per registrable site key; missing keys fall back
 * to [SiteControlState] defaults. Removing a site restores defaults.
 */
class SiteControlStore {

    private val controls = ConcurrentHashMap<SiteKey, SiteControlState>()

    fun stateFor(site: SiteKey): SiteControlState = controls[site] ?: SiteControlState(site)

    fun update(site: SiteKey, transform: (SiteControlState) -> SiteControlState): SiteControlState {
        val next = transform(stateFor(site))
        controls[site] = next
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

    fun setJavascript(site: SiteKey, policy: JavascriptPolicy): SiteControlState =
        update(site) { it.copy(javascript = policy) }

    fun setCookies(site: SiteKey, policy: CookiesPolicy): SiteControlState =
        update(site) { it.copy(cookies = policy) }

    fun setNotifications(site: SiteKey, policy: NotificationsPolicy): SiteControlState =
        update(site) { it.copy(notifications = policy) }

    fun remove(site: SiteKey): Boolean = controls.remove(site) != null

    fun snapshotAll(): List<SiteControlState> = controls.values.sortedBy { it.site.value }
}

/**
 * Connects the live per-tab protection controller with the durable per-site controls.
 *
 * Effective level: RELAXED whenever the tab is currently temporarily relaxed ("Page broken?" /
 * Undo), otherwise the durable per-site control preference. This is the interface hook the
 * protection and navigation layers consult.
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
}
