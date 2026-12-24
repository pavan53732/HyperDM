package com.hyperdm.storage.database

import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.downloads.DownloadOptions
import com.hyperdm.downloads.DuplicateConflictAction
import com.hyperdm.downloads.SubtitleSource
import java.util.Base64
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
        parts = options.parts,
        downloadLimitKbps = options.downloadLimitKbps,
        uploadLimitKbps = options.uploadLimitKbps,
        useProxy = options.useProxy,
        retryOnFailure = options.retryOnFailure,
        wifiOnly = options.wifiOnly,
        allowPartialMerge = options.allowPartialMerge,
        forceMerge = options.forceMerge,
        conflictAction = options.conflictAction.name,
        subtitlesEncoded = encodeSubtitles(subtitles),
        activeTimeMs = activeTimeMs,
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
        options = DownloadOptions(
            parts = parts,
            downloadLimitKbps = downloadLimitKbps,
            uploadLimitKbps = uploadLimitKbps,
            useProxy = useProxy,
            retryOnFailure = retryOnFailure,
            wifiOnly = wifiOnly,
            allowPartialMerge = allowPartialMerge,
            forceMerge = forceMerge,
            conflictAction = runCatching { DuplicateConflictAction.valueOf(conflictAction) }
                .getOrDefault(DuplicateConflictAction.AUTO_RENAME),
        ),
        subtitles = decodeSubtitles(subtitlesEncoded),
        activeTimeMs = activeTimeMs,
    )

    private fun encodeSubtitles(sources: List<SubtitleSource>): String = sources.joinToString("\n") { source ->
        listOf(source.url, source.fileName, source.language.orEmpty()).joinToString("|") { value ->
            Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(Charsets.UTF_8))
        }
    }

    private fun decodeSubtitles(encoded: String): List<SubtitleSource> = encoded.lineSequence()
        .filter { it.isNotBlank() }
        .mapNotNull { line ->
            val fields = line.split('|')
            if (fields.size != 3) return@mapNotNull null
            runCatching {
                val decoded = fields.map { String(Base64.getUrlDecoder().decode(it), Charsets.UTF_8) }
                SubtitleSource(decoded[0], decoded[1], decoded[2].ifEmpty { null })
            }.getOrNull()
        }.toList()
}