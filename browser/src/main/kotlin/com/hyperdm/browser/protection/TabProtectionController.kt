package com.hyperdm.browser.protection

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class MatchedFilterRule(val sourceName: String, val rule: String)

/** Input for a one-time "Open anyway?" approval request. */
data class ApprovalRequest(
    val destinationUrl: String,
    val destinationHost: String,
    val disposition: ApprovalDisposition,
    val activationId: String? = null,
)

/** Input for the quiet explicit-link notice. */
data class ExplicitLinkRequest(
    val destinationUrl: String,
    val destinationHost: String,
)

/** Result of approving a pending "Open anyway?" chip. */
data class ApprovedAction(
    val destinationUrl: String,
    val disposition: ApprovalDisposition,
)

/**
 * Per-tab protection state machine.
 *
 * Owns the tab's protection level, temporary relaxation (Page broken? / Undo),
 * recent block records for the protection panel, one-time approvals ("Open
 * anyway?"), and quiet explicit-link notices ("Blocked by ad protection").
 *
 * All state is in memory only, including for private tabs; nothing here persists.
 * Two tabs on the same site hold independent state: create one controller per tab
 * ([ProtectionRegistry]).
 *
 * Invariants:
 * - Relaxation always records the previous level, and is undone by Undo, tab
 *   close, navigation to another site, or after 10 minutes, whichever comes first.
 * - Approvals apply only to one exact destination and disposition, and are
 *   invalidated by expiry, dismissal, approval, a new document, or tab close.
 * - Ad-rule matches and no-input attempts are silent (panel record only); a
 *   visible link deliberately activated and matched by an ad rule may show the
 *   quiet notice with a one-time Proceed.
 */
