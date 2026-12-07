package com.hyperdm.browser.manage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkImportSanitizerTest {

    @Test
    fun `accepts plain https link`() {
        val link = LinkImportSanitizer.sanitize("https://example.com/watch?v=1")
        assertNotNull(link)
        assertEquals("https://example.com/watch?v=1", link!!.url)
        assertEquals("example.com/…", link.urlLabel)
        assertFalse(link.likelyDirectFile)
    }

    @Test
    fun `strips userinfo credentials`() {
        val link = LinkImportSanitizer.sanitize("https://user:secret@cdn.example.com/file.mp4")
        assertNotNull(link)
        assertEquals("https://cdn.example.com/file.mp4", link!!.url)
        assertTrue(link.likelyDirectFile)
    }

    @Test
    fun `drops fragment and default port`() {
        val link = LinkImportSanitizer.sanitize("https://example.com:443/path#top")
        assertEquals("https://example.com/path", link!!.url)
    }

    @Test
    fun `rejects non-http schemes and blank input`() {
        assertNull(LinkImportSanitizer.sanitize(null))
        assertNull(LinkImportSanitizer.sanitize("   "))
        assertNull(LinkImportSanitizer.sanitize("ftp://example.com/file"))
        assertNull(LinkImportSanitizer.sanitize("javascript:alert(1)"))
        assertNull(LinkImportSanitizer.sanitize("example.com/no-scheme"))
    }

    @Test
    fun `takes the first url from share text`() {
        val link = LinkImportSanitizer.sanitize(
            "Check this out: https://a.example.com/page and https://b.example.com/other",
        )
        assertEquals("https://a.example.com/page", link!!.url)
    }

    @Test
    fun `strips trailing sentence punctuation`() {
        val link = LinkImportSanitizer.sanitize("See https://example.com/video.mp4.")
        assertEquals("https://example.com/video.mp4", link!!.url)
    }

    @Test
    fun `rejects over-long urls`() {
        val long = "https://example.com/" + "x".repeat(3000)
        assertNull(LinkImportSanitizer.sanitize(long))
    }

    @Test
    fun `classifies manifest links as direct-file candidates`() {
        assertTrue(LinkImportSanitizer.sanitize("https://example.com/playlist.m3u8")!!.likelyDirectFile)
        assertTrue(LinkImportSanitizer.sanitize("https://example.com/manifest.mpd")!!.likelyDirectFile)
        assertFalse(LinkImportSanitizer.sanitize("https://example.com/page")!!.likelyDirectFile)
    }
}
