package com.hyperdm.browser.geckoview

import com.hyperdm.browser.navigation.popup.ActivationId
import com.hyperdm.browser.navigation.popup.ActivationKind
import com.hyperdm.browser.navigation.popup.ActivationTarget
import com.hyperdm.browser.navigation.popup.AdNoticeState
import com.hyperdm.browser.navigation.popup.AdRuleMatcher
import com.hyperdm.browser.navigation.popup.ApprovalChipState
import com.hyperdm.browser.navigation.popup.ApprovalTimeout
import com.hyperdm.browser.navigation.popup.BlockRecorder
import com.hyperdm.browser.navigation.popup.PopupDecision
import com.hyperdm.browser.navigation.popup.PopupPolicy
import com.hyperdm.browser.navigation.popup.PopupRequest
import com.hyperdm.browser.navigation.popup.PopupTabContext
import com.hyperdm.browser.navigation.popup.RequestDisposition
import com.hyperdm.browser.navigation.popup.TimeoutSource
import com.hyperdm.browser.navigation.popup.Urls
import com.hyperdm.browser.navigation.popup.UserActivation
import com.hyperdm.browser.manage.SiteProtectionLevelSource
import com.hyperdm.browser.navigation.redirect.DefaultSiteKeyProvider
import com.hyperdm.browser.navigation.redirect.NavigationAdRuleMatcher
import com.hyperdm.browser.navigation.redirect.NavigationTrigger
import com.hyperdm.browser.navigation.redirect.RedirectOutcome
import com.hyperdm.browser.navigation.redirect.RedirectPolicy
import com.hyperdm.browser.navigation.redirect.SiteKeyProvider
import com.hyperdm.browser.navigation.redirect.UrlNormalization
import com.hyperdm.browser.navigation.redirect.NavigationRequest as RedirectNavigationRequest
import com.hyperdm.browser.navigation.redirect.BlockReason as RedirectBlockReason
import com.hyperdm.browser.protection.ApprovalDisposition
import com.hyperdm.browser.protection.NavigationPolicyOutcome
import com.hyperdm.browser.protection.ProtectionLevel
import com.hyperdm.browser.protection.SiteKey
import com.hyperdm.browser.protection.TabProtectionController
import com.hyperdm.browser.protection.BlockReason as ProtectionBlockReason
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A same-tab hand-off approval offered by the redirect policy.
 *
 * In-memory only: [destinationUrl] is retained for the exact-destination approval and is
 * never logged or persisted. UI should render [destinationHost].
 */
data class HandoffApproval(
    val destinationUrl: String,
    val destinationHost: String,
    val documentId: String,
    val activationId: String?,
    val requestedAtEpochMs: Long,
    val expiresAtEpochMs: Long,
)

/**
 * A user-initiated external-app hand-off awaiting explicit browser confirmation.
 *
 * Nothing is launched by the policy adapter; the app performs the launch only after
 * [LiveNavigationPolicyHooks.confirmExternalLaunch] returns the destination.
 */
data class PendingExternalLaunch(
    val destinationUrl: String,
    val destinationHost: String,
    val requestedAtEpochMs: Long,
)

/**
 * Concrete [NavigationPolicyHooks] composing the popup, redirect, and tab-protection
 * policies into one live adapter.
 *
 * ## Mapping
 * - Top-level load requests become redirect-policy requests. Initial navigations and
 *   redirect hops are evaluated identically; a [RedirectOutcome.Block] denies the hop,
 *   and a [RedirectOutcome.OfferApproval] is surfaced as a one-time [HandoffApproval]
 *   (mirrored into the tab's [TabProtectionController]) while the hop is denied.
 * - New-session requests become popup-policy requests with the current tab/document and
 *   the latest trusted activation. A silently blocked popup is reported to the redirect
 *   policy through [RedirectPolicy.recordPopupDenied] so a later same-tab fallback is
 *   recognized as [RedirectBlockReason.POPUP_FALLBACK].
 * - External responses are routed to [RedirectPolicy.evaluateExternalLaunch]; the
 *   adapter never launches an app by itself.
 * - A committed document invalidates redirect approvals, popup approvals/notices
 *   (through the popup context listener), protection approvals/notices, and the
 *   remembered activation.
 *
 * ## Threading
 * Main-thread confined, like [PopupPolicy] and [TabProtectionController]: the browser
 * integration dispatches engine callbacks on the main thread and this class is not
 * internally synchronized.
 *
 * ## Privacy
 * Nothing here logs. Full destinations live only in in-memory state needed for an exact
 * one-time approval; panel and diagnostic surfaces receive redacted hosts.
 */
