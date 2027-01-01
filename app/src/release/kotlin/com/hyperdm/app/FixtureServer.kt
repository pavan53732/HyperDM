package com.hyperdm.app

import android.content.Context

/** Release-build no-op stub for [FixtureServer]; the real server lives in `src/debug`. */
object FixtureServer {
    fun start(context: Context) {}
    fun stop() {}
    fun urlFor(path: String = "/"): String = ""
}
