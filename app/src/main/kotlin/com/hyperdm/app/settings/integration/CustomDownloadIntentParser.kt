package com.hyperdm.app.settings.integration

import com.hyperdm.app.settings.SafeJson
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale

data class CustomDownloadItem(
    val url: String,
    val fileName: String? = null,
)

data class CustomDownloadRequest(
    val items: List<CustomDownloadItem>,
    val headers: Map<String, String>,
    val referrer: String?,
    val forceEditor: Boolean,
    val secureOnly: Boolean,
    val hideBrowserOption: Boolean,
    val truncated: Boolean = false,
) {
    val urls: List<String> get() = items.map { it.url }
    val primaryUrl: String get() = items.first().url
}

data class CustomDownloadParseResult(
    val request: CustomDownloadRequest? = null,
    val rejection: RejectionReason? = null,
    /** Count of headers/entries dropped for being malformed or unsafe (non-fatal). */
    val droppedHeaderCount: Int = 0,
) {
    val isSuccess: Boolean get() = request != null && request.items.isNotEmpty()

    enum class RejectionReason {
        UNSUPPORTED_ACTION,
        UNSUPPORTED_SCHEME,
        NO_VALID_URLS,
    }
}

/**
 * Pure-JVM parser for `1dmdownload` / `idmdownload` custom download intents (2.23.1–2.23.5).
 *
 * Callers on Android pass `Intent.action`, `Intent.dataString` and a plain map of extras
 * (converting any `Bundle` extra to `Map<String, Any?>` first). Keeping this class free of
 * Android types lets JVM unit tests exercise URL reconstruction, delimited lists, flags and
 * header validation directly.
 *
 * Documented external API (matching the reference FAQ schema):
 * - Action VIEW (or SEND text); schemes `1dmdownload`, `idmdownload`, or direct http(s) data.
 * - Filename extras: `extra_filename`, `idm.extra.FILENAME`, `title` (`S.title` in intent: URIs).
 * - Header extras: `headers`, `request`, `android.media.intent.extra.HTTP_HEADERS`, `extra_headers`.
 *   Values accepted as JSON object/array string, `Key: Value` lines, Map/Bundle, or flat [key, value] array.
 * - Multi-URL extras: `url_list_delimited` + `url_list_delimited.filename` + `url_list_delimited.delimiter`
 *   (default delimiter `\n`), and arrays `url_list`, `video_list` (`video_list.filename`/`.name`), `subs`.
 *   Per the reference contract, a non-empty multi-URL list takes precedence over the data URL.
 * - Flags: `secure_uri` (boolean, upgrades http to https), `force_editor` (boolean),
 *   `hide_browser_option` (boolean), plus `extra_referer`, `extra_useragent`, `extra_cookies`.
 */
object CustomDownloadIntentParser {

    const val ACTION_VIEW = "android.intent.action.VIEW"
    const val ACTION_SEND = "android.intent.action.SEND"
    const val EXTRA_TEXT = "android.intent.extra.TEXT"
    const val EXTRA_TITLE = "android.intent.extra.TITLE"

    const val SCHEME_1DM = "1dmdownload"
    const val SCHEME_IDM = "idmdownload"

    const val MAX_LINKS = 200
    const val MAX_HEADERS = 64
    private const val MAX_HEADER_NAME_LENGTH = 128
    private const val MAX_HEADER_VALUE_LENGTH = 8192
    private const val MAX_URL_LENGTH = 8192
    private const val MAX_DELIMITER_LENGTH = 32
    private const val MAX_HEADER_JSON_LENGTH = 256 * 1024

    private val HEADER_NAME_REGEX = Regex("""^[!#${'$'}%&'*+.^_`|~0-9A-Za-z-]{1,128}$""")

    private val FORBIDDEN_HEADERS = setOf(
        "host",
        "content-length",
        "connection",
        "proxy-connection",
        "transfer-encoding",
        "upgrade",
        "http2-settings",
        "te",
        "trailer",
    )

    private val HEADER_KEYS = listOf(
        "headers",
        "request",
        "android.media.intent.extra.HTTP_HEADERS",
        "extra_headers",
    )

    private val FILENAME_KEYS = listOf(
        "extra_filename",
        "idm.extra.FILENAME",
        "title",
        EXTRA_TITLE,
    )

