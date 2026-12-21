package com.hyperdm.app.features.browseractions

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Outbound page translation.
 *
 * HyperDM ships no translation engine, so per the feature-parity contract the current page URL
 * is handed to a public translation service through [Intent.ACTION_VIEW]. The page URL appears
 * only as a query parameter of that intent; it is never logged, persisted, or sent to any other
 * destination.
 */
object Translate {

    private const val SERVICE_URL = "https://translate.google.com/translate"

    /**
     * Builds an ACTION_VIEW intent that opens [pageUrl] in the translation service.
     *
     * Returns null when [pageUrl] is not an http(s) URL with a host (nothing to translate via
     * the web service). Surrounding whitespace is trimmed before validation.
     */
    fun buildIntent(context: Context, pageUrl: String): Intent? {
        val trimmed = pageUrl.trim()
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrBlank()) return null

        val target = Uri.parse(SERVICE_URL).buildUpon()
            .appendQueryParameter("sl", "auto")
            .appendQueryParameter("tl", "en")
            .appendQueryParameter("u", trimmed)
            .build()
        return Intent(Intent.ACTION_VIEW, target)
    }
}
