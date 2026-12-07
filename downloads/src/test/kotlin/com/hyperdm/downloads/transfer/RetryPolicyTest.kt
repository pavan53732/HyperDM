package com.hyperdm.downloads.transfer

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RetryPolicyTest {

    private val policy = RetryPolicy(maxAttempts = 4, baseDelayMs = 1_000, maxDelayMs = 10_000, jitterFraction = 0.0)
    private val scheduler = RetryScheduler(policy)

    @Test
    fun `transient failures retry within the max attempt budget`() {
        // maxAttempts=4 -> at most 4 total attempts, i.e. retry while 0..2 attempts were made.
        assertThat(scheduler.shouldRetry(0, FailureClass.TRANSIENT)).isTrue()
        assertThat(scheduler.shouldRetry(2, FailureClass.TRANSIENT)).isTrue()
        assertThat(scheduler.shouldRetry(3, FailureClass.TRANSIENT)).isFalse()
        assertThat(scheduler.shouldRetry(9, FailureClass.TRANSIENT)).isFalse()
    }

    @Test
    fun `permanent and action required failures never retry`() {
        assertThat(scheduler.shouldRetry(0, FailureClass.PERMANENT)).isFalse()
        assertThat(scheduler.shouldRetry(0, FailureClass.ACTION_REQUIRED)).isFalse()
    }

    @Test
    fun `backoff grows exponentially and is capped`() {
        assertThat(scheduler.delayMs(1)).isEqualTo(1_000L)
        assertThat(scheduler.delayMs(2)).isEqualTo(2_000L)
        assertThat(scheduler.delayMs(3)).isEqualTo(4_000L)
        // 4th attempt would be 8s, 5th 16s -> capped at 10s
        assertThat(scheduler.delayMs(4)).isEqualTo(8_000L)
        assertThat(scheduler.delayMs(5)).isEqualTo(10_000L)
        assertThat(scheduler.delayMs(30)).isEqualTo(10_000L)
    }

    @Test
    fun `jitter is deterministic when disabled`() {
        assertThat(RetryScheduler(policy).delayMs(2)).isEqualTo(2_000L)
    }

    @Test
    fun `policy validates its inputs`() {
        assertThat(runCatching { RetryPolicy(maxAttempts = 0) }.isFailure).isTrue()
        assertThat(runCatching { RetryPolicy(baseDelayMs = 0) }.isFailure).isTrue()
        assertThat(runCatching { RetryPolicy(maxDelayMs = 1) }.isFailure).isTrue()
        assertThat(runCatching { RetryPolicy(jitterFraction = 1.0) }.isFailure).isTrue()
    }

    @Test
    fun `jitter never produces zero delay`() {
        val jittered = RetryScheduler(RetryPolicy(baseDelayMs = 10, maxDelayMs = 100, jitterFraction = 0.9))
        repeat(100) { assertThat(jittered.delayMs(1)).isAtLeast(1L) }
    }
}
