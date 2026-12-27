package com.hyperdm.browser.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationChunkerTest {
    private fun joined(parts: List<TranslationChunker.Part>): String =
        parts.joinToString("") { it.text + it.separator }

    @Test fun `short text stays one part with an empty separator`() {
        val parts = TranslationChunker.splitText("Bonjour le monde", maxChars = 100)
        assertEquals(1, parts.size)
        assertEquals("Bonjour le monde", parts[0].text)
        assertEquals("", parts[0].separator)
    }

    @Test fun `empty text produces no parts`() {
        assertTrue(TranslationChunker.splitText("", maxChars = 10).isEmpty())
    }

    @Test fun `long text splits at whitespace and reassembles with the original spacing`() {
        val original = "alpha beta gamma delta epsilon zeta eta theta iota kappa"
        val parts = TranslationChunker.splitText(original, maxChars = 16)
        assertTrue(parts.size > 1)
        for (part in parts) {
            assertTrue(part.text.isNotEmpty())
            assertTrue(part.text.length <= 16 || !part.text.contains(' '))
            assertFalseBlankSeparatorRule(part)
        }
        assertEquals(original, joined(parts))
        // Separators keep the inter-part whitespace and never ride along with the translated text.
        assertEquals(" ", parts[0].separator)
    }

    private fun assertFalseBlankSeparatorRule(part: TranslationChunker.Part) {
        assertTrue("separator must be whitespace only", part.separator.all { it.isWhitespace() })
    }

    @Test fun `text without whitespace hard splits and still reassembles`() {
        val original = "a".repeat(95)
        val parts = TranslationChunker.splitText(original, maxChars = 20)
        assertEquals(5, parts.size)
        assertTrue(parts.all { it.text.length <= 20 })
        assertEquals(original, joined(parts))
    }

    @Test fun `hard split never tears a surrogate pair`() {
        val emoji = "\uD83D\uDE00"
        // 9 'a' characters then an emoji: maxChars=10 would put the emoji's high surrogate at the
        // cut boundary, so the split must move back one code unit.
        val original = "a".repeat(9) + emoji + "b".repeat(5)
        val parts = TranslationChunker.splitText(original, maxChars = 10)
        assertEquals(original, joined(parts))
        for (part in parts) {
            assertTrue(part.text.isNotEmpty())
            assertTrue(part.text.length <= 10)
            assertTrue(!part.text.last().isHighSurrogate())
            assertTrue(!part.text.first().isLowSurrogate())
        }
    }

    @Test fun `split preserves trailing whitespace as a separator`() {
        val original = "one two   three four"
        val parts = TranslationChunker.splitText(original, maxChars = 8)
        assertEquals(original, joined(parts))
        assertTrue(parts.any { it.separator.length > 1 })
    }

    @Test fun `plan skips empty blocks and keeps block ids`() {
        val plan = TranslationChunker.plan(
            listOf(
                PageTextBlock(0, ""),
                PageTextBlock(1, "Bonjour"),
                PageTextBlock(5, "Le monde"),
            ),
        )
        assertEquals(listOf(1, 5), plan.blocks.map { it.blockId })
        assertEquals(1, plan.batches.size)
        assertEquals(listOf(1, 5), plan.batches[0].items.map { it.blockId })
    }

    @Test fun `plan splits the character budget into multiple batches`() {
        val blocks = (0 until 6).map { id -> PageTextBlock(id, "x".repeat(100)) }
        val plan = TranslationChunker.plan(
            blocks = blocks,
            maxCharsPerBlock = 120,
            maxCharsPerBatch = 250,
            maxBlocksPerBatch = 100,
        )
        assertTrue(plan.batches.size >= 3)
        for (batch in plan.batches) {
            val chars = batch.items.sumOf { it.text.length }
            assertTrue(chars <= 250)
        }
        val itemCount = plan.batches.sumOf { it.items.size }
        assertEquals(6, itemCount)
    }

    @Test fun `plan limits blocks per batch`() {
        val blocks = (0 until 10).map { id -> PageTextBlock(id, "short") }
        val plan = TranslationChunker.plan(
            blocks = blocks,
            maxCharsPerBlock = 120,
            maxCharsPerBatch = 100_000,
            maxBlocksPerBatch = 3,
        )
        assertEquals(4, plan.batches.size)
        assertTrue(plan.batches.all { batch -> batch.items.map { it.blockId }.toSet().size <= 3 })
    }

    @Test fun `single oversized part still becomes its own batch`() {
        val blocks = listOf(PageTextBlock(0, "x".repeat(50)))
        val plan = TranslationChunker.plan(
            blocks = blocks,
            maxCharsPerBlock = 120,
            maxCharsPerBatch = 10,
            maxBlocksPerBatch = 4,
        )
        assertEquals(1, plan.batches.size)
        assertEquals(50, plan.batches[0].items.single().text.length)
    }

    @Test fun `reassemble rebuilds blocks with separators and fails on missing translations`() {
        val original = "alpha beta gamma delta epsilon zeta"
        val plan = TranslationChunker.plan(
            listOf(PageTextBlock(0, original), PageTextBlock(1, "petit")),
            maxCharsPerBlock = 12,
        )
        val translations = HashMap<Pair<Int, Int>, String>()
        for (block in plan.blocks) {
            for ((index, part) in block.parts.withIndex()) {
                translations[block.blockId to index] = part.text.uppercase()
            }
        }
        val assembled = TranslationChunker.reassemble(plan, translations)!!
        assertEquals(original.uppercase(), assembled[0])
        assertEquals("PETIT", assembled[1])

        translations.remove(0 to 0)
        assertNull(TranslationChunker.reassemble(plan, translations))
    }

    @Test fun `reassemble preserves internal spacing of split parts`() {
        val plan = TranslationChunker.plan(
            listOf(PageTextBlock(7, "one two three four five")),
            maxCharsPerBlock = 9,
        )
        val translations = HashMap<Pair<Int, Int>, String>()
        for ((index, part) in plan.blocks.single().parts.withIndex()) {
            translations[7 to index] = part.text.reversed()
        }
        val result = TranslationChunker.reassemble(plan, translations)!![7]!!
        assertTrue(result.startsWith("owt") || result.startsWith("one"))
        assertEquals(plan.blocks.single().parts.sumOf { it.text.length + it.separator.length }, result.length)
    }

    @Test fun `invalid limits are rejected`() {
        assertTrue(runCatching { TranslationChunker.splitText("abc", maxChars = 0) }.isFailure)
        assertTrue(runCatching { TranslationChunker.plan(emptyList(), maxCharsPerBlock = 0) }.isFailure)
        assertTrue(runCatching { TranslationChunker.plan(emptyList(), maxCharsPerBatch = 0) }.isFailure)
        assertTrue(runCatching { TranslationChunker.plan(emptyList(), maxBlocksPerBatch = 0) }.isFailure)
    }
}
