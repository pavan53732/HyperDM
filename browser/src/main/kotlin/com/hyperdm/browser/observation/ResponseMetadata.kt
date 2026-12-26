package com.hyperdm.browser.observation

/** Bounded parsing of HTTP metadata; no URL or content is exposed to diagnostics. */
object ResponseMetadata {
    private val contentRange = Regex("^\\s*bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)\\s*$", RegexOption.IGNORE_CASE)
    private val segments = Regex("(?:seg|segment|chunk|fragment|frag|part)[-_/]?\\d+", RegexOption.IGNORE_CASE)

    /** The total object size, not the transferred chunk length. Unknown totals stay null. */
    fun contentLength(statusCode: Int, bytes: Long?, range: String?): Long? = if (statusCode == 206) {
        contentRange.matchEntire(range.orEmpty())?.groupValues?.get(3)?.toLongOrNull()
    } else bytes?.takeIf { it >= 0L }

    /** Readable test name for the same total-length contract. */
    fun totalLength(statusCode: Int, contentRange: String?, contentLength: Long): Long =
        contentLength(statusCode, contentLength, contentRange) ?: -1L

    fun isDownloadableVideo(url: String, contentType: String?): Boolean = isDownloadableVideo(url, contentType, emptySet())

    private val MANIFEST_EXTENSIONS = setOf("m3u8", "mpd")
    private val GENERIC_MANIFEST_TYPES = setOf(
        "text/plain",
        "application/octet-stream",
        "binary/octet-stream",
        "application/xml",
        "text/xml",
    )
    private val MANIFEST_CONTENT_TYPES = setOf(
        "application/vnd.apple.mpegurl",
        "application/x-mpegurl",
        "application/mpegurl",
        "audio/mpegurl",
        "audio/x-mpegurl",
        "application/dash+xml",
        "application/x-mpeg-dash+xml",
        "video/vnd.mpeg.dash.mpd",
    )

    fun isDownloadableVideo(url: String, contentType: String?, skippedExtensions: Set<String>): Boolean {
        val path = runCatching { java.net.URI(url).path.orEmpty().substringBefore('?').lowercase() }.getOrDefault("")
        val ext = path.substringAfterLast('.', "")
        if (ext in skippedExtensions.map(String::lowercase)) return false
        if (path.endsWith(".ts") || path.endsWith(".m4s") ||
            segments.containsMatchIn(path) && ext in setOf("ts", "m4s", "m2ts", "cmfv", "cmfa") ||
            contentType.equals("video/mp2t", ignoreCase = true) || contentType.equals("video/iso.segment", ignoreCase = true)) return false
        val type = contentType?.substringBefore(';')?.trim()?.lowercase()
        if (ext in MANIFEST_EXTENSIONS && (type.isNullOrEmpty() || type in GENERIC_MANIFEST_TYPES || type in MANIFEST_CONTENT_TYPES)) {
            return true
        }
        if (type == null) return ext in setOf("mp4", "webm", "mkv", "mov", "avi", "mpeg", "mpg")
        return type.startsWith("video/") || type.startsWith("audio/") || type in MANIFEST_CONTENT_TYPES
    }
}
