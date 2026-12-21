package com.hyperdm.app.protection

import com.hyperdm.app.R
import com.hyperdm.app.ui.UiText
import com.hyperdm.browser.protection.ApprovalDisposition
import com.hyperdm.browser.protection.BlockReason
import org.junit.Assert.assertEquals
import org.junit.Test

class ProtectionLabelsTest {

    @Test
    fun `block reason labels are human readable`() {
        assertEquals(UiText.of(R.string.protection_reason_ad_rule), BlockReason.AD_RULE.label())
        assertEquals(
            UiText.of(R.string.protection_reason_unwanted_navigation),
            BlockReason.UNWANTED_NAVIGATION.label(),
        )
        assertEquals(
            UiText.of(R.string.protection_reason_unsolicited_popup),
            BlockReason.UNSOLICITED_POPUP.label(),
        )
        assertEquals(
            UiText.of(R.string.protection_reason_external_launch),
            BlockReason.EXTERNAL_APP_LAUNCH.label(),
        )
        assertEquals(
            UiText.of(R.string.protection_reason_drive_by),
            BlockReason.DRIVE_BY_DOWNLOAD.label(),
        )
    }

    @Test
    fun `disposition labels name the requested destination`() {
        assertEquals(
            UiText.of(R.string.protection_disposition_new_tab),
            ApprovalDisposition.NEW_TAB.label(),
        )
        assertEquals(
            UiText.of(R.string.protection_disposition_same_tab),
            ApprovalDisposition.SAME_TAB.label(),
        )
    }

    @Test
    fun `relative time labels are bounded and stable`() {
        assertEquals(UiText.of(R.string.protection_just_now), relativeTime(0L, now = 4_500L))
        assertEquals(
            UiText.of(R.string.protection_seconds_ago, 5L),
            relativeTime(0L, now = 5_000L),
        )
        assertEquals(
            UiText.of(R.string.protection_minutes_ago, 2L),
            relativeTime(0L, now = 120_000L),
        )
        assertEquals(
            UiText.of(R.string.protection_hours_ago, 3L),
            relativeTime(0L, now = 3 * 3_600_000L),
        )
        // Clock skew clamps to "just now".
        assertEquals(UiText.of(R.string.protection_just_now), relativeTime(5_000L, now = 0L))
    }
}
