package com.hyperdm.media.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RedactedLabelTest {

    @Test
    fun `label contains only host and ordinal`() {
        val label = RedactedLabel.label(
            "https://user:pass@cdn.example.com:8080/path/v.mp4?token=abc#frag",
            2,
        )
        assertEquals("cdn.example.com · 2", label)
    }

    @Test
    fun `label never leaks url or credential material`() {
        val url = "https://alice:hunter2@media.example.net:8443/private/video.mp4?X-Amz-Signature=deadbeef&expires=9999999999#part"
        val label = RedactedLabel.label(url, 1)
        assertFalse(label.contains("alice"))
        assertFalse(label.contains("hunter2"))
        assertFalse(label.contains("deadbeef"))
        assertFalse(label.contains("expires"))
        assertFalse(label.contains("9999999999"))
        assertFalse(label.contains("/private"))
        assertFalse(label.contains("8443"))
        assertFalse(label.contains("?X-Amz"))
        assertFalse(label.contains("#part"))
        assertFalse(label.contains("https"))
        assertFalse(label.contains("@"))
        assertFalse(label.contains("://"))
        assertEquals("media.example.net · 1", label)
    }

    @Test
    fun `host is normalized and lowercased`() {
        assertEquals("cdn.example.com", RedactedLabel.host("HTTPS://CDN.Example.COM/Video.MP4"))
    }

    @Test
    fun `unknown host degrades to unknown`() {
        assertEquals("unknown · 1", RedactedLabel.label("not a url at all", 1))
        assertEquals("unknown · 1", RedactedLabel.label("", 1))
        assertEquals("unknown · 1", RedactedLabel.label("ftp://host/x.mp4", 1))
    }

    @Test
    fun `ordinal is coerced to at least one`() {
        assertEquals("cdn.example.com · 1", RedactedLabel.label("https://cdn.example.com/v.mp4", 0))
        assertEquals("cdn.example.com · 1", RedactedLabel.label("https://cdn.example.com/v.mp4", -5))
    }

    @Test
    fun `ipv6 host renders without brackets or port`() {
        assertEquals("::1 · 1", RedactedLabel.label("http://[::1]:8080/v.mp4", 1))
    }

    @Test
    fun `host never includes userinfo or port`() {
        assertEquals("cdn.example.com", RedactedLabel.host("https://user:pass@cdn.example.com:9999/x"))
    }

    @Test
    fun `sanitizeHint drops hints containing urls`() {
        assertNull(RedactedLabel.sanitizeHint("Watch at https://cdn.example/v.mp4"))
        assertNull(RedactedLabel.sanitizeHint("www.cdn.example/v.mp4"))
        assertNull(RedactedLabel.sanitizeHint("cdn.example.com/v.mp4?token=s3cret"))
        assertNull(RedactedLabel.sanitizeHint("user@cdn.example.com"))
        assertNull(RedactedLabel.sanitizeHint(""))
    }

    @Test
    fun `sanitizeHint preserves plain visible text`() {
        assertEquals("My Video Title", RedactedLabel.sanitizeHint("  My Video Title  "))
        assertEquals("Episode 5", RedactedLabel.sanitizeHint("Episode 5"))
    }

    @Test
    fun `sanitizeHint drops overlong hints`() {
        assertNull(RedactedLabel.sanitizeHint("x".repeat(121)))
    }

    @Test
    fun `labels for distinct urls on same host differ only by ordinal`() {
        val a = RedactedLabel.label("https://cdn.example.com/one.mp4", 1)
        val b = RedactedLabel.label("https://cdn.example.com/two.mp4?token=zz", 2)
        assertTrue(a.startsWith("cdn.example.com · "))
        assertTrue(b.startsWith("cdn.example.com · "))
        assertFalse(a == b)
    }
}
