package com.hyperdm.storage.database

import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.downloads.DownloadState
import kotlinx.coroutines.flow.map

/**
 * Room-backed [DownloadJobRepository].
 *
 * Request headers and the referrer are deliberately not persisted: they may contain credentials
 * and are re-supplied in memory when a transfer resumes after process death.
 */
class RoomDownloadJobRepository(private val dao: DownloadJobDao) : DownloadJobRepository {

    private companion object {
        /** Redacted value for the [DownloadJobEntity.headersJson] column. */
        const val REDACTED_HEADERS_JSON = "{}"
    }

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
        // Never persist request headers or the referrer verbatim: both can carry credentials.
        headersJson = REDACTED_HEADERS_JSON,
        referrer = null,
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
        // Redacted on write and ignored on read, including rows written before this fix.
        headers = emptyMap(),
        referrer = null,
    )
}