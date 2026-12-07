package com.hyperdm.testing

import android.content.Context
import java.io.IOException
import java.io.InputStream

/**
 * Helpers for reading the shared fixture assets from an instrumentation context.
 *
 * Fixture HTML and media live under `testing/src/main/assets/hyperdm-fixtures/` and
 * are packaged into the instrumentation APK only (the `:testing` module is consumed
 * exclusively from `androidTestImplementation` configurations).
 *
 * ```kotlin
 * val ctx = InstrumentationRegistry.getInstrumentation().context
 * val html = FixtureAssets.text(ctx, "player-independent.html")
 * val clip = FixtureAssets.bytes(ctx, "media.mp4")
 * ```
 *
 * The same helpers back [FixtureServer]'s asset routes, so a page can be inspected
 * directly and via the server with identical content.
 */
object FixtureAssets {
    const val FIXTURE_DIR = "hyperdm-fixtures"

    /** Opens a fixture asset from [context]'s assets. Throws [IOException] when missing. */
    @Throws(IOException::class)
    fun open(context: Context, name: String): InputStream =
        context.assets.open("$FIXTURE_DIR/$name")

    /** Reads a fixture asset as UTF-8 text (HTML, JS, playlists). */
    @Throws(IOException::class)
    fun text(context: Context, name: String): String =
        open(context, name).bufferedReader(Charsets.UTF_8).use { it.readText() }

    /** Reads a fixture asset as raw bytes (media). */
    @Throws(IOException::class)
    fun bytes(context: Context, name: String): ByteArray =
        open(context, name).use { it.readBytes() }
}
