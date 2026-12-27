package com.hyperdm.browser.translate

/**
 * Splits long page blocks into provider-sized parts and batches blocks for provider requests.
 *
 * Splitting happens only at whitespace boundaries when possible and keeps every separator in
 * [Part.separator] so reassembly preserves the original spacing between parts. A part's text is
 * what the provider translates; the separator is never sent to the provider. Blocks are batched
 * under both a character budget and a block-count budget so a large page never produces one
 * unbounded native translation request.
 */
object TranslationChunker {
    const val MAX_CHARS_PER_BLOCK = 1_200
    const val MAX_CHARS_PER_BATCH = 4_800
    const val MAX_BLOCKS_PER_BATCH = 32

    data class Part(
        /** Translatable text without its trailing separator. */
        val text: String,
        /** Whitespace that followed [text] in the original block; preserved on reassembly. */
        val separator: String,
    )

    data class BlockParts(
        val blockId: Int,
        val parts: List<Part>,
    )

    data class Item(
        val blockId: Int,
        val partIndex: Int,
        val text: String,
    )

    data class Batch(
        val items: List<Item>,
    )

    data class Plan(
        val blocks: List<BlockParts>,
        val batches: List<Batch>,
    )

    /** Splits one block into parts no longer than [maxChars] (unless a single token is longer). */
    fun splitText(text: String, maxChars: Int = MAX_CHARS_PER_BLOCK): List<Part> {
        require(maxChars > 0) { "maxChars must be positive" }
        if (text.isEmpty()) return emptyList()
        if (text.length <= maxChars) return listOf(Part(text, ""))

        val parts = ArrayList<Part>()
        var start = 0
        while (text.length - start > maxChars) {
            var cut = start + maxChars
            var breakAt = -1
            for (index in cut downTo start + 1) {
                if (text[index - 1].isWhitespace()) {
                    breakAt = index
                    break
                }
            }
            if (breakAt < 0) {
                // No whitespace boundary inside the window: hard split on a code-point boundary.
                var hardCut = cut
                if (hardCut > start + 1 && text[hardCut - 1].isHighSurrogate()) hardCut--
                val partText = text.substring(start, hardCut)
                val separatorEnd = advanceWhitespace(text, hardCut)
                parts += Part(partText, text.substring(hardCut, separatorEnd))
                start = separatorEnd
            } else {
                var textEnd = breakAt
                while (textEnd > start && text[textEnd - 1].isWhitespace()) textEnd--
                val separatorEnd = advanceWhitespace(text, breakAt)
                parts += Part(text.substring(start, textEnd), text.substring(textEnd, separatorEnd))
                start = separatorEnd
            }
            if (start >= text.length) break
        }
        if (start < text.length) parts += Part(text.substring(start), "")
        return parts
    }

    /** Builds the per-block parts and request batches for a page extraction. */
    fun plan(
        blocks: List<PageTextBlock>,
        maxCharsPerBlock: Int = MAX_CHARS_PER_BLOCK,
        maxCharsPerBatch: Int = MAX_CHARS_PER_BATCH,
        maxBlocksPerBatch: Int = MAX_BLOCKS_PER_BATCH,
    ): Plan {
        require(maxCharsPerBlock > 0) { "maxCharsPerBlock must be positive" }
        require(maxCharsPerBatch > 0) { "maxCharsPerBatch must be positive" }
        require(maxBlocksPerBatch > 0) { "maxBlocksPerBatch must be positive" }

        val blockParts = ArrayList<BlockParts>(blocks.size)
        val batches = ArrayList<Batch>()
        var current = ArrayList<Item>()
        var currentChars = 0
        val currentBlocks = HashSet<Int>()

        fun flush() {
            if (current.isNotEmpty()) {
                batches += Batch(current)
                current = ArrayList()
                currentChars = 0
                currentBlocks.clear()
            }
        }

        for (block in blocks) {
            val parts = splitText(block.text, maxCharsPerBlock)
            if (parts.isEmpty()) continue
            blockParts += BlockParts(block.id, parts)
            for ((partIndex, part) in parts.withIndex()) {
                val item = Item(block.id, partIndex, part.text)
                val addsBlock = block.id !in currentBlocks
                val nextChars = currentChars + part.text.length
                val exceedsBlocks = addsBlock && currentBlocks.size >= maxBlocksPerBatch
                val exceedsChars = current.isNotEmpty() && nextChars > maxCharsPerBatch
                if (exceedsBlocks || exceedsChars) flush()
                current += item
                currentChars += part.text.length
                currentBlocks += block.id
            }
        }
        flush()
        return Plan(blockParts, batches)
    }

    /**
     * Reassembles translated parts back into one string per block. Every item in [plan] must
     * have a translation; missing entries make reassembly return null so partial provider output
     * is never applied to the page.
     */
    fun reassemble(
        plan: Plan,
        translations: Map<Pair<Int, Int>, String>,
    ): Map<Int, String>? {
        val result = LinkedHashMap<Int, String>()
        for (block in plan.blocks) {
            val text = StringBuilder()
            for ((partIndex, part) in block.parts.withIndex()) {
                val translated = translations[block.blockId to partIndex] ?: return null
                text.append(translated).append(part.separator)
            }
            result[block.blockId] = text.toString()
        }
        return result
    }

    private fun advanceWhitespace(text: String, from: Int): Int {
        var index = from
        while (index < text.length && text[index].isWhitespace()) index++
        return index
    }
}
