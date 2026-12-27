package com.hyperdm.browser.reader

/**
 * Pure-Kotlin, readability-style content extractor (2.1.16, 2.25.4).
 *
 * Pipeline: bounded tolerant parse -> metadata discovery -> boilerplate filtering + candidate
 * scoring -> block extraction -> sanitized HTML + plain text + word count / reading time.
 * Every entry point is total: malformed, empty, oversized or script-only input yields a
 * [ReaderExtractionResult.Failure] instead of throwing.
 */
object ReaderExtractor {

    const val MAX_INPUT_CHARS = 4_000_000
    const val MIN_BLOCK_CHARS = 25
    const val MIN_LOOSE_BLOCK_CHARS = 40
    const val MIN_READER_CHARS = 40
    const val MIN_FALLBACK_CHARS = 20
    const val MAX_TITLE_CHARS = 300
    const val MAX_BYLINE_CHARS = 120
    const val MAX_SITE_CHARS = 100
    const val MAX_TIME_CHARS = 80
    const val MAX_EXCERPT_CHARS = 200

    private val SKIP_TAGS = setOf(
        "script", "style", "noscript", "template", "svg", "canvas", "nav", "aside", "footer",
        "header", "form", "button", "select", "textarea", "option", "input", "iframe",
        "audio", "video", "object", "embed", "dialog", "menu",
    )

    private val BOILERPLATE_TAGS = SKIP_TAGS

    private val BLOCKISH_TAGS = READER_BLOCK_TAGS + setOf("table", "tbody", "thead", "tfoot", "tr", "details")

    private val CONTAINER_TAGS = setOf(
        "div", "section", "article", "main", "body", "td", "th", "figure", "details",
        "center", "hgroup", "dl", "dd", "dt", "table", "tbody", "thead", "tfoot", "tr",
    )

    private val BOILERPLATE_TOKENS = setOf(
        "ad", "ads", "advert", "adverts", "advertisement", "advertising", "banner", "breadcrumb",
        "breadcrumbs", "comment", "comments", "disqus", "footer", "header", "menu", "nav",
        "navbar", "navigation", "newsletter", "pagination", "pager", "popup", "promo", "related",
        "share", "sharing", "sidebar", "social", "sponsor", "sponsored", "subscribe", "tags",
        "toolbar", "cookie", "consent", "modal", "widget", "recommend", "recommended", "outbrain",
        "taboola", "masthead", "login", "signup", "sidebar-wrapper", "skip", "skiplink",
    )

    private val BOILERPLATE_ROLES = setOf(
        "navigation", "banner", "contentinfo", "complementary", "search", "dialog", "menu",
        "menubar", "toolbar",
    )

    private val TOKEN_SPLIT = Regex("[^a-z0-9]+")

    private val AUTHOR_CLASS_TOKENS = setOf("author", "byline", "writer", "posted-by", "post-author")
    private val TIME_CLASS_TOKENS = setOf("published", "pubdate", "publish-date", "date", "posted-on", "entry-date")

    fun extract(
        html: String?,
        baseUrl: String? = null,
        maxInputChars: Int = MAX_INPUT_CHARS,
    ): ReaderExtractionResult {
        if (html.isNullOrBlank()) return ReaderExtractionResult.Failure(ReaderFailure.EMPTY_INPUT)
        if (html.length > maxInputChars) return ReaderExtractionResult.Failure(ReaderFailure.TOO_LARGE)
        return try {
            extractInternal(html, baseUrl)
        } catch (_: RuntimeException) {
            // Defensive: any unforeseen parser edge degrades to a clean failure message.
            ReaderExtractionResult.Failure(ReaderFailure.MALFORMED)
        }
    }

