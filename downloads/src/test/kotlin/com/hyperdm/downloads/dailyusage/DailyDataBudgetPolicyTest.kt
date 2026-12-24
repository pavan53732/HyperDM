package com.hyperdm.downloads.dailyusage

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyDataBudgetPolicyTest {
    @Test
    fun `zero is unlimited and finite limits allow block and report progress`() {
        val unlimited = DailyBudgetDecision(DailyDataBudget.UNLIMITED, 999)
        val limited = DailyDataBudget(1024).evaluate(usedBytes = 512)
        val blocked = DailyDataBudget(1024).evaluate(usedBytes = 1024)

        assertTrue(unlimited.allowed)
        assertNull(unlimited.progress)
        assertEquals(512, limited.remainingBytes)
        assertEquals(0.5, limited.progress!!, 0.0001)
        assertFalse(blocked.allowed)
        assertEquals(0, blocked.remainingBytes)
        assertEquals(1.0, blocked.progress!!, 0.0001)
        assertEquals(0, DailyDataBudget.UNLIMITED.evaluate(Long.MAX_VALUE).limitBytes)
    }

    @Test
    fun `monotonic delta handles first sight resume duplicates and backtracking`() {
        val day = UsageDay("2026-12-23")
        val nextDay = UsageDay("2026-12-24")
        val usage = DailyUsageTracker(initialRecordedBytes = 400)
        assertEquals(500, usage.delta(jobId = "a", day = day, observedBytes = 500))
        assertEquals(100, usage.delta(jobId = "a", day = day, observedBytes = 600))
        assertEquals(0, usage.delta(jobId = "a", day = day, observedBytes = 600))
        assertEquals(0, usage.delta(jobId = "a", day = day, observedBytes = 200))
        assertEquals(50, usage.delta(jobId = "a", day = day, observedBytes = 650))
        assertEquals(-1, usage.delta(jobId = "a", day = nextDay, observedBytes = Long.MAX_VALUE))

        val today = UsageDay.forEpochMillis(1_766_000_000_000)
        assertEquals(today, UsageDay.forEpochMillis(today.startEpochMillis))
        assertEquals("1970-01-01", UsageDay.forEpochMillis(0).value)
        assertEquals("1969-12-31", UsageDay.forEpochMillis(-1).value)
    }

    @Test
    fun `budget gate suspends before requesting a real network pause`() = runTest {
        val store = object : DailyUsageSource {
            var calls = 0
            override suspend fun decisionNow(nowEpochMillis: Long): DailyBudgetDecision {
                calls++
                return DailyDataBudget(100).evaluate(100)
            }
        }
        val network = RecordingBudgetNetwork()
        network.available = false
        assertEquals(BudgetTransferDecision.NETWORK_UNAVAILABLE,
            DailyDataBudgetGate.beforeTransfer("offline", store, network, 0))
        network.available = true
        assertEquals(listOf<String>(), network.pausedJobs)
        val storeAllowed = object : DailyUsageSource {
            override suspend fun decisionNow(nowEpochMillis: Long) = DailyDataBudget.UNLIMITED.evaluate(0)
        }

        assertEquals(
            BudgetTransferDecision.PAUSE_REQUESTED,
            DailyDataBudgetGate.beforeTransfer("job", store, network, 0),
        )
        assertEquals(listOf("job"), network.pausedJobs)
        assertEquals(
            BudgetTransferDecision.ALLOW,
            DailyDataBudgetGate.beforeTransfer("job-2", storeAllowed, network, 0),
        )
        assertEquals(listOf("job"), network.pausedJobs)
    }
}

private class RecordingBudgetNetwork : DailyBudgetNetworkInfo {
    val pausedJobs = mutableListOf<String>()
    var available = true
    override suspend fun isAvailable(): Boolean = available
    override suspend fun pauseAtBudget(jobId: String): Boolean {
        pausedJobs += jobId
        return true
    }
}
