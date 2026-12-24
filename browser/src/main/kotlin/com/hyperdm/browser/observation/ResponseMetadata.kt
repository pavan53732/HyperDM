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

    fun isDownloadableVideo(url: String, contentType: String?, skippedExtensions: Set<String>): Boolean {
        val path = runCatching { java.net.URI(url).path.orEmpty().substringBefore('?').lowercase() }.getOrDefault("")
        if (path.substringAfterLast('.', "") in skippedExtensions.map(String::lowercase)) return false
        if (path.endsWith(".ts") || path.endsWith(".m4s") ||
            segments.containsMatchIn(path) && path.substringAfterLast('.', "") in setOf("ts", "m4s", "m2ts", "cmfv", "cmfa") ||
            contentType.equals("video/mp2t", ignoreCase = true) || contentType.equals("video/iso.segment", ignoreCase = true)) return false
        val type = contentType?.substringBefore(';')?.lowercase() ?: return path.substringAfterLast('.', "") in setOf("mp4", "webm", "mkv", "mov", "avi", "mpeg", "mpg")
        return type.startsWith("video/") || type.startsWith("audio/") || type == "application/vnd.apple.mpegurl" || type == "application/x-mpegurl" || type == "application/dash+xml"
    }
}
