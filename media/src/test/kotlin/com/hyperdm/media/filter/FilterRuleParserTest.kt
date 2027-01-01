package com.hyperdm.media.filter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FilterRuleParserTest {

    @Test
    fun `skips comments blanks and malformed lines`() {
        val rules = FilterRuleParser.parse(
            """
            ! a comment
            popup||a.example.com^
            ||b.example.com^/x

            unknown||c.example.com^
            ||
            popup||^
            """.trimIndent(),
        )
        assertEquals(2, rules.size)
    }

    @Test
    fun `parses explicit categories`() {
        assertEquals(
            FilterRuleCategory.POPUP,
            FilterRuleParser.parseLine("popup||a.example.com^/p")?.category,
        )
        assertEquals(
            FilterRuleCategory.DOCUMENT,
            FilterRuleParser.parseLine("document||a.example.com^/p")?.category,
        )
        assertEquals(
            FilterRuleCategory.SUBRESOURCE,
            FilterRuleParser.parseLine("||a.example.com^/p")?.category,
        )
    }

    @Test
    fun `parses host and path around the separator`() {
        val rule = FilterRuleParser.parseLine("document||jump.redirect.test^/trap.html")
        assertEquals("jump.redirect.test", rule?.hostPattern)
        assertEquals("/trap.html", rule?.pathPattern)
        assertEquals("document||jump.redirect.test^/trap.html", rule?.source)
    }

    @Test
    fun `domain-only rule has a null path`() {
        val rule = FilterRuleParser.parseLine("document||jump.redirect.test^")
        assertEquals("jump.redirect.test", rule?.hostPattern)
        assertNull(rule?.pathPattern)
    }

    @Test
    fun `wildcards survive parsing`() {
        val rule = FilterRuleParser.parseLine("popup||jump.redirect.test^/ads/*")
        assertEquals("/ads/*", rule?.pathPattern)
    }

    @Test
    fun `path separator inside the path is preserved`() {
        assertEquals("/trap^", FilterRuleParser.parseLine("||jump.redirect.test^/trap^")?.pathPattern)
    }

    @Test
    fun `rejects hosts with unsupported characters`() {
        assertNull(FilterRuleParser.parseLine("||a b.com^"))
        assertNull(FilterRuleParser.parseLine("||a.com:80^"))
        assertNull(FilterRuleParser.parseLine("||a.com/path^"))
    }

    @Test
    fun `parses an exception rule as an allow action`() {
        val rule = FilterRuleParser.parseLine("@@||cdn.media.test^/player.js")

        assertEquals(FilterAction.ALLOW, rule?.action)
        assertEquals(FilterRuleCategory.SUBRESOURCE, rule?.category)
        assertEquals("cdn.media.test", rule?.hostPattern)
    }

    @Test
    fun `parses multi-host lines and strips comments while ignoring localhost`() {
        val rules = FilterRuleParser.parseHostsEntries("0.0.0.0 localhost ad1.example.com ad2.example.com # tracker", "Hosts")
        assertEquals(listOf("ad1.example.com", "ad2.example.com"), rules.map { it.hostPattern })
        assertEquals(listOf(true, true), rules.map { it.isHostsEntry })
    }
}
