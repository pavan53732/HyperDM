package com.hyperdm.storage.tabs

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Replaces any URL-like value with a fixed marker before it can reach a log line.
 *
 * Tab URLs and media referrers routinely carry session tokens, query parameters and
 * fragments, so they are never rendered verbatim in `toString()`.
 */
internal fun redactForLog(value: String?): String =
    if (value.isNullOrEmpty()) "" else "[redacted]"

/**
 * Durable, ordinary tab metadata (Wave 1).
 *
 * Mirrors the fields the architecture allows to persist for ordinary tabs. Private-tab
 * metadata never reaches this table: [RoomTabStore] filters it out before writing.
 */
@Entity(tableName = "tab_records")
data class TabRecordEntity(
    @PrimaryKey val tabId: String,
    val documentId: String,
    val url: String,
    val title: String,
    val position: Int,
    val muted: Boolean,
    val lastAccessedAtEpochMs: Long,
) {
    override fun toString(): String =
        "TabRecordEntity(tabId=$tabId, documentId=$documentId, url=${redactForLog(url)}, " +
            "title=$title, position=$position, muted=$muted, " +
            "lastAccessedAtEpochMs=$lastAccessedAtEpochMs)"
}

/**
 * Durable per-tab media cache entry (Wave 1).
 *
 * Holds the media items a tab has surfaced so they can be restored after a restart.
 * [url] and [referrer] are redacted in [toString].
 */
@Entity(tableName = "tab_media_cache", indices = [Index(value = ["tabId"])])
data class TabMediaCacheEntity(
    @PrimaryKey val id: String,
    val tabId: String,
    val url: String,
    val title: String,
    val mimeType: String?,
    val qualityLabel: String?,
    val referrer: String?,
    val capturedAtMs: Long,
) {
    override fun toString(): String =
        "TabMediaCacheEntity(id=$id, tabId=$tabId, url=${redactForLog(url)}, title=$title, " +
            "mimeType=$mimeType, qualityLabel=$qualityLabel, " +
            "referrer=${redactForLog(referrer)}, capturedAtMs=$capturedAtMs)"
}
