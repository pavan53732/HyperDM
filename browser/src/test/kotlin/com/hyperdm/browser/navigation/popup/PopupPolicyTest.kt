package com.hyperdm.browser.navigation.popup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PopupPolicyTest {

    private class FakeContext(initialDocumentId: String = "doc-1") : PopupTabContext {
        var documentId: String = initialDocumentId
        override val tabId: String = "tab-1"
        override val currentDocumentId: String get() = documentId
        override val sourceOrigin: String? = null
        private val listeners = mutableListOf<(String, String) -> Unit>()

        override fun onDocumentChange(listener: (String, String) -> Unit) {
            listeners += listener
        }

        fun commit(newDocumentId: String) {
            val old = documentId
            documentId = newDocumentId
            listeners.forEach { it(old, newDocumentId) }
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

    private val context = FakeContext()
    private val adRules = FakeAdRules()
    private val recorder = RecordingRecorder()
    private var now = 1_000L
    private lateinit var policy: PopupPolicy

    private fun newPolicy() {
        policy = PopupPolicy(
            context = context,
            adRules = adRules,
            recorder = recorder,
            clock = { now },
        )
    }

    private fun request(
        destination: String = "https://example.com/new",
        disposition: RequestDisposition = RequestDisposition.NEW_TAB,
        documentId: String = context.documentId,
    ) = PopupRequest(destination, disposition, context.tabId, documentId)

    private fun activation(
        kind: ActivationKind = ActivationKind.TAP,
        target: ActivationTarget = ActivationTarget.Other,
        id: String = "act-1",
    ) = UserActivation(kind, target, ActivationId(id))

    private val tapOnLink = activation(target = ActivationTarget.Link("https://example.com/new"))
    private val keyboardOnLink = activation(ActivationKind.KEYBOARD, ActivationTarget.Link("https://example.com/new"), "act-kb")
    private val accessibilityOnLink = activation(ActivationKind.ACCESSIBILITY, ActivationTarget.Link("https://example.com/new"), "act-acc")
    private val script = UserActivation()
    private val playTap = activation(target = ActivationTarget.PlayControl, id = "act-play")
    private val signIn = activation(target = ActivationTarget.SignInControl, id = "act-signin")

    // ------------------------------------------------------------- trusted vs script activation

    @Test
    fun `trusted tap on a matching visible link opens a new tab`() {
        newPolicy()
        assertEquals(PopupDecision.ALLOW_NEW_TAB, policy.decide(request(), tapOnLink))
        assertNull(policy.pendingApproval())
        assertTrue(recorder.entries.isEmpty())
    }

    @Test
    fun `saved popup exception allows a new-tab popup before unsolicited blocking`() {
        policy = PopupPolicy(
            context = context,
            adRules = adRules,
            recorder = recorder,
            clock = { now },
            popupExceptionAllowed = { source, destination ->
                source == "example.com" && destination == "https://cdn.example.net/popup"
            },
        )
        val request = request(destination = "https://cdn.example.net/popup")
            .copy(sourceSite = "example.com")

        // No trusted activation at all, yet the user's saved exception allows it.
        assertEquals(PopupDecision.ALLOW_NEW_TAB, policy.decide(request, script))
        assertTrue(recorder.entries.isEmpty())
    }

    @Test
    fun `saved popup exception does not authorize a same-tab fallback`() {
        policy = PopupPolicy(
            context = context,
            adRules = adRules,
            recorder = recorder,
            clock = { now },
            popupExceptionAllowed = { _, _ -> true },
        )
        val fallback = request(disposition = RequestDisposition.SAME_TAB)
            .copy(sourceSite = "example.com")

        // A same-tab fallback is an ordinary navigation, judged by the redirect policy.
        assertEquals(PopupDecision.SILENT_BLOCK, policy.decide(fallback, script))
    }

    @Test
    fun `saved popup exception needs a known source site`() {
        policy = PopupPolicy(
            context = context,
            adRules = adRules,
            recorder = recorder,
            clock = { now },
            popupExceptionAllowed = { _, _ -> true },
        )

        assertEquals(PopupDecision.SILENT_BLOCK, policy.decide(request(), script))
    }

    @Test
    fun `keyboard and accessibility activation of a matching visible link also open`() {
        newPolicy()
        assertEquals(PopupDecision.ALLOW_NEW_TAB, policy.decide(request(), keyboardOnLink))
        assertEquals(PopupDecision.ALLOW_NEW_TAB, policy.decide(request(), accessibilityOnLink))
    }

    @Test
    fun `script request without trusted input is silently blocked and recorded`() {
        newPolicy()
        assertEquals(PopupDecision.SILENT_BLOCK, policy.decide(request(), script))
        assertNull(policy.pendingApproval())
        assertNull(policy.pendingAdNotice())

        val entry = recorder.entries.single()
        assertEquals(BlockReason.NO_INPUT, entry.reason)
        assertEquals("example.com", entry.destinationHost)
        assertEquals("tab-1", entry.tabId)
        assertEquals("doc-1", entry.documentId)
    }

    @Test
    fun `a trusted tap on a visible link that is not visible does not authorize`() {
        newPolicy()
        val hidden = activation(target = ActivationTarget.Link("https://example.com/new", visible = false))
        assertEquals(PopupDecision.BLOCK_SHOW_APPROVAL, policy.decide(request(), hidden))
    }

    @Test
    fun `a trusted tap on a visible link that does not match the destination does not authorize`() {
        newPolicy()
        val otherLink = activation(target = ActivationTarget.Link("https://example.com/elsewhere"))
        assertEquals(PopupDecision.BLOCK_SHOW_APPROVAL, policy.decide(request(), otherLink))
    }

    // ------------------------------------------------------------- trusted Play tap

    @Test
    fun `a trusted play tap does not authorize popups`() {
        newPolicy()
        assertEquals(PopupDecision.SILENT_BLOCK, policy.decide(request(), playTap))
        assertNull(policy.pendingApproval())
        assertNull(policy.pendingAdNotice())
        assertEquals(BlockReason.PLAY_TRIGGERED, recorder.entries.single().reason)
    }

    // ------------------------------------------------------------- non-HTTP(S) schemes

    @Test
    fun `non-http schemes never receive an approval chip`() {
        newPolicy()
        val app = request(destination = "intent://app.example.com/#Intent;scheme=https;end")
        val javascript = request(destination = "javascript:void(0)")
        val mailto = request(destination = "mailto:user@example.com")

        assertEquals(PopupDecision.SILENT_BLOCK, policy.decide(app, activation()))
        assertEquals(PopupDecision.SILENT_BLOCK, policy.decide(javascript, activation()))
        assertEquals(PopupDecision.SILENT_BLOCK, policy.decide(mailto, activation()))
        assertNull(policy.pendingApproval())
        assertEquals(3, recorder.entries.count { it.reason == BlockReason.NON_HTTP_SCHEME })
    }

    // ------------------------------------------------------------- ad-rule silent block

    @Test
    fun `ad rule match without visible-link activation is silent and recorded`() {
        newPolicy()
        adRules.match = true
        assertEquals(PopupDecision.SILENT_BLOCK, policy.decide(request(), script))
        assertNull(policy.pendingAdNotice())
        assertNull(policy.pendingApproval())
        assertEquals(BlockReason.AD_RULE, recorder.entries.single().reason)
    }

    @Test
    fun `ad rule match from a play tap receives no ad-rule override`() {
        newPolicy()
        adRules.match = true
        assertEquals(PopupDecision.SILENT_BLOCK, policy.decide(request(), playTap))
        assertNull(policy.pendingAdNotice())
        assertEquals(BlockReason.AD_RULE, recorder.entries.single().reason)
    }

    @Test
    fun `ad-listed deliberately activated visible link shows a quiet notice and one-time proceed`() {
        newPolicy()
        adRules.match = true
        assertEquals(PopupDecision.SILENT_BLOCK, policy.decide(request(), tapOnLink))

        val notice = policy.pendingAdNotice()
        assertNotNull(notice)
        assertEquals("https://example.com/new", notice!!.destination)
        assertEquals("example.com", notice.destinationHost)
        assertEquals(RequestDisposition.NEW_TAB, notice.disposition)

        assertEquals(RequestDisposition.NEW_TAB, policy.proceedAdNotice())
        assertNull(policy.pendingAdNotice())
        assertNull(policy.proceedAdNotice())
    }

    // ------------------------------------------------------------- sign-in allowance

    @Test
    fun `recognized user-initiated sign-in flow is allowed directly`() {
        newPolicy()
        assertEquals(PopupDecision.ALLOW_SIGNIN, policy.decide(request(), signIn))
        assertNull(policy.pendingApproval())
        assertTrue(recorder.entries.isEmpty())
    }

    @Test
    fun `sign-in without trusted input is not allowed`() {
        newPolicy()
        val untrustedSignIn = UserActivation(ActivationKind.NONE, ActivationTarget.SignInControl, null)
        assertEquals(PopupDecision.SILENT_BLOCK, policy.decide(request(), untrustedSignIn))
        assertEquals(BlockReason.NO_INPUT, recorder.entries.single().reason)
    }

    @Test
    fun `an ad rule beats a sign-in flow`() {
        newPolicy()
        adRules.match = true
        assertEquals(PopupDecision.SILENT_BLOCK, policy.decide(request(), signIn))
        assertEquals(BlockReason.AD_RULE, recorder.entries.single().reason)
    }

    // ------------------------------------------------------------- approval state machine

    @Test
    fun `blocked trusted non-matching request offers one approval chip`() {
        newPolicy()
        assertEquals(PopupDecision.BLOCK_SHOW_APPROVAL, policy.decide(request(), activation()))

        val chip = policy.pendingApproval()
        assertNotNull(chip)
        assertEquals("https://example.com/new", chip!!.destination)
        assertEquals("example.com", chip.destinationHost)
        assertEquals(RequestDisposition.NEW_TAB, chip.disposition)
        assertEquals(ActivationId("act-1"), chip.activationId)
        assertEquals(1_000L, chip.requestedAtEpochMs)
        assertEquals(9_000L, chip.expiresAtEpochMs)
        assertEquals(TimeoutSource.BASE, chip.timeoutSource)
        assertEquals(8_000L, chip.baseTimeoutMillis)
        assertEquals(BlockReason.AWAITING_APPROVAL, recorder.entries.single().reason)
    }

    @Test
    fun `approval opens the retained disposition and clears the chip`() {
        newPolicy()
        policy.decide(request(), activation())
        assertEquals(RequestDisposition.NEW_TAB, policy.approve())
        assertNull(policy.pendingApproval())
        assertNull(policy.approve())
    }

    @Test
    fun `expired approval cannot be used`() {
        newPolicy()
        policy.decide(request(), activation())
        now = 9_000L
        assertNull(policy.pendingApproval())
        assertNull(policy.approve())
    }

    @Test
    fun `dismiss clears the approval`() {
        newPolicy()
        policy.decide(request(), activation())
        policy.dismiss()
        assertNull(policy.pendingApproval())
        assertNull(policy.approve())
    }

    // ------------------------------------------------------------- invalidation

    @Test
    fun `document change invalidates pending approvals and notices`() {
        newPolicy()
        adRules.match = true
        policy.decide(request(), tapOnLink) // quiet ad notice
        adRules.match = false
        policy.decide(request(), activation()) // approval chip
        assertNotNull(policy.pendingApproval())
        assertNotNull(policy.pendingAdNotice())

        context.commit("doc-2")

        assertNull(policy.pendingApproval())
        assertNull(policy.pendingAdNotice())
        assertNull(policy.approve())
        assertNull(policy.proceedAdNotice())
    }

    @Test
    fun `tab close invalidates pending approvals`() {
        newPolicy()
        policy.decide(request(), activation())
        policy.onTabClosed()
        assertNull(policy.pendingApproval())
        assertNull(policy.approve())
    }

    @Test
    fun `requests from a stale document are ignored and unrecorded`() {
        newPolicy()
        assertEquals(PopupDecision.SILENT_BLOCK, policy.decide(request(documentId = "doc-old"), tapOnLink))
        assertTrue(recorder.entries.isEmpty())
        assertNull(policy.pendingApproval())
    }

    // ------------------------------------------------------------- coalescing and repeat activation

    @Test
    fun `repeat requests from the same activation coalesce into one chip`() {
        newPolicy()
        val act = activation()
        policy.decide(request("https://example.com/a"), act)
        val first = policy.pendingApproval()

        assertEquals(PopupDecision.BLOCK_SHOW_APPROVAL, policy.decide(request("https://example.com/b"), act))
        val second = policy.pendingApproval()

        assertSame(first, second)
        assertEquals("https://example.com/a", second!!.destination)
        assertEquals(1, recorder.entries.count { it.reason == BlockReason.AWAITING_APPROVAL })
    }

    @Test
    fun `a later same-tab fallback does not replace a pending popup approval`() {
        newPolicy()
        val act = activation()
        policy.decide(request(disposition = RequestDisposition.NEW_TAB), act)

        assertEquals(
            PopupDecision.BLOCK_SHOW_APPROVAL,
            policy.decide(request(disposition = RequestDisposition.SAME_TAB), act),
        )
        assertEquals(RequestDisposition.NEW_TAB, policy.pendingApproval()!!.disposition)
        assertEquals(RequestDisposition.NEW_TAB, policy.approve())
    }

    @Test
    fun `a fresh trusted action replaces the previous approval`() {
        newPolicy()
        policy.decide(request(), activation(id = "act-1"))
        policy.decide(request(), activation(id = "act-2"))
        assertEquals(ActivationId("act-2"), policy.pendingApproval()!!.activationId)
        assertEquals(2, recorder.entries.count { it.reason == BlockReason.AWAITING_APPROVAL })
    }

    @Test
    fun `a repeat trusted activation on a matching visible link is eligible again`() {
        newPolicy()
        policy.decide(request(), activation(id = "act-1")) // blocked -> chip
        assertEquals(
            PopupDecision.ALLOW_NEW_TAB,
            policy.decide(request(), activation(id = "act-2", target = ActivationTarget.Link("https://example.com/new"))),
        )
    }

    @Test
    fun `a same-tab trusted request offers the same approval path`() {
        newPolicy()
        assertEquals(
            PopupDecision.BLOCK_SHOW_APPROVAL,
            policy.decide(request(disposition = RequestDisposition.SAME_TAB), activation()),
        )
        assertEquals(RequestDisposition.SAME_TAB, policy.pendingApproval()!!.disposition)
    }

    @Test
    fun `decide never returns an allow for a blocked request`() {
        newPolicy()
        val decisions = listOf(
            policy.decide(request(), script),
            policy.decide(request(), playTap),
            policy.decide(request(), activation()),
        )
        assertFalse(decisions.contains(PopupDecision.ALLOW_NEW_TAB))
        assertFalse(decisions.contains(PopupDecision.ALLOW_SIGNIN))
    }
}
