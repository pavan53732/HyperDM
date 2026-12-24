package com.hyperdm.storage.preferences

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.hyperdm.downloads.dailyusage.DailyBudgetDecision
import com.hyperdm.downloads.dailyusage.DailyDataBudget
import com.hyperdm.downloads.dailyusage.DailyDataBudgetRecorder
import com.hyperdm.downloads.dailyusage.DailyDataBudgetSource
import com.hyperdm.downloads.dailyusage.DailyJobUsage
import com.hyperdm.downloads.dailyusage.DailyUsageJournal
import com.hyperdm.downloads.dailyusage.DailyUsageMutation
import com.hyperdm.downloads.dailyusage.UsageDay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest

/**
 * Persistent app-only daily usage. DataStore.edit atomically commits the new daily total, the
 * corresponding per-job high-water marks and the UTC day. Corrupt persisted values are bounded
 * or ignored, never copied to logs or exposed as URL/request properties.
 */
class DailyDataBudgetStore(
    private val context: Context,
    private val clock: () -> Long = System::currentTimeMillis,
) : DailyDataBudgetSource, DailyDataBudgetRecorder {
    private val writeLock = Mutex()

    override val decisions: Flow<DailyBudgetDecision> = context.dataStore.data.map { prefs ->
        prefs.journal().decisionForDay(currentDay().value)
    }

    override suspend fun decisionNow(nowEpochMillis: Long): DailyBudgetDecision =
        context.dataStore.data.first().journal()
            .decisionForDay(UsageDay.forEpochMillis(nowEpochMillis).value)

    override suspend fun setBudget(bytes: Long) {
        DailyDataBudget(bytes)
        context.dataStore.edit { it[LIMIT] = bytes }
    }

    override suspend fun recordProgress(jobId: String, day: String, observedBytes: Long): DailyUsageMutation =
        writeLock.withLock {
            var mutation = DailyUsageMutation(0, decisionNow(UsageDay(day).startEpochMillis))
            context.dataStore.edit { prefs ->
                val journal = prefs.journal()
                val result = journal.recordProgress(jobId, day, observedBytes)
                mutation = result.mutation
                if (result.mutation.accepted) prefs.toMutablePreferences().writeJournal(result.journal)
            }
            mutation
        }

    private fun currentDay() = UsageDay.forEpochMillis(clock())

    private fun Preferences.journal(): DailyUsageJournal = DailyUsageJournal.initial(
        day = this[DAY]?.takeIf { isUtcDate(it) } ?: currentDay().value,
        usedBytes = this[USED]?.coerceAtLeast(0) ?: 0,
        marks = readMarks(),
        limitBytes = this[LIMIT]?.coerceAtLeast(0) ?: 0,
    )

    private fun Preferences.readMarks(): Map<String, DailyJobUsage> {
        val day = this[DAY]?.takeIf { isUtcDate(it) } ?: currentDay().value
        val count = this[MARK_COUNT]?.coerceIn(0, MAX_SAVED_JOBS) ?: 0
        return buildMap {
            repeat(count) { index ->
                val id = this@readMarks[stringPreferencesKey("$MARK_PREFIX${index}_id")]
                val recorded = this@readMarks[longPreferencesKey("$MARK_PREFIX${index}_recorded")]
                val observed = this@readMarks[longPreferencesKey("$MARK_PREFIX${index}_observed")]
                if (id != null && recorded != null && recorded >= 0 && observed != null && observed >= 0) {
                    put(id, DailyJobUsage(day, recorded, observed))
                }
            }
        }
    }

    private fun androidx.datastore.preferences.core.MutablePreferences.writeJournal(journal: DailyUsageJournal) {
        val stale = asMap().keys.filter { it.name.startsWith(MARK_PREFIX) }
        stale.forEach { remove(it) }
        this[DAY] = journal.day
        this[USED] = journal.usedBytes
        this[LIMIT] = journal.budget.limitBytes
        this[MARK_COUNT] = journal.marks.size
        journal.marks.entries.sortedBy { it.key }.forEachIndexed { index, (jobId, mark) ->
            // Job IDs can themselves be sourced from opaque download URLs. A digest keeps them out
            // of local property names and avoids a delimiter-based persistence format.
            this[stringPreferencesKey("$MARK_PREFIX${index}_id")] = jobId.digest()
            this[longPreferencesKey("$MARK_PREFIX${index}_recorded")] = mark.recordedTotalBytes
            this[longPreferencesKey("$MARK_PREFIX${index}_observed")] = mark.observedBytes
        }
    }

    companion object {
        private const val MARK_PREFIX = "wave5_daily_job_"
        private const val MAX_SAVED_JOBS = 1024
        private val LIMIT = longPreferencesKey("wave5_daily_budget_bytes")
        private val DAY = stringPreferencesKey("wave5_daily_utc_day")
        private val USED = longPreferencesKey("wave5_daily_used_bytes")
        private val MARK_COUNT = intPreferencesKey("wave5_daily_job_count")

        private fun isUtcDate(value: String): Boolean = try {
            // Round-trip persistence accepts only the canonical compact UTC representation.
            java.time.LocalDate.parse(value).toString() == value
        } catch (_: java.time.format.DateTimeParseException) {
            false
        }

        private fun String.digest(): String = MessageDigest.getInstance("SHA-256").digest(toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}
