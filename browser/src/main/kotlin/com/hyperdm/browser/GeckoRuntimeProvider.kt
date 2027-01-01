package com.hyperdm.browser

import com.hyperdm.browser.security.BrowserPrivacyPreferencesStore
import com.hyperdm.browser.security.GeckoDnsConfigurator
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings

/**
 * Creates the single process-wide GeckoRuntime with explicit privacy defaults:
 * - Enhanced Tracking Protection (STRICT, including fingerprinting protection)
 * - HTTPS-only mode (`GeckoRuntimeSettings.HTTPS_ONLY`)
 * - Telemetry disabled (no `telemetryDelegate` registered)
 *
 * DNS changes apply on a new runtime only.
 */
object GeckoRuntimeProvider {
    @Volatile private var runtime: GeckoRuntime? = null
    fun get(context: android.content.Context): GeckoRuntime {
        runtime?.let { return it }
        return synchronized(this) {
            runtime ?: run {
                val contentBlocking = ContentBlocking.Settings.Builder()
                    .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.STRICT)
                    .build()
                val settings = GeckoRuntimeSettings.Builder()
                    .consoleOutput(BuildConfig.DEBUG)
                    .contentBlocking(contentBlocking)
                    .allowInsecureConnections(GeckoRuntimeSettings.HTTPS_ONLY)
                    .also { GeckoDnsConfigurator.apply(it, BrowserPrivacyPreferencesStore(context).dnsConfiguration()) }
                    .build()
                GeckoRuntime.create(context.applicationContext, settings).also { runtime = it }
            }
        }
    }
}
