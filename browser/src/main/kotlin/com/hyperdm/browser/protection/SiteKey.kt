package com.hyperdm.browser.protection

/**
 * Key identifying a site for protection decisions.
 *
 * The caller (navigation policy / site classifier) supplies the normalized
 * registrable domain from the pinned Public Suffix List, including its private
 * section; for IP literals, `localhost`, and hosts without a registrable domain
 * the exact normalized host is used. See ARCHITECTURE.md, "Navigation and
 * one-time approval".
 */
@JvmInline
value class SiteKey(val value: String)
