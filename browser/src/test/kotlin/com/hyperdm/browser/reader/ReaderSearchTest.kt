package com.hyperdm.browser.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderSearchTest {

    @Test
    fun emptyQueryOrTextYieldsNoMatches() {
        assertTrue(ReaderSearch.findAll("some text", "   ").isEmpty())
        assertTrue(ReaderSearch.findAll("", "text").isEmpty())
        assertTrue(ReaderSearch.findAll("some text", "text", limit = 0).isEmpty())
    }

    @Test
    fun findsCaseInsensitiveNonOverlappingMatchesWithExactOffsets() {
        val text = "Harbour lights. The HARBOUR bell rang; harbour gulls answered the harbour keeper."
        val matches = ReaderSearch.findAll(text, "harbour")
        assertEquals(4, matches.size)
        for (match in matches) {
            assertEquals("harbour", text.substring(match.start, match.end).lowercase())
            assertTrue(match.end > match.start)
        }
        val starts = matches.map { it.start }
        assertEquals(starts.sorted(), starts)
        for (i in 1 until starts.size) assertTrue(starts[i] > starts[i - 1])
    }

    @Test
    fun queryWhitespaceIsCollapsed() {
        val text = "The quiet harbour rose slowly."
        val matches = ReaderSearch.findAll(text, "  quiet   harbour\n")
        assertEquals(1, matches.size)
        assertEquals("quiet harbour", text.substring(matches[0].start, matches[0].end))
    }

    @Test
    fun snippetContainsMatchAndHighlightOffsetsAreAligned() {
        val prefix = "A ".repeat(120)
        val text = "$prefix TARGETWORD appears here and then more words follow to pad the context. " + "B ".repeat(120)
        val matches = ReaderSearch.findAll(text, "targetword", snippetRadius = 40)
        assertEquals(1, matches.size)
        val m = matches[0]
        assertTrue(m.snippet.startsWith("\u2026"))
        assertTrue(m.snippet.endsWith("\u2026"))
        val highlighted = m.snippet.substring(m.snippetMatchStart, m.snippetMatchEnd)
        assertEquals("TARGETWORD", highlighted)
        assertTrue(m.snippetMatchStart >= 0)
        assertTrue(m.snippetMatchEnd <= m.snippet.length)
    }

    @Test
    fun respectsMatchLimit() {
        val text = "x x x x x x x x x x"
        assertEquals(3, ReaderSearch.findAll(text, "x", limit = 3).size)
        assertEquals(10, ReaderSearch.countMatches(text, "x"))
        assertEquals(4, ReaderSearch.countMatches(text, "x", limit = 4))
    }

    @Test
    fun sliceAroundNeverSplitsSurrogatePairs() {
        val text = "abc \uD83D\uDE00 def"
        for (index in 0..text.length) {
            val slice = ReaderSearch.sliceAround(text, index, radius = 3)
            assertFalse(Character.isLowSurrogate(slice.first()))
            assertFalse(Character.isHighSurrogate(slice.last()))
        }
    }

    @Test
    fun matchOffsetsStayWithinSurrogateBoundariesForEmojiSearch() {
        val text = "start \uD83D\uDE00 middle \uD83D\uDE00 end"
        val matches = ReaderSearch.findAll(text, "\uD83D\uDE00")
        assertEquals(2, matches.size)
        for (m in matches) {
            assertEquals("\uD83D\uDE00", text.substring(m.start, m.end))
            assertFalse(Character.isLowSurrogate(text[m.start]))
            assertFalse(Character.isHighSurrogate(text[m.end - 1]))
        }
    }

    @Test
    fun findStateTracksCurrentMatch() {
        val text = "alpha beta alpha gamma alpha"
        val state = ReaderFindState.of(text, "alpha", startIndex = 1)
        assertEquals(3, state.matchCount)
        assertEquals(1, state.currentIndex)
        assertTrue(state.current != null)
        assertEquals("alpha", text.substring(state.current!!.start, state.current!!.end))

        val overshoot = ReaderFindState.of(text, "alpha", startIndex = 99)
        assertEquals(2, overshoot.currentIndex)

        val none = ReaderFindState.of(text, "missing")
        assertEquals(0, none.matchCount)
        assertEquals(-1, none.currentIndex)
        assertEquals(null, none.current)

        val blank = ReaderFindState.of(text, "")
        assertEquals(0, blank.matchCount)
    }
}
