package com.hyperdm.browser.translate

import com.hyperdm.browser.search.JsonLite

/**
 * Message contract between the native translation engine and the strict-CSP-safe content
 * script (`assets/extensions/hyperdm/translate.js`).
 *
 * Wire messages are small JSON objects carrying a protocol version, a type, a bounded request
 * id and only bounded text blocks. The codec is pure Kotlin (no Android JSON classes) so it is
 * unit-testable on the JVM, and it sanitizes both encoded and decoded messages.
 */
object PageTranslateBridge {
    const val PROTOCOL_VERSION = 1

    const val TYPE_TRANSLATE = "hyperdm.translate.translate"
    const val TYPE_APPLY = "hyperdm.translate.apply"
    const val TYPE_RESTORE = "hyperdm.translate.restore"
    const val TYPE_BLOCKS = "hyperdm.translate.blocks"
    const val TYPE_APPLIED = "hyperdm.translate.applied"
    const val TYPE_RESTORED = "hyperdm.translate.restored"
    const val TYPE_ERROR = "hyperdm.translate.error"

    const val MAX_BLOCKS = 400
    const val MAX_BLOCK_CHARS = 8_000
    const val MAX_TRANSLATED_CHARS = 16_000
    const val MAX_BLOCK_ID = 1_000_000
    const val MAX_REQUEST_ID_CHARS = 64
    const val MAX_MESSAGE_CHARS = 2_000_000

    private val REQUEST_ID_PATTERN = Regex("^[A-Za-z0-9._-]{1,$MAX_REQUEST_ID_CHARS}$")

    sealed interface PageTranslateMessage {
        val wireType: String
        val requestId: String?
    }

    /** Native -> page: extract text blocks for the requested language pair. */
    data class Translate(
        override val requestId: String,
        val sourceLanguage: String = TranslationLanguages.AUTO,
        val targetLanguage: String = TranslationLanguages.DEFAULT_TARGET,
    ) : PageTranslateMessage {
        override val wireType: String get() = TYPE_TRANSLATE
    }

    /** Native -> page: replace cached text blocks with translated text. */
    data class Apply(
        override val requestId: String,
        val translations: List<PageTextBlock>,
    ) : PageTranslateMessage {
        override val wireType: String get() = TYPE_APPLY
    }

    /** Native -> page: restore every cached original text block without reloading the page. */
    data class Restore(
        override val requestId: String,
    ) : PageTranslateMessage {
        override val wireType: String get() = TYPE_RESTORE
    }

    /** Page -> native: extracted text blocks and the document's declared language, if known. */
    data class Blocks(
        override val requestId: String,
        val blocks: List<PageTextBlock>,
        val pageLanguage: String? = null,
    ) : PageTranslateMessage {
        override val wireType: String get() = TYPE_BLOCKS
    }

    /** Page -> native: number of blocks that were actually replaced. */
    data class Applied(
        override val requestId: String,
        val translatedCount: Int,
    ) : PageTranslateMessage {
        override val wireType: String get() = TYPE_APPLIED
    }

    /** Page -> native: number of blocks restored to their original text. */
    data class Restored(
        override val requestId: String,
        val restoredCount: Int,
    ) : PageTranslateMessage {
        override val wireType: String get() = TYPE_RESTORED
    }

    /** Page -> native: typed page-script error; never carries page text or exception wording. */
    data class Error(
        override val requestId: String?,
        val code: PageTranslateErrorCode,
    ) : PageTranslateMessage {
        override val wireType: String get() = TYPE_ERROR
    }

