package com.hyperdm.browser.navigation.redirect

/**
 * Decides whether a URL matches an explicit navigation ad rule.
 *
 * Per the architecture, only explicit popup rules (for new-tab requests) and explicit top-level
 * document rules (for top-level navigation) may block a top-level document. A subresource rule
 * or a domain-only match from a general filter list can never block a top-level document on its
 * own; the filtering layer must pass only the two explicit categories through this matcher.
 */
fun interface NavigationAdRuleMatcher {

    /**
     * True when [url] matches an explicit navigation ad rule that applies to top-level
     * navigation. Must be cheap and side-effect free; called for every evaluated hop.
     */
    fun matchesNavigationAdRule(url: String): Boolean
}
