package com.hyperdm.storage.preferences

import com.hyperdm.downloads.dailyusage.DailyBudgetDecision
import com.hyperdm.downloads.dailyusage.DailyDataBudget
import com.hyperdm.downloads.dailyusage.DailyDataBudgetRecorder
import com.hyperdm.downloads.dailyusage.DailyDataBudgetSource
import com.hyperdm.downloads.dailyusage.DailyUsageJournal
import com.hyperdm.downloads.dailyusage.DailyUsageMutation
import com.hyperdm.downloads.dailyusage.UsageDay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DomainBudgetStoreContractTest {
    @Test
    fun `store normalizes per-domain rules and validates changes before persistence`() = runTest {
        val store = FakeDomainPartPreferences()
        store.saveParts("CDN.example.", 8)
        store.saveParts("Other.example", 16)

        assertEquals(8, store.defaults.value.partsFor("cdn.example"))
        assertEquals(16, store.defaults.value.partsFor("other.example"))
        assertEquals(1, store.defaults.value.partsFor("unlisted.example"))
        store.remove("cdn.example")
        assertEquals(1, store.defaults.value.partsFor("cdn.example"))
    }

    @Test
    fun `daily journal persists anchors rotates UTC day and does not replay resumed progress`() = runTest {
        val day1 = "2026-12-23"
        val day2 = "2026-12-24"
        val data = DailyUsageJournal.initial(UsageDay.forEpochMillis(0).value)
        val store = JournalDailyUsageStore(data)
        store.recordProgress("a", day1, 100)
        store.recordProgress("a", day1, 100)
        store.recordProgress("a", day1, 150)
        store.recordProgress("b", day1, 75)
        store.recordProgress("a", day1, 90)

        assertEquals(225, store.decisionForDay(day1).usedBytes)
        assertTrue(store.decisionForDay(day1).allowed)
        store.setBudget(224)
        assertFalse(store.decisionForDay(day1).allowed)
        store.recordProgress("b", day1, 25)
        assertEquals(225, store.decisionForDay(day1).usedBytes)

        // A new adapter over the same durable journal models a process restart.
        val restored = JournalDailyUsageStore(data)
        restored.recordProgress("a", day1, 150)
        assertEquals(225, restored.decisionForDay(day1).usedBytes)
        restored.recordProgress("a", day2, 20)
        assertEquals(20, restored.decisionForDay(day2).usedBytes)
        assertEquals(0, restored.decisionForDay(day1).usedBytes)
    }
}

private class FakeDomainPartPreferences : DomainPartPreferences {
    override val defaults = MutableStateFlow(com.hyperdm.downloads.transport.DomainPartDefaults())
    override suspend fun setDefault(parts: Int) {
        defaults.value = defaults.value.withDefault(parts)
    }
    override suspend fun saveParts(domain: String, parts: Int) {
        defaults.value = defaults.value.withDomain(domain, parts)
    }
    override suspend fun remove(domain: String) {
        defaults.value = defaults.value.withoutDomain(domain)
    }
    override suspend fun save(default: com.hyperdm.downloads.transport.DomainPartDefaults) {
        defaults.value = default
    }
}

/** Exercises the same durable journal used by each DataStore transaction in DailyDataBudgetStore. */
private class JournalDailyUsageStore(
    private val journal: DailyUsageJournal,
) : DailyDataBudgetSource, DailyDataBudgetRecorder {
    override val decisions = MutableStateFlow(journal.budget.evaluate(0))
    override suspend fun setBudget(bytes: Long) {
        journal.setLimit(bytes)
        decisions.value = journal.budget.evaluate(journal.usedBytes)
    }
    override suspend fun decisionNow(nowEpochMillis: Long): DailyBudgetDecision =
        journal.decisionForDay(UsageDay.forEpochMillis(nowEpochMillis).value)
    override suspend fun recordProgress(jobId: String, day: String, observedBytes: Long): DailyUsageMutation {
        val result = journal.recordProgress(jobId, day, observedBytes)
        decisions.value = journal.budget.evaluate(journal.usedBytes)
        return result.mutation
    }
    fun decisionForDay(day: String): DailyBudgetDecision = journal.decisionForDay(day)
}
