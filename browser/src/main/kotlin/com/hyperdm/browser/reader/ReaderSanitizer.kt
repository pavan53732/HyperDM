package com.hyperdm.browser.reader

/**
 * Produces the Reader view's sanitized HTML.
 *
 * Output is rebuilt from an allowlist of structural tags: no scripts, styles, images, media,
 * iframes, forms, event handlers or style attributes can survive. Links keep only an absolute
 * `http`/`https`/`mailto` href; every other attribute is dropped. Text is HTML-escaped.
 */
object ReaderSanitizer {

    const val MAX_OUTPUT_CHARS = 500_000

    private val ALLOWED_TAGS = setOf(
        "p", "br", "hr", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "pre", "code",
        "ul", "ol", "li", "strong", "em", "b", "i", "u", "s", "sup", "sub", "a", "figure",
        "figcaption", "dl", "dt", "dd", "table", "thead", "tbody", "tr", "th", "td",
        "small", "mark", "abbr", "cite", "q",
    )

    private val SAFE_HREF_PREFIXES = listOf("http://", "https://", "mailto:")

    private val INLINE_TAGS = setOf("strong", "em", "b", "i", "u", "s", "code", "sup", "sub", "a", "br", "small", "mark", "abbr", "cite", "q")

    internal fun isInlineAllowed(tag: String): Boolean = tag in INLINE_TAGS

    internal fun escapeText(text: String): String {
        val sb = StringBuilder(text.length + 16)
        for (ch in text) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    internal fun escapeAttribute(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&#39;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    internal fun isSafeHref(href: String?): Boolean {
        val trimmed = href?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > 2_048) return false
        val lower = trimmed.lowercase()
        if (lower.startsWith("javascript:") || lower.startsWith("data:") ||
            lower.startsWith("vbscript:") || lower.startsWith("file:")
        ) return false
        return SAFE_HREF_PREFIXES.any { lower.startsWith(it) }
    }

    /**
     * Sanitizes a subtree into a minimal, self-contained HTML fragment.
     *
     * @param descendants when false only [node]'s inline children are emitted (no nested block
     * structure), which is used for headings, list items and figcaptions.
     */
    internal fun sanitize(node: ReaderNode, maxChars: Int = MAX_OUTPUT_CHARS): String {
        val sb = StringBuilder()
        appendNode(node, sb, maxChars, root = true)
        return sb.toString().trim()
    }

    private fun appendNode(node: ReaderNode, sb: StringBuilder, maxChars: Int, root: Boolean) {
        if (sb.length >= maxChars) return
        when (node) {
            is ReaderNode.Text -> {
                val text = normalizeInline(ReaderEntities.decode(node.raw))
                if (text.isNotEmpty()) appendLimited(sb, escapeText(text), maxChars)
            }
            is ReaderNode.Element -> {
                val tag = node.tag
                if (tag == "br") {
                    appendLimited(sb, "<br>", maxChars)
                    return
                }
                if (tag == "hr") {
                    appendLimited(sb, "<hr>", maxChars)
                    return
                }
                if (tag !in ALLOWED_TAGS) {
                    for (child in node.children) appendNode(child, sb, maxChars, root = false)
                    return
                }
                if (tag == "img" || tag == "figure") {
                    // Figures may carry captions; keep only the caption text.
                    for (child in node.children) appendNode(child, sb, maxChars, root = false)
                    return
                }
                appendLimited(sb, "<$tag", maxChars)
                if (tag == "a") {
                    val href = node.attr("href")?.trim()
                    if (href != null && isSafeHref(href)) {
                        appendLimited(sb, " href=\"${escapeAttribute(href)}\"", maxChars)
                    }
                }
                appendLimited(sb, ">", maxChars)
                for (child in node.children) {
                    if (sb.length >= maxChars) break
                    appendNode(child, sb, maxChars, root = false)
                }
                appendLimited(sb, "</$tag>", maxChars)
            }
        }
    }

    private fun normalizeInline(raw: String): String = raw.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ')

    private fun appendLimited(sb: StringBuilder, value: String, maxChars: Int) {
        val room = maxChars - sb.length
        if (room <= 0) return
        if (value.length <= room) sb.append(value)
        else sb.append(value, 0, room)
    }
}
