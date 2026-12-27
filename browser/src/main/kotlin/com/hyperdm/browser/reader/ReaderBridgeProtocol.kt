package com.hyperdm.browser.reader

/**
 * Message contract between the GeckoView Reader content script and native code (2.1.16).
 *
 * The content script only reports plain-text blocks (`{"k":"p","t":"..."}`) plus page metadata;
 * it never sends rendered HTML. Native rebuilds the sanitized HTML, plain text, word count and
 * reading time from the allowlisted block kinds, so hostile page markup cannot reach the Reader
 * view. All lengths and counts are bounded.
 */
object ReaderBridgeProtocol {

    const val VERSION = 1
    const val MESSAGE_REQUEST = "reader-extract-request"
    const val MESSAGE_RESULT = "reader-extract-result"
    const val MAX_BLOCKS = 5_000
    const val MAX_BLOCK_CHARS = 20_000
    const val MAX_TEXT_CHARS = 500_000
    const val MAX_TITLE_CHARS = 300

    data class Request(
        val requestId: String,
        val maxBlocks: Int = MAX_BLOCKS,
    )

    sealed interface Response {
        /** A valid extraction result rebuilt from the script's plain-text blocks. */
        data class Extracted(val requestId: String?, val document: ReaderDocument) : Response

        /** The script reported a known failure (empty document, oversized page, no content). */
        data class Failed(val requestId: String?, val failure: ReaderFailure) : Response

        /** Malformed or unexpected message; callers ignore it and keep the page view. */
        data class Invalid(val reason: String) : Response
    }

    fun buildRequestJson(request: Request): String = buildString {
        append('{')
        append("\"type\":").append(ReaderJson.quote(MESSAGE_REQUEST)).append(',')
        append("\"v\":").append(VERSION).append(',')
        append("\"id\":").append(ReaderJson.quote(request.requestId)).append(',')
        append("\"maxBlocks\":").append(request.maxBlocks.coerceIn(1, MAX_BLOCKS))
        append('}')
    }

    /**
     * Builds the JS expression the browser evaluates in the page to trigger the grab.
     * The entry point is installed by `assets/reader/reader-extract.js`.
     */
    fun buildTriggerScript(requestId: String): String =
        "globalThis.__hyperdmReaderExtract&&globalThis.__hyperdmReaderExtract(${ReaderJson.quote(requestId)})"

    /** Parses a content-script response message; never throws. */
    fun parseResponseJson(raw: String?): Response {
        if (raw.isNullOrBlank()) return Response.Invalid("empty")
        val parsed = ReaderJson.parse(raw) ?: return Response.Invalid("malformed-json")
        val obj = parsed as? Map<*, *> ?: return Response.Invalid("not-object")
        val type = obj["type"] as? String
        if (type != MESSAGE_RESULT) return Response.Invalid("unexpected-type")
        val requestId = (obj["id"] as? String)?.takeIf { it.isNotEmpty() && it.length <= 128 }
        val ok = obj["ok"] as? Boolean ?: return Response.Invalid("ok-not-boolean")
        if (!ok) {
            val errorId = obj["errorId"] as? String
            return Response.Failed(requestId, ReaderFailure.fromId(errorId))
        }

        val blocks = ArrayList<ReaderExtractor.ReaderBlock>()
        var totalChars = 0
        val rawBlocks = obj["blocks"] as? List<*> ?: return Response.Invalid("blocks-missing")
        if (rawBlocks.size > MAX_BLOCKS) return Response.Invalid("too-many-blocks")
        for (item in rawBlocks) {
            // A structurally broken block means the payload is not from our content script.
            val block = item as? Map<*, *> ?: return Response.Invalid("block-not-object")
            val kind = block["k"] as? String ?: return Response.Invalid("block-kind-missing")
            val rawText = block["t"] as? String ?: return Response.Invalid("block-text-missing")
            if (rawText.length > MAX_BLOCK_CHARS) return Response.Invalid("block-too-large")
            val normalizedKind = kind.lowercase()
            val text = if (normalizedKind == "code" || normalizedKind == "pre") {
                normalizeCodeText(rawText)
            } else {
                normalizeBlockText(rawText)
            }
            if (text.isEmpty()) continue
            if (totalChars + text.length > MAX_TEXT_CHARS) return Response.Invalid("too-large")
            totalChars += text.length
            val mapped = mapBlock(kind, text) ?: continue
            blocks.add(mapped)
        }
        if (blocks.isEmpty()) return Response.Failed(requestId, ReaderFailure.NO_CONTENT)

        val textContent = ReaderExtractor.renderText(blocks)
        val sanitizedHtml = ReaderExtractor.renderHtml(blocks)
        val title = cleanMeta(obj["title"], MAX_TITLE_CHARS) ?: firstHeading(blocks) ?: "Untitled"
        val wordCount = ReaderTextStats.countWords(textContent)
        // The script sends the host name only, never the page URL (privacy invariant C.4).
        // Reject anything that is not a bare host (schemes, paths, credentials, ports, spaces).
        val rawHost = cleanMeta(obj["host"], 253)
        val host = if (rawHost != null && rawHost.none { it == '/' || it == ':' || it == '@' || it == ' ' || it == '?' || it == '#' }) {
            ReaderExtractor.hostOf("https://$rawHost")
        } else null
        val document = ReaderDocument(
            title = title,
            byline = cleanMeta(obj["byline"], ReaderExtractor.MAX_BYLINE_CHARS),
            // Fall back to the host label so the Reader chrome always has a source name.
            siteName = cleanMeta(obj["siteName"], ReaderExtractor.MAX_SITE_CHARS) ?: host,
            publishedTime = cleanMeta(obj["publishedTime"], ReaderExtractor.MAX_TIME_CHARS),
            excerpt = ReaderExtractor.excerptOf(textContent),
            textContent = textContent,
            sanitizedHtml = sanitizedHtml,
            wordCount = wordCount,
            readingTimeMinutes = ReaderTextStats.readingTimeMinutes(wordCount),
            sourceHost = host,
        )
        return Response.Extracted(requestId, document)
    }

