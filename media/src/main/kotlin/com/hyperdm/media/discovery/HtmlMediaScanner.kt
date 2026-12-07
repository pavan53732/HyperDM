package com.hyperdm.media.discovery

import java.net.URI

/**
 * Scans a document's markup and structured scripts for media sources before playback
 * (ARCHITECTURE.md "Discovery before Play").
 *
 * Supported shapes:
 *  - `video`/`audio` elements and their `source` children (`src` attribute);
 *  - structured metadata: Open Graph `og:video`/`og:audio` (incl. `:url`/`:secure_url`) and
 *    JSON-LD `VideoObject`/`AudioObject`/`MediaObject` `contentUrl`;
 *  - direct media file extensions on `href`/`src` attributes;
 *  - manifest references (HLS `.m3u8`, DASH `.mpd`) anywhere in markup.
 *
 * Relative URLs are resolved against the document base URL (first `<base href>` if present,
 * otherwise the input base). Every declaration is reported exactly once even if it appears in
 * several shapes. Embed-page references (for example JSON-LD `embedUrl`, or `contentUrl` values
 * that point at a player page rather than a media file) are ignored as direct media. Non-fetchable
 * schemes (`data:`, `blob:`, `javascript:`) are ignored.
 */
object HtmlMediaScanner {

    private val DIRECT_MEDIA_EXTENSIONS = setOf(
        "mp4", "m4v", "webm", "ogv", "ogg", "mov", "avi", "flv", "wmv", "mpg", "mpeg",
        "ts", "mkv", "mp3", "m4a", "aac", "flac", "wav", "oga", "opus",
    )

    private val MANIFEST_EXTENSIONS = setOf("m3u8", "m3u", "mpd")

    private val TAG_RE = Regex("""<(video|audio|source|a|meta|script)\b([^>]*)>""", RegexOption.IGNORE_CASE)

    private val ATTR_RE = Regex(
        """([a-zA-Z_:][-a-zA-Z0-9_:.]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))""",
    )

    private val CLOSE_SCRIPT_RE = Regex("""</script\s*>""", RegexOption.IGNORE_CASE)

    /** Returns one declaration per distinct resolved source URL, in document order. */
    fun scan(input: DocumentInput): List<DeclaredMedia> {
        val base = input.baseUrl?.trim()?.takeIf { it.isNotBlank() }
        val baseUri = base?.let { runCatching { URI(it) }.getOrNull() }
        val baseHref = findBaseHref(input.html)?.let { runCatching { URI(it) }.getOrNull() }
        val effectiveBase = baseHref ?: baseUri

        val seen = LinkedHashMap<String, DeclaredMedia>()

        fun add(raw: String?, kind: DeclarationKind) {
            val candidate = resolve(raw, effectiveBase) ?: return
            if (candidate !in seen) seen[candidate] = DeclaredMedia(candidate, kind)
        }

        for (match in TAG_RE.findAll(input.html)) {
            val tag = match.groupValues[1].lowercase()
            val attrs = parseAttributes(match.groupValues[2])

            when (tag) {
                "video" -> attrs["src"]?.let { add(it, DeclarationKind.VIDEO_ELEMENT) }
                "audio" -> attrs["src"]?.let { add(it, DeclarationKind.AUDIO_ELEMENT) }
                "source" -> {
                    val url = attrs["src"] ?: continue
                    when {
                        isManifest(url) -> add(url, DeclarationKind.MANIFEST_REFERENCE)
                        isAudio(url) -> add(url, DeclarationKind.AUDIO_ELEMENT)
                        else -> add(url, DeclarationKind.VIDEO_ELEMENT)
                    }
                }
                "a" -> {
                    val href = attrs["href"] ?: continue
                    when {
                        isManifest(href) -> add(href, DeclarationKind.MANIFEST_REFERENCE)
                        isDirectMedia(href) -> add(href, DeclarationKind.DIRECT_EXTENSION)
                    }
                }
                "meta" -> {
                    val property = attrs["property"]?.trim()?.lowercase()
                    if (property != null && property in OPEN_GRAPH_MEDIA_PROPERTIES) {
                        val content = attrs["content"] ?: continue
                        when {
                            isManifest(content) -> add(content, DeclarationKind.OPEN_GRAPH)
                            isDirectMedia(content) -> add(content, DeclarationKind.OPEN_GRAPH)
                        }
                    }
                }
                "script" -> {
                    val type = attrs["type"]?.trim()?.lowercase()
                    if (type == "application/ld+json") {
                        val close = CLOSE_SCRIPT_RE.find(input.html, match.range.last + 1)
                        if (close != null) {
                            val body = input.html.substring(match.range.last + 1, close.range.first)
                            addJsonLdDeclarations(body, ::add)
                        }
                    }
                }
            }
        }

        return seen.values.toList()
    }

