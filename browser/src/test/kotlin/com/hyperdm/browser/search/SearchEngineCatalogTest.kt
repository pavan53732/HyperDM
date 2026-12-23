package com.hyperdm.browser.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchEngineCatalogTest {

    @Test
    fun `catalogue exposes the 1DM engine set in stable order`() {
        assertEquals(
            listOf("google", "bing", "yahoo", "yahoo_japan", "yandex", "brave", "aol"),
            SearchEngineCatalog.engines.map { it.id },
        )
        assertEquals(
            SearchEngineCatalog.engines.size,
            SearchEngineCatalog.engines.map { it.id }.distinct().size,
        )
        assertTrue(SearchEngineCatalog.engines.all { it.displayName.isNotBlank() })
        assertTrue(SearchEngineCatalog.engines.all { it.searchTemplate.contains("%s") })
    }

    @Test
    fun `ask ids migrate to google and unknown ids fall back to google`() {
        assertEquals("google", SearchEngineCatalog.canonicalId("ask"))
        assertEquals("google", SearchEngineCatalog.canonicalId("ask.com"))
        assertEquals("google", SearchEngineCatalog.canonicalId("ASK"))
        assertEquals("google", SearchEngineCatalog.canonicalId("not-an-engine"))
        assertEquals("google", SearchEngineCatalog.canonicalId(null))
        assertEquals("bing", SearchEngineCatalog.canonicalId(" Bing "))
        assertEquals("google", SearchEngineCatalog.find("ask").id)
    }

    @Test
    fun `search url encodes spaces and reserved characters`() {
        val url = SearchEngineCatalog.searchUrl("bing", "hello world&more")

        assertEquals("https://www.bing.com/search?q=hello%20world%26more", url)
    }

    @Test
    fun `ask users search with google after migration`() {
        val url = SearchEngineCatalog.searchUrl("ask", "hyperdm")

        assertTrue(url.startsWith("https://www.google.com/search?q="))
        assertTrue(url.endsWith("hyperdm"))
    }

    @Test
    fun `suggest url exists for built-in engines and is null without endpoint`() {
        val google = SearchEngineCatalog.find("google")
        assertNotNull(SearchEngineCatalog.suggestUrl(google, "cat"))
        assertTrue(SearchEngineCatalog.suggestUrl(google, "cat")!!.contains("cat"))

        val noSuggest = SearchEngine("plain", "Plain", "https://plain.example/?q=%s", null)
        assertNull(SearchEngineCatalog.suggestUrl(noSuggest, "cat"))
    }

    @Test
    fun `preferences canonicalize retired engines per profile`() {
        val prefs = SearchPreferences(
            normal = SearchProfileSettings(engineId = "ask"),
            incognito = SearchProfileSettings(engineId = "ask.com", autoSuggest = true),
        ).canonicalized()

        assertEquals("google", prefs.normal.engineId)
        assertEquals("google", prefs.incognito.engineId)
        assertTrue(prefs.incognito.autoSuggest)
    }

    @Test
    fun `incognito defaults keep remote suggestions and history off`() {
        val prefs = SearchPreferences()

        assertEquals("google", prefs.forProfile(SearchProfile.NORMAL).engineId)
        assertTrue(prefs.forProfile(SearchProfile.NORMAL).autoSuggest)
        assertTrue(prefs.forProfile(SearchProfile.NORMAL).includeHistory)
        assertEquals(false, prefs.forProfile(SearchProfile.INCOGNITO).autoSuggest)
        assertEquals(false, prefs.forProfile(SearchProfile.INCOGNITO).includeHistory)
        assertTrue(prefs.forProfile(SearchProfile.INCOGNITO).includeBookmarks)
    }
}
