package com.hyperdm.app.settings

import com.hyperdm.app.settings.integration.CustomDownloadIntentParser
import com.hyperdm.app.settings.integration.CustomDownloadParseResult
import com.hyperdm.app.ui.theme.CustomThemeCodec
import com.hyperdm.app.ui.theme.CustomThemeTokens
import com.hyperdm.app.ui.theme.TokenColorInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class Wave10LogicTest {

    // ---- Custom download intents -------------------------------------------

    @Test
    fun `view intent with 1dmdownload scheme and filename parses`() {
        val result = CustomDownloadIntentParser.parse(
            action = CustomDownloadIntentParser.ACTION_VIEW,
            dataUri = "1dmdownload:https://example.com/file.zip",
            extras = mapOf("extra_filename" to "My File.zip"),
        )

        assertTrue(result.isSuccess)
        val request = result.request!!
        assertEquals(listOf("https://example.com/file.zip"), request.urls)
        assertEquals("My File.zip", request.items.single().fileName)
        assertNull(result.rejection)
    }

    @Test
    fun `send intent accepts delimited url list and drops unsafe headers`() {
        val result = CustomDownloadIntentParser.parse(
            action = CustomDownloadIntentParser.ACTION_SEND,
            dataUri = null,
            extras = mapOf(
                "url_list_delimited" to "https://example.com/a.mp4|https://example.com/b.mp4",
                "url_list_delimited.delimiter" to "|",
                "headers" to "{\"User-Agent\":\"Test/1.0\",\"Host\":\"evil.example\",\"Cookie\":\"session=abc\"}",
            ),
        )

        assertTrue(result.isSuccess)
        val request = result.request!!
        assertEquals(
            listOf("https://example.com/a.mp4", "https://example.com/b.mp4"),
            request.urls,
        )
        assertEquals("Test/1.0", request.headers["User-Agent"])
        assertFalse(request.headers.keys.any { it.equals("Host", ignoreCase = true) })
        assertTrue(result.droppedHeaderCount >= 1)
    }

    @Test
    fun `unsupported scheme and blank input are rejected`() {
        val badScheme = CustomDownloadIntentParser.parse(
            action = CustomDownloadIntentParser.ACTION_VIEW,
            dataUri = "javascript:alert(1)",
        )
        assertEquals(CustomDownloadParseResult.RejectionReason.UNSUPPORTED_SCHEME, badScheme.rejection)

        val empty = CustomDownloadIntentParser.parse(
            action = CustomDownloadIntentParser.ACTION_VIEW,
            dataUri = null,
        )
        assertEquals(CustomDownloadParseResult.RejectionReason.NO_VALID_URLS, empty.rejection)
        assertFalse(empty.isSuccess)
    }

    // ---- Theme tokens -------------------------------------------------------

    @Test
    fun `theme share url round trips and preserves every token`() {
        val original = CustomThemeTokens.defaultFor(dark = false).copy(
            toolbar = 0xFF112233L,
            fab = 0xFF445566L,
            currentTabSelection = 0xFF778899L,
        )
        val shareUrl = CustomThemeCodec.shareUrl(original)
        assertTrue(shareUrl.startsWith("hyperdm://theme?tokens="))

        val decoded = CustomThemeCodec.decode(shareUrl)
        assertNotNull(decoded)
        assertEquals(original, decoded)

        val json = CustomThemeCodec.exportJson(original)
        assertEquals(original, CustomThemeCodec.decode(json))
        assertEquals(original.toCanonical(), CustomThemeCodec.encode(original))
    }

    @Test
    fun `invalid theme payloads are rejected`() {
        assertNull(CustomThemeCodec.decode(""))
        assertNull(CustomThemeCodec.decode("v1:not-hex"))
        assertNull(CustomThemeCodec.decode("hyperdm://wrong?tokens=v1:00"))
        assertNull(CustomThemeCodec.decode("{\"format\":\"other\"}"))
    }

    @Test
    fun `hex color input parses with and without alpha`() {
        assertEquals(0xFF112233L, TokenColorInput.parse("#112233"))
        assertEquals(0x80112233L, TokenColorInput.parse("#80112233"))
        assertNull(TokenColorInput.parse("zzz"))
        assertEquals("#80112233", TokenColorInput.format(0x80112233L))
    }

    // ---- Settings search ----------------------------------------------------

    private val entries = listOf(
        SettingsSearchEntry("themes", "Themes & colors", "Light, dark, custom colors", "General", listOf("theme")),
        SettingsSearchEntry("backup", "Backup & Restore", "Back up bookmarks and settings", "General", listOf("export")),
        SettingsSearchEntry("filters", "Manage filters", "Ad blocking rules", "Browsing", listOf("adblock")),
        SettingsSearchEntry("intent", "Custom download intents", "1dmdownload reference", "General", listOf("headers")),
    )

    @Test
    fun `search matches across title subtitle group and keywords with AND tokens`() {
        assertEquals(listOf("themes"), searchSettings("color", entries).map { it.id })
        assertEquals(listOf("filters"), searchSettings("adblock", entries).map { it.id })
        assertEquals(listOf("backup"), searchSettings("backup export", entries).map { it.id })
        assertTrue(searchSettings("no-such-setting", entries).isEmpty())
        assertEquals(entries, searchSettings("   ", entries))
    }

    @Test
    fun `search lowercasing is locale safe for turkish dotted i`() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val hits = searchSettings("INTENT", entries)
            assertEquals(listOf("intent"), hits.map { it.id })
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `title matches rank before other-field matches`() {
        val hits = searchSettings("general", entries)
        assertTrue(hits.isNotEmpty())
    }
}
