package com.hyperdm.storage.savedpages

/** Pure-JVM HTML entity decoding and plain-text extraction for Reader mode and bookmark import. */
object HtmlEntities {

    private val NAMED = mapOf(
        "amp" to '&', "lt" to '<', "gt" to '>', "quot" to '"', "apos" to '\'',
        "nbsp" to ' ', "ndash" to '–', "mdash" to '—', "hellip" to '…',
        "copy" to '©', "reg" to '®', "trade" to '™', "laquo" to '«', "raquo" to '»',
        "lsquo" to '‘', "rsquo" to '’', "ldquo" to '“', "rdquo" to '”',
    )

    private val ENTITY = Regex("&(#[xX][0-9a-fA-F]{1,6}|#[0-9]{1,7}|[a-zA-Z][a-zA-Z0-9]{1,15});")

    fun decode(raw: String): String = ENTITY.replace(raw) { match ->
        val body = match.groupValues[1]
        when {
            body.startsWith("#x", ignoreCase = true) -> {
                body.substring(2).toIntOrNull(16)?.let(::safeCodePoint) ?: match.value
            }
            body.startsWith("#") -> {
                body.substring(1).toIntOrNull()?.let(::safeCodePoint) ?: match.value
            }
            else -> NAMED[body]?.toString() ?: match.value
        }
    }

    private fun safeCodePoint(cp: Int): String? {
        if (cp <= 0 || cp > Character.MAX_CODE_POINT || cp in 0xD800..0xDFFF) return null
        return String(Character.toChars(cp))
    }
}

object HtmlTextExtractor {

    private val BLOCK_END = Regex("</?(p|div|br|li|ul|ol|h[1-6]|tr|section|article|blockquote|pre)\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val SCRIPT_STYLE = Regex("<(script|style|noscript|template|head)\\b[^>]*>[\\s\\S]*?</\\1\\s*>", RegexOption.IGNORE_CASE)
    private val COMMENT = Regex("<!--[\\s\\S]*?-->")
    private val TAG = Regex("<[^>]+>")
    private val HORIZONTAL_WS = Regex("[ \\t\\u00A0]+")
    private val BLANK_LINES = Regex("\\n{3,}")

    /**
     * Extracts readable plain text from an HTML fragment or document. Scripts, styles, and tags
     * are removed before entity decoding, so decoded markup is never re-interpreted as HTML.
     */
    fun plainText(html: String): String {
        val withoutScripts = SCRIPT_STYLE.replace(html, " ")
        val withoutComments = COMMENT.replace(withoutScripts, " ")
        val withBreaks = BLOCK_END.replace(withoutComments, "\n")
        val stripped = TAG.replace(withBreaks, "")
        val decoded = HtmlEntities.decode(stripped)
        return decoded.lineSequence()
            .map { line -> HORIZONTAL_WS.replace(line, " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .let { BLANK_LINES.replace(it, "\n\n") }
            .trim()
    }
}
