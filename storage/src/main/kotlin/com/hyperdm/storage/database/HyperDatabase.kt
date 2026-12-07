package com.hyperdm.storage.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(entities = [DownloadJobEntity::class], version = 1, exportSchema = false)
abstract class HyperDatabase : RoomDatabase() {
    abstract fun downloadJobDao(): DownloadJobDao

    companion object {
        fun create(context: Context): HyperDatabase =
            Room.databaseBuilder(context.applicationContext, HyperDatabase::class.java, "hyperdm.db")
                .fallbackToDestructiveMigration()
                .build()
    }
}