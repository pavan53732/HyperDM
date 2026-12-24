package com.hyperdm.browser.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchSuggestParserTest {

    @Test
    fun `parses OpenSearch query and suggestions array`() {
        val parsed = SearchSuggestParser.parse(
            """["cat",["cat videos","cat food","cat toys"]]""",
        )

        assertEquals(listOf("cat videos", "cat food", "cat toys"), parsed)
    }

    @Test
    fun `parses bare string array`() {
        assertEquals(
            listOf("one", "two"),
            SearchSuggestParser.parse("""["one","two"]"""),
        )
    }

    @Test
    fun `parses object payload with phrase items`() {
        val parsed = SearchSuggestParser.parse(
            """{"suggestions":[{"phrase":"alpha"},{"phrase":"beta"},{"value":"gamma"}]}""",
        )

        assertEquals(listOf("alpha", "beta", "gamma"), parsed)
    }

    @Test
    fun `decodes escapes and unicode`() {
        val parsed = SearchSuggestParser.parse(
            """["q",["say \"hi\"","back\\slash","caf\u00e9"]]""",
        )

        assertEquals(listOf("say \"hi\"", "back\\slash", "caf\u00e9"), parsed)
    }

    @Test
    fun `drops blanks and duplicates and caps result`() {
        val parsed = SearchSuggestParser.parse(
            """["q",["a","","a","b","c","d"]]""",
            limit = 3,
        )

        assertEquals(listOf("a", "b", "c"), parsed)
    }

    @Test
    fun `malformed or empty payloads yield no suggestions`() {
        assertTrue(SearchSuggestParser.parse(null).isEmpty())
        assertTrue(SearchSuggestParser.parse("").isEmpty())
        assertTrue(SearchSuggestParser.parse("not json").isEmpty())
        assertTrue(SearchSuggestParser.parse("""{"unexpected":"shape"}""").isEmpty())
        assertTrue(SearchSuggestParser.parse("""["q",["x"]]""", limit = 0).isEmpty())
    }
}
