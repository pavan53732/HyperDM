package com.hyperdm.downloads

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * A permit gate whose limit is read on every acquisition, so a settings change takes effect
 * without recreating the owning queue.
 *
 * Waiters park on a version counter instead of a fixed semaphore; [signal] wakes them after the
 * configured limit changes. The counter also gives every release a fresh emission, so a waiter
 * never misses the moment a permit frees up.
 */
internal class ConcurrencyGate(private val limit: () -> Int) {

    private val mutex = Mutex()
    private val active = MutableStateFlow(0)
    private val version = MutableStateFlow(0)

    suspend fun <T> withPermit(block: suspend () -> T): T {
        acquire()
        try {
            return block()
        } finally {
            release()
        }
    }

    /** Wakes parked waiters, e.g. after the limit was raised in settings. */
    fun signal() {
        version.value += 1
    }

    private suspend fun acquire() {
        while (true) {
            mutex.withLock {
                if (active.value < limit().coerceAtLeast(1)) {
                    active.value += 1
                    return
                }
            }
            version.first { active.value < limit().coerceAtLeast(1) }
        }
    }

    private suspend fun release() {
        // A permit holder is often cancelled (pause/cancel joins the runner), and withLock is a
        // cancellable suspension point: without NonCancellable a contended mutex would throw and
        // leak the permit forever.
        withContext(NonCancellable) {
            mutex.withLock { active.value -= 1 }
            signal()
        }
    }
}
