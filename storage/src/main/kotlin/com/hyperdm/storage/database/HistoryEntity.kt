package com.hyperdm.storage.database

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Room row for one committed ordinary visit.
 *
 * Private browsing never reaches this table: [com.hyperdm.browser.manage.BrowserHistory] drops
 * private tabs before recording. [sourceUrl] is the normalized page URL kept for reopening;
 * [urlLabel] is the redacted `host/…` label shown in the UI.
 */
@Entity(
    tableName = "history_entries",
    indices = [Index(value = ["visitedAtEpochMs"])],
)
data class HistoryEntity(
    @PrimaryKey val id: String,
    val tabId: String,
    val urlLabel: String,
    val title: String,
    val visitedAtEpochMs: Long,
    val sourceUrl: String,
)
