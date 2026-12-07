package com.hyperdm.browser.manage

/**
 * One committed ordinary visit.
 *
 * [urlLabel] is a redacted `host/…` label; [sourceUrl] is the normalized HTTP(S) page URL kept
 * internally for reopening and never rendered or exported.
 */
data class HistoryEntry(
    val id: String,
    val tabId: String,
    val urlLabel: String,
    val title: String,
    val visitedAtEpochMs: Long,
    val sourceUrl: String,
)
