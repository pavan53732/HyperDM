package com.hyperdm.media.filter

/**
 * Category of a filter rule. Only the two explicit navigation categories may gate a
 * top-level document, per the architecture's filter-engine selection rules: an explicit
 * popup rule for new-tab requests, an explicit top-level document rule for same-tab
 * navigation. A subresource rule (or a domain-only rule from a general filter list) can
 * never block a top-level document on its own — the engine keeps categories separate so
 * the browser policy makes that decision.
 */
enum class FilterRuleCategory {
    /** Explicit popup/new-tab rule: eligible to block new-tab requests. */
    POPUP,

    /** Explicit top-level document rule: eligible to block current-tab navigation. */
    DOCUMENT,

    /** Network/subresource rule: reserved for request-level filtering, never navigation. */
    SUBRESOURCE,
}

/**
 * A single parsed filter rule.
 *
 * [hostPattern] matches the full host (lowercased) and is required. [pathPattern] is
 * optional; when null the rule matches any path on a matching host. Patterns support a
 * minimal wildcard syntax:
 *  - `*` matches any run of characters (including empty);
 *  - `^` matches one URL separator character (anything except a letter, digit, `.`,
 *    `_`, `%`, or `-`) or the end of the string, mirroring the uBlock Origin/Adblock
 *    Plus separator anchor in simplified form.
 *
 * Matching is case-insensitive for both host and path. The original rule line is kept in
 * [source] so the protection panel can show a redacted category and destination without
 * exposing full URLs.
 */
data class FilterRule(
    val category: FilterRuleCategory,
    val hostPattern: String,
    val pathPattern: String? = null,
    val source: String? = null,
)
