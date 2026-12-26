package com.hyperdm.storage.database.wave8

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * Wave 8 folder tree. Existing `bookmarks` rows remain canonical; a placement maps a bookmark id
 * to the folder that holds it, so bookmarks created outside the Bookmarks screen still appear in
 * the root folder automatically.
 */
@Entity(tableName = "bm_folders")
data class BookmarkFolderEntity(
    @PrimaryKey val id: String,
    val parentId: String?,
    val name: String,
    val position: Int,
)

@Entity(tableName = "bm_placements")
data class BookmarkPlacementEntity(
    @PrimaryKey val bookmarkId: String,
    val folderId: String,
    val position: Int,
)

/** One offline saved page or PDF. [locationUri] is a SAF/MediaStore/file reference, never logged. */
@Entity(tableName = "saved_pages")
data class SavedPageEntity(
    @PrimaryKey val id: String,
    val title: String,
    val fileName: String,
    val locationUri: String,
    val sourceUrl: String,
    val urlLabel: String,
    val mimeType: String,
    val savedAtEpochMs: Long,
    val sizeBytes: Long,
    val readerMode: Boolean,
)

@Dao
interface Wave8BookmarkDao {

    @Query("SELECT * FROM bm_folders ORDER BY position ASC, name ASC")
    suspend fun folders(): List<BookmarkFolderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFolder(folder: BookmarkFolderEntity)

    @Query("DELETE FROM bm_folders WHERE id = :id")
    suspend fun deleteFolder(id: String): Int

    @Query("DELETE FROM bm_folders")
    suspend fun clearFolders()

    @Query("SELECT * FROM bm_placements ORDER BY position ASC, bookmarkId ASC")
    suspend fun placements(): List<BookmarkPlacementEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlacement(placement: BookmarkPlacementEntity)

    @Query("DELETE FROM bm_placements WHERE bookmarkId IN (:bookmarkIds)")
    suspend fun deletePlacements(bookmarkIds: List<String>)

    @Query("DELETE FROM bm_placements")
    suspend fun clearPlacements()
}

@Dao
interface SavedPageDao {

    @Query("SELECT * FROM saved_pages ORDER BY savedAtEpochMs DESC, id DESC")
    suspend fun all(): List<SavedPageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(page: SavedPageEntity)

    @Query("DELETE FROM saved_pages WHERE id IN (:ids)")
    suspend fun delete(ids: List<String>)

    @Query("DELETE FROM saved_pages")
    suspend fun clear()
}
