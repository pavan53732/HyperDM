package com.hyperdm.downloads.torrent

import kotlinx.coroutines.flow.Flow

/**
 * Engine-agnostic torrent contracts for Wave 11 (2.10.1–2.10.3, 2.10.6, 2.10.7).
 *
 * [TorrentEngine] is the only port the app layer (W11-07 UI, W11-05 persistence wiring) and
 * the storage/adapter layers depend on. The real engine selected under H3 is hidden behind
 * `TorrentEngineAdapter` (W11-02); no engine library type appears in this file or in the
 * models it uses, and `:core` never imports torrent types.
 *
 * Contract rules for implementations:
 * - Every method is safe to call from a coroutine on the main dispatcher; blocking engine or
 *   disk work runs on an engine-owned dispatcher.
 * - Unexpected engine failures are returned as typed [TorrentError] values, not thrown.
 *   Cancellation of the calling coroutine still propagates as [kotlinx.coroutines.CancellationException].
 * - Error messages are user-safe and never contain raw magnet URIs, tracker URLs with
 *   passkeys, page contents or credentials.
 * - When H3 finds no compatible real engine, the adapter reports
 *   [TorrentErrorCode.ENGINE_UNAVAILABLE] from each operation instead of faking transfers.
 */

/** How [TorrentEngine.remove] treats already downloaded data (2.10.11). */
enum class TorrentRemovalMode {
    /** Stop and forget the job; keep its downloaded files untouched. */
    KEEP_FILES,

    /**
     * Stop and forget the job, then delete only the files listed by this torrent (scoped by
     * `TorrentFileScoper`, W11-04); sibling files in the folder are never touched.
     */
    DELETE_TORRENT_FILES,
}

/** Outcome of adding a torrent from a magnet, `.torrent` bytes or an info hash (2.10.1, 2.10.2). */
sealed interface TorrentAddResult {
    /** The job was created; [state] is its initial snapshot (status is never FAILED here). */
    data class Added(val state: TorrentJobState) : TorrentAddResult {
        init {
            require(state.status != TorrentJobStatus.FAILED) { "A new job cannot start failed" }
        }
    }

    /** The info hash already exists; nothing was added (2.10.2). */
    data class Duplicate(
        val existingJobId: String,
        val infoHash: TorrentInfoHash,
    ) : TorrentAddResult {
        init {
            require(existingJobId.isNotBlank()) { "Existing job id must not be blank" }
        }
    }

    /**
     * The input itself cannot be added: invalid magnet/hash/metainfo, unsupported pure-v2
     * torrent on the selected engine, invalid file priority index, or unusable save folder.
     */
    data class Rejected(val error: TorrentError) : TorrentAddResult

    /** The engine or storage failed while adding; nothing was added. */
    data class Failed(val error: TorrentError) : TorrentAddResult
}

/** Outcome of pause / resume / remove / force recheck / priority changes. */
sealed interface TorrentOperationResult {
    /** The operation completed; state changes arrive through [TorrentEngine.observeJob]. */
    data class Success(val jobId: String) : TorrentOperationResult {
        init {
            require(jobId.isNotBlank()) { "Job id must not be blank" }
        }
    }

    data class Failure(val error: TorrentError) : TorrentOperationResult
}

/** Outcome of handing `.torrent` metainfo to the auto-save sink (2.10.7). */
sealed interface TorrentMetainfoSinkResult {
    /** The `.torrent` file was durably written to the user-chosen folder. */
    data object Saved : TorrentMetainfoSinkResult

    /** Auto-save is disabled or has no folder configured; nothing was written. */
    data object Disabled : TorrentMetainfoSinkResult

    /** Writing failed; the torrent transfer itself must continue unaffected. */
    data class Failed(val error: TorrentError) : TorrentMetainfoSinkResult
}

/**
 * Port for 2.10.7 auto-save. Implemented by `TorrentAutoSave` (W11-04) and invoked by the
 * engine adapter (W11-02) when metadata becomes available and
 * [TorrentAddRequest.autoSave] is active. The engine adapter passes the metainfo bytes it
 * already holds; the sink decides file naming and writes through the granted folder.
 */
fun interface TorrentMetainfoSink {
    /**
     * Persist [torrentBytes] for [infoHash] under [suggestedFileName] (a sanitized,
     * `.torrent`-suffixed name derived from the torrent title) using [policy]. Implementations
     * must not log the bytes or the folder path, and must never throw for ordinary I/O
     * failures; return [TorrentMetainfoSinkResult.Failed] instead.
     */
    suspend fun save(
        suggestedFileName: String,
        infoHash: TorrentInfoHash,
        torrentBytes: ByteArray,
        policy: TorrentAutoSavePolicy,
    ): TorrentMetainfoSinkResult
}

