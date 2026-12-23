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

        val safePageUrl = sanitizeForTranslation(uri)
        val target = Uri.parse(SERVICE_URL).buildUpon()
            .appendQueryParameter("sl", "auto")
            .appendQueryParameter("tl", "en")
            .appendQueryParameter("u", safePageUrl)
            .build()
        return Intent(Intent.ACTION_VIEW, target)
    }

    /**
     * Removes credentials and secrets before the page URL leaves the app in an external intent:
     * fragment, userinfo, and query parameters that carry tokens, auth state, signatures,
     * session ids, API keys or one-time codes are dropped. Non-sensitive query parameters stay
     * so the translated page still resolves; the raw URL is never logged.
     */
    internal fun sanitizeForTranslation(uri: Uri): String {
        val builder = uri.buildUpon().fragment(null)
        if (uri.userInfo != null) {
            val host = uri.host
            if (host.isNullOrBlank()) {
                builder.encodedAuthority(null)
            } else {
                val hostPart = if (host.contains(":") && !host.startsWith("[")) "[$host]" else host
                builder.encodedAuthority(
                    if (uri.port != -1) "$hostPart:${uri.port}" else hostPart,
                )
            }
        }
        builder.clearQuery()
        for (name in uri.queryParameterNames) {
            if (isSensitiveParam(name)) continue
            uri.getQueryParameters(name)?.forEach { value ->
                builder.appendQueryParameter(name, value)
            }
        }
        return builder.build().toString()
    }

    private val SENSITIVE_EXACT = setOf(
        "key", "sig", "code", "state", "pwd", "pass", "sid", "expires",
        "expires_in", "policy", "ticket",
    )

    private val SENSITIVE_SUBSTRINGS = listOf(
        "token", "auth", "secret", "session", "password", "passwd", "credential",
        "signature", "apikey", "api_key", "api-key", "jwt", "ticket", "x-amz-", "x-goog-",
    )

    private fun isSensitiveParam(name: String): Boolean {
        val lower = name.lowercase()
        if (lower in SENSITIVE_EXACT) return true
        return SENSITIVE_SUBSTRINGS.any { lower.contains(it) }
    }
}
