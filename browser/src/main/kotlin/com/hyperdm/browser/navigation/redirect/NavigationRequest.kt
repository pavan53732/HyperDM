package com.hyperdm.browser.navigation.redirect

/**
 * How a navigation request was initiated.
 *
 * The distinction drives the same-tab hand-off and external-app rules: a trusted activation
 * (tap, keyboard, or accessibility on a visible matching link or form) or a recognized
 * user-initiated sign-in flow authorizes an initial cross-site navigation, while a page script
 * without trusted input must either receive a one-time approval or be blocked.
 */
enum class NavigationTrigger {

    /**
     * A trusted user activation on a visible link or form matching the destination.
     * This is the only trigger that makes an initial cross-site navigation eligible directly.
     */
    TRUSTED_ACTIVATION,

    /** A recognized user-initiated sign-in flow (e.g. the configured sign-in destination). */
    SIGN_IN,

    /**
     * The page's script initiated the navigation and no trusted activation for this exact
     * destination exists. The requesting document may be the one that made the call.
     */
    SCRIPT,
}

/**
 * A single same-tab top-level navigation or external-launch request to evaluate.
 *
 * [sourceUrl] is the URL the navigation leaves from: the previous hop for a redirect, or the
 * current document URL for an initial navigation. [activationId] identifies the trusted user
 * activation that initiated the chain (the same gesture for a Play tap, its popup denial, and
 * any ensuing fallback); it is null when the request is fully page-initiated. [documentId] is
 * the current top-level document identity from the tab session.
 *
 * [isPopupFallback] marks a script-initiated navigation that is the same-tab fallback of a
 * `window.open()` popup the guard denied for the same document and activation (the classic
 * `window.open(u) || (location = u)` pattern).
 */
data class NavigationRequest(
    val url: String,
    val sourceUrl: String,
    val trigger: NavigationTrigger,
    val documentId: String,
    val activationId: String? = null,
    val isRedirect: Boolean = false,
    val isPopupFallback: Boolean = false,
)
