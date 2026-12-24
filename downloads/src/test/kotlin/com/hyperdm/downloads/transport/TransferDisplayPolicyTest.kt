package com.hyperdm.downloads.transport

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class TransferDisplayPolicyTest {
    @Test
    fun `formatting uses binary sizes decimal rates and an explicit bits policy`() {
        assertEquals("1.0 KiB", TransferDisplayPolicy.formatBytes(1024))
        assertEquals("1.0 MiB", TransferDisplayPolicy.formatBytes(1024 * 1024, Locale.US))
        assertEquals("1.0 KiB/s", TransferDisplayPolicy.formatSpeed(1024, SpeedUnit.BYTES_PER_SECOND))
        assertEquals("8.0 kbit/s", TransferDisplayPolicy.formatSpeed(1000, SpeedUnit.BITS_PER_SECOND))
        assertEquals("8.0 Mbit/s", TransferDisplayPolicy.formatSpeed(1_000_000, SpeedUnit.BITS_PER_SECOND))
        assertEquals("—", TransferDisplayPolicy.formatSpeed(-1))
        assertEquals("0 B", TransferDisplayPolicy.formatBytes(Long.MIN_VALUE))
    }

    @Test
    fun `usage progress is only a ratio within an app daily allowance`() {
        assertEquals("unlimited", TransferDisplayPolicy.dailyUsageSummary(usedBytes = 900, limitBytes = 0))
        assertEquals("45%", TransferDisplayPolicy.dailyUsageSummary(usedBytes = 900, limitBytes = 2000))
        assertEquals("100%", TransferDisplayPolicy.dailyUsageSummary(usedBytes = 9000, limitBytes = 2000))
        assertEquals("0%", TransferDisplayPolicy.dailyUsageSummary(usedBytes = -1, limitBytes = 2000))
    }
}
