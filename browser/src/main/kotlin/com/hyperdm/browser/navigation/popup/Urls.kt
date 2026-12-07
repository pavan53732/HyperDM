package com.hyperdm.browser.navigation.popup

import java.net.URI

/**
 * URL helpers for the popup policy. Pure JVM (`java.net.URI`) so the policy stays
 * unit-testable; only HTTP(S) destinations are supported.
 */
object Urls {

    private val DEFAULT_PORTS = mapOf("http" to 80, "https" to 443)

    /**
     * Normalizes an HTTP(S) URL for matching: lowercased scheme and host, default port
     * removed, non-empty path, query preserved, fragment dropped. Returns null when the
     * string is not a parseable HTTP(S) URL.
     */
    fun normalize(raw: String): String? {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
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
        val normalizedPath = if (path.isEmpty()) "/" else path
        val query = uri.rawQuery?.let { "?$it" } ?: ""
        return "$scheme://$host$portPart$normalizedPath$query"
    }

    /** Bare lowercase host for protection-panel redaction; "unknown" when unparseable. */
    fun hostOf(raw: String): String {
        val host = runCatching { URI(raw).host }.getOrNull()
            ?.lowercase()
            ?.takeIf { it.isNotBlank() }
        return host ?: "unknown"
    }

    /** Origin (scheme://host[:port], default port omitted) of an HTTP(S) URL. */
    fun originOf(raw: String): String? {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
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
        return "$scheme://$host$portPart"
    }
}
