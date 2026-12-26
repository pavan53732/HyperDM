package com.hyperdm.app.features.linkgrabber

import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Category of a grabbed link. [WEB_PAGE] marks links to other HTML pages found during a scan,
 * which power "Export page links" separately from downloadable files.
 */
enum class LinkKind { VIDEO, AUDIO, IMAGE, SUBTITLE, ARCHIVE, DOCUMENT, WEB_PAGE, OTHER }

/**
 * A single grabbed link with display and filter metadata. Pure JVM model; [fileName] always
 * carries the full decoded filename (2.6.29) and never truncates characters.
 */
data class GrabbedLink(
    val url: String,
    val fileName: String,
    val kind: LinkKind,
    val sizeBytes: Long? = null,
    val durationSeconds: Long? = null,
    val mimeType: String? = null,
    val sourcePageUrl: String? = null,
    val pageTitle: String? = null,
    val anchorText: String? = null,
    val depth: Int = 0,
    val lastModifiedEpochMs: Long? = null,
    val extension: String = extractExtension(fileName),
) {
    val isMedia: Boolean get() = kind == LinkKind.VIDEO || kind == LinkKind.AUDIO

    companion object {
        fun extractExtension(fileName: String): String {
            val clean = fileName.substringBefore('?').substringBefore('#')
            val dot = clean.lastIndexOf('.')
            if (dot <= 0 || dot == clean.lastIndexOf('/') + 1 || dot == clean.lastIndexOf('\\') + 1) return ""
            val ext = clean.substring(dot + 1).lowercase()
            return if (ext.length in 1..12 && ext.all { it.isLetterOrDigit() }) ext else ""
        }
    }
}

/**
 * Grabber scan and filter configuration.
 *
 * - [maxDepth]: 0 scans only seed pages; 1 also follows page links one hop, and so on (0..5).
 * - [threadCount]: maximum concurrent network fetches (1..16).
 * - [includeRulesText]: newline-separated rules a link must match when non-empty.
 * - [skipUrlRulesText]: newline-separated "Skip if url" rules; a match always excludes (2.6.15).
 * - [skipIfFileExists]: excludes links whose filename is already in the download list / known files.
 * - [fileNameQuery]: space-separated terms on filename; prefix a term with `!` to negate it.
 * - [regexQuery] + [useRegex]: regex search over filename and URL.
 * - [extensionRulesText]: space/comma-separated extensions, with `!ext` negation (e.g. `mp4, !zip`).
 * - [minSizeBytes]/[maxSizeBytes]: size filter bounds (2.6.18).
 * - [minDurationSeconds]/[maxDurationSeconds]: minimum/maximum media time filter (2.6.18 / v15.6).
 */
data class LinkGrabberConfig(
    val maxDepth: Int = 0,
    val threadCount: Int = 4,
    val includeRulesText: String = "",
    val skipUrlRulesText: String = "",
    val skipIfFileExists: Boolean = false,
    val fileNameQuery: String = "",
    val regexQuery: String = "",
    val useRegex: Boolean = false,
    val extensionRulesText: String = "",
    val minSizeBytes: Long? = null,
    val maxSizeBytes: Long? = null,
    val minDurationSeconds: Long? = null,
    val maxDurationSeconds: Long? = null,
    val kinds: Set<LinkKind> = emptySet(),
    val followWebPages: Boolean = true,
    val probeRemoteFiles: Boolean = true,
) {
    val sanitizedDepth: Int get() = maxDepth.coerceIn(0, MAX_DEPTH)
    val sanitizedThreadCount: Int get() = threadCount.coerceIn(1, MAX_THREADS)

    companion object {
        const val MAX_DEPTH = 5
        const val MAX_THREADS = 16
    }
}

/** Options chosen when saving/downloading selected grabber links (2.6.14 "save options"). */
data class GrabberSaveOptions(
    val openEditor: Boolean = false,
    val fileNamePrefix: String = "",
    val fileNameSuffix: String = "",
    val skipExistingFileNames: Boolean = true,
)

/** Pure classification of link types from file extension and/or MIME type. */
object LinkKindClassifier {
    private val VIDEO_EXT = setOf(
        "mp4", "m4v", "webm", "mkv", "avi", "mov", "flv", "wmv", "mpg", "mpeg", "ogv", "3gp",
        "ts", "m2ts", "m3u8", "mpd",
    )
    private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "oga", "opus", "wma", "mka", "ac3")
    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "ico", "avif", "heic", "tiff")
    private val SUB_EXT = setOf("srt", "vtt", "ass", "ssa", "sub")
    private val ARCHIVE_EXT = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "zst", "apk", "iso", "tgz")
    private val DOC_EXT = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "epub", "csv", "rtf")

    fun fromExtensionOrMime(ext: String, mimeType: String? = null): LinkKind {
        val cleanMime = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        when {
            cleanMime.startsWith("video/") || (cleanMime == "application/x-mpegurl" || cleanMime == "application/vnd.apple.mpegurl" || cleanMime == "application/dash+xml") -> return LinkKind.VIDEO
            cleanMime.startsWith("audio/") -> return LinkKind.AUDIO
            cleanMime.startsWith("image/") -> return LinkKind.IMAGE
            cleanMime.contains("subrip") || cleanMime == "text/vtt" || cleanMime.contains("ttml") || cleanMime.contains("ass") -> return LinkKind.SUBTITLE
        }
        return when (ext.lowercase()) {
            in VIDEO_EXT -> LinkKind.VIDEO
            in AUDIO_EXT -> LinkKind.AUDIO
            in IMAGE_EXT -> LinkKind.IMAGE
            in SUB_EXT -> LinkKind.SUBTITLE
            in ARCHIVE_EXT -> LinkKind.ARCHIVE
            in DOC_EXT -> LinkKind.DOCUMENT
            else -> LinkKind.OTHER
        }
    }
}

