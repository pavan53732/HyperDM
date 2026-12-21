package com.hyperdm.storage.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface SiteControlDao {

    @Query("SELECT * FROM site_controls")
    suspend fun getAllControls(): List<SiteControlEntity>

    @Query("SELECT * FROM popup_exceptions")
    suspend fun getAllPopupExceptions(): List<PopupExceptionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertControl(entity: SiteControlEntity)

    @Query("DELETE FROM site_controls WHERE site = :site")
    suspend fun deleteControl(site: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPopupException(entity: PopupExceptionEntity)

    @Query(
        "DELETE FROM popup_exceptions " +
            "WHERE sourceSite = :sourceSite AND destinationOrigin = :destinationOrigin",
    )
    suspend fun deletePopupException(sourceSite: String, destinationOrigin: String): Int
}
