package com.hyperdm.browser.protection

/**
 * Platform accessibility inputs used to compute the one-time approval timeout.
 *
 * On API 29+, the app supplies [accessibleTimeoutMillis] from
 * `AccessibilityManager.getRecommendedTimeoutMillis(FLAG_CONTENT_TEXT or
 * FLAG_CONTENT_CONTROLS, base)`. Below API 29 it is null.
 */
data class AccessibilityInfo(
    val accessibleTimeoutMillis: Long? = null,
    val accessibilityEnabled: Boolean = false,
)
