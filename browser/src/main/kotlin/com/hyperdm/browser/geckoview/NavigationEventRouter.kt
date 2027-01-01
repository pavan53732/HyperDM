package com.hyperdm.browser.geckoview

import com.hyperdm.browser.context.ContextMenuTarget
import com.hyperdm.browser.session.NavigationEventSink

/**
 * Routes engine navigation events into the per-tab document lifecycle and the policy
 * hooks.
 *
 * Document identity: a top-level navigation commit mints a new document id. Because
 * GeckoView reports one `onLocationChange` per committed document (after any redirect
 * chain resolves), the router debounces: it arms a pending-top-level-load flag when a
 * top-level load request is allowed (or when `onPageStart` fires) and commits exactly
 * one new document at the next `onLocationChange`. Location changes that arrive without
 * a pending top-level load (e.g., fragment-only changes) do not mint a new document.
 *
 * This class is deliberately free of GeckoView types so it is fully JVM-testable. The
 * GeckoView adapter ([com.hyperdm.browser.GeckoBrowserSession]) translates engine callbacks
 * into these engine-neutral forms.
 */
class NavigationEventRouter(
    private val sink: NavigationEventSink,
    private val hooks: NavigationPolicyHooks = NeutralNavigationPolicyHooks,
) {

    @Volatile
    private var pendingTopLevelLoad = false

    @Volatile
    private var lastUrl = ""

    /**
     * Decides a top-level load request. Allowed same-tab requests arm the commit gate;
     * denied requests never arm it, so a later location change cannot mint a document
     * for a blocked navigation. New-window requests are forwarded to the hooks but do
     * not arm the current tab's gate — their document belongs to the new session.
     */
    fun onLoadRequest(request: NavigationRequest): NavigationAction {
        val action = hooks.onLoadRequest(request)
        if (action == NavigationAction.ALLOW &&
            !request.isSubframe &&
            request.target != NavigationTarget.NEW
        ) {
            lastUrl = request.url
            pendingTopLevelLoad = true
        }
        return action
    }

    /** Decides a subframe load request. Never affects document identity. */
    fun onSubframeLoadRequest(request: NavigationRequest): NavigationAction =
        hooks.onSubframeLoadRequest(request)

    /**
     * A top-level page started loading. Arms the commit gate so document identity is
     * minted even when GeckoView did not deliver an `onLoadRequest` for this navigation.
     */
    fun onPageStart(url: String) {
        lastUrl = url
        pendingTopLevelLoad = true
        sink.onTopLevelNavigationStarted(url)
    }

    /**
     * Commits the current top-level navigation when one is pending, minting a new
     * document id. Returns true when a new document was minted.
     */
    fun onLocationChange(url: String?): Boolean {
        if (!pendingTopLevelLoad) {
            url?.let { lastUrl = it }
            return false
        }
        pendingTopLevelLoad = false
        val committed = url ?: lastUrl
        lastUrl = committed
        sink.onTopLevelNavigationCommitted(committed)
        return true
    }

    /** Forwards a popup/new-session request to the hooks. */
    fun onNewSession(request: NewSessionRequest): NewSessionAction = hooks.onNewSession(request)

    /** Forwards an external response to the hooks. */
    fun onExternalResponse(request: ExternalResponseRequest) {
        hooks.onExternalResponse(request)
    }

    fun onTitleChanged(title: String) = sink.onTitleChanged(title)

    fun onProgressChanged(progress: Int) = sink.onProgressChanged(progress)

    fun onCanGoBackChanged(canGoBack: Boolean) = sink.onCanGoBackChanged(canGoBack)

    fun onCanGoForwardChanged(canGoForward: Boolean) = sink.onCanGoForwardChanged(canGoForward)

    fun onLoadError(url: String, errorCode: Int) = sink.onLoadError(url, errorCode)

    /** Forwards a long-press target to the tab; the tab decides whether it raises a menu. */
    fun onContextMenu(target: ContextMenuTarget) = sink.onContextMenu(target)
}
