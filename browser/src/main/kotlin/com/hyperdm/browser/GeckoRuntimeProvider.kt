package com.hyperdm.browser

import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings

/** Creates the single process-wide GeckoRuntime. */
object GeckoRuntimeProvider {

    @Volatile
    private var runtime: GeckoRuntime? = null

    fun get(context: android.content.Context): GeckoRuntime {
        runtime?.let { return it }
        return synchronized(this) {
            runtime ?: run {
                // Gecko console output carries page console text and source URLs into logcat.
                // Keep it for debug builds only; release builds stay silent.
                val settings = GeckoRuntimeSettings.Builder()
                    .consoleOutput(BuildConfig.DEBUG)
                    .build()
                GeckoRuntime.create(context.applicationContext, settings).also { runtime = it }
            }
        }
    }
}