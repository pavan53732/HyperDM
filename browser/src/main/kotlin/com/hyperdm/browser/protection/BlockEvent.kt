package com.hyperdm.browser.protection

/** Category of a blocked request, shown in the tab's protection panel. */
enum class BlockReason {

    /** Matched a navigation ad rule (silent unless a visible link was deliberately activated). */
    AD_RULE,

    /** Cross-site or script-initiated navigation blocked after trusted input (non-ad). */
    UNWANTED_NAVIGATION,

    /** New-tab/popup attempt without trusted activation. */
    UNSOLICITED_POPUP,

    /** Unsolicited external-app launch attempt. */
    EXTERNAL_APP_LAUNCH,

    /** Drive-by download safeguard triggered. */
    DRIVE_BY_DOWNLOAD,
}

/**
 * One bounded block record shown in the protection panel.
 *
 * Only the redacted destination host is stored; full URLs and credential material
 * never enter this record or the panel.
 */
data class BlockEvent(
    val reason: BlockReason,
    val destinationHost: String,
    val atEpochMs: Long,
)
