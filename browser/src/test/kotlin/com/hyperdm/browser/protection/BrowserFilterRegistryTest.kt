package com.hyperdm.browser.protection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserFilterRegistryTest {
    private val registry = BrowserFilterRegistry(BrowserFilterSnapshot(
        network = listOf(BrowserFilterRule("ads.example", null, false, "Fixture", "||ads.example^", "||ads.example^")),
    ))
    private val blocked = mutableListOf<BrowserFilterMatch>()
    private val handler = BrowserFilterMessageHandler(registry, object : BrowserProtectionCallbacks {
        override fun networkEnabled(host: String) = true
        override fun cosmeticEnabled(host: String) = true
        override fun onBlocked(tabId: String, match: BrowserFilterMatch) { blocked += match }
    }, ::browserPolicyLabel)

    @Test fun `blocked resource emits redacted matched source and rule once`() {
        val match = handler.onFilterRequest("tab1", "https://ads.example/script?secret=value", "https://publisher.example/")
        assertEquals("ads.example", match?.host)
        assertEquals("Fixture", match?.source)
        assertTrue(match?.rule?.contains("secret") == false)
        assertEquals(1, blocked.size)
    }

    @Test fun `exception defeats matching block and never records a block`() {
        registry.publish(BrowserFilterSnapshot(network = listOf(
            BrowserFilterRule("ads.example", null, false, "Fixture", "block", "||ads.example^"),
            BrowserFilterRule("ads.example", null, true, "Fixture", "allow", "@@||ads.example^"),
        )))
        assertNull(handler.onFilterRequest("tab1", "https://ads.example/script", "https://publisher.example/"))
        assertTrue(blocked.isEmpty())
    }

    @Test fun `site bypass applies immediately to network and cosmetic rules`() {
        val disabled = BrowserFilterMessageHandler(registry, object : BrowserProtectionCallbacks {
            override fun networkEnabled(host: String) = false
            override fun cosmeticEnabled(host: String) = false
            override fun onBlocked(tabId: String, match: BrowserFilterMatch) = error("Unexpected block")
        }, ::browserPolicyLabel)
        assertNull(disabled.onFilterRequest("tab1", "https://ads.example/script", "https://publisher.example/"))
        assertEquals("", disabled.cosmeticCss("https://publisher.example/"))
    }

    @Test fun `nonexistent and malformed requests do not throw`() {
        assertNull(handler.onFilterRequest(null, "javascript:alert(1)", "https://publisher.example/"))
        assertNull(handler.onFilterRequest(null, null, null))
    }

    @Test fun `abp thirdPartyOnly requestType and domains options are enforced`() {
        val snapshot = BrowserFilterSnapshot(
            network = listOf(
                BrowserFilterRule(
                    hostPattern = "tracker.example",
                    pathPattern = null,
                    allow = false,
                    sourceName = "Fixture",
                    source = "tracker.example",
                    original = "||tracker.example^\$script,third-party,domain=news.example|~trusted.news.example",
                    thirdPartyOnly = true,
                    requestType = "SCRIPT",
                    domains = listOf("news.example", "~trusted.news.example"),
                ),
            ),
        )
        // Matching third-party script on news.example -> blocked
        assertEquals(
            "Fixture",
            snapshot.networkDecision("https://sub.tracker.example/a.js", true, "script", "news.example")?.sourceName,
        )
        // First-party request -> not blocked
        assertNull(
            snapshot.networkDecision("https://sub.tracker.example/a.js", true, "script", "tracker.example"),
        )
        // Wrong resource type -> not blocked
        assertNull(
            snapshot.networkDecision("https://sub.tracker.example/a.png", true, "image", "news.example"),
        )
        // Excluded domain -> not blocked
        assertNull(
            snapshot.networkDecision("https://sub.tracker.example/a.js", true, "script", "trusted.news.example"),
        )
    }

    @Test fun `wildcard host and path rules match through precompiled expressions`() {
        val snapshot = BrowserFilterSnapshot(
            network = listOf(
                BrowserFilterRule(
                    hostPattern = "*.tracker.example",
                    pathPattern = "/ads/*",
                    allow = false,
                    sourceName = "Fixture",
                    source = "*.tracker.example/ads/*",
                    original = "||*.tracker.example/ads/*",
                ),
            ),
        )
        // Matching wildcard host and path -> blocked, repeatedly (the expression is compiled once).
        repeat(3) {
            assertEquals(
                "Fixture",
                snapshot.networkDecision("https://a.tracker.example/ads/banner.js", true)?.sourceName,
            )
        }
        // Path outside the wildcard -> not blocked
        assertNull(snapshot.networkDecision("https://a.tracker.example/content/banner.js", true))
        // Host outside the wildcard -> not blocked
        assertNull(snapshot.networkDecision("https://a.other.example/ads/banner.js", true))
    }

    @Test fun `element picker cosmetic-create persists a hide rule for the sending site`() {
        val created = mutableListOf<Pair<String, String>>()
        val applied = applyCosmeticHideRule(
            host = "publisher.example",
            selector = "div.ad-slot",
            site = SiteKey("publisher.example"),
            create = { key, selector -> created += key.value to selector },
        )
        assertTrue(applied)
        assertEquals(listOf("publisher.example" to "div.ad-slot"), created)
    }

    @Test fun `cosmetic-create for another site is rejected`() {
        val created = mutableListOf<Pair<String, String>>()
        val applied = applyCosmeticHideRule(
            host = "other.example",
            selector = "div.ad-slot",
            site = SiteKey("publisher.example"),
            create = { key, selector -> created += key.value to selector },
        )
        assertFalse(applied)
        assertTrue(created.isEmpty())
    }
}
