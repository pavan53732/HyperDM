package com.hyperdm.app.features.browseractions

import com.hyperdm.app.di.PendingLinkPreviewHolder
import kotlinx.coroutines.flow.StateFlow

enum class LinkPreviewKind { WEB_PAGE, IMAGE, VIDEO, AUDIO, MAGNET }

/**
 * Immutable request for [LinkPreviewScreen]. [initialUrl] stays fixed for "Open original URL"
 * while the in-preview current URL may change through Back/Forward or page navigation.
 */
data class LinkPreviewRequest(
    val url: String,
    val initialUrl: String = url,
    val bypassBlockers: Boolean = false,
    val userAgent: String? = null,
)

/** Pure classification and metadata helpers for link previews (2.6.19, 2.6.20). */
object LinkPreviewClassifier {

    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "avif", "ico", "heic", "tif", "tiff")
    private val VIDEO_EXT = setOf("mp4", "m4v", "webm", "mkv", "mov", "avi", "3gp", "ogv", "mpg", "mpeg", "m3u8", "mpd", "ts")
    private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "wav", "ogg", "oga", "flac", "opus", "wma")

    fun extensionOf(url: String): String {
        val path = url.substringBefore('#').substringBefore('?').substringAfterLast('/')
        val dot = path.lastIndexOf('.')
        if (dot <= 0 || dot == path.length - 1) return ""
        return path.substring(dot + 1).lowercase()
    }

    fun classify(url: String, contentType: String? = null): LinkPreviewKind {
        val trimmed = url.trim()
        if (trimmed.startsWith("magnet:", ignoreCase = true)) return LinkPreviewKind.MAGNET
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (mime.startsWith("image/")) return LinkPreviewKind.IMAGE
        if (mime.startsWith("video/") || mime.contains("mpegurl") || mime.contains("dash+xml")) return LinkPreviewKind.VIDEO
        if (mime.startsWith("audio/")) return LinkPreviewKind.AUDIO
        if (mime.isNotEmpty() && (mime.contains("html") || mime.startsWith("text/"))) return LinkPreviewKind.WEB_PAGE
        val ext = extensionOf(trimmed)
        return when {
            ext in IMAGE_EXT -> LinkPreviewKind.IMAGE
            ext in VIDEO_EXT -> LinkPreviewKind.VIDEO
            ext in AUDIO_EXT -> LinkPreviewKind.AUDIO
            else -> LinkPreviewKind.WEB_PAGE
        }
    }

    fun magnetDisplayName(url: String): String {
        if (!url.startsWith("magnet:", true)) return url.take(80)
        val dn = Regex("""[?&]dn=([^&]+)""").find(url)?.groupValues?.get(1)
            ?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
        if (!dn.isNullOrBlank()) return dn
        val xt = Regex("""[?&]xt=([^&]+)""").find(url)?.groupValues?.get(1)
        return xt?.substringAfterLast(':') ?: url.take(64)
    }

    fun hostLabel(url: String): String =
        runCatching { java.net.URI(url).host }.getOrNull() ?: url.take(40)

    /**
     * A passively displayable form of [url]: `scheme://host` plus the path, with userinfo,
     * every query parameter and the fragment removed.
     *
     * Signed download and preview URLs routinely carry credentials in the query string, so the
     * raw URL must never be rendered in a chrome element the user did not ask to see. The
     * deliberate "copy full URL" action is the only place the raw value belongs.
     *
     * Returns [hostLabel] when the URL cannot be parsed, and an empty string when even that
     * yields nothing — callers should hide the line in that case rather than print a blank.
     */
    fun redactedDisplayUrl(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return ""
        return runCatching {
            val uri = java.net.URI(trimmed)
            val scheme = uri.scheme?.lowercase()
            val host = uri.host
            if (scheme == null || host.isNullOrBlank()) return@runCatching hostLabel(trimmed)
            val path = uri.path.orEmpty()
            if (path.isEmpty() || path == "/") "$scheme://$host" else "$scheme://$host$path"
        }.getOrDefault(hostLabel(trimmed))
    }

    /**
     * The path component of [url] with scheme, authority, query and fragment stripped, for use
     * directly beneath a [hostLabel] title where repeating the host would waste the only line
     * available. Blank when the URL has no meaningful path.
     */
    fun redactedPathSegment(url: String): String {
        val display = redactedDisplayUrl(url)
        if (display.isEmpty()) return ""
        val schemeEnd = display.indexOf("://")
        if (schemeEnd < 0) return ""
        val afterAuthority = display.indexOf('/', schemeEnd + 3)
        if (afterAuthority < 0) return ""
        val path = display.substring(afterAuthority)
        return if (path == "/") "" else path
    }
}

/**
 * In-memory handoff from browser/context menu to the Link Preview route. Never logged.
 *
 * State now lives in [PendingLinkPreviewHolder]; this object is a source-compatible facade
 * kept for existing call sites.
 */
object PendingLinkPreview {

    @Volatile
    internal var holder: PendingLinkPreviewHolder = PendingLinkPreviewHolder()

    val request: StateFlow<LinkPreviewRequest?> get() = holder.request

    fun set(request: LinkPreviewRequest?) = holder.set(request)

    fun clear() = holder.clear()

    internal fun resetForTest() {
        holder = PendingLinkPreviewHolder()
    }
}