class TabProtectionController(
    initialTabId: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private val _state = MutableStateFlow(TabProtectionState())
    /** Current tab lease; actor thread and reset semantics remain per-session. */
    var tabId: String = initialTabId
        private set
    val state: StateFlow<TabProtectionState> = _state.asStateFlow()

    /** Prunes expired state, then returns the current snapshot. */
    fun snapshot(now: Long = clock()): TabProtectionState {
        pruneExpired(now)
        return _state.value
    }

    // --------------------------------------------------------------- relaxation

    /**
     * Relaxes protection for [site] in this tab for 10 minutes, recording the
     * previous level for Undo. Refreshes the expiry when already relaxed for the
     * same site; any relaxation for a different site is undone first.
     */
    fun relaxForSite(site: SiteKey, now: Long = clock()): TabProtectionState {
        require(site.value.isNotBlank()) { "site must not be blank" }
        val current = snapshot(now)
        val rel = current.relaxation
        if (rel?.site == site) {
            update {
                it.copy(relaxation = rel.copy(expiresAtEpochMs = now + ApprovalTimeoutPolicy.RELAXATION_DURATION_MS))
            }
        } else {
            update { st ->
                val base = undoInternal(st)
                base.copy(
                    level = ProtectionLevel.RELAXED,
                    relaxation = RelaxationRecord(
                        site = site,
                        previousLevel = base.level,
                        relaxedAtEpochMs = now,
                        expiresAtEpochMs = now + ApprovalTimeoutPolicy.RELAXATION_DURATION_MS,
                    ),
                )
            }
        }
        return snapshot(now)
    }

    /** Restores the previous protection level; no-op when not relaxed. */
    fun undoRelaxation(now: Long = clock()): TabProtectionState {
        update(::undoInternal)
        return snapshot(now)
    }

    /**
     * Restores the snapshot when the active top-level site changes away from the
     * relaxed site (navigation to another site). A null site is ignored: callers
     * report the committed top-level site, and transient loading states must not
     * tear down an active relaxation.
     */
    fun onActiveSiteChanged(site: SiteKey?, now: Long = clock()): TabProtectionState {
        val s = snapshot(now)
        val rel = s.relaxation
        if (rel != null && site != null && site != rel.site) {
            update(::undoInternal)
        }
        return snapshot(now)
    }

    /** Whether this tab is currently relaxed for [site]. */
    fun isRelaxedFor(site: SiteKey, now: Long = clock()): Boolean {
        val s = snapshot(now)
        return s.relaxed && s.relaxedSite == site
    }

    // ------------------------------------------------------------------ blocks

    /** Records a bounded block event, newest first, for the protection panel. */
    fun recordBlock(reason: BlockReason, destinationHost: String, now: Long = clock(), matchedRule: MatchedFilterRule? = null): TabProtectionState {
        require(destinationHost.isNotBlank()) { "destinationHost must not be blank" }
    val event = BlockEvent(reason, destinationHost, now, matchedRule?.rule?.take(500), matchedRule?.sourceName?.take(100))
        update { st ->
            st.copy(
                recentBlocks = (listOf(event) + st.recentBlocks)
                    .take(ApprovalTimeoutPolicy.MAX_RECENT_BLOCKS),
            )
        }
        return snapshot(now)
    }

    /** Records an observed subresource request (allowed or blocked) for the Page Resources inspector. */
    fun recordResource(
        host: String,
        resourceType: String,
        allowed: Boolean,
        reason: BlockReason? = null,
        now: Long = clock(),
    ) {
        if (host.isBlank()) return
        val entry = PageResourceEvent(
            host = host.take(253),
            resourceType = resourceType.ifBlank { "resource" }.take(32),
            allowed = allowed,
            reason = reason,
            timestamp = now,
        )
        update { st ->
            st.copy(
                recentResources = (listOf(entry) + st.recentResources).take(100),
            )
        }
    }

    // ---------------------------------------------------------------- approval

    /**
     * Requests the "Open anyway?" chip for a blocked initial HTTP(S) destination
     * after trusted input. Repeat requests for the same destination (e.g. a same-
     * tab fallback after a denied popup, or repeats within one activation) coalesce
     * into the existing chip and never replace it. A fresh trusted action can show
     * a new chip after the previous one is consumed or dismissed.
     */
    fun requestApproval(
        request: ApprovalRequest,
        accessibility: AccessibilityInfo = AccessibilityInfo(),
        now: Long = clock(),
    ): TabProtectionState {
        require(isHttpDestination(request.destinationUrl)) { "Approval requires an HTTP(S) destination" }
        val current = snapshot(now)
        if (current.pendingApprovals.values.any { it.destinationUrl == request.destinationUrl }) {
            return current
        }
        val validFor = ApprovalTimeoutPolicy.approvalValidForMillis(accessibility)
        val id = request.activationId?.let { "$it|${request.destinationUrl}" }
            ?: "${request.disposition}:${request.destinationUrl}"
        update { st ->
            st.copy(
                pendingApprovals = st.pendingApprovals + (
                    id to PendingApproval(
                        id = id,
                        destinationUrl = request.destinationUrl,
                        destinationHost = request.destinationHost,
                        disposition = request.disposition,
                        shownAtEpochMs = now,
                        expiresAtEpochMs = validFor?.let { now + it },
                    )
                    ),
            )
        }
        return snapshot(now)
    }

    /**
     * Consumes the approval and returns the action to perform. Returns null when
     * the approval is absent or expired (an expired approval cannot be used).
     */
    fun approve(id: String, now: Long = clock()): ApprovedAction? {
        pruneExpired(now)
        val approval = _state.value.pendingApprovals[id] ?: return null
        update { st -> st.copy(pendingApprovals = st.pendingApprovals - id) }
        return ApprovedAction(approval.destinationUrl, approval.disposition)
    }

    /** Dismisses a pending approval without navigating. */
    fun dismissApproval(id: String, now: Long = clock()): TabProtectionState {
        update { st -> st.copy(pendingApprovals = st.pendingApprovals - id) }
        return snapshot(now)
    }

    // ------------------------------------------------ explicit-link quiet notice

    /**
     * Shows the quiet "Blocked by ad protection" notice for a visible link the
     * user deliberately activated. One notice per exact destination; a fresh
     * trusted action can show a new notice after the old one is consumed or
     * dismissed.
     */
    fun showExplicitLinkNotice(request: ExplicitLinkRequest, now: Long = clock()): TabProtectionState {
        require(isHttpDestination(request.destinationUrl)) { "Notice requires an HTTP(S) destination" }
        if (_state.value.notices.values.any { it.destinationUrl == request.destinationUrl }) {
            return snapshot(now)
        }
        val id = "${request.destinationUrl}#$now"
        update { st ->
            st.copy(
                notices = st.notices + (
                    id to ExplicitLinkNotice(id, request.destinationUrl, request.destinationHost, now)
                    ),
            )
        }
        return snapshot(now)
    }

    /** Consumes the one-time Proceed and returns the exact destination; null if absent. */
    fun proceedExplicitLink(id: String, now: Long = clock()): String? {
        val notice = _state.value.notices[id] ?: return null
        update { st -> st.copy(notices = st.notices - id) }
        return notice.destinationUrl
    }

    /** Dismisses a quiet notice without navigating. */
    fun dismissNotice(id: String, now: Long = clock()): TabProtectionState {
        update { st -> st.copy(notices = st.notices - id) }
        return snapshot(now)
    }

    // ------------------------------------------------------------- navigation outcomes

    /**
     * Consumes a navigation-policy outcome (Assignments 6/7).
     *
     * - Ad-rule matches and no-input attempts are recorded silently for the panel.
     * - A trusted non-ad blocked initial HTTP(S) destination becomes an "Open
     *   anyway?" chip.
     * - An ad-listed visible link that was deliberately activated becomes the quiet
     *   "Blocked by ad protection" notice with a one-time Proceed.
     */
    fun onNavigationPolicyOutcome(
        outcome: NavigationPolicyOutcome,
        accessibility: AccessibilityInfo = AccessibilityInfo(),
        now: Long = clock(),
    ): TabProtectionState {
        if (outcome !is NavigationPolicyOutcome.Blocked) return snapshot(now)
        if (outcome.destinationHost.isNotBlank()) {
            recordBlock(outcome.reason, outcome.destinationHost, now)
        }

        if (outcome.reason == BlockReason.AD_RULE) {
            if (outcome.trustedActivation && outcome.visibleDeliberateLink && outcome.destinationUrl != null) {
                showExplicitLinkNotice(
                    ExplicitLinkRequest(outcome.destinationUrl, outcome.destinationHost),
                    now,
                )
            }
            return snapshot(now)
        }

        if (outcome.reason == BlockReason.UNWANTED_NAVIGATION &&
            outcome.trustedActivation &&
            outcome.disposition != null &&
            outcome.destinationUrl != null
        ) {
            requestApproval(
                ApprovalRequest(
                    destinationUrl = outcome.destinationUrl,
                    destinationHost = outcome.destinationHost,
                    disposition = outcome.disposition,
                    activationId = outcome.activationId,
                ),
                accessibility,
                now,
            )
        }
        return snapshot(now)
    }

    // ------------------------------------------------------------ invalidation

    /**
     * A new document commits: pending approvals (all versions) and quiet notices
     * invalidate. Relaxation for the current site survives a reload of the same
     * site (that is the point of "Page broken?").
     */
    fun onDocumentChanged(now: Long = clock()): TabProtectionState {
        update { st -> st.copy(pendingApprovals = emptyMap(), notices = emptyMap()) }
        return snapshot(now)
    }

    /** Tab close: drop all in-memory protection state. */
    fun close() {
        _state.value = TabProtectionState()
    }

    /** Rebind an idle pooled renderer; no approvals, blocks or relaxation cross tabs. */
    internal fun rebind(tabId: String) {
        this.tabId = tabId
        close()
    }

    // ----------------------------------------------------------------- internal

    private fun pruneExpired(now: Long) {
        update { st ->
            var s = st
            val rel = st.relaxation
            if (rel != null && now >= rel.expiresAtEpochMs) {
                s = s.copy(level = rel.previousLevel, relaxation = null)
            }
            val approvals = s.pendingApprovals
                .filterValues { it.expiresAtEpochMs == null || now < it.expiresAtEpochMs }
            if (approvals.size != s.pendingApprovals.size) {
                s = s.copy(pendingApprovals = approvals)
            }
            s
        }
    }

    private fun undoInternal(st: TabProtectionState): TabProtectionState {
        val rel = st.relaxation ?: return st
        return st.copy(level = rel.previousLevel, relaxation = null)
    }

    private fun update(transform: (TabProtectionState) -> TabProtectionState) {
        _state.update(transform)
    }

    private fun isHttpDestination(url: String): Boolean =
        url.startsWith("https://") || url.startsWith("http://")
}
