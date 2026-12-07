package com.hyperdm.browser.protection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ApprovalTimeoutPolicyTest {

    @Test
    fun `default (API 26-28 without accessibility) uses the 8s base timeout`() {
        assertEquals(8_000L, ApprovalTimeoutPolicy.approvalValidForMillis(AccessibilityInfo()))
        assertEquals(8_000L, ApprovalTimeoutPolicy.approvalValidForMillis(AccessibilityInfo(null, false)))
    }

    @Test
    fun `API 29 plus uses the recommended accessibility timeout`() {
        assertEquals(30_000L, ApprovalTimeoutPolicy.approvalValidForMillis(AccessibilityInfo(30_000, true)))
        assertEquals(25_000L, ApprovalTimeoutPolicy.approvalValidForMillis(AccessibilityInfo(25_000, false)))
    }

    @Test
    fun `recommendation below the base is raised to the base`() {
        assertEquals(8_000L, ApprovalTimeoutPolicy.approvalValidForMillis(AccessibilityInfo(3_000, true)))
        assertEquals(8_000L, ApprovalTimeoutPolicy.approvalValidForMillis(AccessibilityInfo(0, false)))
    }

    @Test
    fun `API 26-28 with accessibility enabled has no expiry`() {
        assertNull(ApprovalTimeoutPolicy.approvalValidForMillis(AccessibilityInfo(null, true)))
    }

    @Test
    fun `relaxation duration is 10 minutes`() {
        assertEquals(10 * 60_000L, ApprovalTimeoutPolicy.RELAXATION_DURATION_MS)
    }

    @Test
    fun `recent block bound is 20`() {
        assertEquals(20, ApprovalTimeoutPolicy.MAX_RECENT_BLOCKS)
    }
}
