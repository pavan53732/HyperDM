package com.hyperdm.app.sdk

import com.hyperdm.core.network.UrlRedaction
import com.hyperdm.core.sdk.SdkContentProtection
import com.hyperdm.core.sdk.SdkDestination
import com.hyperdm.core.sdk.SdkDownloadRequest
import com.hyperdm.core.sdk.SdkDownloadState
import com.hyperdm.core.sdk.SdkDownloadStatus
import com.hyperdm.core.sdk.SdkProgressUpdate
import com.hyperdm.core.sdk.SdkRequestValidator
import com.hyperdm.core.sdk.SdkResponse
import com.hyperdm.core.sdk.SdkResultCode
import com.hyperdm.downloads.DownloadFileTypes
import com.hyperdm.downloads.DownloadFilename
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.downloads.DownloadOptions
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.DownloadState
import com.hyperdm.downloads.DuplicateConflictAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.transformWhile
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * Narrow port over the app's transfer queue for SDK-started jobs.
 *
 * [DownloadQueue] is a concrete engine class wired to the Android app graph (temp directory,
 * OkHttp `DirectTransfer`, application coroutine scope, media hooks), so the gateway talks to this
 * interface instead and [DownloadQueueSdkPort] adapts the real queue by plain delegation. JVM unit
 * tests substitute a fake that mirrors the queue's state transitions.
 */
interface SdkDownloadQueuePort {

    /** Enqueues [job] on the engine; the engine resolves conflicts and starts it when a slot is free. */
    suspend fun enqueue(job: DownloadJob)

    /** Stops a running job and checkpoints it as PAUSED (engine no-op for non-pauseable states). */
    suspend fun pause(id: String)

    /** Restarts a PAUSED job; true when the engine accepted the restart. */
    suspend fun resumePaused(id: String): Boolean

    /** Starts a HELD job (parked by Wi-Fi-only or "save for later"); true when it was HELD. */
    suspend fun startHeld(id: String): Boolean

    /** Stops [id] and removes its partial file; the engine also drops non-completed job rows. */
    suspend fun cancel(id: String)
}

/** Production adapter that delegates [SdkDownloadQueuePort] to the real [DownloadQueue]. */
class DownloadQueueSdkPort(private val queue: DownloadQueue) : SdkDownloadQueuePort {

    override suspend fun enqueue(job: DownloadJob) = queue.enqueue(job)

    override suspend fun pause(id: String) = queue.pause(id)

    override suspend fun resumePaused(id: String): Boolean = queue.retry(id)

    override suspend fun startHeld(id: String): Boolean = queue.promoteHeld(id)

    override suspend fun cancel(id: String) = queue.cancel(id)
}

/**
 * Real [SdkDownloadGateway] delegating to the app's existing download engine
 * (`1DM_COMPLETE_FEATURE_CAPTURE` 2.23.11, H7, W15-02 follow-up).
 *
 * - Jobs are enqueued on the shared [DownloadQueue] through [SdkDownloadQueuePort] and persisted
 *   through the existing [DownloadJobRepository]. There is no separate SDK store.
 * - **SDK namespace**: every job id the gateway creates starts with [SDK_ID_PREFIX] (`sdk-`). Only
 *   ids in that namespace (and present in the repository) are addressable; a browser job id is
 *   reported as [SdkResultCode.NOT_FOUND] without ever touching the queue, and [listDownloads] /
 *   [observeProgress] filter the shared repository to the SDK namespace.
 * - **Engine gaps are reported honestly**: the engine publisher has no per-job subfolder API, so a
 *   valid [SdkDestination.SubFolder] is refused with [SdkResultCode.INVALID_DESTINATION]; the queue
 *   never rejects an enqueue as busy, so [SdkResultCode.BUSY] is never produced; on API 29+ the
 *   default publisher writes to MediaStore (`content://media/...`), not the app FileProvider, so
 *   [openCompletedResult] refuses any completed job whose `publishedUri` is not an app-owned
 *   `content://<resultContentAuthority>/files/<name>` FileProvider URI with
 *   [SdkResultCode.INTERNAL_ERROR]. All of these are listed in the lane's handoff report.
 * - **Cancellation**: the engine has no persisted CANCELLED state (`DownloadQueue.cancel` removes
 *   the row), while the SDK contract exposes a terminal [SdkDownloadState.CANCELLED]. The gateway
 *   therefore writes a CANCELLED tombstone through [DownloadJobRepository.upsert] after stopping
 *   the transfer. With `deletePartialFile = true` the partial is removed by the engine first
 *   (`queue.cancel`); with `deletePartialFile = false` the transfer is paused and the `.part` file
 *   in the engine temp directory is retained.
 * - **Redaction**: the gateway has no logging at all. [SdkDownloadStatus.hostLabel] is recomputed
 *   from the job URL with [UrlRedaction.hostLabel] (never the raw URL), [fileName] is a sanitized
 *   file name (path segment or caller name, never a query string or full URL), and progress ticks
 *   carry byte counters and state only.
 *
 * Every method maps expected failures to a typed [SdkResultCode] and never throws for them; an
 * unexpected exception becomes [SdkResultCode.INTERNAL_ERROR] (cancellation is rethrown).
 */
