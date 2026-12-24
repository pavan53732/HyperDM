package com.hyperdm.browser.chrome

import com.hyperdm.browser.navigation.redirect.DefaultSiteKeyProvider
import kotlinx.coroutines.flow.Flow

/** Where the browser puts the address bar. */
enum class AddressBarPosition {
    TOP,
    BOTTOM,
}

/**
 * One-hand alignment of the toolbar actions.
 *
 * [OFF] keeps the platform default (actions at the end when the bar is on top, at the start
 * when it is on the bottom, mirroring 1DM's reversed bottom-bar ordering). [LEFT] and [RIGHT]
 * pin the action cluster to the chosen thumb side.
 */
enum class OneHandMode {
    OFF,
    LEFT,
    RIGHT,
}

/**
 * Browser shell preferences owned by `:browser` and persisted by `:storage`.
 *
 * [siteDesktopOverrides] maps a registrable site key to an explicit desktop (`true`) or mobile
 * (`false`) choice; a missing key follows [desktopModeDefault].
 */
data class BrowserPreferences(
    val addressBarPosition: AddressBarPosition = AddressBarPosition.TOP,
    val oneHandMode: OneHandMode = OneHandMode.OFF,
    val desktopModeDefault: Boolean = false,
    val hideMenuStripOnScroll: Boolean = true,
    val siteDesktopOverrides: Map<String, Boolean> = emptyMap(),
)

/** Read side of browser shell preferences; backed by DataStore in `:storage`. */
interface BrowserPreferencesProvider {
    val changes: Flow<BrowserPreferences>
    fun current(): BrowserPreferences
}

/** Write side of browser shell preferences. */
interface BrowserPreferencesEditor {
    suspend fun setAddressBarPosition(position: AddressBarPosition)
    suspend fun setOneHandMode(mode: OneHandMode)
    suspend fun setDesktopModeDefault(enabled: Boolean)
    suspend fun setHideMenuStripOnScroll(enabled: Boolean)

    /** Sets the per-site desktop choice, or removes the override when [desktop] is null. */
    suspend fun setSiteDesktopMode(siteKey: String, desktop: Boolean?)
}

/**
 * Site key for an http(s) URL, or null when [url] is not an http(s) address with a host.
 *
 * Only the registrable key is returned; paths, queries, and credentials never reach a key.
 */
fun siteKeyForUrl(url: String): String? {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return null
    val lower = trimmed.lowercase()
    if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
    val key = runCatching { DefaultSiteKeyProvider.siteKey(trimmed) }.getOrNull() ?: return null
    if (key.isBlank() || key == lower) return null
    return key
}

/**
 * Effective desktop mode for [url]: an explicit per-tab override wins, then the durable per-site
 * override, then the global default.
 */
fun resolveDesktopMode(
    url: String,
    preferences: BrowserPreferences,
    tabOverride: Boolean? = null,
): Boolean {
    if (tabOverride != null) return tabOverride
    val siteKey = siteKeyForUrl(url) ?: return preferences.desktopModeDefault
    return preferences.siteDesktopOverrides[siteKey] ?: preferences.desktopModeDefault
}

/** True when the site key has an explicit desktop/mobile override. */
fun BrowserPreferences.hasSiteOverride(siteKey: String): Boolean =
    siteDesktopOverrides.containsKey(siteKey)
