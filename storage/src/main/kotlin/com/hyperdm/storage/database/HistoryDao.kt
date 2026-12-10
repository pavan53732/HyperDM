package com.hyperdm.storage.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface HistoryDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: HistoryEntity)

    @Query("SELECT * FROM history_entries ORDER BY visitedAtEpochMs DESC, id DESC")
    suspend fun getAll(): List<HistoryEntity>

    @Query("DELETE FROM history_entries WHERE id = :id")
    suspend fun delete(id: String): Int

    @Query("DELETE FROM history_entries")
    suspend fun clear()

    @Query("SELECT COUNT(*) FROM history_entries")
    suspend fun count(): Int
}
