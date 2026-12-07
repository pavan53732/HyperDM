package com.hyperdm.browser.navigation.popup

/**
 * Hook into the filter engine (integration lands in a later assignment).
 *
 * Returns true when [request]'s destination matches a navigation ad rule for the
 * requested disposition: an explicit popup rule for new-tab requests, an explicit
 * top-level document rule for same-tab navigation. The engine integration supplies the
 * rule category for the protection panel in a later assignment; this hook stays a pure
 * predicate so the popup policy logic is decidable without the engine.
 */
fun interface AdRuleMatcher {
    fun matches(request: PopupRequest): Boolean
}
