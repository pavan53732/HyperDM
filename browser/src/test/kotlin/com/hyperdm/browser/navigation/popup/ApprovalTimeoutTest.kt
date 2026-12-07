package com.hyperdm.browser.navigation.popup

import org.junit.Assert.assertEquals
import org.junit.Test

class ApprovalTimeoutTest {

    @Test
    fun `API 29 recommended timeout is used when positive`() {
        val timeout = ApprovalTimeout.api29(recommendedMillis = { 12_000L })
        val resolution = timeout.resolve()
        assertEquals(12_000L, resolution.millis)
        assertEquals(TimeoutSource.RECOMMENDED_API29, resolution.source)
    }

    @Test
    fun `API 29 falls back to the base when recommended is unavailable or non-positive`() {
        val none = ApprovalTimeout.api29(recommendedMillis = { null }).resolve()
        assertEquals(8_000L, none.millis)
        assertEquals(TimeoutSource.BASE, none.source)

        val zero = ApprovalTimeout.api29(recommendedMillis = { 0L }).resolve()
        assertEquals(8_000L, zero.millis)
        assertEquals(TimeoutSource.BASE, zero.source)
    }

    @Test
    fun `API 26-28 uses the base timeout when accessibility is disabled`() {
        val resolution = ApprovalTimeout.api26To28(accessibilityEnabled = { false }).resolve()
        assertEquals(8_000L, resolution.millis)
        assertEquals(TimeoutSource.BASE, resolution.source)
    }

    @Test
    fun `API 26-28 stays until invalidation when accessibility is enabled`() {
        val resolution = ApprovalTimeout.api26To28(accessibilityEnabled = { true }).resolve()
        assertEquals(Long.MAX_VALUE, resolution.millis)
        assertEquals(TimeoutSource.ACCESSIBILITY_STAYS, resolution.source)
    }

    @Test
    fun `default configuration is API 29 behavior with base fallback`() {
        val resolution = ApprovalTimeout().resolve()
        assertEquals(8_000L, resolution.millis)
        assertEquals(TimeoutSource.BASE, resolution.source)
    }
}
