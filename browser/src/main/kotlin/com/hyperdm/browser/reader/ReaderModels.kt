package com.hyperdm.browser.reader

/** Outcome of a Reader-mode extraction (2.1.16, 2.25.4). */
sealed interface ReaderExtractionResult {
    data class Success(val document: ReaderDocument) : ReaderExtractionResult
    data class Failure(val reason: ReaderFailure) : ReaderExtractionResult
}

/** Stable failure ids shared with [ReaderBridgeProtocol] and the app UI. */
enum class ReaderFailure(val id: String) {
    EMPTY_INPUT("empty-input"),
    TOO_LARGE("too-large"),
    NO_CONTENT("no-content"),
    MALFORMED("malformed"),
    ;

    companion object {
        fun fromId(id: String?): ReaderFailure =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: MALFORMED
    }
}

/**
 * A normalized Reader view of one document.
 *
 * Every field is bounded and sanitized before it reaches a consumer: [textContent] is plain
 * text with paragraphs separated by a blank line, and [sanitizedHtml] only contains an allowlist
 * of structural tags with no scripts, styles, event handlers, images, forms or remote loads.
 * [sourceHost] is the host label only, never the full page URL (privacy invariant C.4).
 */
data class ReaderDocument(
    val title: String,
    val byline: String? = null,
    val siteName: String? = null,
    val publishedTime: String? = null,
    val excerpt: String? = null,
    val textContent: String,
    val sanitizedHtml: String,
    val wordCount: Int,
    val readingTimeMinutes: Int,
    val sourceHost: String? = null,
) {
    /** Plain-text export suitable for sharing, saving and text-to-speech input. */
    fun toPlainText(): String = ReaderPlainText.export(this)
}

/** Word counting and reading-time estimation shared by extraction and the bridge parser. */
object ReaderTextStats {
    const val WORDS_PER_MINUTE = 200

    fun countWords(text: String): Int {
        var count = 0
        var inWord = false
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            when {
                isHan(cp) -> {
                    count++
                    inWord = false
                }
                Character.isLetterOrDigit(cp) || cp == '\''.code -> {
                    if (!inWord) {
                        count++
                        inWord = true
                    }
                }
                else -> inWord = false
            }
            i += Character.charCount(cp)
        }
        return count
    }

    fun readingTimeMinutes(wordCount: Int): Int =
        if (wordCount <= 0) 0 else (wordCount + WORDS_PER_MINUTE - 1) / WORDS_PER_MINUTE

    private fun isHan(cp: Int): Boolean =
        cp in 0x4E00..0x9FFF || cp in 0x3400..0x4DBF || cp in 0xF900..0xFAFF ||
            cp in 0x20000..0x2FA1F
}
