package com.hyperdm.browser.manage

import com.hyperdm.core.network.UrlRedaction
import java.net.URI

/**
 * A link accepted from the Android share menu or pasted text.
 *
 * The sanitizer strips credentials (userinfo), fragments, and accepts only HTTP(S) links, so a
 * shared/imported link entering the browser or download flow never carries secrets.
 */
data class ImportedLink(
    val url: String,
    val urlLabel: String,
    val likelyDirectFile: Boolean,
)

/**
 * Sanitizes external link input.
 *
 * Import boundary:
 * - Only HTTP(S) URLs are accepted; anything else yields null.
 * - Userinfo (username/password) is dropped; fragments are dropped; the URL is normalized.
 * - Input longer than [MAX_URL_LENGTH] is rejected.
 * - Multiple URLs in one share blob: the first http(s) token is taken; surrounding text is
 *   ignored (no HTML parsing, no embedded content).
 * - [likelyDirectFile] is a filename-extension heuristic so the UI can offer either "Open in
 *   browser to detect media" or "Download a direct file".
 */
object LinkImportSanitizer {

    const val MAX_URL_LENGTH = 2048

    private val DIRECT_FILE_EXTENSIONS = setOf(
        "mp4", "m4v", "webm", "mov", "mkv", "avi", "ts", "mpeg", "mpg", "flv",
        "mp3", "m4a", "aac", "wav", "ogg", "ogv", "oga", "flac", "opus",
        "m3u8", "mpd",
    )

    fun sanitize(text: String?): ImportedLink? {
        val trimmed = text?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val candidate = firstHttpToken(trimmed) ?: return null
        if (candidate.length > MAX_URL_LENGTH) return null
        val normalized = normalizeCandidate(candidate) ?: return null
        return ImportedLink(
            url = normalized,
            urlLabel = UrlRedaction.hostLabel(normalized),
            likelyDirectFile = isLikelyDirectFile(normalized),
        )
    }

    private val TOKEN_RE = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)

    private fun firstHttpToken(text: String): String? =
        TOKEN_RE.find(text)?.value?.let(::stripTrailingPunctuation)

    private fun stripTrailingPunctuation(token: String): String {
        var s = token
        while (s.isNotEmpty() && s.last() in ".,;:!?)}\"") s = s.dropLast(1)
        return s
    }

    private fun normalizeCandidate(candidate: String): String? {
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase() ?: return null
        if (host.isBlank()) return null
        val port = uri.port
        val portPart = when {
            port == -1 -> ""
            (scheme == "http" && port == 80) || (scheme == "https" && port == 443) -> ""
            else -> ":$port"
        }
        val path = uri.rawPath ?: ""
        val normalizedPath = if (path.isEmpty()) "/" else path
        val query = uri.rawQuery?.let { "?$it" } ?: ""
        // Userinfo is intentionally omitted: credentials never enter the app.
        return "$scheme://$host$portPart$normalizedPath$query"
    }

    private fun isLikelyDirectFile(url: String): Boolean {
        val ext = runCatching { URI(url).rawPath }.getOrNull()
            ?.substringAfterLast('.', "")
            ?.lowercase()
        return ext != null && ext in DIRECT_FILE_EXTENSIONS
    }
}