class LiveNavigationPolicyHooks(
    private val context: PopupTabContext,
    private val protection: TabProtectionController,
    private val adRules: AdRuleMatcher = AdRuleMatcher { false },
    private val navigationAdRules: NavigationAdRuleMatcher = NavigationAdRuleMatcher { false },
    private val siteKeyProvider: SiteKeyProvider = DefaultSiteKeyProvider,
    private val timeout: ApprovalTimeout = ApprovalTimeout(),
    private val recorder: BlockRecorder = BlockRecorder.NoOp,
    private val clock: () -> Long = System::currentTimeMillis,
    private val currentUrl: () -> String = { context.sourceOrigin ?: "" },
    private val popupExceptionAllowed: (sourceSite: String, destinationOrigin: String) -> Boolean =
        { _, _ -> false },
    private val protectionLevel: SiteProtectionLevelSource =
        SiteProtectionLevelSource { ProtectionLevel.STANDARD },
) : NavigationPolicyHooks {

    /**
     * True when the current site is relaxed: either the tab's temporary relaxation ("Page
     * broken?") or a durable per-site preference. Relaxed sites skip ad-rule gating only;
     * popup, hand-off, external-launch, and scheme safeguards stay active.
     */
    private fun isRelaxed(): Boolean {
        if (protection.snapshot().level == ProtectionLevel.RELAXED) return true
        val url = currentUrl()
        if (url.isBlank()) return false
        return protectionLevel.levelFor(SiteKey(siteKeyProvider.siteKey(url))) ==
            ProtectionLevel.RELAXED
    }

    /** Ad-rule matchers with the site's protection level applied. */
    private val effectiveAdRules = AdRuleMatcher { request -> !isRelaxed() && adRules.matches(request) }

    private val effectiveNavigationAdRules = NavigationAdRuleMatcher { url ->
        !isRelaxed() && navigationAdRules.matchesNavigationAdRule(url)
    }

    private val redirectPolicy = RedirectPolicy(effectiveNavigationAdRules, siteKeyProvider)

    private val popupPolicy = PopupPolicy(
        context = context,
        adRules = effectiveAdRules,
        timeout = timeout,
        recorder = recorder,
        clock = clock,
        popupExceptionAllowed = popupExceptionAllowed,
    )

    private val _pendingHandoff = MutableStateFlow<HandoffApproval?>(null)

    /** Pending same-tab hand-off approval; null when none is active. */
    val pendingHandoff: StateFlow<HandoffApproval?> = _pendingHandoff.asStateFlow()

    private val _pendingExternalLaunch = MutableStateFlow<PendingExternalLaunch?>(null)

    /** User-initiated app hand-off awaiting explicit confirmation; null when none. */
    val pendingExternalLaunch: StateFlow<PendingExternalLaunch?> =
        _pendingExternalLaunch.asStateFlow()

    private val _lastBlockReason = MutableStateFlow<RedirectBlockReason?>(null)

    /** Redacted reason of the last redirect-policy block, for tests and the protection UI. */
    val lastBlockReason: StateFlow<RedirectBlockReason?> = _lastBlockReason.asStateFlow()

    /** Popup approval chip state, owned by the popup policy. */
    val popupApproval: StateFlow<ApprovalChipState?> get() = popupPolicy.approvalState

    /** Quiet ad-protection notice state, owned by the popup policy. */
    val popupAdNotice: StateFlow<AdNoticeState?> get() = popupPolicy.adNoticeState

    private var activation = UserActivation()

    private var lastNewWindowGesture = false

    private var handoffRequest: RedirectNavigationRequest? = null

    private var handoffApprovalId: String? = null

    private val deniedPopups = mutableSetOf<DeniedPopup>()

    init {
        // The popup policy registers its own listener first, so it invalidates before this one.
        context.onDocumentChange { oldDocumentId, _ ->
            redirectPolicy.onDocumentChanged(oldDocumentId)
            deniedPopups.removeAll { it.documentId == oldDocumentId }
            clearHandoff()
            _pendingExternalLaunch.value = null
            _lastBlockReason.value = null
            activation = UserActivation()
            lastNewWindowGesture = false
            protection.onDocumentChanged()
            currentUrl().takeIf { it.isNotBlank() }?.let {
                protection.onActiveSiteChanged(SiteKey(siteKeyProvider.siteKey(it)))
            }
        }
    }

    // ---------------------------------------------------------------- activation input

    /**
     * Records the trusted activation supplied by the gesture/DOM observation layer.
     *
     * The activation is retained until the next one arrives or the document changes.
     * Requests without a trusted activation are never authorized.
     */
    fun recordActivation(activation: UserActivation) {
        this.activation = activation
    }

    // ------------------------------------------------------------- navigation hooks

    override fun onLoadRequest(request: NavigationRequest): NavigationAction {
        if (request.isSubframe) return NavigationAction.ALLOW
        if (request.target == NavigationTarget.NEW) {
            // The popup itself is decided in onNewSession; remember the gesture for it.
            lastNewWindowGesture = request.hasUserGesture
            return NavigationAction.ALLOW
        }
        return decideRedirect(request, ApprovalDisposition.SAME_TAB)
    }

    override fun onSubframeLoadRequest(request: NavigationRequest): NavigationAction =
        NavigationAction.ALLOW

    override fun onNewSession(request: NewSessionRequest): NewSessionAction {
        val hasGesture = request.hasUserGesture || lastNewWindowGesture
        lastNewWindowGesture = false
        val act = activationFor(hasGesture)
        val popupRequest = PopupRequest(
            destination = request.url,
            disposition = RequestDisposition.NEW_TAB,
            tabId = context.tabId,
            documentId = context.currentDocumentId,
            sourceSite = currentUrl().takeIf { it.isNotBlank() }?.let(siteKeyProvider::siteKey),
        )
        val decision = popupPolicy.decide(popupRequest, act)
        mirrorPopupOutcome(popupRequest, act, decision)
        return when (decision) {
            PopupDecision.ALLOW_NEW_TAB, PopupDecision.ALLOW_SIGNIN -> NewSessionAction.ALLOW
            PopupDecision.SILENT_BLOCK, PopupDecision.BLOCK_SHOW_APPROVAL -> NewSessionAction.DENY
        }
    }

    override fun onExternalResponse(request: ExternalResponseRequest) {
        val scheme = UrlNormalization.schemeOf(request.url)
        val isExternal = request.requestExternalApp ||
            (scheme != null && scheme != "http" && scheme != "https")
        if (!isExternal) return // Downloads and media stay with the download pipeline.

        val act = activation
        val redirectRequest = RedirectNavigationRequest(
            url = request.url,
            sourceUrl = currentUrl(),
            trigger = if (act.isTrusted) {
                NavigationTrigger.TRUSTED_ACTIVATION
            } else {
                NavigationTrigger.SCRIPT
            },
            documentId = context.currentDocumentId,
            activationId = act.activationId?.value,
        )
        when (val outcome = redirectPolicy.evaluateExternalLaunch(
            redirectRequest,
            linkedToBlockedContent = isDeniedPopupFallback(request.url, act),
        )) {
            is RedirectOutcome.RequireConfirmation -> {
                _pendingExternalLaunch.value = PendingExternalLaunch(
                    destinationUrl = outcome.destination,
                    destinationHost = Urls.hostOf(outcome.destination),
                    requestedAtEpochMs = clock(),
                )
            }

            is RedirectOutcome.Block -> {
                protection.onNavigationPolicyOutcome(
                    NavigationPolicyOutcome.Blocked(
                        reason = ProtectionBlockReason.EXTERNAL_APP_LAUNCH,
                        destinationHost = Urls.hostOf(outcome.url),
                        // Never surface an app-launch URI to the panel.
                        destinationUrl = null,
                        activationId = act.activationId?.value,
                        trustedActivation = act.isTrusted,
                    ),
                )
            }

            else -> Unit
        }
    }

    // ------------------------------------------------------------- approval actions

    /**
     * Grants the pending hand-off approval for its exact document, activation, and
     * destination. Returns false when nothing is pending or it expired; the caller then
     * re-issues the navigation, which is evaluated normally (redirect hops included).
     */
    fun approvePendingHandoff(): Boolean {
        val pending = _pendingHandoff.value ?: return false
        if (clock() >= pending.expiresAtEpochMs) {
            clearHandoff()
            return false
        }
        val request = handoffRequest ?: return false
        if (!redirectPolicy.approveHandoff(request)) return false
        handoffApprovalId?.let { protection.approve(it) }
        clearHandoff()
        return true
    }

    /** Dismisses the pending hand-off approval without navigating. */
    fun dismissPendingHandoff() {
        handoffApprovalId?.let { protection.dismissApproval(it) }
        clearHandoff()
    }

    /**
     * Consumes the popup approval and returns the retained disposition (new tab or
     * same tab). Null when nothing is pending or it expired.
     */
    fun approvePendingPopup(): RequestDisposition? {
        val chip = popupPolicy.pendingApproval()
        val disposition = popupPolicy.approve() ?: return null
        protection.snapshot().pendingApprovals.values
            .firstOrNull {
                it.destinationUrl == chip?.destination &&
                    it.disposition == disposition.toApprovalDisposition()
            }
            ?.let { protection.approve(it.id) }
        return disposition
    }

    /** Consumes the quiet ad notice and returns the one-time Proceed disposition. */
    fun proceedAdNotice(): RequestDisposition? {
        val disposition = popupPolicy.proceedAdNotice() ?: return null
        protection.snapshot().notices.values.firstOrNull()
            ?.let { protection.proceedExplicitLink(it.id) }
        return disposition
    }

    /** Dismisses the popup approval chip without opening anything. */
    fun dismissPendingPopup() {
        val chip = popupPolicy.pendingApproval()
        popupPolicy.dismiss()
        protection.snapshot().pendingApprovals.values
            .firstOrNull { it.destinationUrl == chip?.destination }
            ?.let { protection.dismissApproval(it.id) }
    }

    /** Dismisses the quiet ad notice without proceeding. */
    fun dismissAdNotice() {
        popupPolicy.dismissAdNotice()
    }

    /** Consumes a pending external hand-off and returns the destination to launch. */
    fun confirmExternalLaunch(): String? {
        val pending = _pendingExternalLaunch.value ?: return null
        _pendingExternalLaunch.value = null
        return pending.destinationUrl
    }

    /** Dismisses a pending external hand-off without launching. */
    fun dismissExternalLaunch() {
        _pendingExternalLaunch.value = null
    }

    // ---------------------------------------------------------------- redirect policy

    private fun decideRedirect(
        request: NavigationRequest,
        disposition: ApprovalDisposition,
    ): NavigationAction {
        val act = activationFor(request.hasUserGesture)
        val popupFallback = isDeniedPopupFallback(request.url, act)
        val redirectRequest = RedirectNavigationRequest(
            url = request.url,
            sourceUrl = request.triggerUri ?: currentUrl(),
            trigger = triggerFor(request, act, popupFallback),
            documentId = context.currentDocumentId,
            activationId = activationIdFor(request, act, popupFallback),
            isRedirect = request.isRedirect,
            isPopupFallback = popupFallback,
        )
        return when (val outcome = redirectPolicy.evaluate(redirectRequest)) {
            RedirectOutcome.Allow -> {
                _lastBlockReason.value = null
                protection.onNavigationPolicyOutcome(NavigationPolicyOutcome.Allowed)
                NavigationAction.ALLOW
            }

            is RedirectOutcome.Block -> {
                mirrorRedirectBlock(outcome, redirectRequest, act, disposition)
                NavigationAction.DENY
            }

            is RedirectOutcome.OfferApproval -> {
                offerHandoff(redirectRequest, outcome.destination, act, disposition)
                NavigationAction.DENY
            }

            RedirectOutcome.ApprovalPending -> NavigationAction.DENY

            is RedirectOutcome.RequireConfirmation -> {
                _pendingExternalLaunch.value = PendingExternalLaunch(
                    destinationUrl = outcome.destination,
                    destinationHost = Urls.hostOf(outcome.destination),
                    requestedAtEpochMs = clock(),
                )
                NavigationAction.DENY
            }
        }
    }

    private fun triggerFor(
        request: NavigationRequest,
        act: UserActivation,
        popupFallback: Boolean,
    ): NavigationTrigger = when {
        request.isDirectNavigation -> NavigationTrigger.TRUSTED_ACTIVATION
        popupFallback -> NavigationTrigger.SCRIPT
        act.isTrusted && act.target is ActivationTarget.SignInControl -> NavigationTrigger.SIGN_IN
        isTrustedLinkTo(request.url, act) -> NavigationTrigger.TRUSTED_ACTIVATION
        else -> NavigationTrigger.SCRIPT
    }

    private fun activationIdFor(
        request: NavigationRequest,
        act: UserActivation,
        popupFallback: Boolean,
    ): String? = when {
        popupFallback -> act.activationId?.value
        request.hasUserGesture -> act.activationId?.value
        request.isDirectNavigation -> act.activationId?.value
        else -> null
    }

    private fun mirrorRedirectBlock(
        outcome: RedirectOutcome.Block,
        request: RedirectNavigationRequest,
        act: UserActivation,
        disposition: ApprovalDisposition,
    ) {
        _lastBlockReason.value = outcome.reason
        val reason = when (outcome.reason) {
            RedirectBlockReason.AD_RULE -> ProtectionBlockReason.AD_RULE
            RedirectBlockReason.EXTERNAL_APP -> ProtectionBlockReason.EXTERNAL_APP_LAUNCH
            RedirectBlockReason.NON_HTTP_SCHEME,
            RedirectBlockReason.DESTINATION_DENIED,
            RedirectBlockReason.POPUP_FALLBACK,
            RedirectBlockReason.UNTRUSTED_CROSS_SITE -> ProtectionBlockReason.UNWANTED_NAVIGATION
        }
        protection.onNavigationPolicyOutcome(
            NavigationPolicyOutcome.Blocked(
                reason = reason,
                destinationHost = Urls.hostOf(outcome.url),
                destinationUrl = outcome.url.takeIf { Urls.normalize(it) != null },
                activationId = request.activationId,
                disposition = disposition,
                trustedActivation = act.isTrusted,
                visibleDeliberateLink = reason == ProtectionBlockReason.AD_RULE &&
                    isTrustedLinkTo(outcome.url, act),
            ),
        )
    }

    private fun offerHandoff(
        request: RedirectNavigationRequest,
        destination: String,
        act: UserActivation,
        disposition: ApprovalDisposition,
    ) {
        val resolution = timeout.resolve()
        val now = clock()
        val expiresAt = when (resolution.source) {
            TimeoutSource.ACCESSIBILITY_STAYS -> Long.MAX_VALUE
            else -> saturatingAdd(now, resolution.millis)
        }
        handoffRequest = request
        _pendingHandoff.value = HandoffApproval(
            destinationUrl = destination,
            destinationHost = Urls.hostOf(destination),
            documentId = request.documentId,
            activationId = request.activationId,
            requestedAtEpochMs = now,
            expiresAtEpochMs = expiresAt,
        )
        val state = protection.onNavigationPolicyOutcome(
            NavigationPolicyOutcome.Blocked(
                reason = ProtectionBlockReason.UNWANTED_NAVIGATION,
                destinationHost = Urls.hostOf(destination),
                destinationUrl = destination,
                activationId = request.activationId,
                disposition = disposition,
                trustedActivation = act.isTrusted,
            ),
        )
        handoffApprovalId = state.pendingApprovals.values
            .firstOrNull { it.destinationUrl == destination && it.disposition == disposition }
            ?.id
    }

    private fun clearHandoff() {
        handoffRequest = null
        handoffApprovalId = null
        _pendingHandoff.value = null
    }

    // ----------------------------------------------------------------- popup policy

    private fun mirrorPopupOutcome(
        request: PopupRequest,
        act: UserActivation,
        decision: PopupDecision,
    ) {
        when (decision) {
            PopupDecision.ALLOW_NEW_TAB, PopupDecision.ALLOW_SIGNIN ->
                protection.onNavigationPolicyOutcome(NavigationPolicyOutcome.Allowed)

            PopupDecision.SILENT_BLOCK -> {
                val adMatch = effectiveAdRules.matches(request)
                protection.onNavigationPolicyOutcome(
                    NavigationPolicyOutcome.Blocked(
                        reason = if (adMatch) {
                            ProtectionBlockReason.AD_RULE
                        } else {
                            ProtectionBlockReason.UNSOLICITED_POPUP
                        },
                        destinationHost = Urls.hostOf(request.destination),
                        destinationUrl = request.destination.takeIf { Urls.normalize(it) != null },
                        activationId = act.activationId?.value,
                        disposition = ApprovalDisposition.NEW_TAB,
                        trustedActivation = act.isTrusted,
                        visibleDeliberateLink = isTrustedLinkTo(request.destination, act),
                    ),
                )
                act.activationId?.let { id ->
                    redirectPolicy.recordPopupDenied(request.documentId, id.value, request.destination)
                    deniedPopups += DeniedPopup(
                        documentId = request.documentId,
                        activationId = id.value,
                        destination = UrlNormalization.normalizeDestination(request.destination),
                    )
                }
            }

            PopupDecision.BLOCK_SHOW_APPROVAL ->
                protection.onNavigationPolicyOutcome(
                    NavigationPolicyOutcome.Blocked(
                        reason = ProtectionBlockReason.UNWANTED_NAVIGATION,
                        destinationHost = Urls.hostOf(request.destination),
                        destinationUrl = request.destination.takeIf { Urls.normalize(it) != null },
                        activationId = act.activationId?.value,
                        disposition = ApprovalDisposition.NEW_TAB,
                        trustedActivation = act.isTrusted,
                    ),
                )
        }
    }

    // ------------------------------------------------------------------- helpers

    /**
     * Returns the recorded activation, or a conservative trusted stand-in when the
     * engine reports a gesture but the observation layer has not supplied a target.
     * The stand-in id is stable per document so repeats coalesce and a popup denial can
     * be correlated with its same-tab fallback; it is never a link match.
     */
    private fun activationFor(hasUserGesture: Boolean): UserActivation {
        if (activation.isTrusted) return activation
        if (!hasUserGesture) return UserActivation()
        return UserActivation(
            kind = ActivationKind.TAP,
            target = ActivationTarget.Other,
            activationId = ActivationId("gesture:${context.currentDocumentId}"),
        )
    }

    private fun isTrustedLinkTo(destination: String, act: UserActivation): Boolean {
        val target = act.target
        if (!act.isTrusted || target !is ActivationTarget.Link || !target.visible) return false
        val href = Urls.normalize(target.href) ?: return false
        return href == Urls.normalize(destination)
    }

    private fun isDeniedPopupFallback(url: String, act: UserActivation): Boolean {
        val activationId = act.activationId?.value ?: return false
        val destination = UrlNormalization.normalizeDestination(url)
        return deniedPopups.any {
            it.documentId == context.currentDocumentId &&
                it.activationId == activationId &&
                it.destination == destination
        }
    }

    private fun RequestDisposition.toApprovalDisposition(): ApprovalDisposition = when (this) {
        RequestDisposition.NEW_TAB -> ApprovalDisposition.NEW_TAB
        RequestDisposition.SAME_TAB -> ApprovalDisposition.SAME_TAB
    }

    private fun saturatingAdd(a: Long, b: Long): Long =
        if (b > Long.MAX_VALUE - a) Long.MAX_VALUE else a + b

    private data class DeniedPopup(
        val documentId: String,
        val activationId: String,
        val destination: String,
    )
}