    fun parse(
        action: String?,
        dataUri: String?,
        extras: Map<String, Any?> = emptyMap(),
    ): CustomDownloadParseResult {
        if (action != null && action != ACTION_VIEW && action != ACTION_SEND) {
            return CustomDownloadParseResult(rejection = CustomDownloadParseResult.RejectionReason.UNSUPPORTED_ACTION)
        }

        val (fragmentExtras, fragmentData) = dataUri?.let { parseIntentUriIfNeeded(it) } ?: (emptyMap<String, Any?>() to null)
        val mergedExtras = LinkedHashMap<String, Any?>(fragmentExtras)
        // Explicit Android extras override values embedded in an intent: URI fragment.
        for ((k, v) in extras) {
            if (v != null) mergedExtras[k] = v
        }

        val effectiveData = when {
            !dataUri.isNullOrBlank() && fragmentData != null -> fragmentData
            !dataUri.isNullOrBlank() -> dataUri.trim()
            action == ACTION_SEND -> (mergedExtras[EXTRA_TEXT] as? String)?.trim()
            else -> null
        }

        val secureOnly = asBoolean(mergedExtras["secure_uri"])
        val forceEditor = asBoolean(mergedExtras["force_editor"])

        val (listItems, truncated) = parseMultiLists(mergedExtras, secureOnly)

        val items = if (listItems.isNotEmpty()) {
            listItems
        } else {
            val singleUrl = extractHttpUrl(effectiveData)
            val cleanSingle = singleUrl?.let { applySecurePolicy(it, secureOnly) }
            if (cleanSingle != null) {
                val singleName = FILENAME_KEYS.firstNotNullOfOrNull { key ->
                    sanitizeFileName(mergedExtras[key] as? String)
                }
                listOf(CustomDownloadItem(cleanSingle, singleName))
            } else {
                emptyList()
            }
        }

        if (items.isEmpty()) {
            val scheme = effectiveData?.let { rawSchemeOf(it) }
            val nonHttpScheme = scheme != null && !scheme.equals("http", true) && !scheme.equals("https", true) &&
                scheme != SCHEME_1DM && scheme != SCHEME_IDM
            val reason = if (nonHttpScheme) {
                CustomDownloadParseResult.RejectionReason.UNSUPPORTED_SCHEME
            } else {
                CustomDownloadParseResult.RejectionReason.NO_VALID_URLS
            }
            return CustomDownloadParseResult(rejection = reason)
        }

        var dropped = 0
        val headers = LinkedHashMap<String, String>()
        val headerSources = HEADER_KEYS.mapNotNull { key ->
            mergedExtras[key]?.let { value -> key to value }
        }
        for ((_, source) in headerSources) {
            val (parsed, bad) = parseHeadersSource(source)
            dropped += bad
            for ((name, value) in parsed) {
                if (headers.keys.none { it.equals(name, ignoreCase = true) }) {
                    if (headers.size < MAX_HEADERS) {
                        headers[name] = value
                    } else {
                        dropped++
                    }
                }
            }
        }

        // Convenience extras fill headers only when the explicit headers map did not set them.
        val userAgent = (mergedExtras["extra_useragent"] as? String) ?: (mergedExtras["user_agent"] as? String)
        mergeConvenienceHeader(headers, "User-Agent", userAgent) { dropped++ }

        val refererCandidate = (mergedExtras["extra_referer"] as? String) ?: (mergedExtras["referer"] as? String)
        val cleanReferer = refererCandidate?.trim()?.takeIf { isValidHttpUrl(it) }
        mergeConvenienceHeader(headers, "Referer", cleanReferer) { dropped++ }

        val cookies = mergedExtras["extra_cookies"] as? String
        mergeConvenienceHeader(headers, "Cookie", cookies) { dropped++ }

        val referrer = cleanReferer
            ?: headers.entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value
                ?.takeIf { isValidHttpUrl(it) }

        return CustomDownloadParseResult(
            request = CustomDownloadRequest(
                items = items,
                headers = headers,
                referrer = referrer,
                forceEditor = forceEditor,
                secureOnly = secureOnly,
                hideBrowserOption = asBoolean(mergedExtras["hide_browser_option"]),
                truncated = truncated,
            ),
            droppedHeaderCount = dropped,
        )
    }

