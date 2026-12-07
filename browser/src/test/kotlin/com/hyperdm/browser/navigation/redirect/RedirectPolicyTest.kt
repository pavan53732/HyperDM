package com.hyperdm.browser.navigation.redirect

import com.hyperdm.browser.navigation.redirect.BlockReason.AD_RULE
import com.hyperdm.browser.navigation.redirect.BlockReason.DESTINATION_DENIED
import com.hyperdm.browser.navigation.redirect.BlockReason.EXTERNAL_APP
import com.hyperdm.browser.navigation.redirect.BlockReason.NON_HTTP_SCHEME
import com.hyperdm.browser.navigation.redirect.BlockReason.POPUP_FALLBACK
import com.hyperdm.browser.navigation.redirect.BlockReason.UNTRUSTED_CROSS_SITE
import com.hyperdm.browser.navigation.redirect.NavigationTrigger.SCRIPT
import com.hyperdm.browser.navigation.redirect.NavigationTrigger.SIGN_IN
import com.hyperdm.browser.navigation.redirect.NavigationTrigger.TRUSTED_ACTIVATION
import com.hyperdm.browser.navigation.redirect.RedirectOutcome.Allow
import com.hyperdm.browser.navigation.redirect.RedirectOutcome.ApprovalPending
import com.hyperdm.browser.navigation.redirect.RedirectOutcome.Block
import com.hyperdm.browser.navigation.redirect.RedirectOutcome.OfferApproval
import com.hyperdm.browser.navigation.redirect.RedirectOutcome.RequireConfirmation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Assignment 7 redirect-policy tests. The fixture authorities mirror the cross-site device
 * fixture setup: `player.media.test`/`cdn.media.test` share the `media.test` site,
 * `jump.redirect.test` and `files.delivery.test` are separate sites.
 */
class RedirectPolicyTest {

    private fun nav(
        url: String,
        source: String = "https://player.media.test/",
        trigger: NavigationTrigger = SCRIPT,
        documentId: String = "doc-1",
        activationId: String? = null,
        isRedirect: Boolean = false,
        isPopupFallback: Boolean = false,
    ) = NavigationRequest(
        url = url,
        sourceUrl = source,
        trigger = trigger,
        documentId = documentId,
        activationId = activationId,
        isRedirect = isRedirect,
        isPopupFallback = isPopupFallback,
    )

    private fun adPolicy(vararg blocked: String): RedirectPolicy = RedirectPolicy(
        adRuleMatcher = NavigationAdRuleMatcher { url -> url in blocked },
    )

    // ------------------------------------------------------------------ allowed redirect chains

    @Test
    fun `once a navigation is allowed ordinary redirect hops pass including cross-site shortlinks tracking and sign-in hops`() {
        val policy = RedirectPolicy()
        val activation = "act-1"

        assertEquals(Allow, policy.evaluate(nav("https://player.media.test/video", trigger = TRUSTED_ACTIVATION, activationId = activation)))

        // Shortlink chain crosses sites, then a tracking redirect, then the media host.
        assertEquals(
            Allow,
            policy.evaluate(
                nav("https://jump.redirect.test/short", source = "https://player.media.test/video", trigger = SCRIPT, activationId = activation, isRedirect = true),
            ),
        )
        assertEquals(
            Allow,
            policy.evaluate(
                nav("https://jump.redirect.test/track", source = "https://jump.redirect.test/short", trigger = SCRIPT, activationId = activation, isRedirect = true),
            ),
        )
        assertEquals(
            Allow,
            policy.evaluate(
                nav("https://files.delivery.test/media.mp4", source = "https://jump.redirect.test/track", trigger = SCRIPT, activationId = activation, isRedirect = true),
            ),
        )
    }

    @Test
    fun `a sign-in hop after an allowed navigation passes`() {
        val policy = RedirectPolicy()
        val activation = "act-1"
        assertEquals(Allow, policy.evaluate(nav("https://player.media.test/", trigger = TRUSTED_ACTIVATION, activationId = activation)))
        assertEquals(
            Allow,
            policy.evaluate(
                nav("https://id.example/signin", source = "https://player.media.test/", trigger = SCRIPT, activationId = activation, isRedirect = true),
            ),
        )
    }

    // ------------------------------------------------------------------ ad-rule hop block

    @Test
    fun `a redirect hop matching a navigation ad rule is blocked`() {
        val policy = adPolicy("https://ads.example/pop")
        val activation = "act-1"
        assertEquals(Allow, policy.evaluate(nav("https://player.media.test/video", trigger = TRUSTED_ACTIVATION, activationId = activation)))

        val outcome = policy.evaluate(
            nav("https://ads.example/pop", source = "https://player.media.test/video", trigger = SCRIPT, activationId = activation, isRedirect = true),
        )
        assertEquals(Block(AD_RULE, "https://ads.example/pop"), outcome)
    }

