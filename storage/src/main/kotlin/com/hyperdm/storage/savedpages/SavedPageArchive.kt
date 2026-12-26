package com.hyperdm.storage.savedpages

/**
 * Pure JVM HTML serializer for offline saved pages and Reader mode (2.25.4, 2.25.8).
 *
 * Only the redacted host label is embedded as metadata; the raw source URL and page content are
 * never logged. Reader mode renders escaped text with no script or remote resource references.
 */
object SavedPageArchive {

    fun wrapDocument(title: String, bodyHtml: String, urlLabel: String): String = buildString {
        append("<!DOCTYPE html><html><head><meta charset=\"utf-8\">")
        append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
        append("<title>").append(escapeHtml(title)).append("</title>")
        append("<meta name=\"hyperdm-saved-from\" content=\"").append(escapeHtml(urlLabel)).append("\">")
        append("</head><body>").append(bodyHtml).append("</body></html>")
    }

    fun readerDocument(
        title: String,
        text: String,
        darkMode: Boolean,
        fontSizeSp: Int,
    ): String {
        val background = if (darkMode) "#303030" else "#ffffff"
        val foreground = if (darkMode) "#eeeeee" else "#202020"
        val paragraphs = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("") { "<p>${escapeHtml(it)}</p>" }
        val size = fontSizeSp.coerceIn(12, 32)
        return buildString {
            append("<!DOCTYPE html><html><head><meta charset=\"utf-8\">")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
            append("<title>").append(escapeHtml(title)).append("</title>")
            append("<style>body{background:").append(background).append(";color:").append(foreground)
                .append(";font-family:serif;font-size:").append(size).append("px;line-height:1.6;")
                .append("padding:16px;margin:0}h1{font-size:1.3em}p{margin:0 0 1em}</style>")
            append("</head><body><h1>").append(escapeHtml(title)).append("</h1>")
            append(paragraphs).append("</body></html>")
        }
    }

    fun escapeHtml(raw: String): String = buildString {
        for (ch in raw) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    fun plainTextFromHtml(html: String): String = HtmlTextExtractor.plainText(html)
}
