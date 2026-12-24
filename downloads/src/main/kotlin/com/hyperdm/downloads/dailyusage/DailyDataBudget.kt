package com.hyperdm.downloads.dailyusage

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** App-observed bytes only: this feature cannot and does not meter the whole device. */
@JvmInline
value class DailyDataBudget(val limitBytes: Long = UNLIMITED_BYTES) {
    init {
        require(limitBytes >= 0) { "Daily limit must be zero (unlimited) or positive." }
    }

    fun evaluate(usedBytes: Long): DailyBudgetDecision = DailyBudgetDecision(this, usedBytes)

    companion object {
        const val UNLIMITED_BYTES = 0L
        val UNLIMITED = DailyDataBudget()
    }
}

data class DailyBudgetDecision(
    val budget: DailyDataBudget,
    val recordedUsedBytes: Long,
) {
    val usedBytes get() = recordedUsedBytes.coerceAtLeast(0)
    val limitBytes get() = budget.limitBytes
    val allowed get() = limitBytes == 0L || usedBytes < limitBytes
    val remainingBytes get() = if (limitBytes == 0L) Long.MAX_VALUE else (limitBytes - usedBytes).coerceAtLeast(0)
    /** Null means the unlimited budget has no finite progress bar. */
    val progress: Double? get() = if (limitBytes == 0L) {
        null
    } else {
        (usedBytes.toDouble() / limitBytes).coerceIn(0.0, 1.0)
    }
}

@JvmInline
value class UsageDay(val value: String) {
    val startEpochMillis: Long get() = LocalDate.parse(value).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    companion object {
        fun forEpochMillis(epochMillis: Long): UsageDay = UsageDay(
            Instant.ofEpochMilli(epochMillis).atZone(ZoneOffset.UTC).toLocalDate().toString(),
        )
    }
}
private data class Watermark(val day: UsageDay, val recordedBytes: Long, val observedBytes: Long)

/**
 * A monotonic high-water mark per job. A restart rehydrates both values atomically, so the last
 * persisted progress and duplicate delivery add no bytes; a smaller progress sample adds none.
 */
class DailyUsageTracker(
    initialRecordedBytes: Long = 0,
) {
    var recordedBytes: Long = initialRecordedBytes.coerceAtLeast(0)
        private set
    var day: UsageDay? = null
        private set
    private val marks = mutableMapOf<String, Watermark>()

    fun delta(jobId: String, day: UsageDay, observedBytes: Long): Long {
        if (observedBytes < 0 || observedBytes == Long.MAX_VALUE) return -1
        if (this.day != day) {
            recordedBytes = 0
            this.day = day
            marks.clear()
        }
        val mark = marks[jobId] ?: Watermark(day, recordedBytes, 0)
        if (mark.day != day) return -1
        val oldMark = mark.observedBytes
        val increment = (observedBytes - oldMark).coerceAtLeast(0)
        val updatedRecorded = safeAdd(recordedBytes, increment)
        val delta = updatedRecorded - recordedBytes
        recordedBytes = updatedRecorded
        marks[jobId] = Watermark(day, recordedBytes, maxOf(oldMark, observedBytes))
        return delta
    }

    companion object {
        fun safeAdd(left: Long, right: Long): Long = when {
            left < 0 || right < 0 -> Long.MAX_VALUE
            left > Long.MAX_VALUE - right -> Long.MAX_VALUE
            else -> left + right
        }
    }
}

interface DailyUsageSource {
    suspend fun decisionNow(nowEpochMillis: Long): DailyBudgetDecision
}

interface DailyDataBudgetSource : DailyUsageSource {
    val decisions: kotlinx.coroutines.flow.Flow<DailyBudgetDecision>
    suspend fun setBudget(bytes: Long)
}

/** Queue callback contract. Persistence remains in :storage; :downloads has no Android dependency. */
interface DailyDataBudgetRecorder {
    suspend fun recordProgress(jobId: String, day: String, observedBytes: Long): DailyUsageMutation
}

/** Android-side network info and queue pause callback. Implementations must actually pause. */
interface DailyBudgetNetworkInfo {
    suspend fun isAvailable(): Boolean
    suspend fun pauseAtBudget(jobId: String): Boolean
}

enum class BudgetTransferDecision { ALLOW, PAUSE_REQUESTED, BLOCKED_PAUSE_FAILED, NETWORK_UNAVAILABLE }

/** The caller can inspect state before every transfer without granting UI access to job internals. */
object DailyDataBudgetGate {
    suspend fun beforeTransfer(
        jobId: String,
        usage: DailyUsageSource,
        networkInfo: DailyBudgetNetworkInfo,
        nowEpochMillis: Long,
    ): BudgetTransferDecision {
        if (!networkInfo.isAvailable()) return BudgetTransferDecision.NETWORK_UNAVAILABLE
        if (usage.decisionNow(nowEpochMillis).allowed) return BudgetTransferDecision.ALLOW
        return if (networkInfo.pauseAtBudget(jobId)) {
            BudgetTransferDecision.PAUSE_REQUESTED
        } else {
            // A declined pause cannot be misrepresented as success.
            BudgetTransferDecision.BLOCKED_PAUSE_FAILED
        }
    }
}
