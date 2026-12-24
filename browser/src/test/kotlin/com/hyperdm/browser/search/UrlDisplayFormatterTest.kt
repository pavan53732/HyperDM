package com.hyperdm.browser.search

import org.junit.Assert.assertEquals
import org.junit.Test

class UrlDisplayFormatterTest {

    @Test
    fun `strips http https scheme and leading www`() {
        assertEquals(
            "example.com/path?q=1#frag",
            UrlDisplayFormatter.format("https://www.example.com/path?q=1#frag"),
        )
        assertEquals("example.com", UrlDisplayFormatter.format("http://example.com/"))
        assertEquals("example.com", UrlDisplayFormatter.format("https://example.com"))
        assertEquals("sub.example.co.uk/a", UrlDisplayFormatter.format("https://sub.example.co.uk/a"))
    }

    @Test
    fun `keeps port while stripping scheme and www`() {
        assertEquals(
            "example.com:8443/a",
            UrlDisplayFormatter.format("https://www.example.com:8443/a"),
        )
        assertEquals(
            "[2001:db8::1]:8080/x",
            UrlDisplayFormatter.format("https://[2001:DB8::1]:8080/x"),
        )
    }

    @Test
    fun `hides credentials and lowercases host only`() {
        assertEquals(
            "example.com/SecretPath",
            UrlDisplayFormatter.format("https://user:pass@www.example.com/SecretPath"),
        )
        assertEquals(
            "example.com/Path",
            UrlDisplayFormatter.format("HTTPS://WWW.Example.COM/Path"),
        )
    }

    @Test
    fun `does not strip look-alike prefixes`() {
        assertEquals("www2.example.com", UrlDisplayFormatter.format("https://www2.example.com/"))
        assertEquals("mywww.example.com", UrlDisplayFormatter.format("https://mywww.example.com"))
    }

    @Test
    fun `blank and about blank have no visible address`() {
        assertEquals("", UrlDisplayFormatter.format(null))
        assertEquals("", UrlDisplayFormatter.format("   "))
        assertEquals("", UrlDisplayFormatter.format("about:blank"))
    }

    @Test
    fun `non http values pass through`() {
        assertEquals("about:config", UrlDisplayFormatter.format("about:config"))
        assertEquals("file:///tmp/x", UrlDisplayFormatter.format("file:///tmp/x"))
        assertEquals("www.example.com", UrlDisplayFormatter.format("www.example.com"))
    }
}
