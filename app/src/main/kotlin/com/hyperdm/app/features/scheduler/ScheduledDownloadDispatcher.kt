package com.hyperdm.app.features.scheduler

import kotlinx.coroutines.CancellationException

enum class ScheduledAction { DOWNLOAD, OPEN_URL, PAUSE_ALL }

data class DispatchResult(
    val completedIds: Set<String>,
    val retryAt: Map<String, Long>,
    val deferredIds: Set<String>,
)

/** Due-item decisions are independent of Android services and the queue implementation. */
class ScheduledDownloadDispatcher(
    private val enqueue: suspend (ScheduledJob) -> Unit,
    private val remove: suspend (String) -> Unit,
    private val openUrl: suspend (String) -> Unit,
    private val pauseAll: suspend () -> Unit = {},
) {
    suspend fun dispatch(jobs: List<ScheduledJob>, now: Long, maxStarts: Int): DispatchResult {
        require(maxStarts > 0)
        val completed = linkedSetOf<String>()
        val retryAt = linkedMapOf<String, Long>()
        val deferred = linkedSetOf<String>()
        var startCount = 0
        for (job in jobs.filter { it.enabled && it.runAtEpochMs <= now }.sortedBy { it.runAtEpochMs }) {
            if (job.action != ScheduledAction.PAUSE_ALL && startCount >= maxStarts) {
                deferred += job.id
                continue
            }
            try {
                when (job.action) {
                    ScheduledAction.DOWNLOAD -> { enqueue(job); startCount++ }
                    ScheduledAction.OPEN_URL -> { openUrl(job.url); startCount++ }
                    ScheduledAction.PAUSE_ALL -> pauseAll()
                }
                remove(job.id)
                completed += job.id
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (job.retryOnFailure) retryAt[job.id] = now + RETRY_DELAY_MS else {
                    remove(job.id)
                }
            }
        }
        return DispatchResult(completed, retryAt, deferred)
    }

    private companion object { const val RETRY_DELAY_MS = 60_000L }
}
