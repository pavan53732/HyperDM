package com.hyperdm.storage.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadJobDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(job: DownloadJobEntity)

    @Query("SELECT * FROM download_jobs WHERE id = :id")
    suspend fun get(id: String): DownloadJobEntity?

    @Query("SELECT * FROM download_jobs ORDER BY createdAt DESC")
    suspend fun getAll(): List<DownloadJobEntity>

    @Query("SELECT * FROM download_jobs ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DownloadJobEntity>>

    @Query("DELETE FROM download_jobs WHERE id = :id")
    suspend fun delete(id: String)
}