/**
 * The torrent engine port. Implemented once by `TorrentEngineAdapter` (W11-02) over the engine
 * approved under H3, and consumed by the app layer (W11-07) and storage wiring.
 */
interface TorrentEngine {
    /**
     * Validate and add a magnet URI (2.10.1). Invalid magnets return
     * [TorrentAddResult.Rejected]; an info hash already present returns
     * [TorrentAddResult.Duplicate]; otherwise metadata fetching starts (or stays paused when
     * [TorrentAddRequest.startPaused] is set).
     */
    suspend fun addMagnet(
        magnetUri: String,
        request: TorrentAddRequest = TorrentAddRequest(),
    ): TorrentAddResult

    /**
     * Add a `.torrent` metainfo file (2.10.1). Malformed metainfo returns
     * [TorrentAddResult.Rejected] with [TorrentErrorCode.INVALID_TORRENT_FILE]; an existing
     * info hash returns [TorrentAddResult.Duplicate] without adding a second job.
     */
    suspend fun addTorrentFile(
        torrentBytes: ByteArray,
        request: TorrentAddRequest = TorrentAddRequest(),
    ): TorrentAddResult

    /**
     * Add by info hash only (2.10.1); behaves like a trackerless magnet. Duplicate hashes
     * return [TorrentAddResult.Duplicate].
     */
    suspend fun addInfoHash(
        infoHash: TorrentInfoHash,
        request: TorrentAddRequest = TorrentAddRequest(),
    ): TorrentAddResult

    /**
     * Pause a job. Pausing an already paused or queued job succeeds idempotently; pausing a
     * completed job returns [TorrentOperationResult.Failure] with
     * [TorrentErrorCode.INVALID_STATE]. Unknown jobs fail with
     * [TorrentErrorCode.JOB_NOT_FOUND].
     */
    suspend fun pause(jobId: String): TorrentOperationResult

    /**
     * Resume a paused, queued or failed job. Resuming a completed job is invalid; use
     * [forceRecheck] to verify finished data. Unknown jobs fail with
     * [TorrentErrorCode.JOB_NOT_FOUND].
     */
    suspend fun resume(jobId: String): TorrentOperationResult

    /**
     * Remove a job. With [TorrentRemovalMode.DELETE_TORRENT_FILES] the engine hands the
     * torrent's own file list to the scoped deleter (W11-04); it must never delete siblings.
     * Removing an unknown job fails with [TorrentErrorCode.JOB_NOT_FOUND].
     */
    suspend fun remove(
        jobId: String,
        mode: TorrentRemovalMode = TorrentRemovalMode.KEEP_FILES,
    ): TorrentOperationResult

    /**
     * Re-verify downloaded data against piece hashes (Force Check, 2.10.9). Reported through
     * [TorrentJobStatus.CHECKING], then [TorrentJobStatus.DOWNLOADING],
     * [TorrentJobStatus.COMPLETED] or [TorrentJobStatus.FAILED]. Unknown jobs fail with
     * [TorrentErrorCode.JOB_NOT_FOUND].
     */
    suspend fun forceRecheck(jobId: String): TorrentOperationResult

    /**
     * Change per-file priorities while the job keeps running (2.10.5). Indices not present in
     * [priorities] are left unchanged. A negative index or an index outside the file list
     * returns [TorrentOperationResult.Failure] with [TorrentErrorCode.INVALID_FILE_INDEX];
     * a job without metadata yet returns [TorrentErrorCode.INVALID_STATE].
     */
    suspend fun setFilePriorities(
        jobId: String,
        priorities: Map<Int, TorrentPriority>,
    ): TorrentOperationResult

    /**
     * State updates for one job. Emits the current snapshot on collection and again on every
     * change; completes when the job is removed or the engine shuts down. Unknown job ids
     * emit nothing and complete immediately.
     */
    fun observeJob(jobId: String): Flow<TorrentJobState>

    /**
     * Snapshots of every existing job, emitted on collection and on every change. Removed
     * jobs disappear from the list. Ordering is by [TorrentJobState.addedAt] then id.
     */
    fun observeJobs(): Flow<List<TorrentJobState>>

    /**
     * Installs the IP filter rule set into the running session. Default returns
     * [TorrentErrorCode.ENGINE_UNAVAILABLE] so implementations that do not override it never
     * silently report success.
     */
    suspend fun applyIpFilter(rules: List<IpFilterRule>): TorrentError? =
        TorrentError(TorrentErrorCode.ENGINE_UNAVAILABLE, "IP filter is not supported by this engine")
}