    @Test
    fun `ad rules gate initial navigations too even after trusted input`() {
        val policy = adPolicy("https://ads.example/direct")
        val outcome = policy.evaluate(nav("https://ads.example/direct", trigger = TRUSTED_ACTIVATION, activationId = "act-1"))
        assertEquals(Block(AD_RULE, "https://ads.example/direct"), outcome)
    }

    // ------------------------------------------------------------------ external-app scheme block

    @Test
    fun `a redirect hop to an app launch scheme is blocked`() {
        val policy = RedirectPolicy()
        val activation = "act-1"
        assertEquals(Allow, policy.evaluate(nav("https://player.media.test/video", trigger = TRUSTED_ACTIVATION, activationId = activation)))

        val intentOutcome = policy.evaluate(
            nav("intent://split.example/#Intent;scheme=https;package=com.example;end", source = "https://player.media.test/video", trigger = SCRIPT, activationId = activation, isRedirect = true),
        )
        assertEquals(Block(EXTERNAL_APP, "intent://split.example/#Intent;scheme=https;package=com.example;end"), intentOutcome)

        val telOutcome = policy.evaluate(
            nav("tel:+15551234567", source = "https://player.media.test/video", trigger = SCRIPT, activationId = activation, isRedirect = true),
        )
        assertEquals(Block(EXTERNAL_APP, "tel:+15551234567"), telOutcome)

        val jsOutcome = policy.evaluate(
            nav("javascript:window.location='https://evil.example'", source = "https://player.media.test/video", trigger = SCRIPT, activationId = activation, isRedirect = true),
        )
        assertEquals(Block(NON_HTTP_SCHEME, "javascript:window.location='https://evil.example'"), jsOutcome)
    }

    // ------------------------------------------------------------------ fallback to denied popup

    @Test
    fun `script fallback to a popup destination denied for the same document and activation is blocked`() {
        val policy = RedirectPolicy()
        policy.recordPopupDenied("doc-1", "act-1", "https://pop.example/window")

        val outcome = policy.evaluate(
            nav("https://pop.example/window", trigger = SCRIPT, documentId = "doc-1", activationId = "act-1", isPopupFallback = true),
        )
        assertEquals(Block(POPUP_FALLBACK, "https://pop.example/window"), outcome)
    }

    @Test
    fun `fallback to a denied popup is blocked whether or not an ad rule also matched`() {
        val policy = adPolicy("https://pop.example/window")
        policy.recordPopupDenied("doc-1", "act-1", "https://pop.example/window")

        val outcome = policy.evaluate(
            nav("https://pop.example/window", trigger = SCRIPT, documentId = "doc-1", activationId = "act-1", isPopupFallback = true),
        )
        assertEquals(Block(AD_RULE, "https://pop.example/window"), outcome)
    }

    @Test
    fun `an independently trusted action on a matching visible link stays eligible under a fresh activation`() {
        val policy = RedirectPolicy()
        policy.recordPopupDenied("doc-1", "act-1", "https://pop.example/window")

        // The denied popup's own activation cannot use the fallback or a re-triggered link.
        val sameActivation = policy.evaluate(
            nav("https://pop.example/window", trigger = TRUSTED_ACTIVATION, documentId = "doc-1", activationId = "act-1"),
        )
        assertEquals(Block(DESTINATION_DENIED, "https://pop.example/window"), sameActivation)

        // A fresh, independently trusted activation on the matching visible link is eligible.
        assertEquals(
            Allow,
            policy.evaluate(
                nav("https://pop.example/window", trigger = TRUSTED_ACTIVATION, documentId = "doc-1", activationId = "act-2"),
            ),
        )
    }

    @Test
    fun `a fallback to a destination that was never denied is not blocked by the popup rule`() {
        val policy = RedirectPolicy()
        val outcome = policy.evaluate(
            nav("https://other.example/x", trigger = SCRIPT, documentId = "doc-1", activationId = "act-1", isPopupFallback = true),
        )
        assertEquals(OfferApproval("https://other.example/x"), outcome)
    }

    // ------------------------------------------------------------------ trusted same-tab hand-off

