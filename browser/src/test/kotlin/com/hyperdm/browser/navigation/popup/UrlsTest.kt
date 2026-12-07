package com.hyperdm.browser.navigation.popup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UrlsTest {

    @Test
    fun `normalize lowercases scheme and host and drops default ports`() {
        assertEquals("https://example.com/a", Urls.normalize("HTTPS://Example.COM:443/a"))
        assertEquals("http://example.com/a", Urls.normalize("http://example.com:80/a"))
        assertEquals("http://example.com:8080/a", Urls.normalize("http://example.com:8080/a"))
    }

    @Test
    fun `normalize equates empty path with root and drops fragments`() {
        assertEquals(Urls.normalize("https://example.com"), Urls.normalize("https://example.com/"))
        assertEquals("https://example.com/a", Urls.normalize("https://example.com/a#section"))
    }

    @Test
    fun `normalize keeps queries`() {
        assertEquals("https://example.com/a?x=1", Urls.normalize("https://example.com/a?x=1"))
    }

    @Test
    fun `normalize rejects non-http schemes and malformed input`() {
        assertNull(Urls.normalize("mailto:user@example.com"))
        assertNull(Urls.normalize("not a url"))
        assertNull(Urls.normalize("ftp://example.com/file"))
    }

    @Test
    fun `hostOf returns the lowercase host or unknown`() {
        assertEquals("example.com", Urls.hostOf("https://EXAMPLE.com/a?q=1"))
        assertEquals("unknown", Urls.hostOf("garbage"))
    }

    @Test
    fun `originOf returns scheme host and effective port`() {
        assertEquals("https://example.com", Urls.originOf("https://example.com/a"))
        assertEquals("https://example.com:8443", Urls.originOf("https://example.com:8443/a"))
        assertEquals("http://example.com", Urls.originOf("http://example.com:80/a"))
        assertNull(Urls.originOf("javascript:void(0)"))
    }
}