    fun encode(message: PageTranslateMessage): String {
        val out = StringBuilder(256)
        out.append('{')
        out.append("\"v\":").append(PROTOCOL_VERSION)
        out.append(",\"type\":\"").append(escape(message.wireType)).append('"')
        when (message) {
            is Translate -> {
                val id = requireRequestId(message.requestId)
                val source = TranslationLanguages.normalizeSource(message.sourceLanguage)
                    ?: throw IllegalArgumentException("Unsupported source language")
                val target = TranslationLanguages.normalizeTarget(message.targetLanguage)
                    ?: throw IllegalArgumentException("Unsupported target language")
                out.append(",\"requestId\":\"").append(escape(id)).append('"')
                out.append(",\"sourceLanguage\":\"").append(escape(source)).append('"')
                out.append(",\"targetLanguage\":\"").append(escape(target)).append('"')
            }
            is Apply -> {
                val id = requireRequestId(message.requestId)
                out.append(",\"requestId\":\"").append(escape(id)).append('"')
                out.append(",\"translations\":").append(encodeBlocks(message.translations, translated = true))
            }
            is Restore -> {
                val id = requireRequestId(message.requestId)
                out.append(",\"requestId\":\"").append(escape(id)).append('"')
            }
            is Blocks -> {
                val id = requireRequestId(message.requestId)
                out.append(",\"requestId\":\"").append(escape(id)).append('"')
                val language = TranslationLanguages.normalize(message.pageLanguage)
                    ?.takeIf { it != TranslationLanguages.AUTO }
                if (language != null) {
                    out.append(",\"pageLanguage\":\"").append(escape(language)).append('"')
                }
                out.append(",\"blocks\":").append(encodeBlocks(message.blocks, translated = false))
            }
            is Applied -> {
                val id = requireRequestId(message.requestId)
                out.append(",\"requestId\":\"").append(escape(id)).append('"')
                out.append(",\"translatedCount\":").append(message.translatedCount.coerceIn(0, MAX_BLOCKS))
            }
            is Restored -> {
                val id = requireRequestId(message.requestId)
                out.append(",\"requestId\":\"").append(escape(id)).append('"')
                out.append(",\"restoredCount\":").append(message.restoredCount.coerceIn(0, MAX_BLOCKS))
            }
            is Error -> {
                val id = sanitizeRequestId(message.requestId)
                if (id != null) {
                    out.append(",\"requestId\":\"").append(escape(id)).append('"')
                }
                out.append(",\"code\":\"").append(escape(message.code.wireName)).append('"')
            }
        }
        out.append('}')
        return out.toString()
    }

    /** Strict decoder: malformed, oversized, unsupported or unknown messages return null. */
    fun decode(raw: String): PageTranslateMessage? {
        if (raw.isEmpty() || raw.length > MAX_MESSAGE_CHARS) return null
        val root = JsonLite.parse(raw) as? Map<*, *> ?: return null
        val version = root.intOrNull("v") ?: return null
        if (version != PROTOCOL_VERSION) return null
        val type = root.stringOrNull("type") ?: return null
        return when (type) {
            TYPE_TRANSLATE -> {
                val id = sanitizeRequestId(root.stringOrNull("requestId")) ?: return null
                val source = TranslationLanguages.normalizeSource(root.stringOrNull("sourceLanguage"))
                    ?: return null
                val target = TranslationLanguages.normalizeTarget(root.stringOrNull("targetLanguage"))
                    ?: return null
                Translate(id, source, target)
            }
            TYPE_APPLY -> {
                val id = sanitizeRequestId(root.stringOrNull("requestId")) ?: return null
                val rawList = root.arrayOrNull("translations") ?: return null
                Apply(id, sanitizeBlockList(rawList, translated = true))
            }
            TYPE_RESTORE -> {
                val id = sanitizeRequestId(root.stringOrNull("requestId")) ?: return null
                Restore(id)
            }
            TYPE_BLOCKS -> {
                val id = sanitizeRequestId(root.stringOrNull("requestId")) ?: return null
                val rawList = root.arrayOrNull("blocks") ?: return null
                val pageLanguage = TranslationLanguages.normalize(root.stringOrNull("pageLanguage"))
                    ?.takeIf { it != TranslationLanguages.AUTO }
                Blocks(id, sanitizeBlockList(rawList, translated = false), pageLanguage)
            }
            TYPE_APPLIED -> {
                val id = sanitizeRequestId(root.stringOrNull("requestId")) ?: return null
                val count = root.intOrNull("translatedCount") ?: return null
                Applied(id, count.coerceIn(0, MAX_BLOCKS))
            }
            TYPE_RESTORED -> {
                val id = sanitizeRequestId(root.stringOrNull("requestId")) ?: return null
                val count = root.intOrNull("restoredCount") ?: return null
                Restored(id, count.coerceIn(0, MAX_BLOCKS))
            }
            TYPE_ERROR -> {
                val id = sanitizeRequestId(root.stringOrNull("requestId"))
                val code = PageTranslateErrorCode.fromWireName(root.stringOrNull("code"))
                Error(id, code)
            }
            else -> null
        }
    }

    /** Returns a valid request id or null; rejects whitespace, quotes, and path-like input. */
    internal fun sanitizeRequestId(raw: String?): String? {
        val value = raw?.trim() ?: return null
        if (!REQUEST_ID_PATTERN.matches(value)) return null
        return value
    }

