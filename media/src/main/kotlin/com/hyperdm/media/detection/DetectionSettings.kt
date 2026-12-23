package com.hyperdm.media.detection

import kotlinx.coroutines.flow.Flow

/**
 * User-configurable media-detection preferences.
 *
 * [skipExtensions] and [skipContentTypes] tell the native sniffer which captured responses to
 * ignore before they reach the catalog. Entries are normalized to lowercase; a leading `!` on a
 * skip entry marks an exception ("never skip this"), mirroring the custom extension filter
 * syntax. [showPageTitle] controls whether the download sheet may use the webpage title as the
 * name of the page's main video.
 */
data class DetectionSettings(
    val skipExtensions: Set<String> = DEFAULT_SKIP_EXTENSIONS,
    val skipContentTypes: Set<String> = DEFAULT_SKIP_CONTENT_TYPES,
    val showPageTitle: Boolean = true,
) {
    fun canonicalized(): DetectionSettings = copy(
        skipExtensions = skipExtensions.canonicalSkipExtensions(),
        skipContentTypes = skipContentTypes.canonicalSkipContentTypes(),
    )

    companion object {
        val DEFAULT_SKIP_EXTENSIONS: Set<String> = setOf(
            "jpg", "jpeg", "png", "gif", "webp", "svg", "ico",
            "css", "js", "json", "woff", "woff2", "html", "htm",
        )
        val DEFAULT_SKIP_CONTENT_TYPES: Set<String> = setOf(
            "image/*", "text/css", "text/javascript", "application/javascript",
            "application/json", "text/html",
        )
    }
}

interface DetectionPreferencesProvider {
    val changes: Flow<DetectionSettings>
    fun current(): DetectionSettings
}

interface DetectionPreferencesEditor {
    suspend fun setSkipExtensions(entries: Set<String>)
    suspend fun setSkipContentTypes(entries: Set<String>)
    suspend fun setShowPageTitle(enabled: Boolean)
    suspend fun resetToDefaults()
}

/** Splits comma/newline/semicolon/space separated extension entries and normalizes each. */
fun parseSkipExtensions(input: String): Set<String> =
    input.split(',', '\n', ';', ' ', '\t')
        .map(::normalizeExtensionEntry)
        .filter { it.isNotEmpty() }
        .toSet()

/** Splits comma/newline/semicolon/space separated content-type entries and normalizes each. */
fun parseSkipContentTypes(input: String): Set<String> =
    input.split(',', '\n', ';', ' ', '\t')
        .map(::normalizeContentTypeEntry)
        .filter { it.isNotEmpty() }
        .toSet()

internal fun normalizeExtensionEntry(raw: String): String {
    val trimmed = raw.trim().lowercase()
    if (trimmed.isEmpty()) return ""
    val negated = trimmed.startsWith("!")
    val body = (if (negated) trimmed.substring(1) else trimmed).trimStart('.')
    if (body.isEmpty() || body.any { it.isWhitespace() || it == '/' }) return ""
    return if (negated) "!$body" else body
}

internal fun normalizeContentTypeEntry(raw: String): String {
    val trimmed = raw.trim().lowercase().substringBefore(';').trim()
    if (trimmed.isEmpty()) return ""
    val negated = trimmed.startsWith("!")
    val body = (if (negated) trimmed.substring(1) else trimmed).trim()
    if (body.isEmpty() || body.any { it.isWhitespace() }) return ""
    val normalized = when {
        body == "*" || body == "*/*" -> "*/*"
        body.endsWith("/*") -> body
        body.endsWith("/") -> body + "*"
        else -> body
    }
    return if (negated) "!$normalized" else normalized
}

fun Set<String>.canonicalSkipExtensions(): Set<String> =
    map(::normalizeExtensionEntry).filter { it.isNotEmpty() }.toSet()

fun Set<String>.canonicalSkipContentTypes(): Set<String> =
    map(::normalizeContentTypeEntry).filter { it.isNotEmpty() }.toSet()
