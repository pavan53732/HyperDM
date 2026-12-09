package com.hyperdm.browser.geckoview

import com.hyperdm.browser.navigation.popup.ActivationId
import com.hyperdm.browser.navigation.popup.ActivationKind
import com.hyperdm.browser.navigation.popup.ActivationTarget
import com.hyperdm.browser.navigation.popup.AdRuleMatcher
import com.hyperdm.browser.navigation.popup.ApprovalTimeout
import com.hyperdm.browser.navigation.popup.BlockReason
import com.hyperdm.browser.navigation.popup.BlockRecorder
import com.hyperdm.browser.navigation.popup.PopupRequest
import com.hyperdm.browser.navigation.popup.PopupTabContext
import com.hyperdm.browser.navigation.popup.ProtectionEntry
import com.hyperdm.browser.navigation.popup.UserActivation
import com.hyperdm.browser.navigation.redirect.NavigationAdRuleMatcher
import com.hyperdm.browser.navigation.redirect.BlockReason as RedirectBlockReason
import com.hyperdm.browser.protection.BlockReason as ProtectionBlockReason
import com.hyperdm.browser.protection.TabProtectionController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Adapter tests: popup/redirect decisions mapped onto the Gecko-neutral hook surface,
 * with the protection controller as the user-facing state sink.
 */
class LiveNavigationPolicyHooksTest {

    private class FakeContext(
        override val tabId: String = "tab-1",
        var documentId: String = "doc-1",
        override var sourceOrigin: String? = "https://player.media.test",
    ) : PopupTabContext {

        override val currentDocumentId: String get() = documentId

        private val listeners = mutableListOf<(String, String) -> Unit>()

        override fun onDocumentChange(listener: (String, String) -> Unit) {
            listeners += listener
        }

        fun commit(newDocumentId: String) {
            val old = documentId
            documentId = newDocumentId
            listeners.toList().forEach { it(old, newDocumentId) }
        }
    }

    private class FakeAdRules(var match: Boolean = false) : AdRuleMatcher {
        override fun matches(request: PopupRequest): Boolean = match
    }

    private class RecordingRecorder : BlockRecorder {
        val entries = mutableListOf<ProtectionEntry>()
        override fun record(entry: ProtectionEntry) {
            entries += entry
        }
    }

    private var now = 1_000L
    private val context = FakeContext()
    private val adRules = FakeAdRules()
    private val recorder = RecordingRecorder()
    private val protection = TabProtectionController("tab-1", { now })

    private fun hooks(navAdBlocked: Set<String> = emptySet()): LiveNavigationPolicyHooks =
        LiveNavigationPolicyHooks(
            context = context,
            protection = protection,
            adRules = adRules,
            navigationAdRules = NavigationAdRuleMatcher { it in navAdBlocked },
            timeout = ApprovalTimeout(),
            recorder = recorder,
            clock = { now },
        )

    private fun activation(
        target: ActivationTarget = ActivationTarget.Other,
        id: String = "act-1",
    ) = UserActivation(ActivationKind.TAP, target, ActivationId(id))

    private fun linkActivation(href: String, id: String = "act-link") =
        UserActivation(ActivationKind.TAP, ActivationTarget.Link(href), ActivationId(id))

    // ------------------------------------------------------------------ popup decisions

    @Test
    fun `no-input popup is silently blocked and recorded`() {
        val hooks = hooks()

        assertEquals(
            NewSessionAction.DENY,
            hooks.onNewSession(NewSessionRequest("https://pop.example/x")),
        )

        val entry = recorder.entries.single()
        assertEquals(BlockReason.NO_INPUT, entry.reason)
        assertEquals("pop.example", entry.destinationHost)
        assertTrue(protection.snapshot().pendingApprovals.isEmpty())
        assertTrue(protection.snapshot().notices.isEmpty())
    }

    @Test
    fun `trusted visible-link activation to the same destination is allowed`() {
        val hooks = hooks()
        hooks.recordActivation(linkActivation("https://pop.example/x"))

        assertEquals(
            NewSessionAction.ALLOW,
            hooks.onNewSession(NewSessionRequest("https://pop.example/x")),
        )
        assertTrue(recorder.entries.isEmpty())
    }

    @Test
    fun `denied popup followed by a same-tab script fallback is blocked as a popup fallback`() {
        val hooks = hooks()
        hooks.recordActivation(activation(ActivationTarget.PlayControl, id = "act-play"))

        assertEquals(
            NewSessionAction.DENY,
            hooks.onNewSession(NewSessionRequest("https://pop.example/x")),
        )

        val fallback = hooks.onLoadRequest(
            NavigationRequest(url = "https://pop.example/x", hasUserGesture = true),
        )

        assertEquals(NavigationAction.DENY, fallback)
        assertEquals(RedirectBlockReason.POPUP_FALLBACK, hooks.lastBlockReason.value)
    }

