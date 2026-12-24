package com.hyperdm.browser

import com.hyperdm.browser.security.BrowserPrivacyPreferencesStore
import com.hyperdm.browser.security.GeckoDnsConfigurator
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings

/** Creates the single process-wide GeckoRuntime. DNS changes apply on a new runtime only. */
object GeckoRuntimeProvider {
    @Volatile private var runtime: GeckoRuntime? = null
    fun get(context: android.content.Context): GeckoRuntime {
        runtime?.let { return it }
        return synchronized(this) {
            runtime ?: run {
                val settings = GeckoRuntimeSettings.Builder()
                    .consoleOutput(BuildConfig.DEBUG)
                    .also { GeckoDnsConfigurator.apply(it, BrowserPrivacyPreferencesStore(context).dnsConfiguration()) }
                    .build()
                GeckoRuntime.create(context.applicationContext, settings).also { runtime = it }
            }
        }
    }
}
