package com.hyperdm.browser.navigation.redirect

/**
 * Decides whether a same-tab top-level navigation hop — an initial navigation or a redirect hop
 * continuing an already-allowed navigation — may be committed, and whether an external-app
 * launch may proceed. Pure JVM logic with no Android dependencies, so it is fully unit-testable.
 *
 * ## Redirect handling
 *
 * Once a navigation is allowed, ordinary HTTP(S) redirects pass, including shortlinks,
 * tracking redirects, and sign-in hops. A redirect is unexpected only when it matches an
 * explicit navigation ad rule, targets a non-HTTP(S) scheme or app launch, or reaches a
 * destination already denied for the same initiating activation. The guard is applied to the
 * hop before it commits.
 *
 * ## Same-tab hand-off
 *
 * A non-ad cross-site navigation from a page script under a trusted activation offers one
 * approval ([RedirectOutcome.OfferApproval]) and then opens in the current tab. The same
 * request is coalesced into [RedirectOutcome.ApprovalPending] until resolved. A script-initiated
 * cross-site navigation that falls back to the destination of a popup denied for the same
 * document and activation is blocked ([BlockReason.POPUP_FALLBACK]); the current tab stays
 * focused. A subsequent independently trusted action on a matching visible link is still
 * eligible because it carries a fresh activation.
 *
 * ## External-app launches
 *
 * User-initiated handoffs require explicit browser confirmation
 * ([RedirectOutcome.RequireConfirmation]); page-triggered launches without trusted input, and
 * attempts linked to blocked ads, popup fallbacks, or destinations already denied for the
 * activation, are blocked. Scheme and app-launch safeguards stay active even after a one-time
 * tab approval.
 *
 * ## Ownership
 *
 * This policy owns redirects and external-app launches only. The navigation guard that owns
 * initial popup/new-tab decisions reports its denials through [recordInitialDenial] and
 * [recordPopupDenied]; call [onDocumentChanged] when a top-level navigation commits so
 * per-document approvals and denials are invalidated.
 */