    private fun mapBlock(kind: String, text: String): ReaderExtractor.ReaderBlock? {
        val inline = escapeInline(text)
        return when (kind.lowercase()) {
            "p", "figcaption" -> ReaderExtractor.ReaderBlock(ReaderExtractor.BlockKind.PARAGRAPH, text = text, inlineHtml = inline)
            "quote", "blockquote" -> ReaderExtractor.ReaderBlock(ReaderExtractor.BlockKind.QUOTE, text = text, inlineHtml = inline)
            "code", "pre" -> ReaderExtractor.ReaderBlock(ReaderExtractor.BlockKind.CODE, text = text, inlineHtml = escapeHtmlBlock(text))
            "li", "ul" -> ReaderExtractor.ReaderBlock(ReaderExtractor.BlockKind.LIST_ITEM, text = text, inlineHtml = inline)
            "oli", "ol" -> ReaderExtractor.ReaderBlock(ReaderExtractor.BlockKind.LIST_ITEM_ORDERED, text = text, inlineHtml = inline)
            "h1", "h2", "h3", "h4", "h5", "h6" ->
                ReaderExtractor.ReaderBlock(ReaderExtractor.BlockKind.HEADING, level = kind[1] - '0', text = text, inlineHtml = inline)
            else -> null
        }
    }

    private fun normalizeBlockText(raw: String): String {
        val sb = StringBuilder(raw.length)
        var pendingSpace = false
        for (ch in raw) {
            if (ch.isWhitespace() || ch == '\u00A0' || ch == '\u200B' || ch == '\uFEFF' || ch < ' ') {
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

    /**
     * Code blocks keep their line breaks: the bridge transports plain text, so indentation
     * and newlines are the only formatting available to `<pre>` output.
     */
    private fun normalizeCodeText(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when {
                ch == '\r' -> Unit
                ch == '\n' -> sb.append('\n')
                ch == '\t' -> sb.append("    ")
                ch < ' ' || ch == '\u00A0' || ch == '\u200B' || ch == '\uFEFF' -> sb.append(' ')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
            .lines()
            .joinToString("\n") { it.trimEnd() }
            .trim('\n')
            .trim()
    }

    private fun escapeInline(text: String): String = ReaderSanitizer.escapeText(text)

    private fun escapeHtmlBlock(text: String): String {
        val sb = StringBuilder(text.length + 16)
        for (ch in text) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '\n' -> sb.append('\n')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun cleanMeta(value: Any?, maxChars: Int): String? {
        val raw = value as? String ?: return null
        // Control characters (including BEL/NUL from hostile metadata) become plain spaces.
        val withoutControls = buildString(raw.length) {
            for (ch in raw) append(if (ch < ' ') ' ' else ch)
        }
        val normalized = withoutControls.replace(Regex("\\s+"), " ").trim()
        if (normalized.isEmpty()) return null
        return normalized.take(maxChars)
    }

    private fun firstHeading(blocks: List<ReaderExtractor.ReaderBlock>): String? =
        blocks.firstOrNull { it.kind == ReaderExtractor.BlockKind.HEADING && it.text.isNotEmpty() }?.text
}
