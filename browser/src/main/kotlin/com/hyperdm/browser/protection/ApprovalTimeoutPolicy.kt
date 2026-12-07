package com.hyperdm.browser.protection

/**
 * Timeout policy for the one-time approval chip and temporary relaxation.
 *
 * - The approval base timeout is 8 seconds.
 * - On API 29+, `AccessibilityManager.getRecommendedTimeoutMillis` decides (at
 *   least the base).
 * - On API 26-28 the base timeout applies when accessibility is disabled; when
 *   accessibility is enabled the chip stays until dismissal, approval, a new
 *   document, or tab close (no expiry).
 */
object ApprovalTimeoutPolicy {

    const val BASE_TIMEOUT_MS = 8_000L

    const val RELAXATION_DURATION_MS = 10 * 60_000L

    const val MAX_RECENT_BLOCKS = 20

    /** How long an approval stays valid from now; null = no expiry. */
    fun approvalValidForMillis(accessibility: AccessibilityInfo): Long? = when {
        accessibility.accessibleTimeoutMillis != null ->
            accessibility.accessibleTimeoutMillis.coerceAtLeast(BASE_TIMEOUT_MS)
        accessibility.accessibilityEnabled -> null
        else -> BASE_TIMEOUT_MS
    }
}
