package com.hyperdm.browser.autofill

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Origin-strict eligibility: same normalized host, same effective port, HTTPS on both sides. */
class AutofillOriginPolicyTest {

    private val policy = AutofillOriginPolicy()

    private fun originOf(url: String): AutofillOrigin {
        val result = policy.pageOrigin(url)
        assertTrue("expected eligible origin for $url but was $result", result is AutofillResult.Success)
        return (result as AutofillResult.Success).value
    }

    @Test fun `page origins include scheme, normalized host and effective port only`() {
        assertEquals(AutofillOrigin("https", "example.com", 443), originOf("https://example.com/login?next=%2F#frag"))
        assertEquals(AutofillOrigin("https", "example.com", 443), originOf("HTTPS://EXAMPLE.COM/"))
        assertEquals(AutofillOrigin("https", "example.com", 443), originOf("https://example.com:443/path"))
        assertEquals(AutofillOrigin("https", "example.com", 8443), originOf("https://example.com:8443/login"))
        assertEquals(AutofillOrigin("https", "example.com", 443), originOf("  https://example.com/login  "))
        assertEquals("https://example.com", originOf("https://example.com/login").toUrlString())
        assertEquals("https://example.com:8443", originOf("https://example.com:8443/login").toUrlString())
    }

    @Test fun `plain HTTP pages and non-web schemes are never eligible`() {
        assertEquals(AutofillError.ORIGIN_NOT_ELIGIBLE, policy.pageOrigin("http://example.com/login").errorOrNull())
        assertEquals(AutofillError.ORIGIN_NOT_ELIGIBLE, policy.pageOrigin("about:config").errorOrNull())
        assertEquals(AutofillError.ORIGIN_NOT_ELIGIBLE, policy.pageOrigin("file:///sdcard/login.html").errorOrNull())
        assertEquals(AutofillError.ORIGIN_NOT_ELIGIBLE, policy.pageOrigin("javascript:alert(1)").errorOrNull())
        assertEquals(AutofillError.ORIGIN_NOT_ELIGIBLE, policy.pageOrigin("data:text/html,<form>").errorOrNull())
        assertEquals(AutofillError.ORIGIN_NOT_ELIGIBLE, policy.pageOrigin("").errorOrNull())
        assertEquals(AutofillError.ORIGIN_NOT_ELIGIBLE, policy.pageOrigin("not a url").errorOrNull())
        assertEquals(AutofillError.ORIGIN_NOT_ELIGIBLE, policy.pageOrigin("https://").errorOrNull())
        assertEquals(AutofillError.ORIGIN_NOT_ELIGIBLE, policy.pageOrigin("https://example.com:").errorOrNull())
        assertEquals(AutofillError.ORIGIN_NOT_ELIGIBLE, policy.pageOrigin("https://example.com:99999/").errorOrNull())
    }

    @Test fun `credentialed page URLs are rejected outright`() {
        assertEquals(
            AutofillError.ORIGIN_NOT_ELIGIBLE,
            policy.pageOrigin("https://alice:secret@example.com/login").errorOrNull(),
        )
        assertEquals(
            AutofillError.ORIGIN_NOT_ELIGIBLE,
            policy.pageOrigin("https://example.com@evil.example/login").errorOrNull(),
        )
    }

    @Test fun `overlong page URLs are rejected`() {
        val longUrl = "https://example.com/" + "a".repeat(2100)
        assertEquals(AutofillError.ORIGIN_NOT_ELIGIBLE, policy.pageOrigin(longUrl).errorOrNull())
    }

    @Test fun `entries require the exact host and port of the page origin`() {
        val page = AutofillOrigin("https", "example.com", 443)
        assertTrue(policy.entryMatchesOrigin("https://example.com", page))
        assertTrue(policy.entryMatchesOrigin("https://example.com/", page))
        assertTrue(policy.entryMatchesOrigin("https://example.com/login?x=1", page))
        assertTrue(policy.entryMatchesOrigin("example.com", page))
        assertTrue(policy.entryMatchesOrigin("EXAMPLE.COM", page))
        assertTrue(policy.entryMatchesOrigin("example.com:443", page))
        assertTrue(policy.entryMatchesOrigin("https://example.com:443", page))
        assertTrue(policy.entryMatchesOrigin("  https://example.com  ", page))

        // Different host: subdomains, parent domains, sibling hosts and www never share.
        assertFalse(policy.entryMatchesOrigin("https://login.example.com", page))
        assertFalse(policy.entryMatchesOrigin("https://www.example.com", page))
        assertFalse(policy.entryMatchesOrigin("https://example.org", page))
        assertFalse(policy.entryMatchesOrigin("https://notexample.com", page))
        assertFalse(policy.entryMatchesOrigin("login.example.com", page))
        assertFalse(policy.entryMatchesOrigin("https://sub.login.example.com", page))

        // Different port.
        assertFalse(policy.entryMatchesOrigin("https://example.com:8443", page))
        assertFalse(policy.entryMatchesOrigin("example.com:8443", page))
        assertFalse(policy.entryMatchesOrigin("https://example.com:80", page))

        // Different scheme.
        assertFalse(policy.entryMatchesOrigin("http://example.com", page))
        assertFalse(policy.entryMatchesOrigin("http://example.com:80", page))
    }

