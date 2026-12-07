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
                val settings = GeckoRuntimeSettings.Builder()
                    .consoleOutput(true)
                    .build()
                GeckoRuntime.create(context.applicationContext, settings).also { runtime = it }
            }
        }
    }
}