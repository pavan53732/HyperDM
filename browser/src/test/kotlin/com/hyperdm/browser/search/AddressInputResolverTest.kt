package com.hyperdm.browser.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AddressInputResolverTest {

    private val resolver = AddressInputResolver()

    private fun open(input: String, engineId: String = "google"): String =
        (resolver.resolve(input, engineId) as ResolvedAddress.Url).url

    private fun search(input: String, engineId: String = "google"): ResolvedAddress.Search =
        resolver.resolve(input, engineId) as ResolvedAddress.Search

    @Test
    fun `explicit http and https urls open unchanged`() {
        assertEquals("https://example.com/a?b=1", open("https://example.com/a?b=1"))
        assertEquals("http://example.com", open("http://example.com"))
        assertEquals("HTTPS://Example.com/A", open("HTTPS://Example.com/A"))
    }

    @Test
    fun `bare hosts get https scheme`() {
        assertEquals("https://example.com", open("example.com"))
        assertEquals("https://www.example.com/path?x=1", open("www.example.com/path?x=1"))
        assertEquals("https://sub.example.co.uk", open("sub.example.co.uk"))
        assertEquals("https://localhost", open("localhost"))
        assertEquals("https://localhost:8080/test", open("localhost:8080/test"))
        assertEquals("https://192.168.1.10:3000", open("192.168.1.10:3000"))
        assertEquals("https://127.0.0.1", open("127.0.0.1"))
        assertEquals("https://[::1]:8080", open("[::1]:8080"))
    }

    @Test
    fun `plain words and sentences search with the selected engine`() {
        val single = search("hyperdm")
        assertEquals("hyperdm", single.query)
        assertEquals("google", single.engineId)
        assertTrue(single.url.startsWith("https://www.google.com/search?q="))

        val sentence = search("hls stream downloader", "bing")
        assertEquals("hls stream downloader", sentence.query)
        assertEquals("bing", sentence.engineId)
        assertEquals("https://www.bing.com/search?q=hls%20stream%20downloader", sentence.url)
    }

    @Test
    fun `decimal versions and non host tokens search instead of opening`() {
        assertEquals("2.5", search("2.5").query)
        assertEquals("3.14", search("3.14").query)
        assertEquals("example.com:bad", search("example.com:bad").query)
        assertEquals("mailto:user@example.com", search("mailto:user@example.com").query)
        assertEquals("example.com/path with space", search("example.com/path with space").query)
    }

    @Test
    fun `retired ask engine resolves to google`() {
        val result = search("cats", "ask")

        assertEquals("google", result.engineId)
        assertTrue(result.url.startsWith("https://www.google.com/search?q=cats"))
    }

    @Test
    fun `blank input has no resolution`() {
        assertNull(resolver.resolve("", "google"))
        assertNull(resolver.resolve("   ", "google"))
    }

    @Test
    fun `spaces in an explicit url are percent encoded`() {
        assertEquals("https://example.com/a%20b", open("https://example.com/a b"))
    }
}
