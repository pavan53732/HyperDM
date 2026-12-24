package com.hyperdm.media.filter

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * At most one worker owns the snapshot. Requests made during a build coalesce to one follow-up;
 * room freezes, and never replaces, the immutable last successful snapshot.
 */
class SingleQueuedFilterRebuilder(
    private val scope: CoroutineScope,
    private val build: suspend (report: (RebuildProgress) -> Unit) -> FilterSnapshot,
) {
    private val pending = AtomicBoolean(false)
    private val active = AtomicBoolean(false)
    private val _snapshot = kotlinx.coroutines.flow.MutableStateFlow(FilterSnapshot())
    val snapshot: kotlinx.coroutines.flow.StateFlow<FilterSnapshot> = _snapshot
    private val _progress = kotlinx.coroutines.flow.MutableStateFlow(RebuildProgress())
    val progress: kotlinx.coroutines.flow.StateFlow<RebuildProgress> = _progress

    fun requestRebuild() {
        pending.set(true)
        if (active.compareAndSet(false, true)) {
            scope.launch { runWorker() }
        }
    }

    private suspend fun runWorker() {
        try {
            while (pending.getAndSet(false)) {
                val progressIfRunning: (RebuildProgress) -> Unit = { _progress.value = it.copy(running = true) }
                try {
                    progressIfRunning(RebuildProgress())
                    // Builder output is validated by the builder before the atomic publication here.
                    val fresh = build(progressIfRunning)
                    _snapshot.value = fresh
                    _progress.value = _progress.value.copy(
                        running = false, finishedAt = System.currentTimeMillis(), error = null,
                    )
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (e: Exception) {
                    // Retain last-known-good rules on every source/parse failure.
                    _progress.value = _progress.value.copy(
                        running = false, finishedAt = System.currentTimeMillis(),
                        error = (e.message ?: e.javaClass.simpleName).take(240),
                    )
                }
            }
        } finally {
            active.set(false)
            // A request racing the final check cannot strand a permanently active lock.
            if (pending.get() && active.compareAndSet(false, true)) scope.launch { runWorker() }
        }
    }
}

/** A completed source set and all local manual rules, immutable during matching. */
data class FilterSnapshot(
    val rules: List<FilterRule> = emptyList(),
    val cosmeticRules: List<CosmeticRule> = emptyList(),
) {
    val matcher get() = FilterRuleMatcher(rules)
}

data class RebuildProgress(
    val completedSources: Int = 0,
    val totalSources: Int = 0,
    val rejectedRules: Int = 0,
    val running: Boolean = false,
    val error: String? = null,
    val finishedAt: Long? = null,
)

class FilterRebuildException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Simplifies browser controllers which choose the currently applicable matcher. */
fun FilterSnapshot.request(url: String, sourceHost: String?, siteEnabled: Boolean): FilterMatch? =
    if (siteEnabled) matcher.matchSubresource(url, sourceHost) else null
