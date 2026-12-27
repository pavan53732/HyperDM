package com.hyperdm.browser.regressions

import com.hyperdm.browser.protection.BrowserCosmeticRule
import com.hyperdm.browser.protection.BrowserFilterMatch
import com.hyperdm.browser.protection.BrowserFilterMessageHandler
import com.hyperdm.browser.protection.BrowserFilterRegistry
import com.hyperdm.browser.protection.BrowserFilterRule
import com.hyperdm.browser.protection.BrowserFilterSnapshot
import com.hyperdm.browser.protection.BrowserProtectionCallbacks
import com.hyperdm.browser.protection.browserPolicyLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 15 regression coverage for the per-site adblock switch.
 *
 * The switch is keyed by the normalized site key handed to [BrowserProtectionCallbacks]. Turning
 * protection off for one site must suppress both its network blocks and its cosmetic hiding
 * without touching the compiled snapshot, and turning it back on must restore blocking at once.
 */
class PerSiteAdblockRegressionTest {

    private val registry = BrowserFilterRegistry(
        BrowserFilterSnapshot(
            network = listOf(
                BrowserFilterRule("ads.example", null, false, "Fixture", "||ads.example^", "||ads.example^"),
                BrowserFilterRule("pixel.example", "/track", false, "Fixture", "||pixel.example^/track", "||pixel.example^/track"),
            ),
            cosmetic = listOf(BrowserCosmeticRule("publisher.example", ".advert", "Fixture")),
        ),
    )

    private val blocked = mutableListOf<BrowserFilterMatch>()
    private val seenSiteKeys = mutableListOf<String>()
    private val disabledSites = mutableSetOf("publisher.example")

    private val handler = BrowserFilterMessageHandler(
        registry,
        object : BrowserProtectionCallbacks {
            override fun networkEnabled(host: String): Boolean {
                seenSiteKeys += host
                return host !in disabledSites
            }

            override fun cosmeticEnabled(host: String): Boolean = host !in disabledSites

            override fun onBlocked(tabId: String, match: BrowserFilterMatch) {
                blocked += match
            }
        },
        ::browserPolicyLabel,
    )

    @Test
    fun `disabled site suppresses network blocking while enabled sites still block`() {
        assertNull(handler.onFilterRequest("tab1", "https://ads.example/script.js", "https://publisher.example/"))
        assertTrue(blocked.isEmpty())

        val match = handler.onFilterRequest("tab2", "https://ads.example/script.js", "https://other.example/")
        assertNotNull(match)
        assertEquals("ads.example", match?.host)
        assertEquals("Fixture", match?.source)
        assertEquals(1, blocked.size)
    }

    @Test
    fun `site key handed to the callback is the lowercased host`() {
        handler.onFilterRequest("tab1", "https://ads.example/s.js", "https://PUBLISHER.example/Path")

        assertEquals("publisher.example", seenSiteKeys.last())
        assertEquals("publisher.example", browserPolicyLabel("https://PUBLISHER.example/Path"))
    }

    @Test
    fun `disabled site suppresses cosmetic hiding and an enabled subdomain still receives it`() {
        assertEquals("", handler.cosmeticCss("https://publisher.example/"))
        assertEquals(
            ".advert { display: none !important; visibility: hidden !important; }",
            handler.cosmeticCss("https://www.publisher.example/"),
        )
    }

    @Test
    fun `re-enabling a site restores blocking without rebuilding the snapshot`() {
        assertNull(handler.onFilterRequest("tab1", "https://ads.example/script.js", "https://publisher.example/"))

        disabledSites.remove("publisher.example")

        val match = handler.onFilterRequest("tab1", "https://ads.example/script.js", "https://publisher.example/")
        assertNotNull(match)
        assertEquals(1, blocked.size)
    }

    @Test
    fun `path rule for a disabled site does not block but does for an enabled one`() {
        assertNull(handler.onFilterRequest("tab1", "https://pixel.example/track?id=1", "https://publisher.example/"))

        val match = handler.onFilterRequest("tab2", "https://pixel.example/track?id=1", "https://reader.example/")
        assertEquals("pixel.example", match?.host)
        assertNull(handler.onFilterRequest("tab2", "https://pixel.example/other", "https://reader.example/"))
    }

    @Test
    fun `networkDecision honours the per-site flag directly`() {
        val snapshot = registry.snapshot

        assertNull(snapshot.networkDecision("https://ads.example/script.js", siteEnabled = false))
        assertNotNull(snapshot.networkDecision("https://ads.example/script.js", siteEnabled = true))
    }

    @Test
    fun `a re-published snapshot still respects the per-site switch`() {
        disabledSites += "other.example"
        registry.publish(
            BrowserFilterSnapshot(
                network = listOf(
                    BrowserFilterRule("ads.example", null, false, "Fixture", "||ads.example^", "||ads.example^"),
                ),
            ),
        )

        // publisher.example and other.example remain off; a third site sees the new rules.
        assertNull(handler.onFilterRequest("tab1", "https://ads.example/script.js", "https://publisher.example/"))
        assertNull(handler.onFilterRequest("tab1", "https://ads.example/script.js", "https://other.example/"))
        assertNotNull(handler.onFilterRequest("tab1", "https://ads.example/script.js", "https://newsite.example/"))
        assertEquals(1, blocked.size)
    }
}
