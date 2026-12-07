package com.hyperdm.media.filter

import com.hyperdm.browser.navigation.popup.PopupRequest
import com.hyperdm.browser.navigation.popup.RequestDisposition
import com.hyperdm.browser.navigation.redirect.NavigationAdRuleMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Evaluates the filter engine adapter against the paired synthetic fixtures' URL
 * inventory (hosts and paths from `FixtureHosts` / `FixtureServer`). All URLs are
 * synthetic loopback fixtures — no real URLs, credentials, or signed links.
 */
class FilterEngineAdapterTest {

    private companion object {
        const val PLAYER = "http://player.media.test:54321"
        const val CDN = "http://cdn.media.test:54321"
        const val JUMP = "http://jump.redirect.test:54321"
        const val DELIVERY = "http://files.delivery.test:54321"

        fun request(url: String, disposition: RequestDisposition = RequestDisposition.NEW_TAB): PopupRequest =
            PopupRequest(
                destination = url,
                disposition = disposition,
                tabId = "tab-1",
                documentId = "doc-1",
            )
    }

    private val engine = FilterEngineFactory.createDefault()

    // ------------------------------------------------------------------
    // Contract shape
    // ------------------------------------------------------------------

    @Test
    fun `one instance satisfies both browser matcher contracts`() {
        assertTrue(engine is com.hyperdm.browser.navigation.popup.AdRuleMatcher)
        assertTrue(engine is NavigationAdRuleMatcher)
    }

    @Test
    fun `default factory builds from the synthetic ruleset`() {
        assertTrue(engine.matches(request("$JUMP/ad-landing.html")))
        assertFalse(engine.matches(request("$PLAYER/signin/destination.html")))
    }

    // ------------------------------------------------------------------
    // Rule categories and dispositions
    // ------------------------------------------------------------------

    @Test
    fun `popup rule matches a new-tab request`() {
        assertTrue(engine.matches(request("$JUMP/ad-landing.html", RequestDisposition.NEW_TAB)))
    }

    @Test
    fun `popup rule does not match a same-tab disposition`() {
        val popupOnly = FilterEngineFactory.create(
            FilterRuleParser.parse("popup||popup-only.example.com^/p"),
        )
        assertTrue(popupOnly.matches(request("http://popup-only.example.com/p")))
        assertFalse(
            popupOnly.matches(request("http://popup-only.example.com/p", RequestDisposition.SAME_TAB)),
        )
        assertFalse(popupOnly.matchesNavigationAdRule("http://popup-only.example.com/p"))
    }

    @Test
    fun `document rule matches the same-tab fallback`() {
        assertTrue(engine.matches(request("$JUMP/ad-landing.html", RequestDisposition.SAME_TAB)))
        assertTrue(engine.matches(request("$JUMP/trap.html", RequestDisposition.SAME_TAB)))
    }

    @Test
    fun `document rule drives the navigation matcher for every evaluated hop`() {
        assertTrue(engine.matchesNavigationAdRule("$JUMP/trap.html"))
        assertTrue(engine.matchesNavigationAdRule("$JUMP/ad-landing.html"))
        assertFalse(engine.matchesNavigationAdRule("$JUMP/popup-target.html"))
    }

    @Test
    fun `subresource rule never gates navigation in either contract`() {
        val adResource = "$CDN/ads/fill.js"
        assertTrue(engine.matchesSubresource(adResource))
        assertFalse(engine.matches(request(adResource, RequestDisposition.NEW_TAB)))
        assertFalse(engine.matches(request(adResource, RequestDisposition.SAME_TAB)))
        assertFalse(engine.matchesNavigationAdRule(adResource))
    }

    @Test
    fun `matcher is a pure predicate ignoring tab and document identity`() {
        val anyTab = request("$JUMP/trap.html").copy(tabId = "other-tab", documentId = "other-doc")
        assertTrue(engine.matches(anyTab))
    }

    // ------------------------------------------------------------------
    // Case-insensitivity and wildcards
    // ------------------------------------------------------------------

    @Test
    fun `host and path matching is case-insensitive`() {
        val upper = "HTTP://JUMP.REDIRECT.TEST:54321/AD-LANDING.HTML"
        assertTrue(engine.matches(request(upper)))
        assertTrue(engine.matchesNavigationAdRule(upper))
    }

    @Test
    fun `star wildcard matches any run of path characters`() {
        assertTrue(engine.matches(request("$JUMP/ads/banner.js")))
        assertTrue(engine.matches(request("$JUMP/ads/deep/x.png")))
        assertFalse(engine.matches(request("$JUMP/ads"))) // `^/ads/*` requires the slash
        assertFalse(engine.matches(request("$JUMP/adsx/y")))
    }

    @Test
    fun `separator anchor matches end of string or a separator character`() {
        val engine2 = FilterEngineFactory.create(FilterRuleParser.parse("document||jump.redirect.test^/trap^"))
        assertTrue(engine2.matchesNavigationAdRule("$JUMP/trap"))
        assertTrue(engine2.matchesNavigationAdRule("$JUMP/trap/"))
        assertFalse(engine2.matchesNavigationAdRule("$JUMP/trap.html")) // `.` is not a separator
    }

