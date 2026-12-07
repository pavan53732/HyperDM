package com.hyperdm.browser.navigation.redirect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class DefaultSiteKeyProviderTest {

    @Test
    fun `same registrable domain groups subdomains together`() {
        assertEquals("media.test", DefaultSiteKeyProvider.siteKey("https://player.media.test/video"))
        assertEquals("media.test", DefaultSiteKeyProvider.siteKey("https://cdn.media.test/embed"))
        assertEquals("media.test", DefaultSiteKeyProvider.siteKey("https://media.test/"))
    }

    @Test
    fun `different registrable domains are distinct`() {
        assertNotEquals(DefaultSiteKeyProvider.siteKey("https://jump.redirect.test/"), DefaultSiteKeyProvider.siteKey("https://files.delivery.test/"))
        assertNotEquals(DefaultSiteKeyProvider.siteKey("https://player.media.test/"), DefaultSiteKeyProvider.siteKey("https://jump.redirect.test/"))
    }

    @Test
    fun `multi-part suffixes keep the registrable domain`() {
        assertEquals("example.co.uk", DefaultSiteKeyProvider.siteKey("https://a.example.co.uk/x"))
        assertEquals("example.co.uk", DefaultSiteKeyProvider.siteKey("https://b.example.co.uk/y"))
        assertNotEquals(DefaultSiteKeyProvider.siteKey("https://a.co.uk/"), DefaultSiteKeyProvider.siteKey("https://b.co.uk/"))
        assertEquals("example.com.br", DefaultSiteKeyProvider.siteKey("https://www.example.com.br/"))
    }

    @Test
    fun `ip literals and localhost use the exact normalized host`() {
        assertEquals("192.168.1.5", DefaultSiteKeyProvider.siteKey("https://192.168.1.5/x"))
        assertEquals("localhost", DefaultSiteKeyProvider.siteKey("https://localhost/"))
        assertEquals("[::1]", DefaultSiteKeyProvider.siteKey("https://[::1]/"))
    }

    @Test
    fun `hosts without a registrable domain fall back to their own labels`() {
        assertEquals("example", DefaultSiteKeyProvider.siteKey("https://example/"))
        assertEquals("co.uk", DefaultSiteKeyProvider.siteKey("https://co.uk/"))
    }
}
