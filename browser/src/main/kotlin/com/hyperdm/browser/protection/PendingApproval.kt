package com.hyperdm.browser.protection

/**
 * A one-time "Open anyway?" approval.
 *
 * The approval applies only to [destinationUrl] and [disposition]. It lives in
 * memory only (including private tabs) and is invalidated by expiry, dismissal,
 * approval, a new document, or tab close.
 */
data class PendingApproval(
    val id: String,
    val destinationUrl: String,
    /** Redacted destination host for the chip; never credential material. */
    val destinationHost: String,
    val disposition: ApprovalDisposition,
    val shownAtEpochMs: Long,
    /**
     * Expiry epoch ms; null means the chip stays until dismissal, approval, a new
     * document, or tab close (API 26-28 with accessibility enabled).
     */
    val expiresAtEpochMs: Long?,
) {
    val hasTimeout: Boolean get() = expiresAtEpochMs != null
}
