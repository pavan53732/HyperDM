package com.hyperdm.browser.security

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Durable browser-only preferences. Values contain no page URLs, request headers or cookies. */
data class BrowserPrivacyPreferences(
    val adBlocking: Boolean = true,
    val saveData: Boolean = false,
    val webRtcBlocked: Boolean = false,
    val permissions: SitePermissionDefaults = SitePermissionDefaults(),
    val clearHistoryOnExit: Boolean = false,
    val clearCookiesOnExit: Boolean = false,
    val clearCacheOnExit: Boolean = false,
    val clearSiteDataOnExit: Boolean = false,
)

class BrowserPrivacyPreferencesStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        "hyperdm_browser_privacy", Context.MODE_PRIVATE,
    )
    private val mutableState = MutableStateFlow(read())
    val state: StateFlow<BrowserPrivacyPreferences> = mutableState

    fun update(transform: (BrowserPrivacyPreferences) -> BrowserPrivacyPreferences) {
        val next = transform(mutableState.value)
        preferences.edit()
            .putBoolean("ad_blocking", next.adBlocking)
            .putBoolean("save_data", next.saveData)
            .putBoolean("webrtc_blocked", next.webRtcBlocked)
            .putBoolean("history_on_exit", next.clearHistoryOnExit)
            .putBoolean("cookies_on_exit", next.clearCookiesOnExit)
            .putBoolean("cache_on_exit", next.clearCacheOnExit)
            .putBoolean("site_data_on_exit", next.clearSiteDataOnExit)
            .putInt("camera", next.permissions.camera.ordinal)
            .putInt("mic", next.permissions.microphone.ordinal)
            .putInt("location", next.permissions.location.ordinal)
            .putInt("external", next.permissions.externalApps.ordinal)
            .apply()
        mutableState.value = next
    }

    /** DoH is applied to new runtimes by [GeckoRuntimeProvider], not silently to live sessions. */
    fun dnsConfiguration(): DnsConfiguration = DnsConfiguration.parse(
        preferences.getString("dns_mode", null), preferences.getString("dns_custom", null),
    )

    fun setDns(configuration: DnsConfiguration): Boolean {
        if (configuration.validate() != DnsValidation.SUPPORTED) return false
        preferences.edit().putString("dns_mode", configuration.preset.name)
            .putString("dns_custom", configuration.customEndpoint.orEmpty()).apply()
        return true
    }

    private fun read(): BrowserPrivacyPreferences {
        fun policy(key: String): SitePermissionDecision = SitePermissionDecision.entries
            .getOrElse(preferences.getInt(key, SitePermissionDecision.ASK.ordinal)) { SitePermissionDecision.ASK }
        return BrowserPrivacyPreferences(
            preferences.getBoolean("ad_blocking", true),
            preferences.getBoolean("save_data", false),
            preferences.getBoolean("webrtc_blocked", false),
            SitePermissionDefaults(policy("camera"), policy("mic"), policy("location"), policy("external")),
            preferences.getBoolean("history_on_exit", false),
            preferences.getBoolean("cookies_on_exit", false),
            preferences.getBoolean("cache_on_exit", false),
            preferences.getBoolean("site_data_on_exit", false),
        )
    }
}
