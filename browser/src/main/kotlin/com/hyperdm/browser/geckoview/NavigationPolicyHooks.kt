package com.hyperdm.browser.geckoview

/**
 * The hook surface the navigation policy workers (Assignments 6/7) implement.
 *
 * All methods have neutral defaults that let every engine event through, so the
 * browser stays usable before any policy is attached. Decision-free events
 * ([onExternalResponse]) are delivered for observation; the policy attaches app-side
 * behavior (e.g., whether to start an external activity) later.
 */
interface NavigationPolicyHooks {

    /**
     * Decides a top-level load request (same-tab navigation or a new-window attempt).
     *
     * A denied request is abandoned by the engine before it replaces the current page
     * or becomes a tab. The router also uses the outcome to arm the document-commit
     * gate: a denied navigation never mints a new document id.
     */
    fun onLoadRequest(request: NavigationRequest): NavigationAction = NavigationAction.ALLOW

    /** Decides a subframe load request. The default keeps embedded players working. */
    fun onSubframeLoadRequest(request: NavigationRequest): NavigationAction = NavigationAction.ALLOW

    /** Decides a new-session (popup) request. */
    fun onNewSession(request: NewSessionRequest): NewSessionAction = NewSessionAction.ALLOW

    /**
     * Observes an external response (download / external-app handoff). GeckoView has
     * no engine-level deny channel for these, so the policy consumes the event and
     * decides app-side behavior.
     */
    fun onExternalResponse(request: ExternalResponseRequest) {}
}

/**
 * Neutral hooks that forward every event upward: nothing is blocked, everything is
 * observed. Assignments 6/7 replace this with real policy decisions.
 */
object NeutralNavigationPolicyHooks : NavigationPolicyHooks