class RedirectPolicy(
    private val adRuleMatcher: NavigationAdRuleMatcher = NavigationAdRuleMatcher { false },
    private val siteKeyProvider: SiteKeyProvider = DefaultSiteKeyProvider,
) {

    private val deniedByActivation = HashMap<String, MutableSet<String>>()
    private val deniedPopupsByDocActivation = HashMap<Pair<String, String>, MutableSet<String>>()
    private val offeredApprovals = HashSet<ApprovalKey>()
    private val grantedApprovals = HashSet<ApprovalKey>()

    /**
     * Evaluates one same-tab top-level navigation or redirect hop.
     *
     * This never commits anything; the caller commits only when the outcome is [RedirectOutcome.Allow]
     * (or after an approval/confirmation is granted). [RedirectOutcome.Block] means the hop must
     * not commit and the current tab keeps focus.
     */
    fun evaluate(request: NavigationRequest): RedirectOutcome {
        val destination = UrlNormalization.normalizeDestination(request.url)

        // 1. Navigation ad rules gate every hop, initial or redirect.
        if (adRuleMatcher.matchesNavigationAdRule(request.url)) {
            return block(request, destination, BlockReason.AD_RULE, recordDenial = false)
        }

        // 2. Scheme and app-launch safeguards stay active even after one-time approval.
        when (val scheme = UrlNormalization.schemeOf(destination)) {
            "http", "https" -> Unit
            null -> return block(request, destination, BlockReason.NON_HTTP_SCHEME, recordDenial = false)
            else -> {
                val reason = if (UrlNormalization.isExternalLaunchScheme(scheme)) {
                    BlockReason.EXTERNAL_APP
                } else {
                    BlockReason.NON_HTTP_SCHEME
                }
                return block(request, destination, reason, recordDenial = false)
            }
        }

        val activation = request.activationId

        // 3. Popup-fallback rule: a script-initiated cross-site navigation falling back to a
        //    popup destination denied for the same document and activation is blocked. A later
        //    independently trusted action (a fresh activation) remains eligible.
        if (request.isPopupFallback && request.trigger == NavigationTrigger.SCRIPT && activation != null) {
            val deniedPopups = deniedPopupsByDocActivation[request.documentId to activation].orEmpty()
            if (destination in deniedPopups && isCrossSite(request)) {
                return block(request, destination, BlockReason.POPUP_FALLBACK, recordDenial = true)
            }
        }

        // 4. A destination already denied for the same initiating activation stays blocked.
        if (activation != null && destination in deniedByActivation[activation].orEmpty()) {
            return block(request, destination, BlockReason.DESTINATION_DENIED, recordDenial = true)
        }

        // 5. Once a navigation is allowed, ordinary HTTP(S) redirects pass: shortlinks, tracking
        //    redirects, and sign-in hops. Only the guards above can stop a redirect hop.
        if (request.isRedirect) return RedirectOutcome.Allow

        // 6. Ordinary same-site top-level HTTP(S) navigation is allowed.
        if (!isCrossSite(request)) return RedirectOutcome.Allow

        // 7. Trusted activation or a recognized sign-in flow authorizes cross-site navigation.
        if (request.trigger == NavigationTrigger.TRUSTED_ACTIVATION ||
            request.trigger == NavigationTrigger.SIGN_IN
        ) {
            return RedirectOutcome.Allow
        }

        // 8. Script-initiated cross-site navigation (same-tab hand-off) needs one-time approval.
        if (request.trigger == NavigationTrigger.SCRIPT) {
            if (activation == null) {
                // No trusted user gesture at all: silently keep the current tab focused.
                return block(request, destination, BlockReason.UNTRUSTED_CROSS_SITE, recordDenial = false)
            }
            val key = ApprovalKey(request.documentId, activation, destination)
            if (key in grantedApprovals) return RedirectOutcome.Allow
            if (key in offeredApprovals) return RedirectOutcome.ApprovalPending
            offeredApprovals += key
            return RedirectOutcome.OfferApproval(request.url)
        }

        // Unknown trigger classification: do not block on an artifact of the caller.
        return RedirectOutcome.Allow
    }

    /**
     * Grants the one-time approval previously offered by [evaluate] for the same document,
     * activation, and destination. Returns false when no offer is pending (for example after a
     * document change or for a destination that was never offered), so the caller can refuse to
     * navigate. The approval applies only to the displayed destination; redirect hops continue
     * to be evaluated normally, and scheme/app-launch safeguards remain active.
     */
    fun approveHandoff(request: NavigationRequest): Boolean {
        val activation = request.activationId ?: return false
        val key = ApprovalKey(request.documentId, activation, UrlNormalization.normalizeDestination(request.url))
        if (key !in offeredApprovals) return false
        grantedApprovals += key
        return true
    }

    /**
     * Reports an initial HTTP(S) destination the navigation guard denied (e.g. after trusted
     * input with no `Open anyway?` approval) for [activationId]. A later redirect hop reaching
     * the same destination within the same activation is blocked by [BlockReason.DESTINATION_DENIED].
     *
     * Pass the raw requested URL; the policy normalizes it canonically for comparison.
     */
    fun recordInitialDenial(activationId: String, destination: String) {
        deniedByActivation.getOrPut(activationId) { HashSet() }.add(UrlNormalization.normalizeDestination(destination))
    }

    /**
     * Reports a popup the guard denied for the same document and activation. The destination is
     * recorded both as a popup denial (for the fallback rule) and as denied for the activation
     * (so a redirect hop to it is also blocked).
     *
     * This is the seam for the wiring layer: when the popup policy ([PopupPolicy]) returns a
     * silent block for a new-tab request, the adapter calls this with that request's document
     * id, activation id, and raw destination so a later same-tab fallback to it is recognized.
     * Pass the raw requested URL; the policy normalizes it canonically for comparison.
     */
    fun recordPopupDenied(documentId: String, activationId: String, destination: String) {
        val normalized = UrlNormalization.normalizeDestination(destination)
        deniedByActivation.getOrPut(activationId) { HashSet() }.add(normalized)
        deniedPopupsByDocActivation.getOrPut(documentId to activationId) { HashSet() }.add(normalized)
    }

    /**
     * Evaluates an external-app launch request (a non-HTTP(S) handoff).
     *
     * A user-initiated handoff requires explicit confirmation ([RedirectOutcome.RequireConfirmation]).
     * Page-triggered launches without trusted input, launches linked to blocked ads or popup
     * fallbacks, and launches to destinations already denied for the activation are blocked.
     * One-time tab approvals never authorize an external launch.
     */
    fun evaluateExternalLaunch(
        request: NavigationRequest,
        linkedToBlockedContent: Boolean = false,
    ): RedirectOutcome {
        val destination = UrlNormalization.normalizeDestination(request.url)
        val activation = request.activationId
        val deniedForActivation = activation != null && destination in deniedByActivation[activation].orEmpty()
        if (request.trigger == NavigationTrigger.SCRIPT || linkedToBlockedContent || deniedForActivation) {
            return block(request, destination, BlockReason.EXTERNAL_APP, recordDenial = false)
        }
        return RedirectOutcome.RequireConfirmation(request.url)
    }

    /**
     * Invalidates per-document state when a top-level navigation commits a new document:
     * pending/granted approvals and popup denials for [documentId] are dropped. Call this from
     * the tab's document-change listener.
     */
    fun onDocumentChanged(documentId: String) {
        deniedPopupsByDocActivation.keys.removeAll { it.first == documentId }
        offeredApprovals.removeAll { it.documentId == documentId }
        grantedApprovals.removeAll { it.documentId == documentId }
    }

    private fun isCrossSite(request: NavigationRequest): Boolean =
        siteKeyProvider.siteKey(request.url) != siteKeyProvider.siteKey(request.sourceUrl)

    private fun block(
        request: NavigationRequest,
        destination: String,
        reason: BlockReason,
        recordDenial: Boolean,
    ): RedirectOutcome {
        if (recordDenial) {
            request.activationId?.let { activation ->
                deniedByActivation.getOrPut(activation) { HashSet() }.add(destination)
            }
        }
        return RedirectOutcome.Block(reason, request.url)
    }

    private data class ApprovalKey(
        val documentId: String,
        val activationId: String,
        val destination: String,
    )
}