/**
 * Pure URL extraction and normalization for pasted/scanned text (2.6.25 special characters and
 * multiple links from text, 2.6.14 multi-URL support). Never logs raw input.
 */
object LinkUrlParser {

    private val ENTITY_REGEX = Regex("""&(#x[0-9a-fA-F]+|#[0-9]+|amp|quot|apos|lt|gt);""")

    // Non-greedy match stopping at whitespace, tag/quotes, or a comma directly before another URL.
    private val URL_IN_TEXT = Regex(
        """https?://.*?(?=\s|$|<|>|"|'|`|,https?://|,http://)""",
        RegexOption.IGNORE_CASE,
    )

    private val LEADING_WRAP = setOf('<', '>', '"', '\'', '(', '[', '{')
    private val TRAILING_WRAP = setOf('.', ',', ';', '!', '?', '>', '"', '\'', ']', '}', ')', ':')

    /** Extracts distinct http(s) URLs from arbitrary text, preserving first-seen order. */
    fun extractLinks(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val decoded = decodeHtmlEntities(text)
        val result = LinkedHashSet<String>()
        for (match in URL_IN_TEXT.findAll(decoded)) {
            val cleaned = trimTrailingPunctuation(match.value)
            val normalized = normalize(cleaned)
            if (normalized != null) result += normalized
        }
        return result.toList()
    }

    /**
     * Validates and normalizes a single URL: http/https only, drops credentials and fragment
     * (except MEGA `#key` fragments which carry the decryption key), preserves encoded and
     * special characters in path and query.
     */
    fun normalize(raw: String): String? {
        var trimmed = raw.trim().trimStart(*LEADING_WRAP.toCharArray()).trimEnd('>', '"', '\'')
        trimmed = trimTrailingPunctuation(trimmed)
        if (trimmed.isEmpty()) return null

        val uri = parseLenient(trimmed) ?: return null
        val scheme = uri.scheme.lowercase()
        val host = uri.host
        if (scheme != "http" && scheme != "https" || host.isNullOrBlank()) return null

        val authority = buildString {
            append(host)
            if (uri.port in 1..65535 && uri.port != defaultPort(scheme)) append(':').append(uri.port)
        }
        val path = encodeNonAsciiAndSpaces(uri.path.orEmpty())
        val query = uri.query?.let { "?${encodeNonAsciiAndSpaces(it)}" }.orEmpty()
        val fragment = uri.fragment
            ?.takeIf { isMegaHost(host) && it.isNotBlank() }
            ?.let { "#${encodeNonAsciiAndSpaces(it)}" }
            .orEmpty()
        return "$scheme://$authority$path$query$fragment"
    }

    private fun defaultPort(scheme: String): Int = if (scheme.equals("http", true)) 80 else 443

    fun isValidHttpUrl(value: String): Boolean = normalize(value) != null

    /** Resolves [candidate] against [baseUrl] (supports relative links and protocol-relative `//`). */
    fun resolve(baseUrl: String?, candidate: String?): String? {
        val raw = candidate?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val lower = raw.lowercase()
        if (lower.startsWith("javascript:") || lower.startsWith("mailto:") ||
            lower.startsWith("tel:") || lower.startsWith("data:") || lower.startsWith("blob:")
        ) return null
        return runCatching {
            val uri = if (baseUrl != null) URI(baseUrl).resolve(raw) else URI(raw)
            normalize(uri.toString())
        }.getOrNull()
            ?: runCatching {
                val base = if (baseUrl != null) URL(baseUrl) else null
                val url = if (base != null) URL(base, raw) else URL(raw)
                normalize(url.toExternalForm())
            }.getOrNull()
    }

    private data class ParsedUrl(
        val scheme: String,
        val host: String?,
        val port: Int,
        val path: String?,
        val query: String?,
        val fragment: String?,
    )

    private fun parseLenient(raw: String): ParsedUrl? {
        val asciiSafe = encodeNonAsciiAndSpaces(raw)
        runCatching { URI(asciiSafe) }.getOrNull()?.let { uri ->
            if (uri.scheme != null && uri.host != null) {
                return ParsedUrl(uri.scheme, uri.host, uri.port, uri.rawPath, uri.rawQuery, uri.rawFragment)
            }
        }
        return runCatching {
            val u = URL(asciiSafe)
            ParsedUrl(u.protocol, u.host, u.port, u.path, u.query, u.ref)
        }.getOrNull()
    }

