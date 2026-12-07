package com.hyperdm.browser.protection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabProtectionControllerTest {

    private class FakeClock(var now: Long = 0L) : () -> Long {
        override fun invoke(): Long = now
    }

    private val siteA = SiteKey("example.com")
    private val siteB = SiteKey("other.net")

    // ------------------------------------------------------------------ relaxation

    @Test
    fun `relaxForSite relaxes only the selected site and records the previous level`() {
        val clock = FakeClock()
        val c = TabProtectionController("tab-1", clock)

        c.relaxForSite(siteA)

        val state = c.snapshot()
        assertTrue(state.relaxed)
        assertEquals(siteA, state.relaxedSite)
        assertEquals(ProtectionLevel.RELAXED, state.level)
        assertEquals(ProtectionLevel.STANDARD, state.relaxation!!.previousLevel)
        assertTrue(c.isRelaxedFor(siteA))
        assertFalse(c.isRelaxedFor(siteB))
    }

    @Test
    fun `undo restores the snapshot and is idempotent`() {
        val c = TabProtectionController("tab-1")
        c.relaxForSite(siteA)

        c.undoRelaxation()

        val state = c.snapshot()
        assertFalse(state.relaxed)
        assertNull(state.relaxation)
        assertEquals(ProtectionLevel.STANDARD, state.level)
        assertFalse(c.isRelaxedFor(siteA))

        // A second undo is a no-op.
        c.undoRelaxation()
        assertEquals(ProtectionLevel.STANDARD, c.snapshot().level)
    }

    @Test
    fun `relaxation expires after 10 minutes and restores the previous level`() {
        val clock = FakeClock()
        val c = TabProtectionController("tab-1", clock)

        c.relaxForSite(siteA)
        assertEquals(10 * 60_000L, c.snapshot().relaxation!!.expiresAtEpochMs)

        clock.now = ApprovalTimeoutPolicy.RELAXATION_DURATION_MS - 1
        assertTrue(c.isRelaxedFor(siteA))

        clock.now = ApprovalTimeoutPolicy.RELAXATION_DURATION_MS
        assertFalse(c.isRelaxedFor(siteA))
        assertEquals(ProtectionLevel.STANDARD, c.snapshot().level)
        assertNull(c.snapshot().relaxation)
    }

    @Test
    fun `navigation to another site restores the snapshot while same-site navigation keeps it`() {
        val clock = FakeClock()
        val c = TabProtectionController("tab-1", clock)
        c.relaxForSite(siteA)

        // Same-site top-level navigation (e.g. the Page broken? reload) keeps relaxation.
        c.onActiveSiteChanged(siteA)
        assertTrue(c.isRelaxedFor(siteA))

        // Navigation to a different site restores the snapshot.
        c.onActiveSiteChanged(siteB)
        assertFalse(c.snapshot().relaxed)
        assertEquals(ProtectionLevel.STANDARD, c.snapshot().level)

        // A null site (transient state) never tears down relaxation.
        c.relaxForSite(siteA)
        c.onActiveSiteChanged(null)
        assertTrue(c.isRelaxedFor(siteA))
    }

    @Test
    fun `repeated relax for the same site refreshes the expiry`() {
        val clock = FakeClock()
        val c = TabProtectionController("tab-1", clock)
        c.relaxForSite(siteA)

        clock.now = 9 * 60_000L
        c.relaxForSite(siteA)

        // Expiry was refreshed at t=9min, so it is still valid at t=19min.
        clock.now = 19 * 60_000L - 1
        assertTrue(c.isRelaxedFor(siteA))
        clock.now = 19 * 60_000L
        assertFalse(c.isRelaxedFor(siteA))
    }

    @Test
    fun `relaxing for a different site replaces the previous relaxation`() {
        val c = TabProtectionController("tab-1")
        c.relaxForSite(siteA)

        c.relaxForSite(siteB)

        assertTrue(c.isRelaxedFor(siteB))
        assertFalse(c.isRelaxedFor(siteA))
        assertEquals(ProtectionLevel.STANDARD, c.snapshot().relaxation!!.previousLevel)

        c.undoRelaxation()
        assertEquals(ProtectionLevel.STANDARD, c.snapshot().level)
    }

    @Test
    fun `two tabs on the same site have independent relaxation state`() {
        val a = TabProtectionController("tab-a")
        val b = TabProtectionController("tab-b")

        a.relaxForSite(siteA)

        assertTrue(a.isRelaxedFor(siteA))
        assertFalse(b.isRelaxedFor(siteA))

        b.undoRelaxation() // no-op on a standard tab
        assertFalse(b.snapshot().relaxed)
        assertFalse(b.isRelaxedFor(siteA))
    }

    // ------------------------------------------------------------------ blocks

    @Test
    fun `recent block records are bounded and newest first`() {
        val c = TabProtectionController("tab-1")
        repeat(25) { i ->
            c.recordBlock(BlockReason.AD_RULE, "ad$i.example")
        }

        val blocks = c.snapshot().recentBlocks
        assertEquals(20, blocks.size)
        assertEquals("ad24.example", blocks.first().destinationHost)
        assertEquals("ad5.example", blocks.last().destinationHost)
        assertEquals(BlockReason.AD_RULE, blocks.first().reason)
    }

    // ------------------------------------------------------------------ approval

    @Test
    fun `trusted non-ad blocked outcome creates an Open anyway chip with host disposition and 8s base timeout`() {
        val clock = FakeClock()
        val c = TabProtectionController("tab-1", clock)

        c.onNavigationPolicyOutcome(
            NavigationPolicyOutcome.Blocked(
                reason = BlockReason.UNWANTED_NAVIGATION,
                destinationHost = "dest.example",
                destinationUrl = "https://dest.example/video",
                disposition = ApprovalDisposition.SAME_TAB,
                trustedActivation = true,
                activationId = "act-1",
            ),
        )

        val chip = c.snapshot().pendingApprovals.values.single()
        assertEquals("https://dest.example/video", chip.destinationUrl)
        assertEquals("dest.example", chip.destinationHost)
        assertEquals(ApprovalDisposition.SAME_TAB, chip.disposition)
        assertTrue(chip.hasTimeout)
        assertEquals(ApprovalTimeoutPolicy.BASE_TIMEOUT_MS, chip.expiresAtEpochMs!! - chip.shownAtEpochMs)
        assertEquals(1, c.snapshot().recentBlocks.size)
        assertEquals(BlockReason.UNWANTED_NAVIGATION, c.snapshot().recentBlocks.first().reason)
    }

    @Test
    fun `repeat requests from the same activation coalesce and a same-tab fallback does not replace a pending popup chip`() {
        val c = TabProtectionController("tab-1")
        val popup = NavigationPolicyOutcome.Blocked(
            reason = BlockReason.UNWANTED_NAVIGATION,
            destinationHost = "dest.example",
            destinationUrl = "https://dest.example/video",
            disposition = ApprovalDisposition.NEW_TAB,
            trustedActivation = true,
            activationId = "act-1",
        )
        c.onNavigationPolicyOutcome(popup)

        // Same activation, same destination, fallback disposition: coalesced.
        c.onNavigationPolicyOutcome(
            popup.copy(disposition = ApprovalDisposition.SAME_TAB),
        )

        val chips = c.snapshot().pendingApprovals.values
        assertEquals(1, chips.size)
        assertEquals(ApprovalDisposition.NEW_TAB, chips.single().disposition)
    }

    @Test
    fun `after dismissal a fresh trusted action can show a new chip for the same destination`() {
        val c = TabProtectionController("tab-1")
        val blocked = NavigationPolicyOutcome.Blocked(
            reason = BlockReason.UNWANTED_NAVIGATION,
            destinationHost = "dest.example",
            destinationUrl = "https://dest.example/video",
            disposition = ApprovalDisposition.NEW_TAB,
            trustedActivation = true,
            activationId = "act-1",
        )
        c.onNavigationPolicyOutcome(blocked)
        val first = c.snapshot().pendingApprovals.values.single()
        c.dismissApproval(first.id)
        assertTrue(c.snapshot().pendingApprovals.isEmpty())

        c.onNavigationPolicyOutcome(
            blocked.copy(activationId = "act-2", disposition = ApprovalDisposition.SAME_TAB),
        )
        val second = c.snapshot().pendingApprovals.values.single()
        assertEquals(ApprovalDisposition.SAME_TAB, second.disposition)
    }

    @Test
    fun `approval applies once and expires after the base timeout`() {
        val clock = FakeClock()
        val c = TabProtectionController("tab-1", clock)
        c.requestApproval(
            ApprovalRequest("https://dest.example/video", "dest.example", ApprovalDisposition.SAME_TAB),
        )

        val id = c.snapshot().pendingApprovals.keys.single()
        clock.now = ApprovalTimeoutPolicy.BASE_TIMEOUT_MS - 1
        val action = c.approve(id)
        assertNotNull(action)
        assertEquals("https://dest.example/video", action!!.destinationUrl)
        assertEquals(ApprovalDisposition.SAME_TAB, action.disposition)
        assertTrue(c.snapshot().pendingApprovals.isEmpty())

        // A second use of the same id cannot succeed.
        assertNull(c.approve(id))
    }

    @Test
    fun `an expired approval cannot be used and is pruned`() {
        val clock = FakeClock()
        val c = TabProtectionController("tab-1", clock)
        c.requestApproval(
            ApprovalRequest("https://dest.example/video", "dest.example", ApprovalDisposition.SAME_TAB),
        )
        val id = c.snapshot().pendingApprovals.keys.single()

        clock.now = ApprovalTimeoutPolicy.BASE_TIMEOUT_MS
        assertNull(c.approve(id))
        assertTrue(c.snapshot().pendingApprovals.isEmpty())
    }

    @Test
    fun `API 29 plus uses the recommended accessibility timeout (at least the base)`() {
        val clock = FakeClock()
        val c = TabProtectionController("tab-1", clock)

        c.requestApproval(
            ApprovalRequest("https://dest.example/video", "dest.example", ApprovalDisposition.NEW_TAB),
            accessibility = AccessibilityInfo(accessibleTimeoutMillis = 30_000, accessibilityEnabled = true),
        )
        val chip = c.snapshot().pendingApprovals.values.single()
        assertEquals(30_000L, chip.expiresAtEpochMs!! - chip.shownAtEpochMs)

        // A recommendation below the base is raised to the base.
        c.dismissApproval(chip.id)
        c.requestApproval(
            ApprovalRequest("https://dest.example/video", "dest.example", ApprovalDisposition.NEW_TAB),
            accessibility = AccessibilityInfo(accessibleTimeoutMillis = 3_000, accessibilityEnabled = true),
        )
        assertEquals(ApprovalTimeoutPolicy.BASE_TIMEOUT_MS,
            c.snapshot().pendingApprovals.values.single().expiresAtEpochMs!! - chip.shownAtEpochMs)
    }

    @Test
    fun `API 26-28 with accessibility enabled keeps the chip until dismissal approval or document change`() {
        val clock = FakeClock()
        val c = TabProtectionController("tab-1", clock)
        c.requestApproval(
            ApprovalRequest("https://dest.example/video", "dest.example", ApprovalDisposition.SAME_TAB),
            accessibility = AccessibilityInfo(accessibleTimeoutMillis = null, accessibilityEnabled = true),
        )

        val chip = c.snapshot().pendingApprovals.values.single()
        assertFalse(chip.hasTimeout)
        assertNull(chip.expiresAtEpochMs)

        // Still usable long after the base timeout.
        clock.now = 5 * 60_000L
        assertNotNull(c.approve(chip.id))
    }

    @Test
    fun `API 26-28 without accessibility uses the 8s base timeout`() {
        val clock = FakeClock()
        val c = TabProtectionController("tab-1", clock)
        c.requestApproval(
            ApprovalRequest("https://dest.example/video", "dest.example", ApprovalDisposition.SAME_TAB),
            accessibility = AccessibilityInfo(accessibleTimeoutMillis = null, accessibilityEnabled = false),
        )
        val chip = c.snapshot().pendingApprovals.values.single()
        assertEquals(ApprovalTimeoutPolicy.BASE_TIMEOUT_MS, chip.expiresAtEpochMs!! - chip.shownAtEpochMs)
    }

    @Test
    fun `document change invalidates pending approvals and notices but keeps relaxation`() {
        val clock = FakeClock()
        val c = TabProtectionController("tab-1", clock)
        c.relaxForSite(siteA)
        c.requestApproval(ApprovalRequest("https://dest.example/video", "dest.example", ApprovalDisposition.NEW_TAB))
        c.showExplicitLinkNotice(ExplicitLinkRequest("https://ads.example/x", "ads.example"))

        c.onDocumentChanged()

        val state = c.snapshot()
        assertTrue(state.pendingApprovals.isEmpty())
        assertTrue(state.notices.isEmpty())
        assertTrue(state.relaxed) // reload of the same site keeps relaxation
    }

    @Test
    fun `close drops all protection state`() {
        val c = TabProtectionController("tab-1")
        c.relaxForSite(siteA)
        c.recordBlock(BlockReason.AD_RULE, "ads.example")
        c.requestApproval(ApprovalRequest("https://dest.example/video", "dest.example", ApprovalDisposition.NEW_TAB))
        c.showExplicitLinkNotice(ExplicitLinkRequest("https://ads.example/x", "ads.example"))

        c.close()

        val state = c.snapshot()
        assertFalse(state.relaxed)
        assertNull(state.relaxation)
        assertTrue(state.pendingApprovals.isEmpty())
        assertTrue(state.notices.isEmpty())
        assertTrue(state.recentBlocks.isEmpty())
    }

    // ------------------------------------------------------ explicit-link notice

    @Test
    fun `deliberately activated visible ad-listed link shows the quiet notice and a one-time Proceed`() {
        val c = TabProtectionController("tab-1")
        c.onNavigationPolicyOutcome(
            NavigationPolicyOutcome.Blocked(
                reason = BlockReason.AD_RULE,
                destinationHost = "ads.example",
                destinationUrl = "https://ads.example/x",
                trustedActivation = true,
                visibleDeliberateLink = true,
            ),
        )

        val notice = c.snapshot().notices.values.single()
        assertEquals("https://ads.example/x", notice.destinationUrl)
        assertEquals("ads.example", notice.destinationHost)
        // No approval chip: ad-rule matches never get the Open anyway chip.
        assertTrue(c.snapshot().pendingApprovals.isEmpty())

        assertEquals("https://ads.example/x", c.proceedExplicitLink(notice.id))
        assertTrue(c.snapshot().notices.isEmpty())
        assertNull(c.proceedExplicitLink(notice.id))
    }

    @Test
    fun `ad-rule attempts without trusted input stay silent`() {
        val c = TabProtectionController("tab-1")
        c.onNavigationPolicyOutcome(
            NavigationPolicyOutcome.Blocked(
                reason = BlockReason.AD_RULE,
                destinationHost = "ads.example",
                destinationUrl = "https://ads.example/x",
                trustedActivation = false,
            ),
        )

        val state = c.snapshot()
        assertTrue(state.notices.isEmpty())
        assertTrue(state.pendingApprovals.isEmpty())
        assertEquals(1, state.recentBlocks.size)
        assertEquals(BlockReason.AD_RULE, state.recentBlocks.first().reason)
    }

    @Test
    fun `ad-rule popup triggered by Play gets no override`() {
        val c = TabProtectionController("tab-1")
        c.onNavigationPolicyOutcome(
            NavigationPolicyOutcome.Blocked(
                reason = BlockReason.AD_RULE,
                destinationHost = "ads.example",
                destinationUrl = "https://ads.example/popup",
                disposition = ApprovalDisposition.NEW_TAB,
                trustedActivation = false,
                visibleDeliberateLink = false,
            ),
        )
        assertTrue(c.snapshot().notices.isEmpty())
        assertTrue(c.snapshot().pendingApprovals.isEmpty())
    }

    @Test
    fun `unwanted navigation without trusted activation is recorded but never offers a chip`() {
        val c = TabProtectionController("tab-1")
        c.onNavigationPolicyOutcome(
            NavigationPolicyOutcome.Blocked(
                reason = BlockReason.UNWANTED_NAVIGATION,
                destinationHost = "dest.example",
                destinationUrl = "https://dest.example/video",
                disposition = ApprovalDisposition.SAME_TAB,
                trustedActivation = false,
            ),
        )
        assertTrue(c.snapshot().pendingApprovals.isEmpty())
        assertEquals(1, c.snapshot().recentBlocks.size)
    }

    @Test
    fun `allowed outcomes leave the state unchanged`() {
        val c = TabProtectionController("tab-1")
        c.onNavigationPolicyOutcome(NavigationPolicyOutcome.Allowed)
        val state = c.snapshot()
        assertTrue(state.recentBlocks.isEmpty())
        assertTrue(state.pendingApprovals.isEmpty())
        assertFalse(state.relaxed)
    }

    @Test
    fun `non-http destinations never become approvals or notices`() {
        val c = TabProtectionController("tab-1")
        var threw = false
        try {
            c.requestApproval(
                ApprovalRequest("intent://host", "host", ApprovalDisposition.NEW_TAB),
            )
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
        assertTrue(c.snapshot().pendingApprovals.isEmpty())

        threw = false
        try {
            c.showExplicitLinkNotice(ExplicitLinkRequest("intent://host", "host"))
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
        assertTrue(c.snapshot().notices.isEmpty())
    }
}
