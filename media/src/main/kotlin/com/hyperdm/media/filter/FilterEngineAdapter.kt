package com.hyperdm.media.filter

import com.hyperdm.browser.navigation.popup.AdRuleMatcher
import com.hyperdm.browser.navigation.popup.PopupRequest
import com.hyperdm.browser.navigation.popup.RequestDisposition
import com.hyperdm.browser.navigation.redirect.NavigationAdRuleMatcher

/**
 * One engine surface implementing both browser matcher contracts (Assignment 9):
 * [AdRuleMatcher] for the popup/new-session policy and [NavigationAdRuleMatcher] for the
 * redirect/navigation guard. Construct via [FilterEngineFactory].
 *
 * Contract semantics (matching the browser policy in the architecture):
 *  - new-tab requests match explicit popup rules ([FilterRuleCategory.POPUP]);
 *  - same-tab fallback navigation matches explicit top-level document rules
 *    ([FilterRuleCategory.DOCUMENT]);
 *  - subresource and domain-only rules never gate navigation — [matchesSubresource] is
 *    exposed for the future request-filtering layer, never for navigation decisions.
 *
 * The adapter is pure and side-effect free: both contract methods only inspect their
 * argument. Instances are immutable and safe to share across tabs and threads after
 * construction.
 */
class FilterEngineAdapter(rules: List<FilterRule>) : AdRuleMatcher, NavigationAdRuleMatcher {

    private val matcher = FilterRuleMatcher(rules)

    override fun matches(request: PopupRequest): Boolean =
        when (request.disposition) {
            RequestDisposition.NEW_TAB -> matcher.matches(request.destination, FilterRuleCategory.POPUP)
            RequestDisposition.SAME_TAB -> matcher.matches(request.destination, FilterRuleCategory.DOCUMENT)
        }

    override fun matchesNavigationAdRule(url: String): Boolean =
        matcher.matches(url, FilterRuleCategory.DOCUMENT)

    /** Whether [url] matches a subresource rule. Never consulted by navigation decisions. */
    fun matchesSubresource(url: String): Boolean =
        matcher.matches(url, FilterRuleCategory.SUBRESOURCE)
}
