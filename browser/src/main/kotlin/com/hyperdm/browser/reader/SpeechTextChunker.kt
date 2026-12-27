package com.hyperdm.browser.reader

/**
 * Splits Reader text into utterance-sized chunks for text-to-speech engines (2.1.17).
 *
 * Android's [android.speech.tts.TextToSpeech.getMaxSpeechInputLength] can be as low as 4000
 * chars on some engines, so [DEFAULT_MAX_CHUNK_CHARS] leaves headroom. Splitting prefers
 * sentence boundaries, then word boundaries, then a hard cut. A split never lands between a
 * high and a low surrogate, so emoji and supplementary-plane CJK stay intact, and the chunks
 * concatenate back to the non-whitespace content of the source text in order.
 */
object SpeechTextChunker {

    const val DEFAULT_MAX_CHUNK_CHARS = 3_800
    const val MIN_MAX_CHUNK_CHARS = 16

    data class Chunk(
        val text: String,
        /** Inclusive UTF-16 offset of the first character of [text] in the source string. */
        val sourceStart: Int,
        /** Exclusive UTF-16 offset of the last character of [text] in the source string. */
        val sourceEnd: Int,
    )

    // Ideographic sentence punctuation is a boundary on its own (CJK text has no inter-word spaces).
    private val CJK_SENTENCE_ENDINGS = setOf('\u3002', '\uFF01', '\uFF1F', '\uFF1B', '\u2026')
    // Latin sentence punctuation only terminates a sentence when followed by a break or closing quote.
    private val LATIN_SENTENCE_ENDINGS = setOf('!', '?', ';')
    private val CLOSING_QUOTES = setOf('"', '\'', '\u201D', '\u2019', '\u00BB', ')', ']', '\uFF09')

    fun chunk(text: String?, maxChars: Int = DEFAULT_MAX_CHUNK_CHARS): List<Chunk> {
        if (text.isNullOrBlank()) return emptyList()
        val limit = maxOf(maxChars, MIN_MAX_CHUNK_CHARS)
        val chunks = ArrayList<Chunk>()
        val n = text.length
        var pos = 0
        while (pos < n) {
            while (pos < n && text[pos].isWhitespace()) pos++
            if (pos >= n) break
            var end = pos + limit
            if (end >= n) {
                end = n
            } else {
                // Never split a surrogate pair at the window edge.
                if (end > pos && Character.isHighSurrogate(text[end - 1]) && Character.isLowSurrogate(text[end])) {
                    end--
                }
                val cut = findCut(text, pos, end, limit)
                end = cut
            }
            var start = pos
            var stop = end
            while (start < stop && text[start].isWhitespace()) start++
            while (stop > start && text[stop - 1].isWhitespace()) stop--
            if (stop > start) {
                chunks.add(Chunk(text.substring(start, stop), start, stop))
            }
            pos = if (end > pos) end else pos + 1
        }
        return chunks
    }

    /** Chooses the largest split offset in `(start, windowEnd]` that respects boundaries. */
    private fun findCut(text: String, start: Int, windowEnd: Int, limit: Int): Int {
        val floor = start + limit / 3
        var sentenceCut = -1
        var wordCut = -1
        var i = windowEnd - 1
        while (i >= floor) {
            val c = text[i]
            if (c.isWhitespace() && wordCut < 0) {
                // Avoid splitting a surrogate pair at a whitespace boundary (whitespace is never
                // a surrogate, so checking the next code unit is enough).
                wordCut = i
            }
            if (isSentenceBoundary(text, i)) {
                var cut = i + 1
                while (cut < windowEnd && text[cut] in CLOSING_QUOTES) cut++
                if (cut > start) {
                    sentenceCut = cut
                    break
                }
            }
            i--
        }
        if (sentenceCut > start) return sentenceCut
        if (wordCut > start) return wordCut
        return windowEnd
    }

    private fun isSentenceBoundary(text: String, index: Int): Boolean {
        val c = text[index]
        if (c in CJK_SENTENCE_ENDINGS) return true
        if (c in LATIN_SENTENCE_ENDINGS) {
            if (index == text.length - 1) return true
            val next = text[index + 1]
            return next.isWhitespace() || next in CLOSING_QUOTES
        }
        if (c != '.') return false
        // Period: not a boundary inside numbers (3.14), domains or abbreviations like "e.g".
        val prev = if (index > 0) text[index - 1] else ' '
        val next = if (index + 1 < text.length) text[index + 1] else ' '
        if (prev.isDigit() && next.isDigit()) return false
        if (next.isWhitespace() || index == text.length - 1) return true
        return next in CLOSING_QUOTES
    }
}