    @Test
    fun `non-ad cross-site script navigation offers one approval then opens in the current tab`() {
        val policy = RedirectPolicy()
        val request = nav("https://files.delivery.test/clip.mp4", trigger = SCRIPT, documentId = "doc-1", activationId = "act-1")

        assertEquals(OfferApproval("https://files.delivery.test/clip.mp4"), policy.evaluate(request))

        // Repeat requests from the same activation are coalesced into one pending approval.
        assertEquals(ApprovalPending, policy.evaluate(request))

        assertTrue(policy.approveHandoff(request))
        assertEquals(Allow, policy.evaluate(request))
    }

    @Test
    fun `approval applies only to the displayed destination and does not spill to other destinations`() {
        val policy = RedirectPolicy()
        val approved = nav("https://files.delivery.test/clip.mp4", trigger = SCRIPT, documentId = "doc-1", activationId = "act-1")
        assertEquals(OfferApproval("https://files.delivery.test/clip.mp4"), policy.evaluate(approved))
        assertTrue(policy.approveHandoff(approved))

        val other = nav("https://other.example/y", trigger = SCRIPT, documentId = "doc-1", activationId = "act-1")
        // Approving the first destination did not grant the second: before `other` is even
        // evaluated, no approval is pending for it.
        assertFalse(policy.approveHandoff(other))
        assertEquals(OfferApproval("https://other.example/y"), policy.evaluate(other))
        assertTrue(policy.approveHandoff(other))
    }

    @Test
    fun `a fresh trusted action makes the same hand-off eligible again under a new activation`() {
        val policy = RedirectPolicy()
        val first = nav("https://files.delivery.test/clip.mp4", trigger = SCRIPT, documentId = "doc-1", activationId = "act-1")
        assertEquals(OfferApproval("https://files.delivery.test/clip.mp4"), policy.evaluate(first))

        val second = nav("https://files.delivery.test/clip.mp4", trigger = SCRIPT, documentId = "doc-1", activationId = "act-2")
        assertEquals(OfferApproval("https://files.delivery.test/clip.mp4"), policy.evaluate(second))
        assertTrue(policy.approveHandoff(second))
        assertEquals(Allow, policy.evaluate(second))
    }

    @Test
    fun `document change invalidates pending and granted approvals`() {
        val policy = RedirectPolicy()
        val request = nav("https://files.delivery.test/clip.mp4", trigger = SCRIPT, documentId = "doc-1", activationId = "act-1")
        assertEquals(OfferApproval("https://files.delivery.test/clip.mp4"), policy.evaluate(request))
        assertTrue(policy.approveHandoff(request))
        assertEquals(Allow, policy.evaluate(request))

        policy.onDocumentChanged("doc-1")

        // The grant is gone: the request needs a fresh offer and approval.
        assertEquals(OfferApproval("https://files.delivery.test/clip.mp4"), policy.evaluate(request))
        assertTrue(policy.approveHandoff(request))
        assertEquals(Allow, policy.evaluate(request))
    }

    @Test
    fun `script cross-site navigation without any trusted activation is blocked and stays silent`() {
        val policy = RedirectPolicy()
        val outcome = policy.evaluate(nav("https://files.delivery.test/clip.mp4", trigger = SCRIPT, documentId = "doc-1", activationId = null))
        assertEquals(Block(UNTRUSTED_CROSS_SITE, "https://files.delivery.test/clip.mp4"), outcome)
    }

    @Test
    fun `trusted activation and recognized sign-in allow initial cross-site navigation without approval`() {
        val policy = RedirectPolicy()
        assertEquals(Allow, policy.evaluate(nav("https://files.delivery.test/a", trigger = TRUSTED_ACTIVATION, activationId = "act-1")))
        assertEquals(Allow, policy.evaluate(nav("https://id.example/signin", trigger = SIGN_IN, documentId = "doc-1")))
    }

    @Test
    fun `ordinary same-site script navigation is allowed without approval`() {
        val policy = RedirectPolicy()
        assertEquals(
            Allow,
            policy.evaluate(
                nav("https://cdn.media.test/embed", source = "https://player.media.test/", trigger = SCRIPT, documentId = "doc-1", activationId = "act-1"),
            ),
        )
    }

    // ------------------------------------------------------------------ denied destinations

    @Test
    fun `a redirect hop reaching a destination already denied for the same activation is blocked`() {
        val policy = RedirectPolicy()
        val activation = "act-1"
        policy.recordInitialDenial(activation, "https://denied.example/checkout")

        val outcome = policy.evaluate(
            nav("https://denied.example/checkout", source = "https://player.media.test/video", trigger = SCRIPT, activationId = activation, isRedirect = true),
        )
        assertEquals(Block(DESTINATION_DENIED, "https://denied.example/checkout"), outcome)
    }

