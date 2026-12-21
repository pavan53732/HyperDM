package com.hyperdm.app.browser

import com.hyperdm.app.R
import com.hyperdm.app.ui.UiText
import com.hyperdm.browser.protection.ApprovalDisposition
import com.hyperdm.browser.protection.BlockEvent
import com.hyperdm.browser.protection.BlockReason
import com.hyperdm.browser.protection.PendingApproval
import com.hyperdm.browser.protection.ProtectionLevel
import com.hyperdm.browser.protection.RelaxationRecord
import com.hyperdm.browser.protection.SiteKey
import com.hyperdm.browser.protection.TabProtectionState
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtectionPanelModelTest {

    private fun relaxedState(
        expiresAtEpochMs: Long,
        site: String = "example.com",
    ) = TabProtectionState(
        level = ProtectionLevel.RELAXED,
        relaxation = RelaxationRecord(
            site = SiteKey(site),
            previousLevel = ProtectionLevel.STANDARD,
            relaxedAtEpochMs = 0L,
            expiresAtEpochMs = expiresAtEpochMs,
        ),
    )

    // ---------------------------------------------------------------- countdown

    @Test
    fun `countdown formats minutes and seconds at several now values`() {
        val state = relaxedState(expiresAtEpochMs = 600_000L)

        assertEquals(
            UiText.of(R.string.protection_expires_in, 10L, 0L),
            panelModel(state, nowMs = 0L).relaxation!!.remainingLabel,
        )
        assertEquals(
            UiText.of(R.string.protection_expires_in, 8L, 55L),
            panelModel(state, nowMs = 65_000L).relaxation!!.remainingLabel,
        )
        assertEquals(
            UiText.of(R.string.protection_expires_in, 0L, 1L),
            panelModel(state, nowMs = 599_000L).relaxation!!.remainingLabel,
        )
        // A sub-second remainder rounds up instead of showing "0m 0s" while active.
        assertEquals(
            UiText.of(R.string.protection_expires_in, 0L, 1L),
            panelModel(state, nowMs = 599_500L).relaxation!!.remainingLabel,
        )
    }

    @Test
    fun `countdown is expired at and after the expiry`() {
        val state = relaxedState(expiresAtEpochMs = 600_000L)

        assertEquals(
            UiText.of(R.string.protection_expired),
            panelModel(state, nowMs = 600_000L).relaxation!!.remainingLabel,
        )
        assertEquals(
            UiText.of(R.string.protection_expired),
            panelModel(state, nowMs = 900_000L).relaxation!!.remainingLabel,
        )
    }

    @Test
    fun `non-expiring record shows the leave-site label`() {
        val state = relaxedState(expiresAtEpochMs = 0L)

        assertEquals(
            UiText.of(R.string.protection_until_leave),
            panelModel(state, nowMs = 123_456L).relaxation!!.remainingLabel,
        )
    }

    // ----------------------------------------------------------------- redaction

    @Test
    fun `relaxation site and events expose only the host`() {
        val state = TabProtectionState(
            level = ProtectionLevel.RELAXED,
            relaxation = RelaxationRecord(
                site = SiteKey("https://user:secret@example.com:8443/path?q=1"),
                previousLevel = ProtectionLevel.STANDARD,
                relaxedAtEpochMs = 0L,
                expiresAtEpochMs = 600_000L,
            ),
            recentBlocks = listOf(
                BlockEvent(
                    reason = BlockReason.AD_RULE,
                    destinationHost = "https://user:secret@ads.example.com:8443/pixel?x=1",
                    atEpochMs = 10L,
                ),
            ),
        )

        val model = panelModel(state, nowMs = 0L)

        assertEquals("example.com", model.relaxation!!.siteLabel)
        assertEquals(
            listOf(UiText.of(R.string.protection_blocked_ad_on, "ads.example.com")),
            model.events,
        )
        assertFalse(model.relaxation!!.siteLabel!!.contains("secret"))
        assertFalse(model.relaxation!!.siteLabel!!.contains("/"))
        assertTrue(
            model.events.flatMap { it.args }
                .none { arg -> arg.toString().contains("secret") || arg.toString().contains("?") },
        )
    }

    // -------------------------------------------------------------- event order

    @Test
    fun `events are newest first and capped at twenty`() {
        val blocks = (0 until 25)
            .map { i -> BlockEvent(BlockReason.AD_RULE, "host$i.example", i.toLong()) }
            .shuffled(Random(7))

        val model = panelModel(TabProtectionState(recentBlocks = blocks), nowMs = 0L)

        assertEquals(20, model.events.size)
        assertEquals(UiText.of(R.string.protection_blocked_ad_on, "host24.example"), model.events.first())
        assertEquals(UiText.of(R.string.protection_blocked_ad_on, "host5.example"), model.events.last())
    }

    @Test
    fun `each block reason maps to a short label`() {
        val state = TabProtectionState(
            recentBlocks = listOf(
                BlockEvent(BlockReason.DRIVE_BY_DOWNLOAD, "a.example", 1L),
                BlockEvent(BlockReason.EXTERNAL_APP_LAUNCH, "b.example", 2L),
                BlockEvent(BlockReason.UNSOLICITED_POPUP, "c.example", 3L),
                BlockEvent(BlockReason.UNWANTED_NAVIGATION, "d.example", 4L),
                BlockEvent(BlockReason.AD_RULE, "e.example", 5L),
            ),
        )

        assertEquals(
            listOf(
                UiText.of(R.string.protection_blocked_ad_on, "e.example"),
                UiText.of(R.string.protection_blocked_navigation_on, "d.example"),
                UiText.of(R.string.protection_popup_blocked_on, "c.example"),
                UiText.of(R.string.protection_app_launch_blocked_on, "b.example"),
                UiText.of(R.string.protection_download_blocked_on, "a.example"),
            ),
            panelModel(state, nowMs = 0L).events,
        )
    }

    // ------------------------------------------------------------------- basics

    @Test
    fun `no relaxation when the record is absent`() {
        val model = panelModel(TabProtectionState(), nowMs = 0L)

        assertNull(model.relaxation)
        assertEquals(UiText.of(R.string.protection_level_standard), model.levelLabel)
        assertEquals(0, model.blockedCount)
        assertEquals(0, model.pendingCount)
        assertTrue(model.events.isEmpty())
    }

    @Test
    fun `counts reflect blocks and pending approvals`() {
        val pending = mapOf(
            "approval-1" to PendingApproval(
                id = "approval-1",
                destinationUrl = "https://example.com/next",
                destinationHost = "example.com",
                disposition = ApprovalDisposition.SAME_TAB,
                shownAtEpochMs = 0L,
                expiresAtEpochMs = null,
            ),
        )
        val state = TabProtectionState(
            recentBlocks = listOf(
                BlockEvent(BlockReason.AD_RULE, "ads.example", 1L),
                BlockEvent(BlockReason.UNSOLICITED_POPUP, "popup.example", 2L),
            ),
            pendingApprovals = pending,
        )

        val model = panelModel(state, nowMs = 0L)

        assertEquals(2, model.blockedCount)
        assertEquals(1, model.pendingCount)
        assertEquals(UiText.of(R.string.protection_level_standard), model.levelLabel)
    }

    @Test
    fun `relaxed state is labelled and undoable`() {
        val model = panelModel(relaxedState(expiresAtEpochMs = 600_000L), nowMs = 0L)

        assertEquals(UiText.of(R.string.protection_level_relaxed), model.levelLabel)
        assertTrue(model.relaxation!!.canUndo)
    }
}
