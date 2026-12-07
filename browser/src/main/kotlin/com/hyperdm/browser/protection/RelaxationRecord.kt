package com.hyperdm.browser.protection

/**
 * Temporary relaxation record for a tab (see ARCHITECTURE.md).
 *
 * The previous level is kept for Undo. Relaxation ends on Undo, tab close,
 * navigation to another site, or after 10 minutes, whichever comes first.
 */
data class RelaxationRecord(
    val site: SiteKey,
    val previousLevel: ProtectionLevel,
    val relaxedAtEpochMs: Long,
    val expiresAtEpochMs: Long,
)
