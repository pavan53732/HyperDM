package com.hyperdm.app.features.pdf

/** Pure-JVM word-wrap and pagination for PDF export (kept free of Android APIs for JVM tests). */
object PdfPaginator {

    const val MAX_LINE_CHARS = 88
    const val MAX_LINES_PER_PAGE = 44

    fun wrapLines(text: String, maxCharsPerLine: Int = MAX_LINE_CHARS): List<String> {
        val limit = maxCharsPerLine.coerceAtLeast(8)
        val lines = ArrayList<String>()
        text.replace("\r\n", "\n").replace('\r', '\n').lineSequence().forEach { rawLine ->
            val trimmed = rawLine.trimEnd()
            if (trimmed.isBlank()) {
                lines.add("")
                return@forEach
            }
            var remaining = trimmed.trimStart()
            while (remaining.length > limit) {
                val breakAt = remaining.lastIndexOf(' ', limit - 1).takeIf { it > 0 } ?: limit
                lines.add(remaining.substring(0, breakAt).trimEnd())
                remaining = remaining.substring(breakAt).trimStart()
            }
            lines.add(remaining)
        }
        return lines
    }

    fun paginate(
        text: String,
        maxCharsPerLine: Int = MAX_LINE_CHARS,
        maxLinesPerPage: Int = MAX_LINES_PER_PAGE,
    ): List<List<String>> {
        val perPage = maxLinesPerPage.coerceAtLeast(1)
        val wrapped = wrapLines(text, maxCharsPerLine)
        if (wrapped.isEmpty()) return listOf(emptyList())
        return wrapped.chunked(perPage)
    }
}
