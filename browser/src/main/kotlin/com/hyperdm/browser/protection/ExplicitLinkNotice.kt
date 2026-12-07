package com.hyperdm.browser.protection

/**
 * Quiet "Blocked by ad protection" notice for a visible link the user
 * deliberately activated. Offers a one-time Proceed for exactly
 * [destinationUrl].
 */
data class ExplicitLinkNotice(
    val id: String,
    val destinationUrl: String,
    /** Redacted destination host for the notice. */
    val destinationHost: String,
    val shownAtEpochMs: Long,
)