    private fun extractInternal(html: String, baseUrl: String?): ReaderExtractionResult {
        val root = ReaderHtmlParser().parse(html)
        val meta = discoverMetadata(root, baseUrl)

        var blocks = ArrayList<ReaderBlock>()
        val best = scoreCandidate(root)
        if (best != null) {
            extractBlocks(best, blocks, isRoot = true, depth = 0)
        }
        if (blocks.isEmpty() || textLength(blocks) < MIN_READER_CHARS) {
            val fallback = ArrayList<ReaderBlock>()
            val body = findFirst(root, "body") ?: root
            extractBlocks(body, fallback, isRoot = true, depth = 0)
            if (textLength(fallback) > textLength(blocks)) blocks = fallback
        }
        if (blocks.isEmpty() || textLength(blocks) < MIN_FALLBACK_CHARS) {
            return ReaderExtractionResult.Failure(ReaderFailure.NO_CONTENT)
        }

        val textContent = renderText(blocks)
        val sanitizedHtml = renderHtml(blocks)
        val title = meta.title?.takeIf { it.isNotEmpty() } ?: firstHeading(blocks) ?: "Untitled"
        val wordCount = ReaderTextStats.countWords(textContent)
        val document = ReaderDocument(
            title = title.take(MAX_TITLE_CHARS),
            byline = meta.byline?.takeIf { it.isNotEmpty() }?.take(MAX_BYLINE_CHARS),
            siteName = meta.siteName?.takeIf { it.isNotEmpty() }?.take(MAX_SITE_CHARS),
            publishedTime = meta.publishedTime?.takeIf { it.isNotEmpty() }?.take(MAX_TIME_CHARS),
            excerpt = excerptOf(textContent),
            textContent = textContent,
            sanitizedHtml = sanitizedHtml,
            wordCount = wordCount,
            readingTimeMinutes = ReaderTextStats.readingTimeMinutes(wordCount),
            sourceHost = hostOf(baseUrl),
        )
        return ReaderExtractionResult.Success(document)
    }

    // ---------------------------------------------------------------- metadata

    private data class Metadata(
        var title: String? = null,
        var byline: String? = null,
        var siteName: String? = null,
        var publishedTime: String? = null,
    )

    private fun discoverMetadata(root: ReaderNode.Element, baseUrl: String?): Metadata {
        val meta = Metadata()
        var documentTitle: String? = null
        var ogTitle: String? = null
        var twitterTitle: String? = null
        var firstAuthorAttr: String? = null
        var firstAuthorText: String? = null
        var firstTimeAttr: String? = null
        var firstTimeText: String? = null
        var siteName: String? = null
        var published: String? = null

        for (el in elements(root)) {
            when (el.tag) {
                "title" -> if (documentTitle == null) documentTitle = clean(plainTextOf(el))
                "meta" -> {
                    val key = (el.attr("property") ?: el.attr("name") ?: el.attr("itemprop")).orEmpty().lowercase()
                    val content = clean(el.attr("content"))
                    if (content.isNullOrEmpty()) continue
                    when (key) {
                        "og:title" -> if (ogTitle == null) ogTitle = content
                        "twitter:title" -> if (twitterTitle == null) twitterTitle = content
                        "og:site_name", "application-name" -> if (siteName == null) siteName = content
                        "author", "article:author", "og:article:author", "twitter:creator" ->
                            if (firstAuthorAttr == null && !content.startsWith("http")) firstAuthorAttr = content
                        "article:published_time", "og:article:published_time", "datepublished",
                        "pubdate", "publishdate", "dc.date.issued", "date" ->
                            if (published == null) published = content
                    }
                }
                "time" -> {
                    val dt = clean(el.attr("datetime"))
                    if (firstTimeAttr == null && dt != null) firstTimeAttr = dt
                    if (firstTimeText == null) firstTimeText = clean(plainTextOf(el))
                }
                "a", "span", "p", "div", "address", "li" -> {
                    val rel = el.attr("rel").orEmpty().lowercase()
                    val itemProp = el.attr("itemprop").orEmpty().lowercase()
                    val tokens = tokensOf(el)
                    val isAuthor = rel.split(' ').contains("author") || itemProp == "author" ||
                        tokens.any { it in AUTHOR_CLASS_TOKENS }
                    val isTime = tokens.any { it in TIME_CLASS_TOKENS }
                    if (!isAuthor && !isTime) continue
                    val candidate = clean(plainTextOf(el))
                    if (candidate.isNullOrEmpty() || candidate.length > MAX_BYLINE_CHARS) continue
                    if (isAuthor && firstAuthorText == null) firstAuthorText = candidate
                    if (isTime && firstTimeAttr == null && candidate.length <= 60) firstTimeAttr = candidate
                }
            }
        }

        meta.title = ogTitle ?: twitterTitle ?: documentTitle
        if (meta.title != null && meta.title!!.length > MAX_TITLE_CHARS) {
            meta.title = meta.title!!.take(MAX_TITLE_CHARS)
        }
        meta.byline = firstAuthorAttr ?: firstAuthorText
        meta.siteName = siteName ?: hostOf(baseUrl)
        meta.publishedTime = published ?: firstTimeAttr ?: firstTimeText
        return meta
    }

