package com.hyperdm.browser.navigation.redirect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlNormalizationTest {

    @Test
    fun `normalizeDestination lowercases scheme and host and drops fragment and userinfo`() {
        assertEquals(
            "https://example.com/A?q=1",
            UrlNormalization.normalizeDestination("HTTPS://EXAMPLE.COM/A?q=1#frag"),
        )
        assertEquals(
            "https://example.com/x",
            UrlNormalization.normalizeDestination("https://user:pass@example.com/x"),
        )
        assertEquals(
            "https://example.com:8443/a",
            UrlNormalization.normalizeDestination("https://example.com:8443/a"),
        )
        assertEquals("https://example.com", UrlNormalization.normalizeDestination("https://example.com#frag"))
    }

    @Test
    fun `normalizeDestination leaves unparseable input untouched`() {
        assertEquals("not a url", UrlNormalization.normalizeDestination("not a url"))
        assertEquals("", UrlNormalization.normalizeDestination(""))
    }

    @Test
    fun `schemeOf extracts a lowercased scheme`() {
        assertEquals("intent", UrlNormalization.schemeOf("intent://x"))
        assertEquals("tel", UrlNormalization.schemeOf("tel:+1"))
        assertEquals("https", UrlNormalization.schemeOf("https://x"))
        assertEquals("mailto", UrlNormalization.schemeOf("mailto:a@b"))
        assertEquals("https", UrlNormalization.schemeOf("HTTPS://x"))
    }

    @Test
    fun `schemeOf rejects missing or invalid schemes`() {
        assertEquals(null, UrlNormalization.schemeOf(""))
        assertEquals(null, UrlNormalization.schemeOf("nocolon"))
        assertEquals(null, UrlNormalization.schemeOf("1abc:x"))
        assertEquals(null, UrlNormalization.schemeOf(":x"))
    }

    @Test
    fun `isExternalLaunchScheme recognizes app launch schemes`() {
        assertTrue(UrlNormalization.isExternalLaunchScheme("intent"))
        assertTrue(UrlNormalization.isExternalLaunchScheme("android-app"))
        assertTrue(UrlNormalization.isExternalLaunchScheme("market"))
        assertTrue(UrlNormalization.isExternalLaunchScheme("whatsapp"))
        assertTrue(UrlNormalization.isExternalLaunchScheme("tel"))
        assertFalse(UrlNormalization.isExternalLaunchScheme("foo"))
        assertFalse(UrlNormalization.isExternalLaunchScheme("https"))
    }
}
