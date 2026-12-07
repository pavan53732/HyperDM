package com.hyperdm.browser.navigation.redirect

import java.net.URI

/**
 * Minimal URL normalization for destination comparisons inside the redirect policy.
 *
 * Comparisons are used to decide whether a hop reaches a destination already denied for the
 * same activation, so equality must be stable and case-insensitive where the scheme defines it
 * to be: scheme and host are lowercased, the fragment is dropped, and userinfo is removed.
 * Path, query, and port are preserved exactly (paths are case-sensitive). Unparseable inputs
 * are compared as-is, trimmed, so the policy never guesses.
 */
internal object UrlNormalization {

    /** Invariant: the scheme of a non-dialect URL is lowercased and stripped of the colon. */
    fun schemeOf(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        val colon = trimmed.indexOf(':')
        if (colon <= 0) return null
        val candidate = trimmed.substring(0, colon)
        if (!candidate.first().isLetter()) return null
        if (!candidate.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }) return null
        return candidate.lowercase()
    }

    /**
     * Returns a canonical form of [url] for denied-destination and approval-key comparisons.
     */
    fun normalizeDestination(url: String): String {
        val cleaned = url.trim().substringBefore('#')
        val uri = runCatching { URI(cleaned) }.getOrNull()
        if (uri == null || uri.scheme == null || uri.host == null) return cleaned
        val scheme = uri.scheme.lowercase()
        val host = uri.host.lowercase()
        val port = if (uri.port == -1) "" else ":${uri.port}"
        val path = uri.rawPath
        val query = uri.rawQuery?.let { "?$it" }
        val rebuilt = buildString {
            append(scheme).append("://").append(host).append(port)
            if (!path.isNullOrEmpty()) append(path)
            if (!query.isNullOrEmpty()) append(query)
        }
        return rebuilt
    }

    /** True when [scheme] represents an external-app launch rather than an unknown custom scheme. */
    fun isExternalLaunchScheme(scheme: String): Boolean = when (scheme) {
        "intent", "android-app", "market", "tel", "mailto", "sms", "geo", "maps",
        "whatsapp", "tg", "telegram", "signal", "viber", "weixin", "line", "zoommtg",
        "facetime", "skype", "teams", "slack", "discord", "spotify", "youtube",
        "vnd.youtube", "twitch", "netflix", "primevideo", "fb", "instagram", "twitter",
        "x", "snapchat", "tiktok", "pinterest", "reddit", "linkedin", "duolingo",
        "paypal", "venmo", "cashapp", "uber", "lyft", "doordash", "grubhub",
        "ebay", "amazon", "waze", "comgooglemaps", "comgoogleearth", "googlegames",
        -> true
        else -> false
    }
}
