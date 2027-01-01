package com.hyperdm.storage.tabs

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Per-tab media row count, projected straight from `tab_media_cache`.
 *
 * Carries no URL, title or referrer: only the tab id and how many media rows it owns, so it is
 * safe to surface in the tab switcher and the tabs drawer.
 */
data class TabMediaCount(
    val tabId: String,
    val count: Int,
)

/**
 * Data access for the Wave 1 tab persistence tables: `tab_records` and `tab_media_cache`.
 *
 * Only ordinary tab metadata is ever written here; private tabs are filtered out by
 * [RoomTabStore] before they reach this DAO.
 */
@Dao
interface TabPersistenceDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTab(row: TabRecordEntity)

    @Query("DELETE FROM tab_records WHERE tabId = :tabId")
    suspend fun deleteTab(tabId: String)

    @Query("SELECT * FROM tab_records ORDER BY position ASC, lastAccessedAtEpochMs DESC")
    suspend fun getAllTabsOrdered(): List<TabRecordEntity>

    @Query("DELETE FROM tab_records")
    suspend fun clearAllTabs()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTabs(rows: List<TabRecordEntity>)

    /**
     * Replaces the whole ordinary-tab snapshot atomically.
     *
     * Used by [RoomTabStore.saveOrdinaryTabs] so a restore never leaves a half-written
     * tab strip behind.
     */
    @Transaction
    suspend fun replaceOrdinaryTabs(rows: List<TabRecordEntity>) {
        clearAllTabs()
        insertTabs(rows)
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMedia(row: TabMediaCacheEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAllMedia(rows: List<TabMediaCacheEntity>)

    @Query("SELECT * FROM tab_media_cache WHERE tabId = :tabId ORDER BY capturedAtMs DESC")
    suspend fun getMediaForTab(tabId: String): List<TabMediaCacheEntity>

    @Query("SELECT COUNT(*) FROM tab_media_cache WHERE tabId = :tabId")
    suspend fun countMediaForTab(tabId: String): Int

    @Query("SELECT COUNT(*) FROM tab_media_cache WHERE tabId = :tabId")
    fun observeMediaCountForTab(tabId: String): Flow<Int>

    /** One grouped count per tab that owns media, for the tab-switcher badges. */
    @Query("SELECT tabId, COUNT(*) AS count FROM tab_media_cache GROUP BY tabId")
    fun observeAllMediaCounts(): Flow<List<TabMediaCount>>

    @Query("DELETE FROM tab_media_cache WHERE tabId = :tabId")
    suspend fun deleteMediaForTab(tabId: String)

    @Query("SELECT DISTINCT tabId FROM tab_media_cache")
    suspend fun getTabIdsWithMedia(): List<String>
}