    private fun trimTrailingPunctuation(input: String): String {
        var value = input.trim()
        while (value.isNotEmpty() && value.last() in TRAILING_WRAP) {
            val last = value.last()
            if (last == ')' && value.count { it == '(' } >= value.count { it == ')' }) break
            if (last == ']' && value.count { it == '[' } >= value.count { it == ']' }) break
            if (last == '}' && value.count { it == '{' } >= value.count { it == '}' }) break
            value = value.dropLast(1)
        }
        return value
    }

    private fun encodeNonAsciiAndSpaces(raw: String): String {
        if (raw.all { it.code in 33..126 }) return raw
        val sb = StringBuilder(raw.length + 16)
        for (ch in raw) {
            when {
                ch == ' ' || ch.code > 126 || ch.code < 33 -> {
                    val bytes = ch.toString().toByteArray(StandardCharsets.UTF_8)
                    for (b in bytes) sb.append('%').append("%02X".format(b.toInt() and 0xFF))
                }
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    internal fun decodeHtmlEntities(text: String): String =
        ENTITY_REGEX.replace(text) { m ->
            when (val token = m.groupValues[1]) {
                "amp" -> "&"
                "quot" -> "\""
                "apos" -> "'"
                "lt" -> "<"
                "gt" -> ">"
                else -> runCatching {
                    val code = if (token.startsWith("#x")) token.drop(2).toInt(16) else token.drop(1).toInt()
                    String(Character.toChars(code))
                }.getOrDefault(m.value)
            }
        }

    private fun isMegaHost(host: String): Boolean {
        val h = host.lowercase()
        return h == "mega.nz" || h.endsWith(".mega.nz") || h == "mega.io" || h.endsWith(".mega.io")
    }
}

/** Extracts full filenames from URLs and Content-Disposition headers (2.6.29). */
object LinkFileNameResolver {

    fun fromUrl(url: String): String {
        val clean = url.substringBefore('#').substringBefore('?')
        val segment = clean.trimEnd('/').substringAfterLast('/')
        val decoded = percentDecode(segment)
        return decoded.takeIf { it.isNotBlank() && '/' !in it } ?: hostOf(url).orEmpty().ifBlank { "link" }
    }

    fun fromContentDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val extMatch = Regex("""filename\*\s*=\s*([^;]+)""", RegexOption.IGNORE_CASE).find(header)
        if (extMatch != null) {
            val raw = unquote(extMatch.groupValues[1].trim())
            val parts = raw.split("'", limit = 3)
            if (parts.size == 3) {
                val charset = runCatching { charsetForLabel(parts[0]) }.getOrDefault(StandardCharsets.UTF_8)
                percentDecodeCharset(parts[2], charset)?.let { if (it.isNotBlank()) return it }
            }
            percentDecodeCharset(raw, StandardCharsets.UTF_8)?.let { if (it.isNotBlank()) return it }
        }
        val basic = Regex("""filename\s*=\s*("(?:[^"\\]|\\.)*"|[^;]+)""", RegexOption.IGNORE_CASE).find(header)
        val value = basic?.groupValues?.get(1)?.let { unquote(it.trim()) }?.replace("\\\"", "\"")?.replace("\\\\", "\\")
        return value?.takeIf { it.isNotBlank() }?.substringAfterLast('/')?.substringAfterLast('\\')
    }

    fun best(url: String, contentDisposition: String? = null): String =
        fromContentDisposition(contentDisposition)?.let { sanitizeFileName(it) } ?: sanitizeFileName(fromUrl(url))

    fun sanitizeFileName(name: String): String =
        name.map { ch -> if (ch in "/\\:*?\"<>|" || ch.code < 32) '_' else ch }.joinToString("")
            .trim()
            .trimEnd('.')
            .ifBlank { "download" }

    /** Percent-decodes UTF-8 while preserving literal `+` characters (path semantics, not form encoding). */
    fun percentDecode(value: String, charset: java.nio.charset.Charset = StandardCharsets.UTF_8): String =
        percentDecodeCharset(value, charset) ?: value

    private fun percentDecodeCharset(value: String, charset: java.nio.charset.Charset): String? =
        runCatching {
            if (!value.contains('%')) return@runCatching String(value.toByteArray(StandardCharsets.ISO_8859_1), charset)
            // URLDecoder decodes %XX runs with the given charset; protect literal '+' first.
            URLDecoder.decode(value.replace("+", "%2B"), charset)
        }.getOrNull()

    private fun charsetForLabel(label: String): java.nio.charset.Charset = when (label.lowercase()) {
        "utf-8", "utf8" -> StandardCharsets.UTF_8
        "iso-8859-1", "latin1", "latin-1" -> StandardCharsets.ISO_8859_1
        "windows-1252", "cp1252" -> java.nio.charset.Charset.forName("Windows-1252")
        else -> java.nio.charset.Charset.forName(label)
    }

    private fun unquote(value: String): String =
        if (value.length >= 2 && value.first() == '"' && value.last() == '"') value.substring(1, value.length - 1) else value

    private fun hostOf(url: String): String? = runCatching { URI(url).host }.getOrNull()
}