    // ---------------------------------------------------------------- scoring

    private fun scoreCandidate(root: ReaderNode.Element): ReaderNode.Element? {
        val scores = HashMap<ReaderNode.Element, Double>()
        for (el in elements(root)) {
            if (!isLeafBlockCandidate(el)) continue
            val length = inlineTextLength(el)
            if (length < MIN_BLOCK_CHARS) continue
            val text = flattenText(el)
            if (isLinkHeavy(text, linkTextLength(el))) continue
            val commas = text.count { it == ',' || it == '\uFF0C' || it == '\u3001' }
            val weight = length + commas * 8.0
            val parent = el.parent
            val grand = parent?.parent
            scores[el] = (scores[el] ?: 0.0) + weight
            if (parent != null && parent.tag != "#document") scores[parent] = (scores[parent] ?: 0.0) + weight
            if (grand != null && grand.tag != "#document") scores[grand] = (scores[grand] ?: 0.0) + weight * 0.5
        }
        var best: ReaderNode.Element? = null
        var bestScore = 0.0
        for ((el, score) in scores) {
            if (el.tag in BOILERPLATE_TAGS) continue
            val adjusted = score * tagWeight(el.tag)
            if (adjusted > bestScore) {
                bestScore = adjusted
                best = el
            }
        }
        return best
    }

    private fun tagWeight(tag: String): Double = when (tag) {
        "article", "main" -> 1.6
        "div", "section" -> 1.1
        "body" -> 0.95
        "td", "th", "li" -> 0.4
        "p", "pre", "blockquote" -> 0.8
        in READER_HEADING_TAGS -> 0.2
        else -> 0.6
    }

    /** True for elements that can themselves be scored as the main text container. */
    private fun isLeafBlockCandidate(el: ReaderNode.Element): Boolean {
        if (el.tag in BOILERPLATE_TAGS || isBoilerplate(el)) return false
        return when (el.tag) {
            "p", "pre", "blockquote", "figcaption" -> true
            in CONTAINER_TAGS -> !hasBlockChildren(el)
            else -> false
        }
    }

    private fun inlineTextLength(el: ReaderNode.Element): Int = flattenText(el).length

    // ---------------------------------------------------------------- extraction

    internal enum class BlockKind { HEADING, PARAGRAPH, QUOTE, CODE, LIST_ITEM, LIST_ITEM_ORDERED }

    internal data class ReaderBlock(
        val kind: BlockKind,
        val level: Int = 0,
        val text: String,
        val inlineHtml: String,
    )