    private fun mergeConvenienceHeader(
        target: LinkedHashMap<String, String>,
        name: String,
        raw: String?,
        onInvalid: () -> Unit,
    ) {
        if (raw == null) return
        val value = raw.trim()
        if (value.isEmpty()) return
        val existingKey = target.keys.firstOrNull { it.equals(name, ignoreCase = true) }
        if (existingKey != null) return
        if (isSafeHeader(name, value) && target.size < MAX_HEADERS) {
            target[name] = value
        } else {
            onInvalid()
        }
    }

    private fun parseMultiLists(
        extras: Map<String, Any?>,
        secureOnly: Boolean,
    ): Pair<List<CustomDownloadItem>, Boolean> {
        val delimitedRaw = extras["url_list_delimited"] as? String
        if (!delimitedRaw.isNullOrBlank()) {
            val delimiter = (extras["url_list_delimited.delimiter"] as? String)
                ?.takeIf { it.isNotEmpty() && it.length <= MAX_DELIMITER_LENGTH }
                ?: "\n"
            val urls = delimitedRaw.split(delimiter)
            val namesRaw = extras["url_list_delimited.filename"] as? String
            val names = namesRaw?.split(delimiter) ?: emptyList()
            val paired = urls.mapIndexed { index, rawUrl -> rawUrl to names.getOrNull(index) }
            return buildItems(paired, secureOnly)
        }

        val arrayKeys = listOf("url_list", "video_list", "subs")
        val pairs = ArrayList<Pair<String?, String?>>()
        var sawAny = false
        for (key in arrayKeys) {
            val values = toStringListOrNull(extras[key]) ?: continue
            sawAny = true
            val names = toStringListOrNull(extras["$key.filename"]) ?: toStringListOrNull(extras["$key.name"])
            for ((index, url) in values.withIndex()) {
                if (pairs.size >= MAX_LINKS * 4) break
                pairs.add(url to names?.getOrNull(index))
            }
        }
        if (!sawAny) return emptyList<CustomDownloadItem>() to false
        return buildItems(pairs, secureOnly)
    }

    private fun buildItems(
        rawPairs: List<Pair<String?, String?>>,
        secureOnly: Boolean,
    ): Pair<List<CustomDownloadItem>, Boolean> {
        val byUrl = LinkedHashMap<String, CustomDownloadItem>()
        var truncated = false
        for ((rawUrl, rawName) in rawPairs) {
            if (rawUrl == null) continue
            val url = extractHttpUrl(rawUrl) ?: continue
            val finalUrl = applySecurePolicy(url, secureOnly) ?: continue
            if (finalUrl in byUrl) continue
            if (byUrl.size >= MAX_LINKS) {
                truncated = true
                break
            }
            byUrl[finalUrl] = CustomDownloadItem(finalUrl, sanitizeFileName(rawName))
        }
        return byUrl.values.toList() to truncated
    }

    private fun toStringListOrNull(value: Any?): List<String>? = when (value) {
        is Array<*> -> value.mapNotNull { it as? String }
        is List<*> -> value.mapNotNull { it as? String }
        else -> null
    }

    /**
     * Parses `intent:<url>#Intent;scheme=...;S.title=...;end` HTML intent URLs. Returns
     * pair of (extra string/boolean entries, data string with `scheme` override applied).
     */
    internal fun parseIntentUriIfNeeded(dataUri: String): Pair<Map<String, Any?>, String> {
        val trimmed = dataUri.trim()
        if (!trimmed.startsWith("intent:", ignoreCase = true)) {
            return emptyMap<String, Any?>() to trimmed
        }
        val withoutPrefix = trimmed.substringAfter(':')
        val hashIndex = withoutPrefix.indexOf("#Intent;")
        if (hashIndex < 0) return emptyMap<String, Any?>() to withoutPrefix

        val basePart = withoutPrefix.substring(0, hashIndex)
        val fragment = withoutPrefix.substring(hashIndex + 1).removePrefix("Intent;").removeSuffix(";end")
        val fragmentExtras = LinkedHashMap<String, Any?>()
        var schemeOverride: String? = null

        for (part in fragment.split(';')) {
            if (part.isBlank()) continue
            val key = part.substringBefore('=', missingDelimiterValue = "")
            if (key.isEmpty() || '=' !in part) continue
            val rawValue = part.substringAfter('=')
            when {
                key == "scheme" -> schemeOverride = rawValue.lowercase(Locale.ROOT)
                key.startsWith("S.") -> fragmentExtras[key.removePrefix("S.")] = percentDecode(rawValue)
                key.startsWith("B.") -> fragmentExtras[key.removePrefix("B.")] = rawValue == "true"
                else -> Unit
            }
        }
        val finalData = if (schemeOverride != null) replaceScheme(basePart, schemeOverride) else basePart
        return fragmentExtras to finalData
    }

