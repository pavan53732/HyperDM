package com.hyperdm.storage.tabs

import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.session.TabMetadata
import com.hyperdm.browser.session.TabStore

/**
 * Room-backed [TabStore] for ordinary tab metadata.
 *
 * Private tabs are never persisted: every write path filters [TabMetadata.isPrivate] out
 * before it reaches [TabPersistenceDao]. No URL is ever logged from this class.
 */
class RoomTabStore(
    private val dao: TabPersistenceDao,
) : TabStore {

    /** Room writes one row per call, so the manager may skip the full-strip rewrite. */
    override val supportsIncrementalUpdates: Boolean = true

    override suspend fun saveOrdinaryTabs(metadata: List<TabMetadata>) {
        val rows = metadata
            .filterNot { it.isPrivate }
            .mapIndexed { index, tab -> tab.toRecord(position = index) }
        dao.replaceOrdinaryTabs(rows)
    }

    override suspend fun loadOrdinaryTabs(): List<TabMetadata> =
        dao.getAllTabsOrdered().map { it.toMetadata() }

    /** Inserts or updates a single ordinary tab. Private tabs are ignored. */
    override suspend fun upsertTab(metadata: TabMetadata, position: Int, muted: Boolean) {
        if (metadata.isPrivate) return
        dao.upsertTab(metadata.toRecord(position = position, muted = muted))
    }

    /** Removes a single tab record. Media rows are cleaned up by [RoomTabMediaCache]. */
    override suspend fun deleteTab(tabId: String) {
        dao.deleteTab(tabId)
    }

    /**
     * Imports legacy in-memory tabs when the durable table is still empty.
     *
     * @return `true` when legacy ordinary tabs were written, `false` when the table already
     *   held rows or nothing importable was supplied.
     */
    suspend fun importLegacyIfEmpty(legacyTabs: List<TabMetadata>): Boolean {
        if (dao.getAllTabsOrdered().isNotEmpty()) return false
        val ordinary = legacyTabs.filterNot { it.isPrivate }
        if (ordinary.isEmpty()) return false
        saveOrdinaryTabs(ordinary)
        return true
    }

    private fun TabMetadata.toRecord(position: Int, muted: Boolean = false): TabRecordEntity =
        TabRecordEntity(
            tabId = tabId,
            documentId = documentId,
            url = url,
            title = title,
            position = position,
            muted = muted,
            lastAccessedAtEpochMs = lastActivityAtEpochMs,
        )

    private fun TabRecordEntity.toMetadata(): TabMetadata =
        TabMetadata(
            tabId = tabId,
            documentId = documentId,
            url = url,
            title = title,
            privacyMode = PrivacyMode.NORMAL,
            lastActivityAtEpochMs = lastAccessedAtEpochMs,
        )
}
