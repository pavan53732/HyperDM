package com.hyperdm.browser.reader

/** Lightweight DOM-like node used by the reader extractor and sanitizer. */
internal sealed interface ReaderNode {
    data class Text(val raw: String) : ReaderNode

    class Element(
        val tag: String,
        val attributes: Map<String, String>,
        val children: MutableList<ReaderNode> = mutableListOf(),
        var parent: Element? = null,
    ) : ReaderNode {
        fun attr(name: String): String? = attributes[name]

        fun add(child: ReaderNode) {
            children.add(child)
            if (child is Element) child.parent = this
        }
    }
}

internal const val READER_MAX_NODES = 250_000
internal const val READER_MAX_DEPTH = 256

internal val READER_HEADING_TAGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")

internal val READER_BLOCK_TAGS = setOf(
    "address", "article", "aside", "blockquote", "center", "details", "dialog", "dd", "div",
    "dl", "dt", "fieldset", "figcaption", "figure", "footer", "form", "h1", "h2", "h3", "h4",
    "h5", "h6", "header", "hgroup", "hr", "li", "main", "menu", "nav", "ol", "p", "pre",
    "section", "summary", "table", "tbody", "td", "tfoot", "th", "thead", "tr", "ul",
)

private val VOID_TAGS = setOf(
    "area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param",
    "source", "track", "wbr",
)

/** Raw-text elements whose contents are skipped entirely (never treated as article text). */
private val RAW_SKIP_TAGS = setOf("script", "style", "noscript", "template", "svg", "canvas")

private val HEADING_TAG_SET = READER_HEADING_TAGS

/**
 * Tolerant, bounded HTML tokenizer and tree builder.
 *
 * Handles comments, doctype/processing instructions, void and self-closing tags, raw text
 * elements, unclosed tags, malformed start tags and implicit closes for paragraphs, list items,
 * table cells, options and headings. Input that exceeds the node or depth budget degrades to a
 * partial tree instead of failing or recursing without bound.
 */
