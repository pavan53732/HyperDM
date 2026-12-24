package com.hyperdm.storage.database

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Room row for a persisted download job.
 *
 * [headersJson] and [referrer] are redacted and never persisted. Request headers and referrers can
 * carry credentials (`Cookie`, `Authorization`, `Proxy-Authorization`, signed query parameters),
 * and a resumed transfer is re-supplied with that context in memory after process death. The
 * repository always writes the empty JSON object for [headersJson] and `null` for [referrer], and
 * never reads them back into a domain job.
 *
 * [headersJson] stays a non-null TEXT column so the Room schema (and its identity hash) is
 * unchanged; no migration is needed.
 */
@Entity(tableName = "download_jobs")
data class DownloadJobEntity(
    @PrimaryKey val id: String,
    val url: String,
    val hostLabel: String,
    val fileName: String,
    val state: String,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val tempPath: String?,
    val publishedUri: String?,
    val destination: String?,
    val errorReason: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val tabId: String?,
    val documentId: String?,
    val headersJson: String,
    val referrer: String?,
    val parts: Int? = null,
    val downloadLimitKbps: Int? = null,
    val uploadLimitKbps: Int? = null,
    val useProxy: Boolean? = null,
    val retryOnFailure: Boolean? = null,
    val wifiOnly: Boolean? = null,
    val allowPartialMerge: Boolean? = null,
    val forceMerge: Boolean = false,
    val conflictAction: String = "AUTO_RENAME",
    val subtitlesEncoded: String = "",
    val activeTimeMs: Long = 0L,
)