class EngineSdkDownloadGateway(
    private val repository: DownloadJobRepository,
    private val queue: SdkDownloadQueuePort,
    /** FileProvider authority of the app, e.g. `com.hyperdm.app.fileprovider`. */
    private val resultContentAuthority: String,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : SdkDownloadGateway {

    override suspend fun start(
        request: SdkDownloadRequest,
        protection: SdkContentProtection,
    ): SdkResponse<SdkDownloadStatus> = guarded {
        val validation = SdkRequestValidator.validate(request, protection)
        if (validation != SdkResultCode.OK) return@guarded SdkResponse.Failure(validation)
        if (request.destination is SdkDestination.SubFolder) {
            // No engine API places a job in a per-download subfolder; refuse instead of flattening.
            return@guarded SdkResponse.Failure(SdkResultCode.INVALID_DESTINATION)
        }
        val url = request.url.trim()
        val id = when (val clientRequestId = request.clientRequestId) {
            null -> SDK_ID_PREFIX + newId()
            else -> SDK_REQUEST_ID_PREFIX + sha256Hex(clientRequestId)
        }
        val existing = repository.get(id)
        if (existing != null) {
            val conflict = when {
                existing.url != url -> SdkResultCode.DUPLICATE_REQUEST
                existing.state in OCCUPYING_STATES -> SdkResultCode.ALREADY_STARTED
                else -> SdkResultCode.DUPLICATE_REQUEST
            }
            return@guarded SdkResponse.Failure(conflict)
        }
        val duplicateActive = repository.getAll().any { job ->
            isSdkId(job.id) && job.url == url && job.state in OCCUPYING_STATES
        }
        if (duplicateActive) return@guarded SdkResponse.Failure(SdkResultCode.ALREADY_STARTED)

        val now = nowMillis()
        val job = DownloadJob(
            id = id,
            url = url,
            hostLabel = UrlRedaction.hostLabel(url),
            fileName = resolveFileName(request, now),
            state = DownloadState.QUEUED,
            totalBytes = 0L,
            downloadedBytes = 0L,
            tempPath = null,
            publishedUri = null,
            // Null keeps the app default destination; the engine publisher decides where files land.
            destination = null,
            errorReason = null,
            createdAt = now,
            updatedAt = now,
            options = DownloadOptions(
                wifiOnly = request.options.wifiOnly,
                conflictAction = if (request.options.overwriteExisting) {
                    DuplicateConflictAction.OVERWRITE
                } else {
                    DuplicateConflictAction.AUTO_RENAME
                },
            ),
        )
        queue.enqueue(job)
        val stored = repository.get(id)?.takeIf { it.id == id && isSdkId(it.id) }
            ?: return@guarded SdkResponse.Failure(SdkResultCode.INTERNAL_ERROR)
        SdkResponse.Success(toStatus(stored), SdkResultCode.ACCEPTED)
    }

    override suspend fun pause(downloadId: String): SdkResponse<SdkDownloadStatus> = guarded {
        val job = sdkJob(downloadId) ?: return@guarded SdkResponse.Failure(SdkResultCode.NOT_FOUND)
        if (job.state !in PAUSEABLE_STATES) {
            return@guarded SdkResponse.Failure(SdkResultCode.INVALID_STATE)
        }
        queue.pause(downloadId)
        val latest = sdkJob(downloadId)
            ?: return@guarded SdkResponse.Failure(SdkResultCode.INTERNAL_ERROR)
        if (latest.state != DownloadState.PAUSED) {
            return@guarded SdkResponse.Failure(SdkResultCode.INVALID_STATE)
        }
        SdkResponse.Success(toStatus(latest), SdkResultCode.OK)
    }

    override suspend fun resume(downloadId: String): SdkResponse<SdkDownloadStatus> = guarded {
        val job = sdkJob(downloadId) ?: return@guarded SdkResponse.Failure(SdkResultCode.NOT_FOUND)
        if (job.state !in RESUMABLE_STATES) {
            return@guarded SdkResponse.Failure(SdkResultCode.INVALID_STATE)
        }
        val started = when (job.state) {
            DownloadState.HELD -> queue.startHeld(downloadId)
            else -> queue.resumePaused(downloadId)
        }
        if (!started) return@guarded SdkResponse.Failure(SdkResultCode.INVALID_STATE)
        val latest = sdkJob(downloadId)
            ?: return@guarded SdkResponse.Failure(SdkResultCode.INTERNAL_ERROR)
        SdkResponse.Success(toStatus(latest), SdkResultCode.OK)
    }

    override suspend fun cancel(
        downloadId: String,
        deletePartialFile: Boolean,
    ): SdkResponse<SdkDownloadStatus> = guarded {
        val job = sdkJob(downloadId) ?: return@guarded SdkResponse.Failure(SdkResultCode.NOT_FOUND)
        if (job.state !in CANCELLABLE_STATES) {
            return@guarded SdkResponse.Failure(SdkResultCode.INVALID_STATE)
        }
        val now = nowMillis()
        val tombstone: DownloadJob = if (deletePartialFile) {
            // The engine stops the transfer, deletes only this job's .part file and drops the row.
            queue.cancel(downloadId)
            val latest = repository.get(downloadId)
            if (latest != null && latest.state == DownloadState.COMPLETED) {
                return@guarded SdkResponse.Failure(SdkResultCode.INVALID_STATE)
            }
            (latest ?: job).copy(
                state = DownloadState.CANCELLED,
                downloadedBytes = 0L,
                tempPath = null,
                publishedUri = null,
                errorReason = null,
                updatedAt = now,
            )
        } else {
            // Pausing stops the runner without touching the partial file in the engine temp dir.
            queue.pause(downloadId)
            val latest = repository.get(downloadId)
                ?: return@guarded SdkResponse.Failure(SdkResultCode.NOT_FOUND)
            if (latest.state == DownloadState.COMPLETED || latest.state == DownloadState.FINALIZING) {
                return@guarded SdkResponse.Failure(SdkResultCode.INVALID_STATE)
            }
            latest.copy(
                state = DownloadState.CANCELLED,
                publishedUri = null,
                errorReason = null,
                updatedAt = now,
            )
        }
        repository.upsert(tombstone)
        SdkResponse.Success(toStatus(tombstone), SdkResultCode.OK)
    }

    override suspend fun queryStatus(downloadId: String): SdkResponse<SdkDownloadStatus> = guarded {
        val job = sdkJob(downloadId) ?: return@guarded SdkResponse.Failure(SdkResultCode.NOT_FOUND)
        SdkResponse.Success(toStatus(job), SdkResultCode.OK)
    }

    override suspend fun listDownloads(
        includeTerminal: Boolean,
    ): SdkResponse<List<SdkDownloadStatus>> = guarded {
        val statuses = repository.getAll()
            .filter { isSdkId(it.id) }
            .filter { includeTerminal || !toSdkState(it.state).isTerminal }
            .sortedWith(
                compareByDescending<DownloadJob> { it.createdAt }
                    .thenByDescending { it.updatedAt }
                    .thenByDescending { it.id },
            )
            .map(::toStatus)
        SdkResponse.Success(statuses, SdkResultCode.OK)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeProgress(downloadId: String?): Flow<SdkProgressUpdate> {
        if (downloadId != null && !isSdkId(downloadId)) return emptyFlow()
        val source = repository.observeAll()
        if (downloadId == null) {
            return source
                .transform { jobs ->
                    jobs.filter { isSdkId(it.id) }.forEach { emit(toProgress(it)) }
                }
                .distinctUntilChanged()
        }
        return source
            .mapNotNull { jobs -> jobs.firstOrNull { it.id == downloadId }?.let(::toProgress) }
            .distinctUntilChanged()
            .transformWhile { update ->
                emit(update)
                !update.state.isTerminal
            }
    }

    override suspend fun openCompletedResult(
        downloadId: String,
    ): SdkResponse<SdkResultHandle> = guarded {
        val job = sdkJob(downloadId) ?: return@guarded SdkResponse.Failure(SdkResultCode.NOT_FOUND)
        if (job.state != DownloadState.COMPLETED) {
            return@guarded SdkResponse.Failure(SdkResultCode.NOT_COMPLETED)
        }
        val uri = job.publishedUri
            ?: return@guarded SdkResponse.Failure(SdkResultCode.INTERNAL_ERROR)
        if (!isOwnFileProviderUri(uri)) {
            // MediaStore/SAF/file:// results are outside the SDK's FileProvider contract.
            return@guarded SdkResponse.Failure(SdkResultCode.INTERNAL_ERROR)
        }
        val safeName = safeFileName(job.fileName)
        SdkResponse.Success(
            SdkResultHandle(
                downloadId = job.id,
                contentUri = uri,
                fileName = safeName,
                mimeType = safeName?.let(::mimeTypeFor),
                sizeBytes = job.totalBytes.takeIf { it > 0L }
                    ?: job.downloadedBytes.takeIf { it > 0L },
            ),
            SdkResultCode.OK,
        )
    }

    private suspend fun sdkJob(downloadId: String): DownloadJob? {
        if (!isSdkId(downloadId)) return null
        val job = repository.get(downloadId) ?: return null
        return job.takeIf { it.id == downloadId && isSdkId(it.id) }
    }

    private fun isSdkId(id: String): Boolean =
        id.startsWith(SDK_ID_PREFIX) && id.length > SDK_ID_PREFIX.length

    private fun toStatus(job: DownloadJob): SdkDownloadStatus = SdkDownloadStatus(
        downloadId = job.id,
        state = toSdkState(job.state),
        downloadedBytes = job.downloadedBytes.coerceAtLeast(0L),
        totalBytes = job.totalBytes.takeIf { it > 0L },
        fileName = safeFileName(job.fileName),
        hostLabel = UrlRedaction.hostLabel(job.url),
        resultCode = resultCodeFor(job.state),
        createdAtMillis = job.createdAt,
        updatedAtMillis = job.updatedAt,
    )

    private fun toProgress(job: DownloadJob): SdkProgressUpdate = SdkProgressUpdate(
        downloadId = job.id,
        state = toSdkState(job.state),
        downloadedBytes = job.downloadedBytes.coerceAtLeast(0L),
        totalBytes = job.totalBytes.takeIf { it > 0L },
        resultCode = resultCodeFor(job.state),
        updatedAtMillis = job.updatedAt,
    )

    private fun toSdkState(state: DownloadState): SdkDownloadState = when (state) {
        DownloadState.QUEUED, DownloadState.RETRY_PENDING -> SdkDownloadState.QUEUED
        DownloadState.HELD, DownloadState.PAUSED -> SdkDownloadState.PAUSED
        DownloadState.RUNNING, DownloadState.FINALIZING -> SdkDownloadState.RUNNING
        DownloadState.COMPLETED -> SdkDownloadState.COMPLETED
        DownloadState.FAILED, DownloadState.ACTION_REQUIRED -> SdkDownloadState.FAILED
        DownloadState.CANCELLED -> SdkDownloadState.CANCELLED
    }

    private fun resultCodeFor(state: DownloadState): SdkResultCode = when (state) {
        DownloadState.FAILED, DownloadState.ACTION_REQUIRED -> SdkResultCode.INTERNAL_ERROR
        DownloadState.CANCELLED -> SdkResultCode.CANCELLED
        else -> SdkResultCode.OK
    }

    private fun resolveFileName(request: SdkDownloadRequest, now: Long): String {
        val fallback = "download-$now"
        val requested = request.fileName
        if (requested != null) return DownloadFilename.sanitize(requested, fallback)
        val url = request.url.trim()
        // The URL path only: the query string (signed tokens) never reaches a file name.
        val segment = runCatching { URI(url).path }.getOrNull()
            ?.substringAfterLast('/')
            ?.takeIf { it.isNotBlank() }
            ?: return fallback
        return DownloadFilename.sanitize(segment, fallback)
    }

    /**
     * Accepts only `content://<resultContentAuthority>/files/<single safe segment>`: the app's own
     * FileProvider root declared in `res/xml/file_provider_paths.xml`. Anything else (MediaStore,
     * SAF, `file://`, foreign authority, traversal or extra path depth) is refused.
     */
    private fun isOwnFileProviderUri(uri: String): Boolean {
        if (resultContentAuthority.isBlank()) return false
        val prefix = "content://$resultContentAuthority/$FILE_PROVIDER_ROOT/"
        if (!uri.startsWith(prefix)) return false
        if (uri.any { it.isISOControl() || it.isWhitespace() }) return false
        val name = uri.substring(prefix.length)
        if (name.isEmpty() || name == "." || name == "..") return false
        if (name.contains('/') || name.contains('\\')) return false
        if (name.contains("..")) return false
        if (name.contains('?') || name.contains('#')) return false
        val lowered = name.lowercase(Locale.ROOT)
        if (lowered.contains("%2e") || lowered.contains("%2f") || lowered.contains("%5c")) return false
        return true
    }

    private fun safeFileName(fileName: String?): String? {
        if (fileName.isNullOrBlank()) return null
        if (fileName.contains("://")) return null
        if (fileName.any { it.isISOControl() || it == '/' || it == '\\' }) return null
        return fileName
    }

    private fun mimeTypeFor(safeFileName: String): String? {
        val extension = DownloadFileTypes.extensionFrom(safeFileName)
            ?.removePrefix(".")
            ?.lowercase(Locale.ROOT)
            ?: return null
        return MIME_TYPES[extension]
    }

    private suspend fun <T> guarded(block: suspend () -> SdkResponse<T>): SdkResponse<T> =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            SdkResponse.Failure(SdkResultCode.INTERNAL_ERROR)
        }

    companion object {
        /** Namespace prefix of every job id the SDK gateway creates in the shared repository. */
        const val SDK_ID_PREFIX: String = "sdk-"

        /** Deterministic-id prefix for requests carrying a caller `clientRequestId`. */
        private const val SDK_REQUEST_ID_PREFIX: String = "sdk-req-"

        /** FileProvider root name declared in `res/xml/file_provider_paths.xml`. */
        private const val FILE_PROVIDER_ROOT: String = "files"

        /** Engine states that mean "a live transfer for this URL already exists". */
        private val OCCUPYING_STATES = setOf(
            DownloadState.QUEUED,
            DownloadState.HELD,
            DownloadState.RUNNING,
            DownloadState.PAUSED,
            DownloadState.RETRY_PENDING,
            DownloadState.FINALIZING,
        )

        /** Mirrors `DownloadQueue.pauseableStates`: the states its `pause` actually transitions. */
        private val PAUSEABLE_STATES = setOf(
            DownloadState.QUEUED,
            DownloadState.RUNNING,
            DownloadState.RETRY_PENDING,
        )

        /** Engine states the gateway resumes: `PAUSED` via `retry`, `HELD` via `promoteHeld`. */
        private val RESUMABLE_STATES = setOf(
            DownloadState.PAUSED,
            DownloadState.HELD,
        )

        /** Engine states the gateway cancels; `FINALIZING` publication is not cancellable. */
        private val CANCELLABLE_STATES = setOf(
            DownloadState.QUEUED,
            DownloadState.HELD,
            DownloadState.RUNNING,
            DownloadState.PAUSED,
            DownloadState.RETRY_PENDING,
        )

        private val MIME_TYPES = mapOf(
            "mp4" to "video/mp4",
            "m4v" to "video/mp4",
            "mkv" to "video/x-matroska",
            "webm" to "video/webm",
            "avi" to "video/x-msvideo",
            "mov" to "video/quicktime",
            "ts" to "video/mp2t",
            "3gp" to "video/3gpp",
            "mp3" to "audio/mpeg",
            "m4a" to "audio/mp4",
            "ogg" to "audio/ogg",
            "wav" to "audio/wav",
            "flac" to "audio/flac",
            "aac" to "audio/aac",
            "opus" to "audio/opus",
            "jpg" to "image/jpeg",
            "jpeg" to "image/jpeg",
            "png" to "image/png",
            "gif" to "image/gif",
            "webp" to "image/webp",
            "pdf" to "application/pdf",
            "zip" to "application/zip",
            "apk" to "application/vnd.android.package-archive",
            "txt" to "text/plain",
        )

        private fun sha256Hex(value: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(value.toByteArray(Charsets.UTF_8))
                .joinToString("") { byte -> String.format(Locale.ROOT, "%02x", byte.toInt() and 0xff) }
    }
}
