package com.hyperdm.downloads.transfer

import kotlin.random.Random

/**
 * Bounded retry policy for transient transfer failures.
 *
 * [maxAttempts] is the total number of attempts per retry cycle (including the first). The
 * wait before attempt *n* grows exponentially: `baseDelayMs * 2^(n-1)`, capped at
 * [maxDelayMs]. [jitterFraction] optionally scatters the delay to avoid synchronized thundering
 * herds; set it to `0.0` for deterministic scheduling (tests, controlled environments).
 */
data class RetryPolicy(
    val maxAttempts: Int = 4,
    val baseDelayMs: Long = 1_000L,
    val maxDelayMs: Long = 30_000L,
    val jitterFraction: Double = 0.25,
) {
    init {
        require(maxAttempts >= 1) { "maxAttempts must be >= 1" }
        require(baseDelayMs > 0) { "baseDelayMs must be > 0" }
        require(maxDelayMs >= baseDelayMs) { "maxDelayMs must be >= baseDelayMs" }
        require(jitterFraction in 0.0..0.9) { "jitterFraction must be in [0, 0.9]" }
    }
}

/** Computes backoff delays for [RetryPolicy]. Deterministic when jitter is disabled. */
class RetryScheduler(private val policy: RetryPolicy) {

    /**
     * Whether a further attempt is allowed after [attemptsSoFar] attempts have already been
     * made. Total attempts never exceed [RetryPolicy.maxAttempts].
     */
    fun shouldRetry(attemptsSoFar: Int, failure: FailureClass): Boolean =
        failure == FailureClass.TRANSIENT && attemptsSoFar < policy.maxAttempts - 1

    /** Delay before the attempt numbered [attempt] (1-based). */
    fun delayMs(attempt: Int): Long {
        require(attempt >= 1) { "attempt must be >= 1" }
        val exponent = (attempt - 1).coerceAtMost(20)
        val base = policy.baseDelayMs * (1L shl exponent)
        val capped = base.coerceAtMost(policy.maxDelayMs)
        if (policy.jitterFraction == 0.0) return capped
        val spread = (capped * policy.jitterFraction).toLong().coerceAtLeast(1L)
        val offset = Random.nextLong(-spread, spread + 1)
        return (capped + offset).coerceAtLeast(1L)
    }
}