    private fun extractBlocks(
        el: ReaderNode.Element,
        out: MutableList<ReaderBlock>,
        isRoot: Boolean,
        depth: Int,
    ) {
        if (depth > 128) return
        val tag = el.tag
        if (tag == "#document") {
            for (child in el.children) if (child is ReaderNode.Element) extractBlocks(child, out, isRoot, depth + 1)
            return
        }
        if (tag in SKIP_TAGS) return
        if (!isRoot && isBoilerplate(el)) return

        when {
            tag in READER_HEADING_TAGS -> {
                val text = flattenText(el)
                if (text.isNotEmpty()) {
                    out.add(ReaderBlock(BlockKind.HEADING, tag[1] - '0', text, sanitizeInline(el)))
                }
                return
            }
            tag == "pre" -> {
                val text = cleanPre(el)
                if (text.isNotEmpty()) {
                    out.add(ReaderBlock(BlockKind.CODE, text = text, inlineHtml = ReaderSanitizer.escapeText(text)))
                }
                return
            }
            tag == "p" -> {
                val text = flattenText(el)
                if (text.isNotEmpty()) out.add(ReaderBlock(BlockKind.PARAGRAPH, text = text, inlineHtml = sanitizeInline(el)))
                return
            }
            tag == "figcaption" -> {
                val text = flattenText(el)
                if (text.isNotEmpty()) out.add(ReaderBlock(BlockKind.PARAGRAPH, text = text, inlineHtml = sanitizeInline(el)))
                return
            }
            tag == "blockquote" -> {
                if (!hasBlockChildren(el)) {
                    val text = flattenText(el)
                    if (text.isNotEmpty()) out.add(ReaderBlock(BlockKind.QUOTE, text = text, inlineHtml = sanitizeInline(el)))
                } else {
                    val inner = ArrayList<ReaderBlock>()
                    for (child in el.children) if (child is ReaderNode.Element) extractBlocks(child, inner, false, depth + 1)
                    for (block in inner) out.add(block.copy(kind = BlockKind.QUOTE))
                }
                return
            }
            tag == "ul" || tag == "ol" -> {
                val ordered = tag == "ol"
                for (child in el.children) {
                    if (child !is ReaderNode.Element) continue
                    if (child.tag == "li") {
                        val inline = inlineOfListItem(child)
                        if (inline.text.isNotEmpty()) {
                            out.add(
                                ReaderBlock(
                                    kind = if (ordered) BlockKind.LIST_ITEM_ORDERED else BlockKind.LIST_ITEM,
                                    text = inline.text,
                                    inlineHtml = inline.html,
                                ),
                            )
                        }
                        for (nested in child.children) {
                            if (nested is ReaderNode.Element && (nested.tag == "ul" || nested.tag == "ol")) {
                                extractBlocks(nested, out, false, depth + 1)
                            }
                        }
                    } else {
                        extractBlocks(child, out, false, depth + 1)
                    }
                }
                return
            }
            tag == "li" -> {
                // A list item outside a list (malformed HTML).
                val inline = inlineOfListItem(el)
                if (inline.text.isNotEmpty()) {
                    out.add(ReaderBlock(BlockKind.LIST_ITEM, text = inline.text, inlineHtml = inline.html))
                }
                return
            }
            tag == "hr" || tag == "br" || tag == "img" -> return
        }

        if (hasBlockChildren(el)) {
            for (child in el.children) {
                if (child is ReaderNode.Element) {
                    extractBlocks(child, out, false, depth + 1)
                }
            }
            return
        }

        // Loose block: a container that directly holds inline content without <p> wrappers.
        if (tag in CONTAINER_TAGS) {
            val text = flattenText(el)
            if (text.length >= MIN_LOOSE_BLOCK_CHARS && !isLinkHeavy(text, linkTextLength(el))) {
                out.add(ReaderBlock(BlockKind.PARAGRAPH, text = text, inlineHtml = sanitizeInline(el)))
            }
        }
    }

    private data class InlineContent(val text: String, val html: String)

    private fun inlineOfListItem(li: ReaderNode.Element): InlineContent {
        val sb = StringBuilder()
        val html = StringBuilder()
        appendInline(li, sb, html)
        val text = normalizeWhitespace(sb.toString())
        return InlineContent(text, html.toString().trim())
    }

