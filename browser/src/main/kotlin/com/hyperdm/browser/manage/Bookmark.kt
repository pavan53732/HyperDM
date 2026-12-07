package com.hyperdm.browser.manage

/**
 * A per-tab bookmark record.
 *
 * Visible fields are the sanitized [title], the redacted [urlLabel] (`host/…` from
 * [com.hyperdm.core.network.UrlRedaction]) and [savedAtEpochMs]. The normalized source page URL
 * ([sourceUrl]) is kept for reopening only — it is never rendered in a label and never included
 * in an export ([BookmarkExport] omits the URL entirely).
 */
data class Bookmark(
    val id: String,
    val tabId: String?,
    val title: String,
    val urlLabel: String,
    val savedAtEpochMs: Long,
    val sourceUrl: String,
)