    /** Removes NUL, C0 controls (except tab/newline/CR), and unpaired UTF-16 surrogates. */
    internal fun stripUnsafeChars(raw: String): String {
        val out = StringBuilder(raw.length)
        var index = 0
        while (index < raw.length) {
            val c = raw[index]
            when {
                c.isHighSurrogate() -> {
                    if (index + 1 < raw.length && raw[index + 1].isLowSurrogate()) {
                        out.append(c).append(raw[index + 1])
                        index += 2
                        continue
                    }
                }
                c.isLowSurrogate() -> Unit
                c == '\u0000' -> Unit
                c < ' ' && c != '\n' && c != '\r' && c != '\t' -> out.append(' ')
                else -> out.append(c)
            }
            index++
        }
        return out.toString()
    }

    internal fun sanitizeBlockList(rawList: List<*>, translated: Boolean): List<PageTextBlock> {
        val maxChars = if (translated) MAX_TRANSLATED_CHARS else MAX_BLOCK_CHARS
        val result = ArrayList<PageTextBlock>()
        val seen = HashSet<Int>()
        for (item in rawList) {
            if (result.size >= MAX_BLOCKS) break
            val map = item as? Map<*, *> ?: continue
            val id = map.intOrNull("id") ?: continue
            if (id !in 0..MAX_BLOCK_ID || !seen.add(id)) continue
            val text = sanitizeText(map.stringOrNull("text"), maxChars) ?: continue
            result += PageTextBlock(id, text)
        }
        return result
    }

    private fun sanitizeText(raw: String?, maxChars: Int): String? {
        if (raw == null || raw.length > maxChars * 2) return null
        val cleaned = stripUnsafeChars(raw).trim()
        if (cleaned.isEmpty() || cleaned.length > maxChars) return null
        return cleaned
    }

    private fun requireRequestId(raw: String?): String =
        sanitizeRequestId(raw) ?: throw IllegalArgumentException("Invalid request id")

    private fun encodeBlocks(blocks: List<PageTextBlock>, translated: Boolean): String {
        val maxChars = if (translated) MAX_TRANSLATED_CHARS else MAX_BLOCK_CHARS
        val out = StringBuilder(128)
        out.append('[')
        var emitted = 0
        val seen = HashSet<Int>()
        for (block in blocks) {
            if (emitted >= MAX_BLOCKS) break
            if (block.id !in 0..MAX_BLOCK_ID || !seen.add(block.id)) continue
            val text = sanitizeText(block.text, maxChars)
                ?: throw IllegalArgumentException("Invalid or oversized text block")
            if (emitted > 0) out.append(',')
            out.append("{\"id\":").append(block.id)
            out.append(",\"text\":\"").append(escape(text)).append("\"}")
            emitted++
        }
        out.append(']')
        return out.toString()
    }

    private fun escape(value: String): String {
        val out = StringBuilder(value.length + 8)
        for (c in value) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\u2028' -> out.append("\\u2028")
                '\u2029' -> out.append("\\u2029")
                else -> if (c < ' ') {
                    out.append("\\u")
                    out.append(c.code.toString(16).padStart(4, '0'))
                } else {
                    out.append(c)
                }
            }
        }
        return out.toString()
    }

    private fun Map<*, *>.stringOrNull(key: String): String? = this[key] as? String

    private fun Map<*, *>.arrayOrNull(key: String): List<*>? = this[key] as? List<*>

    private fun Map<*, *>.intOrNull(key: String): Int? {
        val value = this[key] ?: return null
        val number = when (value) {
            is Int -> value.toDouble()
            is Long -> value.toDouble()
            is Double -> value
            else -> return null
        }
        if (!number.isFinite() || number < Int.MIN_VALUE || number > Int.MAX_VALUE) return null
        val intValue = number.toInt()
        return intValue.takeIf { it.toDouble() == number }
    }
}

enum class PageTranslateErrorCode(val wireName: String) {
    INVALID_MESSAGE("invalid_message"),
    NO_TEXT("no_text"),
    SCRIPT_ERROR("script_error"),
    PAGE_UNAVAILABLE("page_unavailable"),
    UNSUPPORTED_LANGUAGE("unsupported_language"),
    APPLY_FAILED("apply_failed"),
    RESTORE_FAILED("restore_failed"),
    UNKNOWN("unknown"),
    ;

    companion object {
        fun fromWireName(raw: String?): PageTranslateErrorCode {
            val value = raw?.trim()?.lowercase() ?: return UNKNOWN
            return entries.firstOrNull { it.wireName == value } ?: UNKNOWN
        }
    }
}
