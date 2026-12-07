package com.hyperdm.media.discovery

import java.net.URI

/**
 * Redacted, user-facing labels. Invariants (all enforced by tests):
 *
 *  - A label contains only a normalized host and an ordinal: `host · N`.
 *  - URL userinfo (username/password), port, path, query, fragment, and any signed token or
 *    credential material never appear in a label.
 *  - Unknown or unparseable URLs degrade to `unknown · N`.
 *  - Display-name hints are sanitized independently: any hint containing a URL or credential
 *    material is dropped (returns null), so callers fall back to a numbered item.
 *
 * Rendering rules follow ARCHITECTURE.md: only the host is rendered; full URLs stay internal to
 * the transfer path or an explicit reveal/copy action.
 */
object RedactedLabel {

    const val UNKNOWN_HOST = "unknown"

    /**
     * The normalized host of [url], with userinfo, port, and IPv6 brackets removed. Never throws;
     * returns [UNKNOWN_HOST] for unparseable input or for schemes other than http/https (only
     * fetchable media candidates are labeled).
     */
    fun host(url: String): String {
        val uri = runCatching { URI(url) }.getOrNull() ?: return UNKNOWN_HOST
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return UNKNOWN_HOST
        val raw = uri.host
        if (raw.isNullOrBlank()) return UNKNOWN_HOST
        val normalized = raw.removePrefix("[").removeSuffix("]").lowercase()
        return normalized.ifBlank { UNKNOWN_HOST }
    }

    /**
     * Short stable label: `host · ordinal`. [ordinal] is the candidate's 1-based position within
     * its source group (see [SourceGrouping.ordinalInGroup]).
     */
    fun label(url: String, ordinal: Int): String {
        val n = ordinal.coerceAtLeast(1)
        return "${host(url)} · $n"
    }

    /**
     * Sanitizes a display-name hint (for example visible link text). Returns null when the hint
     * contains a URL or credential-like material, so the caller falls back to a numbered item.
     * Names are never derived from hidden URL components.
     */
    fun sanitizeHint(hint: String?): String? {
        if (hint.isNullOrBlank()) return null
        val trimmed = hint.trim()
        if (trimmed.length > 120) return null
        if (containsUrlLike(trimmed)) return null
        return trimmed
    }

    private fun containsUrlLike(text: String): Boolean {
        if ("://" in text) return true
        val lower = text.lowercase()
        if (lower.startsWith("www.")) return true
        // Bare host/path shapes: host.tld, host.tld/path, host.tld?query, user@host.tld
        return BARE_URL_RE.containsMatchIn(text) || lower.contains('@') && BARE_HOST_RE.containsMatchIn(text)
    }

    private val BARE_HOST_RE = Regex("""[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+""", RegexOption.IGNORE_CASE)

    private val BARE_URL_RE = Regex(
        """[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+(:\d+)?(/[^\s]*|\?[^\s]*)?$""",
        RegexOption.IGNORE_CASE,
    )
}