    @Test
    fun `recognized sign-in flow is allowed`() {
        val hooks = hooks()
        hooks.recordActivation(activation(ActivationTarget.SignInControl, id = "act-signin"))

        assertEquals(
            NewSessionAction.ALLOW,
            hooks.onNewSession(NewSessionRequest("https://id.example/signin")),
        )
        assertTrue(recorder.entries.isEmpty())
    }

    @Test
    fun `ad-rule popup gets no approval chip and a deliberately activated visible ad link gets the quiet notice`() {
        adRules.match = true
        val hooks = hooks()

        // No trusted input: silent, no chip, no notice.
        assertEquals(
            NewSessionAction.DENY,
            hooks.onNewSession(NewSessionRequest("https://ads.example/x")),
        )
        assertTrue(protection.snapshot().pendingApprovals.isEmpty())
        assertTrue(protection.snapshot().notices.isEmpty())

        // Deliberately activated visible link listed by the ad rules: still blocked, but
        // the quiet notice (with one-time Proceed) is shown instead of an approval chip.
        hooks.recordActivation(linkActivation("https://ads.example/x", id = "act-2"))
        assertEquals(
            NewSessionAction.DENY,
            hooks.onNewSession(NewSessionRequest("https://ads.example/x")),
        )

        assertTrue(protection.snapshot().pendingApprovals.isEmpty())
        val notice = protection.snapshot().notices.values.single()
        assertEquals("https://ads.example/x", notice.destinationUrl)
        assertEquals("ads.example", notice.destinationHost)
    }

    // ------------------------------------------------------------------ invalidation

    @Test
    fun `document change invalidates pending popup and handoff approvals`() {
        val hooks = hooks()
        hooks.recordActivation(activation())

        assertEquals(
            NewSessionAction.DENY,
            hooks.onNewSession(NewSessionRequest("https://pop.example/x")),
        )
        assertNotNull(hooks.popupApproval.value)
        assertEquals(1, protection.snapshot().pendingApprovals.size)

        assertEquals(
            NavigationAction.DENY,
            hooks.onLoadRequest(
                NavigationRequest(
                    url = "https://files.delivery.test/clip.mp4",
                    hasUserGesture = true,
                    triggerUri = "https://player.media.test/",
                ),
            ),
        )
        assertNotNull(hooks.pendingHandoff.value)
        assertEquals(2, protection.snapshot().pendingApprovals.size)

        context.commit("doc-2")

        assertNull(hooks.popupApproval.value)
        assertNull(hooks.pendingHandoff.value)
        assertTrue(protection.snapshot().pendingApprovals.isEmpty())
        assertTrue(protection.snapshot().notices.isEmpty())
    }

    // ------------------------------------------------------------------ redirect hops

    @Test
    fun `redirect hops after an allowed navigation pass but ad-rule and non-http hops are denied`() {
        val hooks = hooks(navAdBlocked = setOf("https://ads.example/pop"))

        assertEquals(
            NavigationAction.ALLOW,
            hooks.onLoadRequest(
                NavigationRequest("https://player.media.test/video", hasUserGesture = true),
            ),
        )
        assertEquals(
            NavigationAction.ALLOW,
            hooks.onLoadRequest(
                NavigationRequest(
                    url = "https://jump.redirect.test/short",
                    isRedirect = true,
                    triggerUri = "https://player.media.test/video",
                ),
            ),
        )

        assertEquals(
            NavigationAction.DENY,
            hooks.onLoadRequest(
                NavigationRequest(
                    url = "https://ads.example/pop",
                    isRedirect = true,
                    triggerUri = "https://jump.redirect.test/short",
                ),
            ),
        )
        assertEquals(RedirectBlockReason.AD_RULE, hooks.lastBlockReason.value)

        assertEquals(
            NavigationAction.DENY,
            hooks.onLoadRequest(
                NavigationRequest(
                    url = "javascript:window.location='https://evil.example'",
                    isRedirect = true,
                    triggerUri = "https://jump.redirect.test/short",
                ),
            ),
        )
        assertEquals(RedirectBlockReason.NON_HTTP_SCHEME, hooks.lastBlockReason.value)
    }

    // ------------------------------------------------------------------ external launch

    @Test
    fun `external responses route to the launch policy and never auto-launch`() {
        val hooks = hooks()
        val intent = "intent://app.example/#Intent;package=com.example;end"

        // Page-triggered without trusted input: blocked, nothing pending.
        hooks.onExternalResponse(ExternalResponseRequest(url = intent, requestExternalApp = true))
        assertNull(hooks.pendingExternalLaunch.value)
        assertEquals(
            ProtectionBlockReason.EXTERNAL_APP_LAUNCH,
            protection.snapshot().recentBlocks.first().reason,
        )

        // User-initiated: requires explicit confirmation, still nothing launched here.
        hooks.recordActivation(activation(id = "act-1"))
        hooks.onExternalResponse(ExternalResponseRequest(url = intent, requestExternalApp = true))
        assertNotNull(hooks.pendingExternalLaunch.value)
        assertEquals(intent, hooks.confirmExternalLaunch())
        assertNull(hooks.pendingExternalLaunch.value)
    }
}
