package com.hyperdm.app.features.pageresources

import java.net.URI

/** Why a pasted QR payload cannot be opened as a link. */
enum class QrLinkError {
    /** The input exceeds the accepted raw or normalized length. */
    TOO_LONG,

    /** The input has no `scheme:` prefix, e.g. a bare host or a scheme-relative `//host`. */
    MISSING_SCHEME,

    /** The input carries a scheme outside the http/https allowlist (`javascript:`, `file:`, ...). */
    UNSUPPORTED_SCHEME,

    /** A syntactically valid http(s) URL without a host. */
    MISSING_HOST,

    /** The input contains whitespace, control characters, or is not a parseable URI. */
    MALFORMED,
}

/** A validated, normalized link ready to hand to the browser. Contains no credentials or fragment. */
data class QrParsedLink(
    /** Normalized absolute URL: lowercase scheme and host, path and query preserved. */
    val url: String,
    /** Lowercase host only, for display and diagnostics. */
    val host: String,
)

/** Typed outcome of validating a pasted or shared QR payload. */
sealed interface QrParseResult {
    /** The input is empty (or only whitespace and invisible formatting characters). */
    data object Empty : QrParseResult

    data class Invalid(val error: QrLinkError) : QrParseResult

    data class Valid(val link: QrParsedLink) : QrParseResult
}

/** Largest raw payload considered, before invisible-character stripping, in UTF-16 chars. */
const val QR_MAX_RAW_INPUT_LENGTH: Int = 4_096

/** Largest normalized URL accepted, in UTF-16 chars. */
const val QR_MAX_URL_LENGTH: Int = 2_048

private val SCHEME_PATTERN = Regex("^([A-Za-z][A-Za-z0-9+.-]*):")

private val ALLOWED_SCHEMES = setOf("http", "https")

/**
 * Validates a pasted or shared QR payload and rebuilds it into a URL that is safe to open.
 *
 * Rules:
 * - Zero-width/format characters (U+200B–U+200F, bidi controls, BOM, soft hyphen, ...) are removed
 *   anywhere, then surrounding whitespace is trimmed. A payload that is empty after this is
 *   [QrParseResult.Empty].
 * - Inputs longer than [QR_MAX_RAW_INPUT_LENGTH], or URLs longer than [QR_MAX_URL_LENGTH], are
 *   rejected as [QrLinkError.TOO_LONG].
 * - Remaining whitespace or ISO control characters are rejected as [QrLinkError.MALFORMED].
 * - Only the `http` and `https` schemes are allowed; explicit scheme prefixes are required, so
 *   `javascript:`, `file:`, `intent:`, `data:`, `about:`, `content:` and bare hosts are rejected.
 * - The URL is rebuilt from scheme + host + port + path + query, dropping any `userInfo`
 *   credentials and the fragment. Ports must be within 1..65535.
 *
 * The raw input is never logged or stored beyond the result's normalized fields. This function is
 * pure and synchronous, so it is deterministic and JVM-unit-testable.
 */
fun parseQrLink(raw: String): QrParseResult {
    if (raw.length > QR_MAX_RAW_INPUT_LENGTH) {
        return QrParseResult.Invalid(QrLinkError.TOO_LONG)
    }

    val cleaned = buildString(raw.length) {
        for (ch in raw) {
            if (!ch.isInvisibleFormatChar()) append(ch)
        }
    }.trim()
    if (cleaned.isEmpty()) return QrParseResult.Empty
    if (cleaned.length > QR_MAX_URL_LENGTH) {
        return QrParseResult.Invalid(QrLinkError.TOO_LONG)
    }
    if (cleaned.any { it.isWhitespace() || it.isISOControl() }) {
        return QrParseResult.Invalid(QrLinkError.MALFORMED)
    }

    val scheme = SCHEME_PATTERN.find(cleaned)?.groupValues?.getOrNull(1)
        ?: return QrParseResult.Invalid(QrLinkError.MISSING_SCHEME)
    val normalizedScheme = scheme.lowercase()
    if (normalizedScheme !in ALLOWED_SCHEMES) {
        return QrParseResult.Invalid(QrLinkError.UNSUPPORTED_SCHEME)
    }

    val uri = runCatching { URI(cleaned) }.getOrNull()
        ?: return QrParseResult.Invalid(QrLinkError.MALFORMED)
    val host = uri.host
    if (host.isNullOrBlank()) {
        return QrParseResult.Invalid(QrLinkError.MISSING_HOST)
    }
    val port = uri.port
    if (port != -1 && port !in 1..65535) {
        return QrParseResult.Invalid(QrLinkError.MALFORMED)
    }

    val normalizedHost = host.lowercase()
    val authority = if (port != -1) "$normalizedHost:$port" else normalizedHost
    val path = uri.rawPath.orEmpty()
    val query = uri.rawQuery?.let { "?$it" }.orEmpty()
    val normalizedUrl = "$normalizedScheme://$authority$path$query"
    if (normalizedUrl.length > QR_MAX_URL_LENGTH) {
        return QrParseResult.Invalid(QrLinkError.TOO_LONG)
    }
    return QrParseResult.Valid(QrParsedLink(url = normalizedUrl, host = normalizedHost))
}

/**
 * True for invisible formatting characters that OCR/paste paths often inject: zero-width
 * space/joiners, LRM/RLM, bidi embeddings and isolates, word joiner, BOM, soft hyphen, and the
 * Mongolian vowel separator.
 */
private fun Char.isInvisibleFormatChar(): Boolean {
    val code = code
    return code == 0x00AD ||
        code == 0x061C ||
        code == 0x180E ||
        code == 0xFEFF ||
        code == 0x2060 ||
        code in 0x200B..0x200F ||
        code in 0x202A..0x202E ||
        code in 0x2061..0x2064 ||
        code in 0x2066..0x2069
}
