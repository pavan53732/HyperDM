package com.hyperdm.browser.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTextChunkerTest {

    @Test
    fun blankInputProducesNoChunks() {
        assertTrue(SpeechTextChunker.chunk(null).isEmpty())
        assertTrue(SpeechTextChunker.chunk("").isEmpty())
        assertTrue(SpeechTextChunker.chunk("   \n\t ").isEmpty())
    }

    @Test
    fun shortTextIsOneChunkWithExactOffsets() {
        val text = "  Hello world.  "
        val chunks = SpeechTextChunker.chunk(text, 100)
        assertEquals(1, chunks.size)
        assertEquals("Hello world.", chunks[0].text)
        assertEquals(2, chunks[0].sourceStart)
        assertEquals(14, chunks[0].sourceEnd)
        assertEquals("Hello world.", text.substring(chunks[0].sourceStart, chunks[0].sourceEnd))
    }

    @Test
    fun splitsAtSentenceBoundaryWithinLimit() {
        val text = "First sentence is here. Second sentence follows! Third one is a question? Fourth remains."
        val chunks = SpeechTextChunker.chunk(text, 55)
        assertTrue(chunks.size >= 2)
        for (chunk in chunks) {
            assertTrue("chunk too long: ${chunk.text.length}", chunk.text.length <= 55)
        }
        assertEquals("First sentence is here. Second sentence follows!", chunks[0].text)
        assertTrue(chunks.drop(1).joinToString(" ") { it.text }.contains("Third one is a question?"))
        // No content lost or reordered.
        assertEquals(normalize(text), normalize(chunks.joinToString(" ") { it.text }))
    }

    @Test
    fun prefersWordBoundaryWhenNoSentenceBoundaryExists() {
        val words = (1..40).joinToString(" ") { "word$it" }
        val chunks = SpeechTextChunker.chunk(words, 40)
        assertTrue(chunks.size > 1)
        for (chunk in chunks) {
            assertTrue(chunk.text.length <= 40)
            assertFalse(chunk.text.startsWith(" "))
            assertFalse(chunk.text.endsWith(" "))
        }
        for (chunk in chunks) {
            val wordsInChunk = chunk.text.split(" ")
            assertTrue(wordsInChunk.all { it.startsWith("word") })
        }
        assertEquals(words, chunks.joinToString(" ") { it.text })
    }

    @Test
    fun hardSplitsOverlongWordWithoutLosingCharacters() {
        val longWord = "a".repeat(10_000)
        val chunks = SpeechTextChunker.chunk(longWord, 100)
        assertTrue(chunks.size >= 100)
        for (chunk in chunks) assertTrue(chunk.text.length <= 100)
        assertEquals(longWord, chunks.joinToString("") { it.text })
        // Offsets exactly describe each chunk.
        for (chunk in chunks) {
            assertEquals(chunk.text, longWord.substring(chunk.sourceStart, chunk.sourceEnd))
        }
    }

    @Test
    fun neverSplitsSurrogatePairs() {
        val emoji = "\uD83D\uDE00" // U+1F600: two UTF-16 code units
        val text = emoji.repeat(60)
        for (limit in intArrayOf(16, 17, 21, 33)) {
            val chunks = SpeechTextChunker.chunk(text, limit)
            assertTrue(chunks.isNotEmpty())
            for (chunk in chunks) {
                assertTrue("chunk exceeds limit", chunk.text.length <= limit)
                assertFalse("chunk starts with low surrogate", Character.isLowSurrogate(chunk.text.first()))
                assertFalse("chunk ends with high surrogate", Character.isHighSurrogate(chunk.text.last()))
                assertTrue("even code unit count", chunk.text.length % 2 == 0)
                assertEquals(chunk.text, text.substring(chunk.sourceStart, chunk.sourceEnd))
            }
            assertEquals(text, chunks.joinToString("") { it.text })
        }
    }

    @Test
    fun doesNotSplitDecimalsOrAbbreviationsInsideNumbers() {
        val text = "The ratio is 3.14159 and the price is 12.50 dollars, which is fine. Next sentence begins here."
        val chunks = SpeechTextChunker.chunk(text, 46)
        assertFalse(chunks.any { it.text.endsWith("3.") || it.text.endsWith("12.") })
        assertTrue(chunks.any { it.text.contains("3.14159") })
        assertTrue(chunks.any { it.text.contains("12.50") })
    }

    @Test
    fun cjkSentencePunctuationIsABoundary() {
        val text = "第一句话结束了。第二句话也结束了！第三句话是问题吗？最后一句还没有结束，但是我们需要继续切分文本内容。"
        val chunks = SpeechTextChunker.chunk(text, 30)
        assertTrue(chunks.size >= 2)
        for (chunk in chunks) assertTrue(chunk.text.length <= 30)
        assertEquals(text, chunks.joinToString("") { it.text })
        assertTrue(chunks[0].text.endsWith("\uFF1F"))
    }

    @Test
    fun tinyMaxCharsIsClampedToSafeMinimum() {
        val text = "abcdefghijklmnopqrstuvwxyz"
        val chunks = SpeechTextChunker.chunk(text, maxChars = 2)
        assertTrue(chunks.isNotEmpty())
        for (chunk in chunks) assertTrue(chunk.text.length <= SpeechTextChunker.MIN_MAX_CHUNK_CHARS)
        assertEquals(text, chunks.joinToString("") { it.text })
    }

    @Test
    fun paragraphsSeparatedByBlankLinesBecomeCleanChunks() {
        val text = "First paragraph line with words.\n\nSecond paragraph line follows here.\n\nThird and final paragraph."
        val chunks = SpeechTextChunker.chunk(text, 200)
        assertEquals(1, chunks.size)
        val chunksSmall = SpeechTextChunker.chunk(text, 60)
        assertTrue(chunksSmall.size >= 2)
        for (chunk in chunksSmall) {
            assertFalse(chunk.text.contains("\n\n"))
            assertTrue(chunk.text.isNotBlank())
        }
        assertTrue(chunksSmall.any { it.text.contains("First paragraph") })
        assertTrue(chunksSmall.any { it.text.contains("Third and final") })
    }

    @Test
    fun closingQuotesStayWithSentence() {
        val text = "He said \"Stop right there.\" Then he left the room quietly and nobody followed him home."
        val chunks = SpeechTextChunker.chunk(text, 36)
        assertTrue(chunks.size >= 2)
        assertTrue(chunks[0].text.endsWith("\"") || chunks[0].text.endsWith("there.\""))
        assertEquals(normalize(text), normalize(chunks.joinToString(" ") { it.text }))
    }

    private fun normalize(value: String): String = value.replace(Regex("\\s+"), " ").trim()
}