    @Test
    fun `domain-only rule matches any path on the host but not other hosts`() {
        val domainOnly = FilterEngineFactory.create(FilterRuleParser.parse("document||jump.redirect.test^"))
        assertTrue(domainOnly.matchesNavigationAdRule("$JUMP/anything-here"))
        assertTrue(domainOnly.matchesNavigationAdRule("$JUMP/"))
        assertFalse(domainOnly.matchesNavigationAdRule("http://jump.redirect.test.evil.example/x"))
        assertFalse(domainOnly.matchesNavigationAdRule("http://evil.jump.redirect.test/x"))
    }

    @Test
    fun `host wildcard matches middle labels only`() {
        val wild = FilterEngineFactory.create(FilterRuleParser.parse("popup||ads.*.example.com^"))
        assertTrue(wild.matches(request("http://ads.foo.example.com/x")))
        assertFalse(wild.matches(request("http://ads.example.com/x")))
        assertFalse(wild.matches(request("http://foo.ads.example.com/x")))
    }

    @Test
    fun `query string and fragment are ignored`() {
        assertTrue(engine.matches(request("$JUMP/trap.html?v=2#section")))
        assertTrue(engine.matchesNavigationAdRule("$JUMP/trap.html?utm_source=x"))
    }

    // ------------------------------------------------------------------
    // Non-HTTP(S) and malformed URLs
    // ------------------------------------------------------------------

    @Test
    fun `non-http schemes never match`() {
        assertFalse(engine.matches(request("hyperdm-fake-app://open?from=independent-page")))
        assertFalse(engine.matches(request("javascript:alert(1)")))
        assertFalse(engine.matches(request("mailto:user@example.com")))
        assertFalse(engine.matchesNavigationAdRule("hyperdm-fake-app://open?from=fixture"))
    }

    @Test
    fun `malformed urls never match`() {
        assertFalse(engine.matches(request("http://")))
        assertFalse(engine.matches(request("http://[broken")))
        assertFalse(engine.matches(request("not a url")))
        assertFalse(engine.matchesNavigationAdRule(""))
    }

    // ------------------------------------------------------------------
    // Fixture inventory: no false positives on legitimate flows
    // ------------------------------------------------------------------

    @Test
    fun `player pages and their media are never blocked on either fixture`() {
        val legitimate = listOf(
            "$PLAYER/player-independent.html",
            "$PLAYER/player-ad-dependency.html",
            "$PLAYER/media/clip.mp4",
            "$PLAYER/media/audio.wav",
            "$PLAYER/media/poster.gif",
            "$PLAYER/hls/master.m3u8",
            "$PLAYER/hls/index.m3u8",
            "$PLAYER/hls/seg-0.ts",
            "$PLAYER/hls/seg-7.ts",
            "$CDN/embed-player.html",
            "$CDN/media/clip.mp4",
            "$CDN/hls/master.m3u8",
            "$CDN/hls/seg-2.ts",
            "$DELIVERY/files/landing.html",
            "$DELIVERY/files/clip.mp4",
            "$DELIVERY/media/playlist.m3u8",
            "$DELIVERY/media/seg-0.ts",
        )
        for (url in legitimate) {
            assertFalse("popup should not match $url", engine.matches(request(url)))
            assertFalse("same-tab should not match $url", engine.matches(request(url, RequestDisposition.SAME_TAB)))
            assertFalse("navigation should not match $url", engine.matchesNavigationAdRule(url))
            assertFalse("subresource should not match $url", engine.matchesSubresource(url))
        }
    }

    @Test
    fun `legitimate sign-in flows are never blocked`() {
        val signIn = listOf(
            "$PLAYER/signin.html",
            "$PLAYER/signin/destination.html",
            "$PLAYER/signin/submit",
            "$PLAYER/player-independent.html#same-site",
        )
        for (url in signIn) {
            assertFalse("new-tab sign-in should not match $url", engine.matches(request(url)))
            assertFalse("same-tab sign-in should not match $url", engine.matches(request(url, RequestDisposition.SAME_TAB)))
            assertFalse("navigation should not match $url", engine.matchesNavigationAdRule(url))
        }
    }

    @Test
    fun `unmatched popup target and trusted controls are never blocked`() {
        val trusted = listOf(
            "$JUMP/popup-target.html", // deliberate negative: unmatched by design
            "$PLAYER/player-independent.html#same-site",
            "$DELIVERY/files/landing.html",
            "$JUMP/redirector?to=$DELIVERY/files/landing.html", // allowed redirector hop
            "$DELIVERY/media/playlist.m3u8",
        )
        for (url in trusted) {
            assertFalse("new-tab should not match $url", engine.matches(request(url)))
            assertFalse("same-tab should not match $url", engine.matches(request(url, RequestDisposition.SAME_TAB)))
            assertFalse("navigation should not match $url", engine.matchesNavigationAdRule(url))
        }
    }

    @Test
    fun `same path on an unrelated host is not blocked`() {
        assertFalse(engine.matches(request("http://trap.html/whatever")))
        assertFalse(engine.matches(request("http://jump.redirect.test.evil/trap.html")))
        assertFalse(engine.matchesNavigationAdRule("http://files.delivery.test/trap.html"))
    }
}
