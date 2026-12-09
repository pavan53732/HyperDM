package com.hyperdm.browser.tabs

import com.hyperdm.browser.tabs.TabScheduler.SubmitResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class TabSchedulerTest {

    private fun expectIllegalArgument(block: () -> Unit) {
        try {
            block()
        } catch (expected: IllegalArgumentException) {
            return
        }
        fail("Expected IllegalArgumentException")
    }

    @Test
    fun `constructor rejects invalid bounds`() {
        expectIllegalArgument { TabScheduler(0, 10) {} }
        expectIllegalArgument { TabScheduler(-1, 10) {} }
        expectIllegalArgument { TabScheduler(1, -1) {} }
        TabScheduler(1, 0) {}
    }

    @Test
    fun `starts at most maxConcurrent and starts the next on completion`() {
        val started = mutableListOf<String>()
        val scheduler = TabScheduler(maxConcurrent = 2, maxQueued = 10) { started += it }

        assertEquals(SubmitResult.ACCEPTED, scheduler.submit("a"))
        assertEquals(SubmitResult.ACCEPTED, scheduler.submit("b"))
        assertEquals(SubmitResult.ACCEPTED, scheduler.submit("c"))
        assertEquals(listOf("a", "b"), started)
        assertEquals(1, scheduler.snapshot().queued)

        assertTrue(scheduler.complete("a"))
        // Completion starts the next item synchronously, before complete returns.
        assertEquals(listOf("a", "b", "c"), started)
        assertFalse(scheduler.complete("a"))

        scheduler.complete("b")
        scheduler.complete("c")
        assertEquals(0, scheduler.snapshot().running)
        assertEquals(0, scheduler.snapshot().queued)
    }

    @Test
    fun `higher priority starts first`() {
        val started = mutableListOf<String>()
        val scheduler = TabScheduler(1, 10) { started += it }

        scheduler.submit("runner")
        scheduler.submit("low", priority = 0)
        scheduler.submit("high", priority = 5)
        scheduler.submit("medium", priority = 2)

        scheduler.complete("runner")
        assertEquals("high", started.last())
        scheduler.complete("high")
        assertEquals("medium", started.last())
        scheduler.complete("medium")
        assertEquals("low", started.last())
    }

    @Test
    fun `equal priority is fifo`() {
        val started = mutableListOf<String>()
        val scheduler = TabScheduler(1, 10) { started += it }

        scheduler.submit("runner")
        listOf("a", "b", "c", "d").forEach { scheduler.submit(it, priority = 3) }

        scheduler.complete("runner")
        repeat(3) { scheduler.complete(started.last()) }
        assertEquals(listOf("runner", "a", "b", "c", "d"), started)
    }

    @Test
    fun `queue full is rejected`() {
        val scheduler = TabScheduler(1, 2) {}

        assertEquals(SubmitResult.ACCEPTED, scheduler.submit("running"))
        assertEquals(SubmitResult.ACCEPTED, scheduler.submit("q1"))
        assertEquals(SubmitResult.ACCEPTED, scheduler.submit("q2"))
        assertEquals(SubmitResult.REJECTED_QUEUE_FULL, scheduler.submit("q3"))

        scheduler.complete("running")
        assertEquals(SubmitResult.ACCEPTED, scheduler.submit("q3"))
    }

    @Test
    fun `zero queue capacity still allows an immediate start`() {
        val started = mutableListOf<String>()
        val scheduler = TabScheduler(1, 0) { started += it }

        assertEquals(SubmitResult.ACCEPTED, scheduler.submit("a"))
        assertEquals(SubmitResult.REJECTED_QUEUE_FULL, scheduler.submit("b"))

        scheduler.complete("a")
        assertEquals(SubmitResult.ACCEPTED, scheduler.submit("b"))
        assertEquals(listOf("a", "b"), started)
    }

    @Test
    fun `duplicate ids are already queued`() {
        val scheduler = TabScheduler(1, 10) {}

        assertEquals(SubmitResult.ACCEPTED, scheduler.submit("running"))
        assertEquals(SubmitResult.ACCEPTED, scheduler.submit("waiting"))
        assertEquals(SubmitResult.ALREADY_QUEUED, scheduler.submit("running"))
        assertEquals(SubmitResult.ALREADY_QUEUED, scheduler.submit("waiting"))
    }

    @Test
    fun `blank ids are rejected`() {
        val started = mutableListOf<String>()
        val scheduler = TabScheduler(1, 10) { started += it }

        assertEquals(SubmitResult.REJECTED_INVALID, scheduler.submit(""))
        assertEquals(SubmitResult.REJECTED_INVALID, scheduler.submit("   "))
        assertTrue(started.isEmpty())
    }

    @Test
    fun `complete and cancel of unknown ids are no-ops`() {
        val scheduler = TabScheduler(1, 10) {}
        assertFalse(scheduler.complete("missing"))
        assertFalse(scheduler.cancel("missing"))
    }

    @Test
    fun `cancel queued never starts`() {
        val started = mutableListOf<String>()
        val scheduler = TabScheduler(1, 10) { started += it }

        scheduler.submit("a")
        scheduler.submit("b")
        scheduler.submit("c")

        assertTrue(scheduler.cancel("b"))
        assertFalse(scheduler.cancel("b"))

        scheduler.complete("a")
        scheduler.complete("c")
        assertEquals(listOf("a", "c"), started)

        // The id is released and can be submitted again.
        assertEquals(SubmitResult.ACCEPTED, scheduler.submit("b"))
        assertEquals(listOf("a", "c", "b"), started)
    }

    @Test
    fun `cancel running releases the slot without a second callback`() {
        val started = mutableListOf<String>()
        val scheduler = TabScheduler(1, 10) { started += it }

        scheduler.submit("a")
        scheduler.submit("b")

        assertTrue(scheduler.cancel("a"))
        // The slot is still held until the caller completes the cancelled run.
        assertEquals(1, scheduler.snapshot().running)

        assertTrue(scheduler.complete("a"))
        assertEquals(listOf("a", "b"), started)

        scheduler.complete("b")
        assertEquals(listOf("a", "b"), started)
    }

    @Test
    fun `id cancelled before its pending start runs never gets a callback`() {
        val started = mutableListOf<String>()
        lateinit var scheduler: TabScheduler
        scheduler = TabScheduler(2, 10) { id ->
            started += id
            if (id == "a") {
                // "b" gets a slot, but its start is queued behind the current dispatch.
                scheduler.submit("b")
                scheduler.cancel("b")
                scheduler.complete("b")
            }
        }

        scheduler.submit("a")
        assertEquals(listOf("a"), started)
        // "a" is still running; the cancelled "b" was released without a callback.
        assertEquals(listOf("a"), scheduler.snapshot().ids)
    }

    @Test
    fun `cancelled but not completed id is still held`() {
        val scheduler = TabScheduler(1, 10) {}

        scheduler.submit("a")
        scheduler.cancel("a")
        assertEquals(SubmitResult.ALREADY_QUEUED, scheduler.submit("a"))

        scheduler.complete("a")
        assertEquals(SubmitResult.ACCEPTED, scheduler.submit("a"))
    }

    @Test
    fun `reprioritize moves a queued item`() {
        val started = mutableListOf<String>()
        val scheduler = TabScheduler(1, 10) { started += it }

        scheduler.submit("runner")
        scheduler.submit("a", 0)
        scheduler.submit("b", 0)

        assertFalse(scheduler.reprioritize("runner", 100))
        assertFalse(scheduler.reprioritize("missing", 100))
        assertTrue(scheduler.reprioritize("b", 5))

        scheduler.complete("runner")
        assertEquals("b", started.last())
    }

    @Test
    fun `reprioritize keeps fifo order within the new level`() {
        val started = mutableListOf<String>()
        val scheduler = TabScheduler(1, 10) { started += it }

        scheduler.submit("runner")
        scheduler.submit("a", 0)
        scheduler.submit("b", 0)
        scheduler.submit("c", 0)

        scheduler.reprioritize("c", 5)
        scheduler.reprioritize("a", 5)

        scheduler.complete("runner")
        assertEquals("a", started.last())
        scheduler.complete("a")
        assertEquals("c", started.last())
        scheduler.complete("c")
        assertEquals("b", started.last())
    }

    @Test
    fun `fairness - priority is a preference and fifo within a level`() {
        val started = mutableListOf<String>()
        val scheduler = TabScheduler(1, 10) { started += it }

        scheduler.submit("low-1", 0)
        scheduler.submit("high-1", 10)
        scheduler.submit("low-2", 0)
        scheduler.submit("high-2", 10)
        scheduler.submit("low-3", 0)

        assertEquals(listOf("low-1"), started)

        scheduler.complete("low-1")
        scheduler.complete("high-1")
        scheduler.complete("high-2")
        scheduler.complete("low-2")

        // Highs run first, but FIFO within each level and the lows still run once the highs drain.
        assertEquals(listOf("low-1", "high-1", "high-2", "low-2", "low-3"), started)
    }

    @Test
    fun `snapshot reports running and queued ids`() {
        val scheduler = TabScheduler(2, 10) {}

        scheduler.submit("a")
        scheduler.submit("b")
        scheduler.submit("c", 5)
        scheduler.submit("d", 0)

        val stats = scheduler.snapshot()
        assertEquals(2, stats.running)
        assertEquals(2, stats.queued)
        assertEquals(listOf("a", "b", "c", "d"), stats.ids)

        scheduler.complete("a")
        assertEquals(listOf("b", "c", "d"), scheduler.snapshot().ids)
    }

    @Test
    fun `ids are released after completion`() {
        val started = mutableListOf<String>()
        val scheduler = TabScheduler(1, 10) { started += it }

        scheduler.submit("a")
        scheduler.complete("a")

        assertEquals(SubmitResult.ACCEPTED, scheduler.submit("a"))
        assertEquals(listOf("a", "a"), started)
    }

    @Test
    fun `large batch starts every id exactly once`() {
        val started = mutableListOf<String>()
        val scheduler = TabScheduler(4, 1000) { started += it }

        repeat(1000) { scheduler.submit("tab-$it") }
        assertEquals(4, started.size)

        var index = 0
        while (index < started.size) {
            scheduler.complete(started[index])
            index++
        }

        assertEquals(1000, started.size)
        assertEquals(1000, started.toSet().size)
        assertEquals(0, scheduler.snapshot().running)
        assertEquals(0, scheduler.snapshot().queued)
    }

    @Test
    fun `large batch with completion inside the callback does not overflow the stack`() {
        val counts = HashMap<String, Int>()
        lateinit var scheduler: TabScheduler
        scheduler = TabScheduler(4, 1000) { id ->
            counts[id] = (counts[id] ?: 0) + 1
            scheduler.complete(id)
        }

        repeat(1000) { scheduler.submit("tab-$it") }

        assertEquals(1000, counts.size)
        assertTrue(counts.values.all { it == 1 })
    }

    @Test
    fun `concurrent submitters never start an id twice`() {
        val seen = ConcurrentHashMap.newKeySet<String>()
        val duplicates = AtomicInteger()
        val errors = Collections.synchronizedList(mutableListOf<Throwable>())

        lateinit var scheduler: TabScheduler
        scheduler = TabScheduler(4, 1000) { id ->
            if (!seen.add(id)) duplicates.incrementAndGet()
            scheduler.complete(id)
        }

        val workers = (0 until 8).map { worker ->
            thread {
                repeat(100) { index ->
                    try {
                        val result = scheduler.submit("w$worker-$index")
                        if (result != SubmitResult.ACCEPTED) {
                            errors += AssertionError("unexpected $result")
                        }
                    } catch (error: Throwable) {
                        errors += error
                    }
                }
            }
        }
        workers.forEach { it.join() }

        assertEquals(emptyList<Throwable>(), errors)
        assertEquals(0, duplicates.get())
        assertEquals(800, seen.size)
        assertEquals(0, scheduler.snapshot().running)
        assertEquals(0, scheduler.snapshot().queued)
    }
}
