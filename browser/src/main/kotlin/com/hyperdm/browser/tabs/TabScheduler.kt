package com.hyperdm.browser.tabs

/**
 * Bounded, cancellable, fair priority scheduler for tab page loads.
 *
 * The scheduler tracks opaque string ids in two states:
 *
 * - **running** - handed to [onStart] and not yet released with [complete] (or completed after
 *   [cancel]ling a running id). At most [maxConcurrent] ids are running.
 * - **queued** - waiting for a free slot. At most [maxQueued] ids are queued.
 *
 * An id is unique while it is queued or running. It is fully released - and may be submitted
 * again - only after [complete] returns true (or after a queued item is cancelled).
 *
 * ### Fairness
 * Priority is a *preference*, not a guarantee: the highest-priority queued item starts first and
 * equal-priority items start in submission order (FIFO). A steady stream of higher-priority work
 * can therefore delay lower-priority work; the scheduler does not time-slice or demote. FIFO
 * within a level means a later arrival never leapfrogs an earlier item of the same priority, and
 * [reprioritize] keeps an item's original submission sequence so it cannot jump ahead of older
 * items in its new level. In a browser a busy selected tab may delay background tabs; that is
 * intended.
 *
 * ### Threading
 * Every method is thread-safe; one internal lock guards all scheduler state. [onStart] is invoked
 * *outside* that lock, so the callback may call back into the scheduler ([submit], [complete],
 * [cancel], [reprioritize], [snapshot]). Starts triggered by a callback are queued and drained
 * iteratively, so a callback that completes synchronously cannot grow the stack.
 *
 * [onStart] may run on any thread that caused a start ([submit] or [complete]). It must not block
 * indefinitely and must not throw; a thrown exception propagates to the caller that triggered the
 * dispatch and leaves the id running until the caller completes it.
 *
 * Cancellation is best effort at the callback boundary: once [onStart] for an id has begun it
 * cannot be recalled, but an id cancelled before its callback runs is skipped.
 */
