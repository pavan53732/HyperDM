package com.hyperdm.storage.database

import androidx.room.Entity
import androidx.room.PrimaryKey

/** Room row for a persisted download job. Headers are stored as a JSON object string. */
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
)