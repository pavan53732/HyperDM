package com.hyperdm.browser.protection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserSourcePolicyTest {
    @Test fun `top-level navigation is its own source`() {
        val request = BrowserRequestProvenance("https://next.example/path", "https://old.example/", 0, "main_document")
        assertEquals(SiteKey("next.example"), sessionSource(SiteKey("old.example"), request))
    }

    @Test fun `third-party resource retains source site's network policy`() {
        assertEquals(SiteKey("news.example"), sessionSource(
            SiteKey("news.example"),
            jsonRequest("https://ads.example/script.js", "https://news.example/"),
        ))
    }

    @Test fun `source origin is not assumed to be resource origin`() {
        assertEquals(SiteKey("news.example"), sessionSource(
            SiteKey("intranet"),
            jsonRequest("https://cdn.example/script.js", "https://news.example/"),
        ))
    }

    @Test fun `malformed source fails open without a match`() {
        assertNull(sessionSource(
            SiteKey("news.example"),
            jsonRequest("https://ads.example/script.js", "notaurl"),
        ))
    }

    private fun jsonRequest(url: String, source: String?): BrowserRequestProvenance =
        BrowserRequestProvenance(url, source.orEmpty(), 1, "script")
}
