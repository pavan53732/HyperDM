package com.hyperdm.downloads

import java.net.URI

/**
 * Known download file types and extension rules for the editor's extension picker and the
 * Download properties sheet (2.9.4, 2.9.5, 2.9.18). Pure and JVM-testable.
 */
object DownloadFileTypes {

    /** A picker entry: [extension] includes the leading dot; [label] is the short type name. */
    data class Type(val extension: String, val label: String)

    /** Order used by the editor's extension picker. */
    val PICKER: List<Type> = listOf(
        Type(".mp4", "MP4 video"),
        Type(".mkv", "MKV video"),
        Type(".mp3", "MP3 audio"),
        Type(".m4a", "M4A audio"),
        Type(".zip", "ZIP archive"),
        Type(".pdf", "PDF document"),
        Type(".apk", "Android app"),
        Type(".jpg", "JPEG image"),
        Type(".png", "PNG image"),
    )

    private val KNOWN: Map<String, String> = mapOf(
        "mp4" to "MP4 video", "mkv" to "MKV video", "webm" to "WebM video",
        "avi" to "AVI video", "mov" to "QuickTime video", "m4v" to "M4V video",
        "3gp" to "3GP video", "ts" to "MPEG transport stream", "flv" to "Flash video",
        "mp3" to "MP3 audio", "m4a" to "M4A audio", "ogg" to "Ogg audio", "wav" to "WAV audio",
        "flac" to "FLAC audio", "aac" to "AAC audio", "opus" to "Opus audio",
        "jpg" to "JPEG image", "jpeg" to "JPEG image", "png" to "PNG image",
        "gif" to "GIF image", "webp" to "WebP image", "bmp" to "Bitmap image",
        "heic" to "HEIC image", "heif" to "HEIF image", "avif" to "AVIF image",
        "jxl" to "JPEG XL image", "svg" to "SVG image", "tif" to "TIFF image",
        "tiff" to "TIFF image", "ico" to "Icon image",
        "pdf" to "PDF document", "epub" to "EPUB book", "txt" to "Text file",
        "md" to "Markdown document", "json" to "JSON data", "xml" to "XML data",
        "csv" to "CSV table", "doc" to "Word document", "docx" to "Word document",
        "xls" to "Excel sheet", "xlsx" to "Excel sheet", "ppt" to "PowerPoint slides",
        "pptx" to "PowerPoint slides",
        "zip" to "ZIP archive", "rar" to "RAR archive", "7z" to "7z archive",
        "tar" to "TAR archive", "gz" to "Gzip archive", "bz2" to "Bzip2 archive",
        "xz" to "XZ archive", "iso" to "Disc image", "dmg" to "Disk image",
        "apk" to "Android app", "apks" to "Android app bundle", "apkm" to "Android app bundle",
        "xapk" to "Android app bundle", "aab" to "Android app bundle",
        "exe" to "Windows program", "msi" to "Windows installer",
        "srt" to "SubRip subtitles", "vtt" to "WebVTT subtitles", "ass" to "ASS subtitles",
        "torrent" to "Torrent file",
    )

    /**
     * The extension from a file name, URL path or Content-Disposition suggestion.
     * Returns null when there is none or when it is not a plausible extension.
     */
    fun extensionFrom(nameOrUrl: String?): String? {
        if (nameOrUrl.isNullOrBlank()) return null
        val value = nameOrUrl.trim()
        val path = if (value.contains("://")) {
            runCatching { URI(value).path }.getOrNull() ?: return null
        } else {
            value.substringAfterLast('/')
        }
        val dot = path.lastIndexOf('.')
        if (dot < 0 || dot == path.lastIndex) return null
        val ext = path.substring(dot + 1).lowercase()
        return if (isPlausible(ext)) ".$ext" else null
    }

    /**
     * Best extension for a download from the typed file name, the server suggestion and the URL,
     * in that order. Null when none of them gives a plausible extension: the editor then offers
     * the file type picker (2.9.4).
     */
    fun detectExtension(fileName: String?, suggested: String?, url: String?): String? =
        extensionFrom(fileName) ?: extensionFrom(suggested) ?: extensionFrom(url)

    /** True when [ext] (with or without the dot) is a plausible extension token. */
    fun isPlausible(ext: String): Boolean {
        val bare = ext.removePrefix(".")
        if (bare.isEmpty() || bare.length > 6) return false
        return bare.all { it.isLetterOrDigit() } && bare.any { it.isLetter() }
    }

    /** True when the website supplies an extension that is missing or not a known type. */
    fun needsExtensionPicker(url: String?, suggested: String?): Boolean {
        val ext = detectExtension(null, suggested, url)?.removePrefix(".")?.lowercase() ?: return true
        return ext !in KNOWN
    }

    /** Human-readable type for a file name, or null when the extension is not known. */
    fun describe(fileName: String): String? {
        val ext = extensionFrom(fileName)?.removePrefix(".") ?: return null
        return KNOWN[ext]
    }

    /**
     * Applies [extension] (with or without the dot) to [fileName]: replaces an existing invalid
     * or different extension, or appends it when the name has none.
     */
    fun applyExtension(fileName: String, extension: String): String {
        val ext = "." + extension.trim().removePrefix(".").lowercase()
        val trimmed = fileName.trim()
        if (trimmed.isEmpty()) return trimmed
        val current = extensionFrom(trimmed)
        val base = if (current != null) {
            trimmed.dropLast(current.length)
        } else if (trimmed.contains('.')) {
            trimmed.substringBeforeLast('.')
        } else {
            trimmed
        }.ifBlank { trimmed }
        return base + ext
    }
}
