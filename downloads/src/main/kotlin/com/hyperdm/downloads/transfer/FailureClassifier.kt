package com.hyperdm.downloads.transfer

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** How a failed request attempt should be treated. */
enum class FailureClass {
    /** Retry with backoff; the failure is expected to be temporary. */
    TRANSIENT,

    /** Do not retry; surface a terminal failed state. */
    PERMANENT,

    /** The user must act (reopen the source, sign in) before this can proceed. */
    ACTION_REQUIRED,
}

/**
 * Classifies HTTP statuses and transport errors for retry decisions.
 *
 * - 429 and 5xx are transient (rate limit / server-side failure).
 * - 401, 403 (refused access) and 410 (expired source) require user action.
 * - Other 4xx responses are permanent client errors.
 * - Transport errors (timeouts, refused connections, unknown hosts, TLS errors, generic I/O) are
 *   transient; disk-full / ENOSPC / insufficient-storage I/O errors are permanent (do not retry).
 *   A cancellation is never classified here.
 */
object FailureClassifier {

    fun classify(status: Int): FailureClass = when (status) {
        429 -> FailureClass.TRANSIENT
        in 500..599 -> FailureClass.TRANSIENT
        401, 403, 410 -> FailureClass.ACTION_REQUIRED
        in 400..499 -> FailureClass.PERMANENT
        else -> FailureClass.PERMANENT
    }

    fun classify(error: Throwable): FailureClass = when (error) {
        is SocketTimeoutException, is ConnectException, is UnknownHostException,
        is SSLException -> FailureClass.TRANSIENT
        is IOException -> if (isDiskFull(error)) FailureClass.PERMANENT else FailureClass.TRANSIENT
        else -> FailureClass.PERMANENT
    }

    private fun isDiskFull(error: IOException): Boolean {
        val message = error.message ?: return false
        val lower = message.lowercase()
        return lower.contains("enospc") ||
            lower.contains("no space left") ||
            lower.contains("insufficient storage") ||
            lower.contains("disk full") ||
            lower.contains("disk quota exceeded")
    }

    /** Seconds from a `Retry-After` header when it carries a delta-seconds value. */
    fun retryAfterSeconds(headers: Map<String, String>): Long? {
        val value = headers.entries.firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }
            ?.value?.trim() ?: return null
        return value.toLongOrNull()?.takeIf { it >= 0 }
    }
}