class TabScheduler(
    private val maxConcurrent: Int,
    private val maxQueued: Int,
    private val onStart: (String) -> Unit,
) {

    init {
        require(maxConcurrent > 0) { "maxConcurrent must be positive, was $maxConcurrent" }
        require(maxQueued >= 0) { "maxQueued must be non-negative, was $maxQueued" }
    }

    /** Outcome of [submit]. */
    enum class SubmitResult {
        /** The id was started immediately or queued. */
        ACCEPTED,

        /** The id is already queued or running (including a cancelled but not yet completed run). */
        ALREADY_QUEUED,

        /** The waiting queue is at [maxQueued]; an item that can start immediately is never rejected. */
        REJECTED_QUEUE_FULL,

        /** The id is blank; ids must be non-empty opaque strings. */
        REJECTED_INVALID,
    }

    /**
     * Point-in-time diagnostics.
     *
     * @param running number of ids occupying a slot (cancelled-but-not-completed ids included).
     * @param queued number of ids waiting.
     * @param ids running ids in start order, followed by queued ids in start order
     *   (priority descending, then submission order).
     */
    data class Stats(val running: Int, val queued: Int, val ids: List<String>)

    private class Queued(val id: String, var priority: Int, val sequence: Long)

    private class Running(val token: Long) {
        var cancelled = false
    }

    private class StartRequest(val id: String, val token: Long)

    private val lock = Any()
    private val running = LinkedHashMap<String, Running>()
    private val queue = ArrayList<Queued>()
    private var nextSequence = 0L
    private var nextToken = 0L

    private val dispatchLock = Any()
    private val pendingStarts = ArrayDeque<StartRequest>()
    private var dispatching = false

    /**
     * Requests that [id] be loaded.
     *
     * Higher [priority] wins; equal priority is FIFO. Submitting an id that is already queued or
     * running returns [SubmitResult.ALREADY_QUEUED]. If a slot is free and nothing is waiting the
     * item starts immediately (and [onStart] may run before this method returns); otherwise it is
     * queued, or rejected with [SubmitResult.REJECTED_QUEUE_FULL] when the queue is full.
     */
    fun submit(id: String, priority: Int = 0): SubmitResult {
        var starts: List<StartRequest> = emptyList()
        val result = synchronized(lock) {
            when {
                id.isBlank() -> SubmitResult.REJECTED_INVALID
                running.containsKey(id) || queue.any { it.id == id } -> SubmitResult.ALREADY_QUEUED
                !(queue.isEmpty() && running.size < maxConcurrent) && queue.size >= maxQueued ->
                    SubmitResult.REJECTED_QUEUE_FULL
                else -> {
                    queue += Queued(id, priority, nextSequence++)
                    starts = pumpLocked()
                    SubmitResult.ACCEPTED
                }
            }
        }
        dispatch(starts)
        return result
    }

    /**
     * Signals that the caller is done with [id] (loaded, failed, or cancelled).
     *
     * Frees the slot, starts the next eligible queued item synchronously (its [onStart] may run
     * before this method returns), and releases the id for resubmission. Returns false when [id]
     * is not running.
     */
    fun complete(id: String): Boolean {
        var starts: List<StartRequest> = emptyList()
        val released = synchronized(lock) {
            if (running.remove(id) != null) {
                starts = pumpLocked()
                true
            } else {
                false
            }
        }
        dispatch(starts)
        return released
    }

    /**
     * Cancels [id].
     *
     * A queued id is removed and its callback never runs. A running id is marked cancelled: no
     * further callback for it is delivered, but its slot is held until [complete]. Returns true
     * when something was cancelled.
     */
    fun cancel(id: String): Boolean = synchronized(lock) {
        val index = queue.indexOfFirst { it.id == id }
        if (index >= 0) {
            queue.removeAt(index)
            true
        } else {
            val entry = running[id]
            if (entry != null && !entry.cancelled) {
                entry.cancelled = true
                true
            } else {
                false
            }
        }
    }

    /**
     * Changes the priority of a queued id, keeping its submission order within the new level.
     * Returns false for running or unknown ids.
     */
    fun reprioritize(id: String, priority: Int): Boolean = synchronized(lock) {
        val entry = queue.firstOrNull { it.id == id }
        if (entry == null) {
            false
        } else {
            entry.priority = priority
            true
        }
    }

    /** Returns a consistent snapshot for diagnostics. */
    /** Running ids in start order (oldest first); read-only diagnostic for preemption. */
    fun runningIds(): List<String> = synchronized(lock) { running.keys.toList() }

    fun snapshot(): Stats = synchronized(lock) {
        val ordered = queue.sortedWith(compareByDescending<Queued> { it.priority }.thenBy { it.sequence })
        Stats(running.size, queue.size, running.keys.toList() + ordered.map { it.id })
    }

    /** Selects up to the free slots' worth of queued ids. Must be called with [lock] held. */
    private fun pumpLocked(): List<StartRequest> {
        if (queue.isEmpty() || running.size >= maxConcurrent) return emptyList()
        val requests = ArrayList<StartRequest>(minOf(queue.size, maxConcurrent - running.size))
        while (running.size < maxConcurrent && queue.isNotEmpty()) {
            var best = 0
            for (index in 1 until queue.size) {
                if (isHigherPriority(queue[index], queue[best])) best = index
            }
            val next = queue.removeAt(best)
            val token = nextToken++
            running[next.id] = Running(token)
            requests += StartRequest(next.id, token)
        }
        return requests
    }

    private fun isHigherPriority(candidate: Queued, current: Queued): Boolean =
        if (candidate.priority != current.priority) {
            candidate.priority > current.priority
        } else {
            candidate.sequence < current.sequence
        }

    /** True while the exact start request still refers to a live, uncancelled run. */
    private fun isStillLive(request: StartRequest): Boolean = synchronized(lock) {
        val entry = running[request.id]
        entry != null && entry.token == request.token && !entry.cancelled
    }

    /**
     * Delivers starts outside [lock]. Reentrant calls only enqueue; the outermost call drains the
     * queue iteratively.
     */
    private fun dispatch(requests: List<StartRequest>) {
        if (requests.isEmpty()) return
        synchronized(dispatchLock) {
            pendingStarts.addAll(requests)
            if (dispatching) return
            dispatching = true
        }
        try {
            while (true) {
                val next = synchronized(dispatchLock) { pendingStarts.removeFirstOrNull() } ?: break
                if (isStillLive(next)) onStart(next.id)
            }
        } finally {
            synchronized(dispatchLock) { dispatching = false }
        }
    }
}
