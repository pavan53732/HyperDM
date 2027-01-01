package com.hyperdm.storage.database

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Room row for a persisted bookmark.
 *
 * [sourceUrl] is the normalized page URL kept for reopening; [urlLabel] is the redacted
 * `host/…` label shown in the UI. The raw URL is never rendered.
 */
@Entity(
    tableName = "bookmarks",
    indices = [Index(value = ["savedAtEpochMs"])],
)
data class BookmarkEntity(
    @PrimaryKey val id: String,
    val tabId: String?,
    val title: String,
    val urlLabel: String,
    val savedAtEpochMs: Long,
    val sourceUrl: String,
)
