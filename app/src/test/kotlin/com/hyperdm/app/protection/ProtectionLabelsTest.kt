package com.hyperdm.app.protection

import com.hyperdm.browser.protection.ApprovalDisposition
import com.hyperdm.browser.protection.BlockReason
import org.junit.Assert.assertEquals
import org.junit.Test

class ProtectionLabelsTest {

    @Test
    fun `block reason labels are human readable`() {
        assertEquals("Ad rule", BlockReason.AD_RULE.label())
        assertEquals("Unwanted navigation", BlockReason.UNWANTED_NAVIGATION.label())
        assertEquals("Unsolicited popup", BlockReason.UNSOLICITED_POPUP.label())
        assertEquals("External app launch", BlockReason.EXTERNAL_APP_LAUNCH.label())
        assertEquals("Drive-by download", BlockReason.DRIVE_BY_DOWNLOAD.label())
    }

    @Test
    fun `disposition labels name the requested destination`() {
        assertEquals("opens a new tab", ApprovalDisposition.NEW_TAB.label())
        assertEquals("navigates this tab", ApprovalDisposition.SAME_TAB.label())
    }

    @Test
    fun `relative time labels are bounded and stable`() {
        assertEquals("just now", relativeTime(0L, now = 4_500L))
        assertEquals("5s ago", relativeTime(0L, now = 5_000L))
        assertEquals("2m ago", relativeTime(0L, now = 120_000L))
        assertEquals("3h ago", relativeTime(0L, now = 3 * 3_600_000L))
        assertEquals("just now", relativeTime(5_000L, now = 0L)) // clock skew clamps
    }
}