    private fun sanitizeInline(el: ReaderNode.Element): String {
        val text = StringBuilder()
        val html = StringBuilder()
        appendInline(el, text, html)
        return html.toString().trim()
    }

    /**
     * Flattens inline content to both plain text and allowlisted inline HTML in one pass.
     * Nested lists and block wrappers inside an inline context become whitespace boundaries.
     */
    private fun appendInline(el: ReaderNode.Element, text: StringBuilder, html: StringBuilder) {
        for (child in el.children) {
            when (child) {
                is ReaderNode.Text -> {
                    val decoded = ReaderEntities.decode(child.raw).replace('\u00A0', ' ')
                    text.append(decoded)
                    html.append(ReaderSanitizer.escapeText(decoded))
                }
                is ReaderNode.Element -> {
                    val tag = child.tag
                    if (tag in SKIP_TAGS || tag == "ul" || tag == "ol") {
                        text.append(' ')
                        continue
                    }
                    if (tag == "br") {
                        text.append(' ')
                        html.append("<br>")
                        continue
                    }
                    if (!ReaderSanitizer.isInlineAllowed(tag)) {
                        // Unknown wrapper: keep only its inline descendants.
                        appendInline(child, text, html)
                        text.append(' ')
                        continue
                    }
                    val open = buildString {
                        append('<').append(tag)
                        if (tag == "a") {
                            val href = child.attr("href")
                            if (ReaderSanitizer.isSafeHref(href)) {
                                append(" href=\"").append(ReaderSanitizer.escapeAttribute(href!!.trim())).append('"')
                            }
                        }
                        append('>')
                    }
                    html.append(open)
                    appendInline(child, text, html)
                    html.append("</").append(tag).append('>')
                }
            }
        }
    }

    // ---------------------------------------------------------------- rendering

    internal fun renderText(blocks: List<ReaderBlock>): String {
        val sb = StringBuilder()
        var listRun = false
        var orderedIndex = 0
        for (block in blocks) {
            val isList = block.kind == BlockKind.LIST_ITEM || block.kind == BlockKind.LIST_ITEM_ORDERED
            if (isList) {
                if (sb.isNotEmpty() && !listRun) sb.append("\n\n")
                if (listRun) sb.append('\n')
                orderedIndex = if (block.kind == BlockKind.LIST_ITEM_ORDERED) orderedIndex + 1 else 0
                if (block.kind == BlockKind.LIST_ITEM_ORDERED) {
                    sb.append(orderedIndex).append(". ")
                } else {
                    sb.append("\u2022 ")
                }
                sb.append(block.text)
                listRun = true
            } else {
                if (sb.isNotEmpty()) sb.append("\n\n")
                sb.append(block.text)
                listRun = false
                orderedIndex = 0
            }
        }
        return sb.toString().trim()
    }

    internal fun renderHtml(blocks: List<ReaderBlock>): String {
        val sb = StringBuilder()
        var openList: BlockKind? = null
        fun closeList() {
            when (openList) {
                BlockKind.LIST_ITEM -> sb.append("</ul>")
                BlockKind.LIST_ITEM_ORDERED -> sb.append("</ol>")
                else -> Unit
            }
            openList = null
        }
        for (block in blocks) {
            val isList = block.kind == BlockKind.LIST_ITEM || block.kind == BlockKind.LIST_ITEM_ORDERED
            if (isList) {
                if (openList != block.kind) {
                    closeList()
                    sb.append(if (block.kind == BlockKind.LIST_ITEM_ORDERED) "<ol>" else "<ul>")
                    openList = block.kind
                }
                sb.append("<li>").append(block.inlineHtml).append("</li>")
                continue
            }
            closeList()
            when (block.kind) {
                BlockKind.HEADING -> {
                    val level = block.level.coerceIn(1, 6)
                    sb.append("<h").append(level).append('>').append(block.inlineHtml).append("</h").append(level).append('>')
                }
                BlockKind.PARAGRAPH -> sb.append("<p>").append(block.inlineHtml).append("</p>")
                BlockKind.QUOTE -> sb.append("<blockquote><p>").append(block.inlineHtml).append("</p></blockquote>")
                BlockKind.CODE -> sb.append("<pre>").append(block.inlineHtml).append("</pre>")
            }
        }
        closeList()
        if (sb.length > ReaderSanitizer.MAX_OUTPUT_CHARS) {
            return sb.substring(0, ReaderSanitizer.MAX_OUTPUT_CHARS)
        }
        return sb.toString()
    }

