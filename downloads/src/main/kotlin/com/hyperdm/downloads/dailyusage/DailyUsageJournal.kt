package com.hyperdm.downloads.dailyusage

/** Serializable watermark that lets accounting resume after process death without replaying bytes. */
data class DailyJobUsage(
    val day: String,
    val recordedTotalBytes: Long,
    val observedBytes: Long,
) {
    init {
        require(recordedTotalBytes >= 0 && observedBytes >= 0)
    }
}

data class DailyUsageMutation(
    val deltaBytes: Long,
    val decision: DailyBudgetDecision,
    val accepted: Boolean = true,
)

data class DailyUsageRecordResult(
    val mutation: DailyUsageMutation,
    val journal: DailyUsageJournal,
)

/**
 * Persistent UTC-day total and per-job watermarks. An anchor is written in the same atomic
 * transaction as the total. Roll-over starts a new day; backtracking and duplicate samples do
 * not subtract or re-add usage. The largest Long saturates rather than wrapping negative.
 */
class DailyUsageJournal private constructor(
    initialDay: String,
    initialUsedBytes: Long,
    initialMarks: Map<String, DailyJobUsage>,
    initialBudget: DailyDataBudget,
) {
    var day: String = initialDay
        private set
    var usedBytes: Long = initialUsedBytes
        private set
    var marks: Map<String, DailyJobUsage> = initialMarks.toMap()
        private set
    var budget: DailyDataBudget = initialBudget
        private set

    fun recordProgress(jobId: String, day: String, observedBytes: Long): DailyUsageRecordResult {
        if (observedBytes < 0) {
            return DailyUsageRecordResult(DailyUsageMutation(0, decisionForDay(day), accepted = false), this)
        }
        if (this.day != day) {
            this.day = day
            usedBytes = 0
            marks = emptyMap()
        }
        val previous = marks[jobId]
        val previousObserved = previous?.observedBytes?.coerceAtLeast(0) ?: 0L
        val desiredDelta = (observedBytes - previousObserved).coerceAtLeast(0)
        val newTotal = DailyUsageTracker.safeAdd(usedBytes, desiredDelta)
        val appliedDelta = newTotal - usedBytes
        usedBytes = newTotal
        marks = marks + (jobId to DailyJobUsage(day, newTotal, maxOf(observedBytes, previousObserved)))
        val mutation = DailyUsageMutation(appliedDelta, budget.evaluate(newTotal))
        return DailyUsageRecordResult(mutation, this)
    }

    fun setLimit(limitBytes: Long) {
        budget = DailyDataBudget(limitBytes)
    }

    fun decisionForDay(day: String): DailyBudgetDecision =
        budget.evaluate(if (this.day == day) usedBytes else 0)

    companion object {
        fun initial(
            day: String,
            usedBytes: Long = 0,
            marks: Map<String, DailyJobUsage> = emptyMap(),
            limitBytes: Long = 0,
        ): DailyUsageJournal {
            require(usedBytes >= 0)
            require(marks.values.all { it.day == day })
            return DailyUsageJournal(day, usedBytes, marks, DailyDataBudget(limitBytes))
        }
    }
}
