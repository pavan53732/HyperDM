package com.hyperdm.browser.reader

/** Plain-text export of a [ReaderDocument] for sharing, saving, copying and read-aloud. */
object ReaderPlainText {

    fun export(document: ReaderDocument, includeMetadata: Boolean = true): String {
        val sb = StringBuilder()
        val title = document.title.trim()
        if (title.isNotEmpty() && !title.equals("Untitled", ignoreCase = true)) {
            sb.append(title).append("\n\n")
        }
        if (includeMetadata) {
            val meta = listOfNotNull(document.byline, document.siteName, document.publishedTime)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (meta.isNotEmpty()) sb.append(meta.joinToString(" | ")).append("\n\n")
        }
        val body = document.textContent.trim().let { raw ->
            // The body often opens with the same heading that was used as the title; emit it once.
            if (title.isNotEmpty() && !title.equals("Untitled", ignoreCase = true) &&
                raw.startsWith(title) &&
                (raw.length == title.length || raw[title.length] == '\n')
            ) {
                raw.substring(title.length).trimStart()
            } else {
                raw
            }
        }
        if (body.isNotEmpty()) sb.append(body)
        return sb.toString().trim()
    }
}