    // ---------------------------------------------------------------- helpers

    private fun textLength(blocks: List<ReaderBlock>): Int = blocks.sumOf { it.text.length }

    private fun firstHeading(blocks: List<ReaderBlock>): String? =
        blocks.firstOrNull { it.kind == BlockKind.HEADING && it.text.isNotEmpty() }?.text

    internal fun excerptOf(text: String): String {
        if (text.length <= MAX_EXCERPT_CHARS) return text
        // Reserve one char for the ellipsis so the excerpt never exceeds MAX_EXCERPT_CHARS.
        val maxBody = MAX_EXCERPT_CHARS - 1
        var cut = text.lastIndexOf(' ', maxBody).let { if (it > 60) it else maxBody }
        // Never cut between a high and a low surrogate.
        if (cut > 0 && cut < text.length && Character.isHighSurrogate(text[cut - 1]) && Character.isLowSurrogate(text[cut])) {
            cut--
        }
        return text.substring(0, cut).trimEnd() + "\u2026"
    }

    /** Decoded, whitespace-collapsed text of a subtree; skips script/style/boilerplate. */
    private fun flattenText(el: ReaderNode.Element, skipBoilerplate: Boolean = true): String {
        val sb = StringBuilder()
        collectText(el, sb, skipBoilerplate)
        return normalizeWhitespace(sb.toString())
    }

    private fun collectText(el: ReaderNode.Element, sb: StringBuilder, skipBoilerplate: Boolean) {
        for (child in el.children) {
            when (child) {
                is ReaderNode.Text -> sb.append(ReaderEntities.decode(child.raw).replace('\u00A0', ' '))
                is ReaderNode.Element -> {
                    if (child.tag in SKIP_TAGS) {
                        sb.append(' ')
                        continue
                    }
                    if (skipBoilerplate && child !== el && isBoilerplate(child)) {
                        sb.append(' ')
                        continue
                    }
                    if (child.tag == "br") {
                        sb.append(' ')
                        continue
                    }
                    collectText(child, sb, skipBoilerplate)
                    sb.append(' ')
                }
            }
        }
    }

    private fun plainTextOf(el: ReaderNode.Element): String = flattenText(el, skipBoilerplate = false)

    private fun cleanPre(el: ReaderNode.Element): String {
        val raw = StringBuilder()
        collectRawPre(el, raw)
        return raw.toString()
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .lines()
            .joinToString("\n") { it.trimEnd() }
            .trim('\n')
            .trim()
    }

    private fun collectRawPre(el: ReaderNode.Element, sb: StringBuilder) {
        for (child in el.children) {
            when (child) {
                is ReaderNode.Text -> sb.append(ReaderEntities.decode(child.raw).replace('\u00A0', ' '))
                is ReaderNode.Element -> if (child.tag == "br") sb.append('\n') else collectRawPre(child, sb)
            }
        }
    }