    private fun replaceScheme(rawUrl: String, newScheme: String): String {
        val idx = rawUrl.indexOf("://")
        return if (idx > 0) "$newScheme${rawUrl.substring(idx)}" else "$newScheme:$rawUrl"
    }

    internal fun extractHttpUrl(dataUri: String?): String? {
        val raw = dataUri?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val lower = raw.lowercase(Locale.ROOT)
        val candidate: String = when {
            lower.startsWith("http://") || lower.startsWith("https://") -> raw
            lower.startsWith("intent:") -> parseIntentUriIfNeeded(raw).second.let { return extractHttpUrl(it) }
            lower.startsWith("$SCHEME_1DM:") || lower.startsWith("$SCHEME_IDM:") -> {
                val rest = raw.substringAfter(':')
                val unslashed = if (rest.startsWith("//")) rest.removePrefix("//") else rest
                val unslashedLower = unslashed.lowercase(Locale.ROOT)
                when {
                    unslashedLower.startsWith("http://") || unslashedLower.startsWith("https://") -> unslashed
                    unslashed.contains('?') -> {
                        queryParamValue(unslashed, "url")
                            ?: queryParamValue(unslashed, "link")
                            ?: ("https://$unslashed")
                    }
                    else -> "https://$unslashed"
                }
            }
            else -> return null
        }
        return candidate.takeIf { isValidHttpUrl(it) }
    }

    private fun queryParamValue(queryOrUrl: String, name: String): String? {
        val query = queryOrUrl.substringAfter('?', missingDelimiterValue = "")
        for (part in query.split('&')) {
            if (part.substringBefore('=') == name && '=' in part) {
                return runCatching { percentDecode(part.substringAfter('=')) }.getOrNull()
            }
        }
        return null
    }

    private fun percentDecode(value: String): String {
        if ('%' !in value) return value
        return runCatching {
            val out = java.io.ByteArrayOutputStream()
            val literal = StringBuilder()
            fun flushLiteral() {
                if (literal.isNotEmpty()) {
                    out.write(literal.toString().toByteArray(StandardCharsets.UTF_8))
                    literal.setLength(0)
                }
            }
            var i = 0
            while (i < value.length) {
                val c = value[i]
                if (c == '%') {
                    flushLiteral()
                    if (i + 2 >= value.length) return value
                    val byte = value.substring(i + 1, i + 3).toInt(16)
                    out.write(byte)
                    i += 3
                } else {
                    literal.append(c)
                    i++
                }
            }
            flushLiteral()
            String(out.toByteArray(), StandardCharsets.UTF_8)
        }.getOrDefault(value)
    }

    private fun applySecurePolicy(url: String, secureOnly: Boolean): String? {
        if (!isValidHttpUrl(url)) return null
        if (!secureOnly) return url
        return if (url.startsWith("https://", ignoreCase = true)) {
            "https://" + url.substringAfter("://")
        } else if (url.startsWith("http://", ignoreCase = true)) {
            "https://" + url.substringAfter("://")
        } else {
            null
        }
    }