    /** Resolves a (possibly relative) URL against the effective base; null when unfetchable. */
    private fun resolve(raw: String?, base: URI?): String? {
        if (raw.isNullOrBlank()) return null
        val decoded = decodeEntities(raw.trim())
        val absolute = if (base == null) {
            decoded
        } else {
            val uri = runCatching { URI(decoded) }.getOrNull()
            if (uri != null && uri.isAbsolute) decoded else runCatching { base.resolve(decoded).toString() }.getOrNull() ?: decoded
        }
        return absolute.takeIf { isFetchable(it) }
    }

    private fun isFetchable(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    private fun parseAttributes(tagInner: String): Map<String, String> {
        val attrs = LinkedHashMap<String, String>()
        for (m in ATTR_RE.findAll(tagInner)) {
            val name = m.groupValues[1].lowercase()
            val value = if (m.groupValues[2].isNotEmpty()) m.groupValues[2]
            else if (m.groupValues[3].isNotEmpty()) m.groupValues[3]
            else m.groupValues[4]
            attrs.putIfAbsent(name, decodeEntities(value))
        }
        return attrs
    }

    private fun findBaseHref(html: String): String? {
        val m = Regex("""<base\b([^>]*)>""", RegexOption.IGNORE_CASE).find(html) ?: return null
        return parseAttributes(m.groupValues[1])["href"]
    }

    private fun addJsonLdDeclarations(
        body: String,
        add: (String, DeclarationKind) -> Unit,
    ) {
        val parsed = runCatching { JsonMini.parse(body) }.getOrNull() ?: return
        val urls = LinkedHashSet<String>()
        collectContentUrls(parsed, urls)
        for (url in urls) {
            when {
                isManifest(url) -> add(url, DeclarationKind.MANIFEST_REFERENCE)
                isDirectMedia(url) -> add(url, DeclarationKind.JSON_LD)
            }
        }
    }

    private fun collectContentUrls(value: JsonMini.JVal, out: MutableSet<String>) {
        when (value) {
            is JsonMini.JVal.JObj -> {
                val type = (value.entries["@type"] as? JsonMini.JVal.JStr)?.v ?: ""
                val isMediaObject = type.endsWith("VideoObject") ||
                    type.endsWith("AudioObject") ||
                    type.endsWith("MediaObject")
                if (isMediaObject) {
                    value.entries["contentUrl"]?.let { if (it is JsonMini.JVal.JStr) out += it.v }
                    value.entries["contentURL"]?.let { if (it is JsonMini.JVal.JStr) out += it.v }
                }
                value.entries.values.forEach { collectContentUrls(it, out) }
            }
            is JsonMini.JVal.JArr -> value.items.forEach { collectContentUrls(it, out) }
            else -> Unit
        }
    }

    private fun isDirectMedia(url: String): Boolean = extensionOf(url) in DIRECT_MEDIA_EXTENSIONS

    private fun isManifest(url: String): Boolean = extensionOf(url) in MANIFEST_EXTENSIONS

    private fun isAudio(url: String): Boolean = extensionOf(url) in AUDIO_EXTENSIONS

    private fun extensionOf(url: String): String {
        val file = url.substringAfterLast('/').substringBefore('?').substringBefore('#')
        return file.substringAfterLast('.', "").lowercase()
    }

    private fun decodeEntities(s: String): String = s
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")

    private val OPEN_GRAPH_MEDIA_PROPERTIES = setOf(
        "og:video", "og:video:url", "og:video:secure_url",
        "og:audio", "og:audio:url", "og:audio:secure_url",
    )

    private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "flac", "wav", "oga", "opus", "ogg")

    /**
     * Minimal strict JSON parser used only for JSON-LD script blocks. Kept inside discovery so the
     * ranking module's strict parser (owned by another assignment) stays untouched.
     */
    private object JsonMini {

