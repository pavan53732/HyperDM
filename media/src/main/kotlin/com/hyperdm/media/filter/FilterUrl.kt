package com.hyperdm.media.filter

import java.net.URI

/**
 * Minimal URL handling for rule matching. Extracts the host and path of an HTTP(S) URL
 * and normalizes both to lowercase, so rule matching is case-insensitive for hosts and
 * paths. Query strings and fragments are not part of the match target (documented
 * simplification; the fixture inventory never depends on query matching).
 *
 * Non-HTTP(S) schemes (app-launch schemes, `javascript:`, `mailto:`, ...) and malformed
 * URLs return null and never match a rule — scheme and app-launch safeguards stay with
 * the browser policy, not with ad rules.
 */
object FilterUrl {

    data class Target(
        val host: String,
        val path: String,
    )

    /** Returns the normalized match target, or null for non-HTTP(S)/malformed URLs. */
    fun target(url: String): Target? {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }

        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            return null
        }

        val host = uri.host ?: return null
        if (uri.scheme?.lowercase() !in setOf("http", "https")) return null

        val path = uri.rawPath ?: "/"
        return Target(
            host = host.lowercase(),
            path = if (path.isEmpty()) "/" else path.lowercase(),
        )
    }
}
