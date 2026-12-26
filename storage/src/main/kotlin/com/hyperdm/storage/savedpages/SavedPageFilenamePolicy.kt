package com.hyperdm.storage.savedpages

import com.hyperdm.core.network.UrlRedaction
import com.hyperdm.storage.media.FilenameSanitizer

/**
 * Filename policy for saved webpages and PDFs (2.18.14, 2.25.3, 2.25.5).
 *
 * The page title is the filename stem, sanitized through the shared spoofing-safe policy so
 * control characters, path separators, and disguised extensions can never escape the saved-pages
 * directory. Raw URLs are never used as filenames; only a redacted host label can serve as a
 * fallback when the title is blank. The final UTF-8 name (stem + extension) never exceeds 255
 * bytes.
 */
object SavedPageFilenamePolicy {

    const val HTML_EXTENSION = "html"
    const val PDF_EXTENSION = "pdf"
    private const val FALLBACK_STEM = "saved-page"
    private const val MAX_NAME_BYTES = 255

    fun htmlFilename(title: String?, taken: Collection<String> = emptyList()): String =
        build(title, HTML_EXTENSION, taken)

    fun pdfFilename(title: String?, taken: Collection<String> = emptyList()): String =
        build(title, PDF_EXTENSION, taken)

    /** Derives a safe name for an explicit extension (`html`, `pdf`). */
    fun filename(title: String?, extension: String, taken: Collection<String> = emptyList()): String =
        build(title, extension.lowercase().trim('.').ifBlank { HTML_EXTENSION }, taken)

    /** Fallback stem from the redacted host label of a source URL; never exposes the full URL. */
    fun fallbackStem(sourceUrl: String): String {
        val host = UrlRedaction.hostLabel(sourceUrl).removeSuffix("/…")
        val sanitized = FilenameSanitizer.sanitize(host, FALLBACK_STEM)
            .trim('.')
            .ifBlank { FALLBACK_STEM }
        return sanitized
    }

    private fun build(title: String?, extension: String, taken: Collection<String>): String {
        val suffix = ".$extension"
        val rawClean = FilenameSanitizer.sanitize(title.orEmpty(), FALLBACK_STEM)
        val stemSource = if (rawClean.endsWith(suffix, ignoreCase = true)) {
            rawClean.dropLast(suffix.length)
        } else {
            rawClean
        }.trim(' ', '.').ifBlank { FALLBACK_STEM }

        var stem = stemSource
        val maxStemBytes = MAX_NAME_BYTES - suffix.toByteArray(Charsets.UTF_8).size
        while (stem.toByteArray(Charsets.UTF_8).size > maxStemBytes) {
            stem = stem.dropLast(1).trimEnd(' ', '.')
            if (stem.isEmpty()) {
                stem = FALLBACK_STEM
                break
            }
        }
        val name = FilenameSanitizer.sanitize("$stem$suffix", "saved-page$suffix")
        return FilenameSanitizer.unique(name, taken)
    }
}
