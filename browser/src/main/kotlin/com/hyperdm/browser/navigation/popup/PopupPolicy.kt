package com.hyperdm.browser.navigation.popup

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Visible chip state for the one-time "Open anyway?" approval. */
data class ApprovalChipState(
    val destination: String,
    val destinationHost: String,
    val disposition: RequestDisposition,
    val activationId: ActivationId,
    val requestedAtEpochMs: Long,
    val expiresAtEpochMs: Long,
    val timeoutSource: TimeoutSource,
    val baseTimeoutMillis: Long,
)

/** Quiet "Blocked by ad protection" notice for a deliberately activated visible ad-listed link. */
data class AdNoticeState(
    val destination: String,
    val destinationHost: String,
    val disposition: RequestDisposition,
    val activationId: ActivationId,
)

/**
 * Popup/new-session policy (Assignment 6).
 *
 * One instance per tab. Decisions:
 * - ad-rule match without a trusted visible-link activation -> silent block (recorded);
 * - ad-rule match on a deliberately activated visible link -> silent block plus the
 *   quiet "Blocked by ad protection" notice with a one-time Proceed
 *   ([proceedAdNotice]);
 * - no trusted input -> silent block (recorded);
 * - trusted gesture on the player's Play control -> silent block (recorded); a trusted
 *   Play tap authorizes no popup;
 * - trusted activation of a visible link matching the destination ->
 *   [PopupDecision.ALLOW_NEW_TAB];
 * - recognized user-initiated sign-in flow -> [PopupDecision.ALLOW_SIGNIN];
 * - any other blocked initial HTTP(S) destination after trusted input -> the one-time
 *   "Open anyway?" approval chip ([PopupDecision.BLOCK_SHOW_APPROVAL]).
 *
 * The approval chip: at most one per trusted activation (repeats are coalesced), an
 * 8-second base timeout resolved through [ApprovalTimeout] (API 29+ recommended system
 * timeout, API 26-28 accessibility-stay behavior), no new tab before approval, and
 * invalidation on a new document or tab close. A later same-tab fallback never replaces
 * a pending popup approval.
 *
 * Intended to run on the main thread, where the browser integration dispatches engine
 * callbacks; the class is not internally synchronized.
 */
