package com.hyperdm.storage.database

import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.downloads.DownloadState
import kotlinx.coroutines.flow.map
import org.json.JSONObject

/** Room-backed [DownloadJobRepository]. */
class RoomDownloadJobRepository(private val dao: DownloadJobDao) : DownloadJobRepository {

    override suspend fun upsert(job: DownloadJob) = dao.upsert(job.toEntity())

    override suspend fun get(id: String): DownloadJob? = dao.get(id)?.toDomain()

    override suspend fun getAll(): List<DownloadJob> = dao.getAll().map { it.toDomain() }

    override fun observeAll() = dao.observeAll().map { jobs -> jobs.map { it.toDomain() } }

    override suspend fun remove(id: String) = dao.delete(id)

    private fun DownloadJob.toEntity() = DownloadJobEntity(
        id = id,
        url = url,
        hostLabel = hostLabel,
        fileName = fileName,
        state = state.name,
        totalBytes = totalBytes,
        downloadedBytes = downloadedBytes,
        tempPath = tempPath,
        publishedUri = publishedUri,
        destination = destination,
        errorReason = errorReason,
        createdAt = createdAt,
        updatedAt = updatedAt,
        tabId = tabId,
        documentId = documentId,
        headersJson = JSONObject(headers as Map<*, *>).toString(),
        referrer = referrer,
    )

    private fun DownloadJobEntity.toDomain() = DownloadJob(
        id = id,
        url = url,
        hostLabel = hostLabel,
        fileName = fileName,
        state = runCatching { DownloadState.valueOf(state) }.getOrDefault(DownloadState.QUEUED),
        totalBytes = totalBytes,
        downloadedBytes = downloadedBytes,
        tempPath = tempPath,
        publishedUri = publishedUri,
        destination = destination,
        errorReason = errorReason,
        createdAt = createdAt,
        updatedAt = updatedAt,
        tabId = tabId,
        documentId = documentId,
        headers = runCatching {
            val json = JSONObject(headersJson)
            buildMap {
                json.keys().forEach { key -> put(key, json.getString(key)) }
            }
        }.getOrDefault(emptyMap()),
        referrer = referrer,
    )
}