    @Test fun `non-default page ports only match entries with the same port`() {
        val page = AutofillOrigin("https", "example.com", 8443)
        assertTrue(policy.entryMatchesOrigin("https://example.com:8443", page))
        assertTrue(policy.entryMatchesOrigin("example.com:8443", page))
        assertFalse(policy.entryMatchesOrigin("https://example.com", page))
        assertFalse(policy.entryMatchesOrigin("example.com", page))
        assertFalse(policy.entryMatchesOrigin("http://example.com:8443", page))
    }

    @Test fun `bare-host entries imply HTTPS on the default or given port`() {
        assertEquals(AutofillOrigin("https", "example.com", 443), policy.entryOrigin("example.com"))
        assertEquals(AutofillOrigin("https", "example.com", 443), policy.entryOrigin("example.com:443"))
        assertEquals(AutofillOrigin("https", "example.com", 8443), policy.entryOrigin("example.com:8443"))
        assertEquals(AutofillOrigin("http", "example.com", 80), policy.entryOrigin("http://example.com"))
        assertEquals(AutofillOrigin("https", "example.com", 443), policy.entryOrigin("https://example.com/account"))
    }

    @Test fun `unusable stored sites never match`() {
        assertNull(policy.entryOrigin(""))
        assertNull(policy.entryOrigin("   "))
        assertNull(policy.entryOrigin("https://"))
        assertNull(policy.entryOrigin("mailto:alice@example.com"))
        assertNull(policy.entryOrigin("javascript:alert(1)"))
        assertNull(policy.entryOrigin("ftp://example.com"))
        assertNull(policy.entryOrigin("https://user:secret@example.com"))
        assertNull(policy.entryOrigin("https://example.com:0"))
        assertNull(policy.entryOrigin("https://example.com:70000"))
        assertNull(policy.entryOrigin("example .com"))
        assertNull(policy.entryOrigin("https://example.com\nnext"))
        val page = AutofillOrigin("https", "example.com", 443)
        assertFalse(policy.entryMatchesOrigin("", page))
        assertFalse(policy.entryMatchesOrigin("mailto:alice@example.com", page))
        assertFalse(policy.entryMatchesOrigin("ftp://example.com", page))
        assertFalse(policy.entryMatchesOrigin("https://user:secret@example.com", page))
    }

    @Test fun `ineligible page origins never match any entry`() {
        val http = AutofillOrigin("http", "example.com", 80)
        assertFalse(policy.entryMatchesOrigin("http://example.com", http))
        assertFalse(policy.entryMatchesOrigin("https://example.com", http))
        assertFalse(policy.entryMatchesOrigin("example.com", http))
    }

    @Test fun `internationalized hosts normalize through the core matcher`() {
        val page = originOf("https://b\u00fccher.example/login")
        assertTrue(page.host.startsWith("xn--"))
        assertTrue(policy.entryMatchesOrigin("b\u00fccher.example", page))
        assertTrue(policy.entryMatchesOrigin("https://xn--bcher-kva.example", page))
        assertFalse(policy.entryMatchesOrigin("https://example.com", page))
    }

    @Test fun `IP literals and localhost follow the same strict origin rule`() {
        val page = originOf("https://127.0.0.1:8443/login")
        assertEquals(AutofillOrigin("https", "127.0.0.1", 8443), page)
        assertTrue(policy.entryMatchesOrigin("https://127.0.0.1:8443", page))
        assertFalse(policy.entryMatchesOrigin("https://127.0.0.1", page))
        assertFalse(policy.entryMatchesOrigin("https://127.0.0.2:8443", page))
        val local = originOf("https://localhost:8443/login")
        assertTrue(policy.entryMatchesOrigin("localhost:8443", local))
        assertFalse(policy.entryMatchesOrigin("localhost", local))
    }

    @Test fun `policy never throws on hostile input`() {
        val inputs = listOf(
            "https://" + "a".repeat(5000) + ".com",
            "https://[::1]:8443/login",
            "https://exa mple.com",
            "https://example.com\\@evil.example",
            "https://%2e%2e%2f.example.com",
            "\u0000",
            "https://example.com/\u0000",
            "https://" + ".".repeat(300),
            "https://" + "a.".repeat(200) + "com",
        )
        for (input in inputs) {
            val result = policy.pageOrigin(input)
            assertTrue(result is AutofillResult.Success || result is AutofillResult.Failure)
            policy.entryOrigin(input)
            policy.entryMatchesOrigin(input, AutofillOrigin("https", "example.com", 443))
        }
    }
}
