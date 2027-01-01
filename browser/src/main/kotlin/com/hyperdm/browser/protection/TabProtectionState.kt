package com.hyperdm.browser.protection

/** One observed subresource request for the current tab's Page Resources inspector. */
data class PageResourceEvent(
    val host: String,
    val resourceType: String,
    val allowed: Boolean,
    val reason: BlockReason? = null,
    val timestamp: Long = 0L,
)

/** Immutable snapshot of one tab's protection state, surfaced to the UI. */
data class TabProtectionState(
    val level: ProtectionLevel = ProtectionLevel.STANDARD,
    val relaxation: RelaxationRecord? = null,
    val recentBlocks: List<BlockEvent> = emptyList(),
    val recentResources: List<PageResourceEvent> = emptyList(),
    val pendingApprovals: Map<String, PendingApproval> = emptyMap(),
    val notices: Map<String, ExplicitLinkNotice> = emptyMap(),
) {
    /** True while a "Protection relaxed" indicator should show. */
    val relaxed: Boolean get() = level == ProtectionLevel.RELAXED && relaxation != null

    val relaxedSite: SiteKey? get() = relaxation?.site
}