    @Test
    fun `denied destination comparison is normalized for scheme case host case and fragment`() {
        val policy = RedirectPolicy()
        val activation = "act-1"
        policy.recordInitialDenial(activation, "HTTPS://Denied.Example/checkout#section")

        val outcome = policy.evaluate(
            nav("https://denied.example/checkout", source = "https://player.media.test/video", trigger = SCRIPT, activationId = activation, isRedirect = true),
        )
        assertEquals(Block(DESTINATION_DENIED, "https://denied.example/checkout"), outcome)
    }

    // ------------------------------------------------------------------ external-app launches

    @Test
    fun `page-triggered external launches without trusted input are blocked`() {
        val policy = RedirectPolicy()
        val outcome = policy.evaluateExternalLaunch(
            nav("intent://app.example/#Intent;package=com.example;end", trigger = SCRIPT, documentId = "doc-1", activationId = "act-1"),
        )
        assertEquals(Block(EXTERNAL_APP, "intent://app.example/#Intent;package=com.example;end"), outcome)
    }

    @Test
    fun `user-initiated external handoff requires explicit confirmation`() {
        val policy = RedirectPolicy()
        val outcome = policy.evaluateExternalLaunch(
            nav("intent://app.example/#Intent;package=com.example;end", trigger = TRUSTED_ACTIVATION, documentId = "doc-1", activationId = "act-1"),
        )
        assertEquals(RequireConfirmation("intent://app.example/#Intent;package=com.example;end"), outcome)
    }

    @Test
    fun `external launches linked to blocked ads or popup fallbacks are blocked even for user-initiated requests`() {
        val policy = RedirectPolicy()
        val request = nav("intent://app.example/#Intent;package=com.example;end", trigger = TRUSTED_ACTIVATION, documentId = "doc-1", activationId = "act-1")
        assertEquals(Block(EXTERNAL_APP, request.url), policy.evaluateExternalLaunch(request, linkedToBlockedContent = true))
    }

    @Test
    fun `external launches to destinations denied for the activation are blocked`() {
        val policy = RedirectPolicy()
        val activation = "act-1"
        policy.recordInitialDenial(activation, "intent://app.example/#Intent;package=com.example;end")
        val request = nav("intent://app.example/#Intent;package=com.example;end", trigger = TRUSTED_ACTIVATION, documentId = "doc-1", activationId = activation)
        assertEquals(Block(EXTERNAL_APP, request.url), policy.evaluateExternalLaunch(request))
    }

    // ------------------------------------------------------------------ safeguards survive approval

    @Test
    fun `scheme ad and denied-destination safeguards stay active after a one-time approval`() {
        val policy = adPolicy("https://ads.example/pop")
        val document = "doc-1"
        val activation = "act-1"

        val handoff = nav("https://files.delivery.test/clip.mp4", trigger = SCRIPT, documentId = document, activationId = activation)
        assertEquals(OfferApproval("https://files.delivery.test/clip.mp4"), policy.evaluate(handoff))
        assertTrue(policy.approveHandoff(handoff))
        assertEquals(Allow, policy.evaluate(handoff))

        // App-launch scheme hop after approval is still blocked.
        assertEquals(
            Block(EXTERNAL_APP, "intent://app.example/#Intent;package=com.example;end"),
            policy.evaluate(
                nav("intent://app.example/#Intent;package=com.example;end", source = "https://files.delivery.test/clip.mp4", trigger = SCRIPT, documentId = document, activationId = activation, isRedirect = true),
            ),
        )

        // Ad-rule hop after approval is still blocked.
        assertEquals(
            Block(AD_RULE, "https://ads.example/pop"),
            policy.evaluate(
                nav("https://ads.example/pop", source = "https://files.delivery.test/clip.mp4", trigger = SCRIPT, documentId = document, activationId = activation, isRedirect = true),
            ),
        )

        // External launch after approval is still gated.
        assertEquals(
            Block(EXTERNAL_APP, "intent://app.example/#Intent;package=com.example;end"),
            policy.evaluateExternalLaunch(
                nav("intent://app.example/#Intent;package=com.example;end", trigger = SCRIPT, documentId = document, activationId = activation),
            ),
        )

        // A destination denied for the same activation stays blocked on redirect.
        policy.recordInitialDenial(activation, "https://denied.example/checkout")
        assertEquals(
            Block(DESTINATION_DENIED, "https://denied.example/checkout"),
            policy.evaluate(
                nav("https://denied.example/checkout", source = "https://files.delivery.test/clip.mp4", trigger = SCRIPT, documentId = document, activationId = activation, isRedirect = true),
            ),
        )
    }
}