    internal fun isValidHttpUrl(url: String): Boolean {
        if (url.isEmpty() || url.length > MAX_URL_LENGTH) return false
        if (url.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val scheme = uri.scheme ?: return false
        if (!scheme.equals("http", true) && !scheme.equals("https", true)) return false
        val host = uri.host
        return !host.isNullOrBlank()
    }

    private fun rawSchemeOf(raw: String): String? {
        val idx = raw.indexOf(':')
        return if (idx <= 0) null else raw.substring(0, idx).lowercase(Locale.ROOT)
    }

    private fun sanitizeFileName(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val basename = raw.replace('\\', '/').substringAfterLast('/')
            .filter { ch -> ch.code >= 0x20 && ch != 0x7F.toChar() }
            .trim()
            .trimEnd('.', ' ')
            .let { name -> if (name.startsWith("..")) name.trimStart('.') else name }
            .take(180)
            .trim()
        return basename.takeIf { it.isNotEmpty() && it != "." && it != ".." }
    }

    private fun asBoolean(value: Any?): Boolean = when (value) {
        is Boolean -> value
        is String -> value.trim().equals("true", ignoreCase = true) || value.trim() == "1"
        is Number -> value.toInt() != 0
        else -> false
    }

    internal fun parseHeadersSource(source: Any?): Pair<Map<String, String>, Int> {
        val out = LinkedHashMap<String, String>()
        var dropped = 0

        fun put(name: Any?, rawValue: Any?) {
            if (out.size >= MAX_HEADERS) {
                dropped++
                return
            }
            val value: String = when (rawValue) {
                is String -> rawValue
                is Number, is Boolean -> rawValue.toString()
                else -> {
                    dropped++
                    return
                }
            }
            val key = (name as? String)?.trim() ?: ""
            if (!isSafeHeader(key, value)) {
                dropped++
                return
            }
            // Case-insensitive replace keeps one canonical entry per header name.
            val existing = out.keys.firstOrNull { it.equals(key, ignoreCase = true) }
            if (existing != null) out.remove(existing)
            out[key] = value
        }

        fun fromPlainLines(text: String) {
            for (line in text.lines()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                val colon = trimmed.indexOf(':')
                if (colon <= 0) {
                    dropped++
                    continue
                }
                put(trimmed.substring(0, colon), trimmed.substring(colon + 1).trim())
            }
        }

        fun fromJsonValue(node: Any?) {
            when (node) {
                is Map<*, *> -> {
                    for ((k, v) in node.entries) put(k, v)
                }
                is List<*> -> {
                    for (entry in node) {
                        when (entry) {
                            is Map<*, *> -> {
                                val headerName = entry["name"] ?: entry["key"] ?: entry["header"]
                                val headerValue = entry["value"]
                                if (headerName != null && headerValue != null) put(headerName, headerValue) else dropped++
                            }
                            is List<*> -> {
                                if (entry.size >= 2) put(entry[0], entry[1]) else dropped++
                            }
                            else -> dropped++
                        }
                    }
                }
                is String -> fromPlainLines(node)
                else -> dropped++
            }
        }

        when (source) {
            is Map<*, *> -> for ((k, v) in source.entries) put(k, v)
            is String -> {
                val text = source.trim()
                if (text.isEmpty()) return out to 0
                if (text.length > MAX_HEADER_JSON_LENGTH) return emptyMap<String, String>() to 1
                if (text.startsWith("{") || text.startsWith("[")) {
                    val parsed = SafeJson.parseResult(text, maxDepth = 12, maxNodes = 2048)
                    if (parsed is SafeJson.Result.Success) fromJsonValue(parsed.value) else dropped++
                } else {
                    fromPlainLines(text)
                }
            }
            is Array<*> -> {
                var i = 0
                while (i < source.size) {
                    if (i + 1 < source.size) {
                        put(source[i], source[i + 1])
                        i += 2
                    } else {
                        dropped++
                        i++
                    }
                }
            }
            is List<*> -> {
                var i = 0
                while (i < source.size) {
                    if (i + 1 < source.size) {
                        put(source[i], source[i + 1])
                        i += 2
                    } else {
                        dropped++
                        i++
                    }
                }
            }
            null -> Unit
            else -> dropped++
        }
        return out to dropped
    }

    private fun isSafeHeader(name: String, value: String): Boolean {
        if (name.length !in 1..MAX_HEADER_NAME_LENGTH) return false
        if (!HEADER_NAME_REGEX.matches(name)) return false
        if (name.lowercase(Locale.ROOT) in FORBIDDEN_HEADERS) return false
        if (value.length > MAX_HEADER_VALUE_LENGTH) return false
        // Reject CR/LF and NUL/control characters: blocks header injection into HTTP requests.
        if (value.any { it.code < 0x20 || it.code == 0x7F }) return false
        return true
    }
}