    private fun linkTextLength(el: ReaderNode.Element): Int {
        var total = 0
        val stack = ArrayDeque<ReaderNode.Element>()
        stack.add(el)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            for (child in current.children) {
                when (child) {
                    is ReaderNode.Element -> if (child.tag == "a") total += flattenText(child).length else stack.add(child)
                    is ReaderNode.Text -> Unit
                }
            }
        }
        return total
    }

    private fun isLinkHeavy(text: String, linkLen: Int): Boolean {
        if (text.length < 80) return linkLen.toDouble() / maxOf(text.length, 1) > 0.7
        return linkLen.toDouble() / text.length > 0.5
    }

    /** Structural block children; pure metadata/raw tags such as script do not count. */
    private fun hasBlockChildren(el: ReaderNode.Element): Boolean =
        el.children.any { it is ReaderNode.Element && (it.tag in BLOCKISH_TAGS || it.tag in STRUCTURAL_SKIP_TAGS) }

    private val STRUCTURAL_SKIP_TAGS = setOf(
        "nav", "aside", "footer", "header", "form", "button", "select", "textarea", "iframe",
        "audio", "video", "object", "embed", "dialog", "menu",
    )

    private fun isBoilerplate(el: ReaderNode.Element): Boolean {
        if (el.tag in BOILERPLATE_TAGS) return true
        val role = el.attr("role")?.lowercase()
        if (role != null && role in BOILERPLATE_ROLES) return true
        if (isHidden(el)) return true
        return tokensOf(el).any { it in BOILERPLATE_TOKENS }
    }

    private fun isHidden(el: ReaderNode.Element): Boolean {
        if (el.attr("hidden") != null) return true
        if (el.attr("aria-hidden")?.equals("true", ignoreCase = true) == true) return true
        val style = el.attr("style")?.lowercase() ?: return false
        return style.contains("display:none") || style.contains("display: none") ||
            style.contains("visibility:hidden") || style.contains("visibility: hidden")
    }

    private fun tokensOf(el: ReaderNode.Element): List<String> {
        val raw = buildString {
            el.attr("class")?.let { append(it).append(' ') }
            el.attr("id")?.let { append(it) }
        }
        if (raw.isBlank()) return emptyList()
        return raw.lowercase().split(TOKEN_SPLIT).filter { it.isNotEmpty() }
    }

    private fun normalizeWhitespace(raw: String): String {
        val sb = StringBuilder(raw.length)
        var pendingSpace = false
        for (ch in raw) {
            if (ch.isWhitespace() || ch == '\u00A0' || ch == '\u200B' || ch == '\uFEFF') {
                if (sb.isNotEmpty()) pendingSpace = true
            } else {
                if (pendingSpace) {
                    sb.append(' ')
                    pendingSpace = false
                }
                sb.append(ch)
            }
        }
        return sb.toString().trim()
    }

    private fun clean(raw: String?): String? {
        if (raw == null) return null
        val normalized = normalizeWhitespace(raw.replace('\u0000', ' '))
        return normalized.ifEmpty { null }
    }

    private fun elements(root: ReaderNode.Element): Sequence<ReaderNode.Element> = sequence {
        val stack = ArrayDeque<ReaderNode.Element>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val el = stack.removeLast()
            if (el !== root) yield(el)
            val children = el.children
            for (i in children.indices.reversed()) {
                val child = children[i]
                if (child is ReaderNode.Element) stack.add(child)
            }
        }
    }

    private fun findFirst(root: ReaderNode.Element, tag: String): ReaderNode.Element? =
        elements(root).firstOrNull { it.tag == tag }

    /** Host-only label from a URL; strips userinfo, port path and a leading `www.`. */
    internal fun hostOf(url: String?): String? {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()
        val schemeEnd = lower.indexOf("://")
        if (schemeEnd < 0) return null
        val scheme = lower.substring(0, schemeEnd)
        if (scheme != "http" && scheme != "https") return null
        var host = trimmed.substring(schemeEnd + 3)
        host = host.substringBefore('/').substringBefore('?').substringBefore('#')
        host = host.substringAfterLast('@')
        if (host.startsWith("[")) return null // IPv6 literals are not shown in the reader chrome.
        host = host.substringBefore(':').lowercase()
        if (host.startsWith("www.")) host = host.removePrefix("www.")
        if (host.isEmpty() || host.length > 253) return null
        if (!host.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }) return null
        return host
    }
}
