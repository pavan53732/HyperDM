package com.hyperdm.browser.protection

/** Category of a blocked request, shown in the tab's protection panel. */
enum class BlockReason {
    FILTER_RULE,
    AD_RULE,
    UNWANTED_NAVIGATION,
    UNSOLICITED_POPUP,
    EXTERNAL_APP_LAUNCH,
    DRIVE_BY_DOWNLOAD,
    /** Category of a rule blocked by the live extension request matcher. */
    NETWORK_REQUEST,
}

/** Host-only block provenance. Raw page URLs and cookies never enter this record. */
data class BlockEvent(
    val reason: BlockReason,
    val destinationHost: String,
    val atEpochMs: Long,
    /** Serialized rules consist of host/path, never a full request URL. */
    val matchedRule: String? = null,
    val sourceName: String? = null,
)
