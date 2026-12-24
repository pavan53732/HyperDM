package com.hyperdm.browser.chrome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserPreferencesTest {

    @Test
    fun `defaults keep the address bar on top with mobile sites`() {
        val prefs = BrowserPreferences()

        assertEquals(AddressBarPosition.TOP, prefs.addressBarPosition)
        assertEquals(OneHandMode.OFF, prefs.oneHandMode)
        assertFalse(prefs.desktopModeDefault)
        assertTrue(prefs.hideMenuStripOnScroll)
        assertTrue(prefs.siteDesktopOverrides.isEmpty())
    }

    @Test
    fun `site key keeps the registrable domain and rejects non-http urls`() {
        assertEquals("example.com", siteKeyForUrl("https://www.example.com/watch?v=1#t"))
        assertEquals("bbc.co.uk", siteKeyForUrl("http://news.bbc.co.uk/story"))
        assertEquals("localhost", siteKeyForUrl("http://localhost:8080/a"))
        assertNull(siteKeyForUrl(""))
        assertNull(siteKeyForUrl("about:blank"))
        assertNull(siteKeyForUrl("file:///tmp/page.html"))
        assertNull(siteKeyForUrl("javascript:alert(1)"))
    }

    @Test
    fun `desktop resolution prefers tab override then site override then default`() {
        val prefs = BrowserPreferences(
            desktopModeDefault = false,
            siteDesktopOverrides = mapOf("example.com" to true, "mobile.test" to false),
        )

        // Per-tab override wins in both directions.
        assertFalse(resolveDesktopMode("https://example.com/", prefs, tabOverride = false))
        assertTrue(resolveDesktopMode("https://mobile.test/", prefs, tabOverride = true))

        // Per-site override beats the global default.
        assertTrue(resolveDesktopMode("https://www.example.com/page", prefs))
        assertFalse(resolveDesktopMode("https://mobile.test/page", prefs))

        // No override follows the default.
        assertFalse(resolveDesktopMode("https://other.test/", prefs))
        assertTrue(resolveDesktopMode("https://other.test/", prefs.copy(desktopModeDefault = true)))
    }

    @Test
    fun `blank or non-http urls use the global default and tab override`() {
        val prefs = BrowserPreferences(desktopModeDefault = true)

        assertTrue(resolveDesktopMode("about:blank", prefs))
        assertFalse(resolveDesktopMode("about:blank", prefs, tabOverride = false))
        assertTrue(resolveDesktopMode("", prefs.copy(desktopModeDefault = false), tabOverride = true))
    }

    @Test
    fun `hasSiteOverride only reports explicit keys`() {
        val prefs = BrowserPreferences(siteDesktopOverrides = mapOf("example.com" to false))

        assertTrue(prefs.hasSiteOverride("example.com"))
        assertFalse(prefs.hasSiteOverride("other.test"))
    }
}
