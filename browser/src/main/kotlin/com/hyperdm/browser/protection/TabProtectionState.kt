package com.hyperdm.browser.protection

/** Immutable snapshot of one tab's protection state, surfaced to the UI. */
data class TabProtectionState(
    val level: ProtectionLevel = ProtectionLevel.STANDARD,
    val relaxation: RelaxationRecord? = null,
    val recentBlocks: List<BlockEvent> = emptyList(),
    val pendingApprovals: Map<String, PendingApproval> = emptyMap(),
    val notices: Map<String, ExplicitLinkNotice> = emptyMap(),
) {
    /** True while a "Protection relaxed" indicator should show. */
    val relaxed: Boolean get() = level == ProtectionLevel.RELAXED && relaxation != null

    val relaxedSite: SiteKey? get() = relaxation?.site
}