internal class ReaderHtmlParser(
    private val maxNodes: Int = READER_MAX_NODES,
    private val maxDepth: Int = READER_MAX_DEPTH,
) {
    private var nodes = 0

    fun parse(html: String): ReaderNode.Element {
        val root = ReaderNode.Element("#document", emptyMap())
        val stack = ArrayList<ReaderNode.Element>()
        stack.add(root)
        var i = 0
        val n = html.length
        while (i < n) {
            if (nodes >= maxNodes) break
            val lt = html.indexOf('<', i)
            if (lt < 0) {
                appendText(stack.last(), html.substring(i))
                break
            }
            if (lt > i) appendText(stack.last(), html.substring(i, lt))
            if (html.startsWith("<!--", lt)) {
                val end = html.indexOf("-->", lt + 4)
                i = if (end < 0) n else end + 3
                continue
            }
            if (lt + 1 >= n) {
                appendText(stack.last(), "<")
                break
            }
            val next = html[lt + 1]
            if (next == '!' || next == '?') {
                val end = html.indexOf('>', lt + 2)
                i = if (end < 0) n else end + 1
                continue
            }
            if (next == '/') {
                var j = lt + 2
                while (j < n && html[j].isWhitespace()) j++
                val nameStart = j
                while (j < n && isTagNameChar(html[j])) j++
                val name = html.substring(nameStart, j).lowercase()
                val end = html.indexOf('>', j)
                i = if (end < 0) n else end + 1
                if (name.isNotEmpty()) closeTag(stack, name)
                continue
            }
            if (!isTagNameStart(next)) {
                appendText(stack.last(), "<")
                i = lt + 1
                continue
            }
            val start = parseStartTag(html, lt)
            if (start == null) {
                appendText(stack.last(), "<")
                i = lt + 1
                continue
            }
            i = start.next
            val name = start.name
            implicitClose(stack, name)
            if (name in RAW_SKIP_TAGS) {
                i = findClosingTag(html, i, name).next
                continue
            }
            if (nodes >= maxNodes) break
            if (stack.size >= maxDepth) {
                // Beyond the depth budget: never create another element. Treat the tag as
                // transparent so its text stays with the deepest real container instead of
                // becoming an empty shell whose content leaks out as a sibling.
                if (name == "title" || name == "textarea") {
                    i = findClosingTag(html, i, name).next
                }
                continue
            }
            val parent = stack.last()
            val el = ReaderNode.Element(name, start.attributes)
            parent.add(el)
            nodes++
            if (name == "title" || name == "textarea") {
                val close = findClosingTag(html, i, name)
                if (close.contentEnd > i) {
                    el.add(ReaderNode.Text(html.substring(i, close.contentEnd)))
                    nodes++
                }
                i = close.next
                continue
            }
            if (start.selfClosing || name in VOID_TAGS) continue
            stack.add(el)
        }
        return root
    }

    private fun implicitClose(stack: ArrayList<ReaderNode.Element>, name: String) {
        when (name) {
            "p" -> if (stack.size > 1 && stack.last().tag == "p") stack.removeAt(stack.lastIndex)
            "li" -> closeOpen(stack, setOf("li"))
            "dt", "dd" -> closeOpen(stack, setOf("dt", "dd"))
            "tr" -> closeOpen(stack, setOf("td", "th", "tr"))
            "td", "th" -> closeOpen(stack, setOf("td", "th"))
            "option" -> closeOpen(stack, setOf("option"))
            in HEADING_TAG_SET -> closeOpen(stack, HEADING_TAG_SET)
            else -> if (name in READER_BLOCK_TAGS && stack.size > 1 && stack.last().tag == "p") {
                stack.removeAt(stack.lastIndex)
            }
        }
    }

    private fun closeOpen(stack: ArrayList<ReaderNode.Element>, tags: Set<String>) {
        while (stack.size > 1 && stack.last().tag in tags) {
            stack.removeAt(stack.lastIndex)
        }
    }

    private fun closeTag(stack: ArrayList<ReaderNode.Element>, name: String) {
        var idx = stack.lastIndex
        while (idx > 0) {
            if (stack[idx].tag == name) {
                while (stack.size > idx) stack.removeAt(stack.lastIndex)
                return
            }
            idx--
        }
    }

    private fun appendText(parent: ReaderNode.Element, raw: String) {
        if (raw.isEmpty()) return
        val last = parent.children.lastOrNull()
        if (last is ReaderNode.Text) {
            parent.children[parent.children.lastIndex] = ReaderNode.Text(last.raw + raw)
        } else if (nodes < maxNodes) {
            parent.add(ReaderNode.Text(raw))
            nodes++
        }
    }

    private data class StartTag(
        val name: String,
        val attributes: Map<String, String>,
        val selfClosing: Boolean,
        val next: Int,
    )

    private fun parseStartTag(html: String, lt: Int): StartTag? {
        val n = html.length
        var i = lt + 1
        val nameStart = i
        while (i < n && isTagNameChar(html[i])) i++
        if (i == nameStart) return null
        val name = html.substring(nameStart, i).lowercase()
        val attrs = LinkedHashMap<String, String>()
        var selfClosing = false
        while (i < n) {
            while (i < n && html[i].isWhitespace()) i++
            if (i >= n) break
            val c = html[i]
            if (c == '>') {
                i++
                break
            }
            if (c == '/') {
                if (i + 1 < n && html[i + 1] == '>') {
                    selfClosing = true
                    i += 2
                    break
                }
                i++
                continue
            }
            val attrStart = i
            while (i < n && !html[i].isWhitespace() && html[i] != '=' && html[i] != '>' && html[i] != '/') i++
            if (i == attrStart) {
                i++
                continue
            }
            val attrName = html.substring(attrStart, i).lowercase()
            while (i < n && html[i].isWhitespace()) i++
            var value = ""
            if (i < n && html[i] == '=') {
                i++
                while (i < n && html[i].isWhitespace()) i++
                if (i < n && (html[i] == '"' || html[i] == '\'')) {
                    val quote = html[i]
                    i++
                    val valueStart = i
                    val closeQuote = html.indexOf(quote, i)
                    if (closeQuote < 0) {
                        val gt = html.indexOf('>', i)
                        val end = if (gt < 0) n else gt
                        value = html.substring(valueStart, minOf(end, valueStart + MAX_ATTR_VALUE_CHARS))
                        i = end
                    } else {
                        value = html.substring(valueStart, minOf(closeQuote, valueStart + MAX_ATTR_VALUE_CHARS))
                        i = closeQuote + 1
                    }
                } else {
                    val valueStart = i
                    while (i < n && !html[i].isWhitespace() && html[i] != '>') i++
                    value = html.substring(valueStart, minOf(i, valueStart + MAX_ATTR_VALUE_CHARS))
                }
            }
            if (attrs.size < MAX_ATTRS && attrName.isNotEmpty()) {
                attrs[attrName] = ReaderEntities.decode(value)
            }
        }
        return StartTag(name, attrs, selfClosing, i)
    }

    private class RawClose(val contentEnd: Int, val next: Int)

    private fun findClosingTag(html: String, from: Int, tag: String): RawClose {
        var search = from
        val len = tag.length
        while (search < html.length) {
            val idx = html.indexOf('<', search)
            if (idx < 0) break
            if (idx + 2 + len <= html.length && html[idx + 1] == '/' &&
                html.regionMatches(idx + 2, tag, 0, len, ignoreCase = true)
            ) {
                val after = idx + 2 + len
                if (after >= html.length || html[after].isWhitespace() || html[after] == '>') {
                    val gt = html.indexOf('>', after)
                    return RawClose(idx, if (gt < 0) html.length else gt + 1)
                }
            }
            search = idx + 1
        }
        return RawClose(html.length, html.length)
    }

    private fun isTagNameStart(ch: Char): Boolean = ch in 'a'..'z' || ch in 'A'..'Z'

    private fun isTagNameChar(ch: Char): Boolean =
        ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '-' || ch == ':' || ch == '_'

    private companion object {
        const val MAX_ATTR_VALUE_CHARS = 4_096
        const val MAX_ATTRS = 64
    }
}
