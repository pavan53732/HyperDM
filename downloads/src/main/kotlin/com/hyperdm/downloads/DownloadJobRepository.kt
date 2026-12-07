package com.hyperdm.downloads

import kotlinx.coroutines.flow.Flow

/** Persistence port for download jobs. Implemented by `:storage`. */
interface DownloadJobRepository {
    suspend fun upsert(job: DownloadJob)
    suspend fun get(id: String): DownloadJob?
    suspend fun getAll(): List<DownloadJob>
    fun observeAll(): Flow<List<DownloadJob>>
    suspend fun remove(id: String)
}