class PopupPolicy(
    private val context: PopupTabContext,
    private val adRules: AdRuleMatcher,
    private val timeout: ApprovalTimeout = ApprovalTimeout(),
    private val recorder: BlockRecorder = BlockRecorder.NoOp,
    private val clock: () -> Long = System::currentTimeMillis,
    private val popupExceptionAllowed: (sourceSite: String, destinationOrigin: String) -> Boolean =
        { _, _ -> false },
) {

    private val _approval = MutableStateFlow<ApprovalChipState?>(null)
    private val _adNotice = MutableStateFlow<AdNoticeState?>(null)

    /** Approval chip visibility; null means no active chip. */
    val approvalState: StateFlow<ApprovalChipState?> = _approval.asStateFlow()

    /** Quiet ad-protection notice visibility; null means no active notice. */
    val adNoticeState: StateFlow<AdNoticeState?> = _adNotice.asStateFlow()

    init {
        context.onDocumentChange { _, _ -> invalidate() }
    }

    /**
     * Decides a page-requested new tab or same-tab fallback.
     *
     * Requests stamped with a tab/document pair that is no longer current are stale and
     * ignored: they are answered [PopupDecision.SILENT_BLOCK] but recorded nowhere.
     */
    fun decide(request: PopupRequest, activation: UserActivation): PopupDecision {
        if (request.tabId != context.tabId || request.documentId != context.currentDocumentId) {
            return PopupDecision.SILENT_BLOCK
        }

        val destinationNormalized = Urls.normalize(request.destination)
        if (destinationNormalized == null) {
            // Non-HTTP(S) schemes (app launches, javascript:, mailto:, ...) are never
            // eligible for a one-time approval; scheme and app-launch safeguards stay
            // active regardless of activation.
            record(BlockReason.NON_HTTP_SCHEME, request)
            return PopupDecision.SILENT_BLOCK
        }

        // A saved user exception (source site -> exact destination origin) allows the popup
        // before any unsolicited-popup blocking. It only applies to new-tab popups: a
        // same-tab fallback is an ordinary navigation and is judged by the redirect policy.
        val sourceSite = request.sourceSite
        if (request.disposition == RequestDisposition.NEW_TAB &&
            sourceSite != null &&
            popupExceptionAllowed(sourceSite, request.destination)
        ) {
            return PopupDecision.ALLOW_NEW_TAB
        }

        val target = activation.target
        val linkMatch = activation.isTrusted &&
            target is ActivationTarget.Link &&
            target.visible &&
            Urls.normalize(target.href) == destinationNormalized
        val adMatch = adRules.matches(request)

        return when {
            adMatch -> {
                if (linkMatch) {
                    activation.activationId?.let { activationId ->
                        _adNotice.value = AdNoticeState(
                            destination = request.destination,
                            destinationHost = Urls.hostOf(request.destination),
                            disposition = request.disposition,
                            activationId = activationId,
                        )
                    }
                }
                record(BlockReason.AD_RULE, request)
                PopupDecision.SILENT_BLOCK
            }

            !activation.isTrusted -> {
                record(BlockReason.NO_INPUT, request)
                PopupDecision.SILENT_BLOCK
            }

            target is ActivationTarget.PlayControl -> {
                record(BlockReason.PLAY_TRIGGERED, request)
                PopupDecision.SILENT_BLOCK
            }

            linkMatch -> PopupDecision.ALLOW_NEW_TAB

            target is ActivationTarget.SignInControl -> PopupDecision.ALLOW_SIGNIN

            else -> offerApproval(request, activation)
        }
    }

    /** Active, unexpired approval chip, or null. */
    fun pendingApproval(): ApprovalChipState? {
        val pending = _approval.value ?: return null
        if (clock() >= pending.expiresAtEpochMs) {
            _approval.value = null
            return null
        }
        return pending
    }

    /**
     * Executes the displayed approval: returns the retained requested disposition (the
     * caller navigates the current tab for a same-tab request or opens a fresh
     * browser-initiated tab without an opener for a new-tab request). Returns null when
     * nothing is pending or the approval has expired; expired approvals cannot be used.
     */
    fun approve(): RequestDisposition? {
        val pending = pendingApproval() ?: return null
        _approval.value = null
        return pending.disposition
    }

    /** Dismisses the approval chip without acting on it. */
    fun dismiss() {
        _approval.value = null
    }

    /** Active quiet ad-protection notice, or null. */
    fun pendingAdNotice(): AdNoticeState? = _adNotice.value

    /**
     * Consumes the quiet "Blocked by ad protection" notice and returns the requested
     * disposition so the caller can perform the one-time Proceed for that exact
     * HTTP(S) destination.
     */
    fun proceedAdNotice(): RequestDisposition? {
        val notice = _adNotice.value ?: return null
        _adNotice.value = null
        return notice.disposition
    }

    /** Dismisses the ad notice without acting on it. */
    fun dismissAdNotice() {
        _adNotice.value = null
    }

    /** Invalidates pending approvals and notices; call when the tab closes. */
    fun onTabClosed() {
        invalidate()
    }

    private fun offerApproval(request: PopupRequest, activation: UserActivation): PopupDecision {
        val activationId = activation.activationId ?: return PopupDecision.SILENT_BLOCK
        val existing = _approval.value
        if (existing != null && existing.activationId == activationId) {
            // Coalesce repeat requests from the same activation: keep the first chip.
            return PopupDecision.BLOCK_SHOW_APPROVAL
        }

        val resolution = timeout.resolve()
        val now = clock()
        val expiresAt = when (resolution.source) {
            TimeoutSource.ACCESSIBILITY_STAYS -> Long.MAX_VALUE
            else -> saturatingAdd(now, resolution.millis)
        }

        _approval.value = ApprovalChipState(
            destination = request.destination,
            destinationHost = Urls.hostOf(request.destination),
            disposition = request.disposition,
            activationId = activationId,
            requestedAtEpochMs = now,
            expiresAtEpochMs = expiresAt,
            timeoutSource = resolution.source,
            baseTimeoutMillis = timeout.baseMillis,
        )
        record(BlockReason.AWAITING_APPROVAL, request)
        return PopupDecision.BLOCK_SHOW_APPROVAL
    }

    private fun record(reason: BlockReason, request: PopupRequest) {
        recorder.record(
            ProtectionEntry(
                tabId = context.tabId,
                documentId = request.documentId,
                reason = reason,
                destinationHost = Urls.hostOf(request.destination),
                atEpochMs = clock(),
            )
        )
    }

    private fun invalidate() {
        _approval.value = null
        _adNotice.value = null
    }

    private fun saturatingAdd(a: Long, b: Long): Long =
        if (b > Long.MAX_VALUE - a) Long.MAX_VALUE else a + b
}
