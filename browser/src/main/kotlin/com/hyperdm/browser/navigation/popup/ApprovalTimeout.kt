package com.hyperdm.browser.navigation.popup

/** The 8-second base approval timeout, per the architecture. */
const val BASE_TIMEOUT_MILLIS: Long = 8_000L

/**
 * Where a chip's lifetime came from: the fixed base timeout, the API 29+ recommended
 * system timeout, or the stay-until-invalidation behavior for API 26-28 with
 * accessibility enabled.
 */
enum class TimeoutSource {
    BASE,
    RECOMMENDED_API29,
    ACCESSIBILITY_STAYS,
}

/** Resolution of the approval timeout: a duration in milliseconds and its source. */
data class TimeoutResolution(val millis: Long, val source: TimeoutSource)

/**
 * Resolves the approval-chip lifetime for the current platform and accessibility state.
 *
 * - On API 29+, the browser integration supplies [recommendedMillis] backed by
 *   `AccessibilityManager.getRecommendedTimeoutMillis(FLAG_CONTENT_TEXT or
 *   FLAG_CONTENT_CONTROLS)`; when it yields a positive value it wins, otherwise the
 *   base timeout applies.
 * - On API 26-28 the base timeout applies while accessibility is disabled; with
 *   accessibility enabled the chip stays until dismissal, approval, a new document, or
 *   tab close, represented by [Long.MAX_VALUE].
 */
class ApprovalTimeout(
    val baseMillis: Long = BASE_TIMEOUT_MILLIS,
    private val recommendedMillis: () -> Long? = { null },
    private val accessibilityEnabled: () -> Boolean = { false },
    private val api29Plus: Boolean = true,
) {

    fun resolve(): TimeoutResolution {
        return if (api29Plus) {
            val recommended = recommendedMillis()?.takeIf { it > 0L }
            if (recommended != null) {
                TimeoutResolution(recommended, TimeoutSource.RECOMMENDED_API29)
            } else {
                TimeoutResolution(baseMillis, TimeoutSource.BASE)
            }
        } else if (accessibilityEnabled()) {
            TimeoutResolution(Long.MAX_VALUE, TimeoutSource.ACCESSIBILITY_STAYS)
        } else {
            TimeoutResolution(baseMillis, TimeoutSource.BASE)
        }
    }

    companion object {

        /** API 29+ configuration; [recommendedMillis] wraps AccessibilityManager. */
        fun api29(
            recommendedMillis: () -> Long?,
            baseMillis: Long = BASE_TIMEOUT_MILLIS,
        ): ApprovalTimeout = ApprovalTimeout(baseMillis, recommendedMillis, { false }, api29Plus = true)

        /** API 26-28 configuration; accessibility-stay behavior when enabled. */
        fun api26To28(
            accessibilityEnabled: () -> Boolean,
            baseMillis: Long = BASE_TIMEOUT_MILLIS,
        ): ApprovalTimeout = ApprovalTimeout(baseMillis, { null }, accessibilityEnabled, api29Plus = false)
    }
}