        sealed class JVal {
            object JNull : JVal()
            data class JBool(val v: Boolean) : JVal()
            data class JNum(val v: Double) : JVal()
            data class JStr(val v: String) : JVal()
            data class JArr(val items: List<JVal>) : JVal()
            data class JObj(val entries: LinkedHashMap<String, JVal>) : JVal()
        }

        fun parse(text: String): JVal {
            val p = Parser(text)
            val value = p.parseValue()
            p.skipWs()
            if (!p.atEnd()) throw IllegalArgumentException("Trailing content after JSON value")
            return value
        }

        private class Parser(private val s: String) {
            private var i = 0

            fun atEnd(): Boolean = i >= s.length

            fun skipWs() {
                while (i < s.length && s[i].isWhitespace()) i++
            }

            fun parseValue(): JVal {
                skipWs()
                if (atEnd()) throw IllegalArgumentException("Unexpected end of JSON")
                return when (s[i]) {
                    '{' -> parseObject()
                    '[' -> parseArray()
                    '"' -> JVal.JStr(parseString())
                    't' -> { expect("true"); JVal.JBool(true) }
                    'f' -> { expect("false"); JVal.JBool(false) }
                    'n' -> { expect("null"); JVal.JNull }
                    else -> parseNumber()
                }
            }

            private fun parseObject(): JVal.JObj {
                expect("{")
                val entries = LinkedHashMap<String, JVal>()
                skipWs()
                if (peek() == '}') { i++; return JVal.JObj(entries) }
                while (true) {
                    skipWs()
                    if (peek() != '"') throw IllegalArgumentException("Expected string key")
                    val key = parseString()
                    skipWs()
                    expect(":")
                    entries[key] = parseValue()
                    skipWs()
                    when (peek()) {
                        ',' -> i++
                        '}' -> { i++; return JVal.JObj(entries) }
                        else -> throw IllegalArgumentException("Expected ',' or '}' in object")
                    }
                }
            }

            private fun parseArray(): JVal.JArr {
                expect("[")
                val items = ArrayList<JVal>()
                skipWs()
                if (peek() == ']') { i++; return JVal.JArr(items) }
                while (true) {
                    items += parseValue()
                    skipWs()
                    when (peek()) {
                        ',' -> i++
                        ']' -> { i++; return JVal.JArr(items) }
                        else -> throw IllegalArgumentException("Expected ',' or ']' in array")
                    }
                }
            }

            private fun parseString(): String {
                expect("\"")
                val sb = StringBuilder()
                while (true) {
                    if (atEnd()) throw IllegalArgumentException("Unterminated string")
                    val c = s[i++]
                    when {
                        c == '"' -> return sb.toString()
                        c == '\\' -> {
                            if (atEnd()) throw IllegalArgumentException("Unterminated escape")
                            when (val e = s[i++]) {
                                '"' -> sb.append('"')
                                '\\' -> sb.append('\\')
                                '/' -> sb.append('/')
                                'b' -> sb.append('\b')
                                'f' -> sb.append('\u000C')
                                'n' -> sb.append('\n')
                                'r' -> sb.append('\r')
                                't' -> sb.append('\t')
                                'u' -> {
                                    if (i + 4 > s.length) throw IllegalArgumentException("Short unicode escape")
                                    val hex = s.substring(i, i + 4)
                                    sb.append(hex.toInt(16).toChar())
                                    i += 4
                                }
                                else -> throw IllegalArgumentException("Invalid escape \\$e")
                            }
                        }
                        else -> sb.append(c)
                    }
                }
            }

            private fun parseNumber(): JVal.JNum {
                val start = i
                while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
                if (start == i) throw IllegalArgumentException("Expected JSON value")
                val text = s.substring(start, i)
                return JVal.JNum(text.toDoubleOrNull() ?: throw IllegalArgumentException("Bad number: $text"))
            }

            private fun peek(): Char {
                skipWs()
                if (atEnd()) throw IllegalArgumentException("Unexpected end of JSON")
                return s[i]
            }

            private fun expect(literal: String) {
                if (!s.startsWith(literal, i)) throw IllegalArgumentException("Expected '$literal' at $i")
                i += literal.length
            }
        }
    }
}
