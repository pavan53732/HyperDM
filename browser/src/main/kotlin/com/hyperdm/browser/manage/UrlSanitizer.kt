package com.hyperdm.browser.manage

import java.net.URI

/**
 * Shared URL and title normalization for recorded browser state (bookmarks and history).
 *
 * Invariants:
 * - Only HTTP(S) URLs are accepted; anything else yields null.
 * - Userinfo (username/password) is always dropped — credential material never enters a record.
 * - The fragment is dropped; scheme and host are lowercased; default ports are omitted.
 * - Path and query are preserved exactly (query parameters matter for page identity).
 *
 * Unparseable or non-HTTP(S) input yields null; callers silently skip such visits.
 */
internal object UrlSanitizer {

    private val DEFAULT_PORTS = mapOf("http" to 80, "https" to 443)

    fun normalizePageUrl(raw: String): String? {
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase() ?: return null
        if (host.isBlank()) return null
        val port = uri.port
        val portPart = when {
            port == -1 -> ""
            DEFAULT_PORTS[scheme] == port -> ""
            else -> ":$port"
        }
        val path = uri.rawPath ?: ""
        val query = uri.rawQuery?.let { "?$it" } ?: ""
        return "$scheme://$host$portPart$path$query"
    }

    const val MAX_TITLE_LENGTH = 200

    /** Bounded, control-char-free title for display and export. */
    fun sanitizeTitle(title: String?): String {
        val trimmed = title?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        val cleaned = trimmed.filterNot { it == '\n' || it == '\r' || it == '\t' || Character.isISOControl(it) }
        return cleaned.take(MAX_TITLE_LENGTH)
    }
}
