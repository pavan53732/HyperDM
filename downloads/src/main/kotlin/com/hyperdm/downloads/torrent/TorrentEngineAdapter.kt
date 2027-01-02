package com.hyperdm.downloads.torrent

import com.frostwire.jlibtorrent.AddTorrentParams
import com.frostwire.jlibtorrent.FileStorage
import com.frostwire.jlibtorrent.InfoHash
import com.frostwire.jlibtorrent.IpFilter
import com.frostwire.jlibtorrent.Priority
import com.frostwire.jlibtorrent.SessionHandle
import com.frostwire.jlibtorrent.SessionManager
import com.frostwire.jlibtorrent.SessionParams
import com.frostwire.jlibtorrent.SettingsPack
import com.frostwire.jlibtorrent.Sha1Hash
import com.frostwire.jlibtorrent.Sha256Hash
import com.frostwire.jlibtorrent.TorrentFlags
import com.frostwire.jlibtorrent.TorrentHandle
import com.frostwire.jlibtorrent.TorrentInfo
import com.frostwire.jlibtorrent.TorrentStatus
import com.frostwire.jlibtorrent.swig.torrent_flags_t
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Resolves an app-local destination identifier (for example a folder id chosen in the UI) to a
 * real directory. `null` names the app's configured default folder.
 */
fun interface TorrentSaveDirectoryResolver {
    /**
     * Returns the writable directory for [identifier], or null when the identifier is unknown
     * or the folder is not available. Implementations must never log the returned path.
     */
    fun resolve(identifier: String?): File?
}

/**
 * Real torrent engine adapter for Wave 11 (catalog 2.10.1, 2.10.2, 2.10.3, 2.10.6, 2.10.9,
 * 2.10.12) built on the engine approved under H3: `com.frostwire:jlibtorrent-android:2.1.3.5`.
 *
 * The adapter implements the frozen [TorrentEngine] contract. Every FrostWire type is private
 * to this file: callers only see HyperDM models and results. The engine is started lazily on
 * the first operation; a device where the native library cannot be loaded reports
 * [TorrentErrorCode.ENGINE_UNAVAILABLE] from every operation instead of faking transfers.
 *
 * Threading: every operation runs on [dispatcher] behind one mutex, so callers on the main
 * dispatcher never block. A single polling loop (every [pollIntervalMillis]) refreshes handle
 * status into [observeJob]/[observeJobs]; libtorrent alerts are deliberately not required.
 *
 * Privacy: no magnet URI, tracker URL, file path, metainfo byte or credential is ever logged
 * or placed in a [TorrentError] message. Engine error text is replaced by a generic message.
 *
 * Persistence: the adapter holds jobs in memory for the lifetime of the instance. Restoring
 * jobs after process death is W11-05's job, which re-adds them through [addTorrentFile],
 * [addMagnet] or [addInfoHash].
 */
class TorrentEngineAdapter(
    private val saveDirectories: TorrentSaveDirectoryResolver,
    private val metainfoSink: TorrentMetainfoSink? = null,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val pollIntervalMillis: Long = DEFAULT_POLL_INTERVAL_MILLIS,
) : TorrentEngine {

    init {
        require(pollIntervalMillis > 0L) { "Poll interval must be positive" }
    }

    // ---- engine session -------------------------------------------------------------------

    private class RunningSession(val manager: SessionManager, val handle: SessionHandle)

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val shutdownScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val closing = AtomicBoolean(false)
    @Volatile private var closed = false
    private var running: RunningSession? = null
    private var unavailable: TorrentError? = null

    // ---- job bookkeeping ------------------------------------------------------------------

    private class JobRecord(
        val id: String,
        val infoHash: TorrentInfoHash,
        val request: TorrentAddRequest,
        val addedAt: Long,
        var displayName: String,
        var state: TorrentJobState,
        var trackers: List<TrackerConfig>,
        var metadataApplied: Boolean,
        var sequential: Boolean = false,
    ) {
        var autoSaveHandled: Boolean = false
    }

    private val records = LinkedHashMap<String, JobRecord>()
    private val states = MutableStateFlow<Map<String, TorrentJobState>>(emptyMap())
    private var refreshJob: Job? = null

    // ---- TorrentEngine: add ----------------------------------------------------------------

    override suspend fun addMagnet(magnetUri: String, request: TorrentAddRequest): TorrentAddResult {
        val parsed = when (val result = TorrentInputParser.parseMagnet(magnetUri)) {
            is TorrentParseResult.Success -> result.value
            is TorrentParseResult.Invalid -> return TorrentAddResult.Rejected(result.error)
        }
        return withContext(dispatcher) {
            mutex.withLock {
                duplicateOf(parsed.infoHash)?.let { return@withLock it }
                val session = runningSession()
                    ?: return@withLock TorrentAddResult.Failed(requireUnavailable())
                val directory = resolveDirectory(request.saveDirectory)
                    ?: return@withLock TorrentAddResult.Rejected(saveFolderError())
                val params = try {
                    AddTorrentParams.parseMagnetUri(magnetUri).also { engineParams ->
                        engineParams.savePath(directoryPath(directory))
                        request.displayName?.let { engineParams.name(it) }
                        engineParams.flags(flagsFor(request, engineParams.flags()))
                    }
                } catch (t: Throwable) {
                    return@withLock if (t is LinkageError) {
                        TorrentAddResult.Failed(errorFrom(t))
                    } else {
                        TorrentAddResult.Rejected(
                            TorrentError(
                                TorrentErrorCode.MALFORMED_MAGNET_URI,
                                "The magnet link cannot be used by the torrent engine.",
                            ),
                        )
                    }
                }
                try {
                    session.handle.asyncAddTorrent(params)
                } catch (t: Throwable) {
                    return@withLock engineAddFailure(parsed.infoHash, t)
                }
                val displayName = displayNameFor(request, parsed.displayName, parsed.infoHash)
                val trackers = trackerConfigs(parsed.trackers)
                val initial = TorrentJobState(
                    id = jobIdFor(parsed.infoHash),
                    infoHash = parsed.infoHash,
                    displayName = displayName,
                    status = if (request.startPaused) {
                        TorrentJobStatus.PAUSED
                    } else {
                        TorrentJobStatus.FETCHING_METADATA
                    },
                    saveDirectory = request.saveDirectory,
                    trackers = trackers,
                    addedAt = now(),
                    updatedAt = now(),
                )
                register(initial, request, trackers, metadataKnown = false)
            }
        }
    }

    override suspend fun addTorrentFile(
        torrentBytes: ByteArray,
        request: TorrentAddRequest,
    ): TorrentAddResult {
        if (torrentBytes.isEmpty()) return TorrentAddResult.Rejected(invalidTorrentError())
        return withContext(dispatcher) {
            mutex.withLock {
                val info = try {
                    TorrentInfo(torrentBytes)
                } catch (t: Throwable) {
                    return@withLock TorrentAddResult.Rejected(
                        if (t is LinkageError) errorFrom(t) else invalidTorrentError(),
                    )
                }
                val valid = runCatching { info.isValid() }.getOrDefault(false)
                if (!valid) return@withLock TorrentAddResult.Rejected(invalidTorrentError())
                val infoHash = infoHashOf(info)
                    ?: return@withLock TorrentAddResult.Rejected(invalidTorrentError())
                duplicateOf(infoHash)?.let { return@withLock it }
                val session = runningSession()
                    ?: return@withLock TorrentAddResult.Failed(requireUnavailable())
                val directory = resolveDirectory(request.saveDirectory)
                    ?: return@withLock TorrentAddResult.Rejected(saveFolderError())
                val storage = runCatching { info.files() }.getOrNull()
                    ?: return@withLock TorrentAddResult.Rejected(invalidTorrentError())
                val baseFiles = filesOf(storage, progress = null, enginePriorities = null)
                TorrentPiecePolicy.validateFilePriorities(baseFiles, request.filePriorities)
                    ?.let { return@withLock TorrentAddResult.Rejected(it) }
                val files = TorrentPiecePolicy.applyFilePriorities(baseFiles, request.filePriorities)
                val plan = planFor(files, info, request.boundaryPriority, sequential = false)
                val params = AddTorrentParams.createInstance()
                try {
                    params.torrentInfo(info)
                    params.savePath(directoryPath(directory))
                    request.displayName?.let { params.name(it) }
                    params.flags(flagsFor(request, params.flags()))
                    params.filePriorities(engineFilePriorities(storage, files))
                    if (plan.hasPieces) params.piecePriorities(enginePiecePriorities(plan))
                    session.handle.asyncAddTorrent(params)
                } catch (t: Throwable) {
                    return@withLock engineAddFailure(infoHash, t)
                }
                val pieces = pieceGeometryOf(info)
                val trackers = trackersOf(info)
                val initial = TorrentJobState(
                    id = jobIdFor(infoHash),
                    infoHash = infoHash,
                    displayName = displayNameFor(request, runCatching { info.name() }.getOrNull(), infoHash),
                    status = if (request.startPaused) {
                        TorrentJobStatus.PAUSED
                    } else {
                        TorrentJobStatus.QUEUED
                    },
                    saveDirectory = request.saveDirectory,
                    totalBytes = files.filter { it.isSelected }.sumOf { it.sizeBytes },
                    pieceCount = pieces.pieceCount,
                    pieceSizeBytes = pieces.pieceSizeBytes,
                    files = files,
                    trackers = trackers,
                    addedAt = now(),
                    updatedAt = now(),
                )
                register(initial, request, trackers, metadataKnown = true)
            }
        }
    }

    override suspend fun addInfoHash(
        infoHash: TorrentInfoHash,
        request: TorrentAddRequest,
    ): TorrentAddResult = withContext(dispatcher) {
        mutex.withLock {
            duplicateOf(infoHash)?.let { return@withLock it }
            val session = runningSession()
                ?: return@withLock TorrentAddResult.Failed(requireUnavailable())
            val directory = resolveDirectory(request.saveDirectory)
                ?: return@withLock TorrentAddResult.Rejected(saveFolderError())
            val params = AddTorrentParams.createInstance()
            try {
                params.setInfoHashes(engineInfoHash(infoHash))
                params.savePath(directoryPath(directory))
                request.displayName?.let { params.name(it) }
                params.flags(flagsFor(request, params.flags()))
                session.handle.asyncAddTorrent(params)
            } catch (t: Throwable) {
                return@withLock engineAddFailure(infoHash, t)
            }
            val initial = TorrentJobState(
                id = jobIdFor(infoHash),
                infoHash = infoHash,
                displayName = displayNameFor(request, null, infoHash),
                status = if (request.startPaused) {
                    TorrentJobStatus.PAUSED
                } else {
                    TorrentJobStatus.FETCHING_METADATA
                },
                saveDirectory = request.saveDirectory,
                addedAt = now(),
                updatedAt = now(),
            )
            register(initial, request, emptyList(), metadataKnown = false)
        }
    }

    // ---- TorrentEngine: lifecycle ----------------------------------------------------------

    override suspend fun pause(jobId: String): TorrentOperationResult = withContext(dispatcher) {
        mutex.withLock {
            val record = records[jobId] ?: return@withLock jobNotFound()
            val previous = record.state
            if (previous.status == TorrentJobStatus.COMPLETED) {
                return@withLock TorrentOperationResult.Failure(
                    TorrentError(
                        TorrentErrorCode.INVALID_STATE,
                        "A completed torrent cannot be paused.",
                    ),
                )
            }
            if (!TorrentStateMachine.canTransition(previous.status, TorrentJobStatus.PAUSED)) {
                return@withLock TorrentOperationResult.Failure(
                    TorrentError(
                        TorrentErrorCode.INVALID_STATE,
                        "The torrent cannot be paused right now.",
                    ),
                )
            }
            val session = runningSession()
                ?: return@withLock TorrentOperationResult.Failure(requireUnavailable())
            try {
                findHandle(session, record.infoHash)?.let { handle -> handle.pause() }
            } catch (t: Throwable) {
                return@withLock TorrentOperationResult.Failure(errorFrom(t))
            }
            publish(record, withStatus(previous, TorrentJobStatus.PAUSED, null))
            TorrentOperationResult.Success(jobId)
        }
    }

    override suspend fun resume(jobId: String): TorrentOperationResult = withContext(dispatcher) {
        mutex.withLock {
            val record = records[jobId] ?: return@withLock jobNotFound()
            val previous = record.state
            if (previous.status == TorrentJobStatus.COMPLETED) {
                return@withLock TorrentOperationResult.Failure(
                    TorrentError(
                        TorrentErrorCode.INVALID_STATE,
                        "A completed torrent is already finished.",
                    ),
                )
            }
            val session = runningSession()
                ?: return@withLock TorrentOperationResult.Failure(requireUnavailable())
            val handle = findHandle(session, record.infoHash)
            if (handle == null && previous.status == TorrentJobStatus.FAILED) {
                return@withLock TorrentOperationResult.Failure(
                    TorrentError(
                        TorrentErrorCode.ENGINE_ERROR,
                        "The torrent is no longer loaded in the engine.",
                        retryable = true,
                    ),
                )
            }
            try {
                handle?.resume()
            } catch (t: Throwable) {
                return@withLock TorrentOperationResult.Failure(errorFrom(t))
            }
            val target = if (previous.hasMetadata) {
                TorrentJobStatus.QUEUED
            } else {
                TorrentJobStatus.FETCHING_METADATA
            }
            val next = if (TorrentStateMachine.canTransition(previous.status, target)) {
                target
            } else {
                previous.status
            }
            publish(record, withStatus(previous, next, previous.error))
            // A resumed job may be the only reason to poll again.
            ensureRefreshLoop()
            TorrentOperationResult.Success(jobId)
        }
    }

    override suspend fun remove(
        jobId: String,
        mode: TorrentRemovalMode,
    ): TorrentOperationResult = withContext(dispatcher) {
        mutex.withLock {
            val record = records[jobId] ?: return@withLock jobNotFound()
            val session = runningSession()
                ?: return@withLock TorrentOperationResult.Failure(requireUnavailable())
            try {
                findHandle(session, record.infoHash)?.let { handle ->
                    session.handle.removeTorrent(handle, removeFlagsFor(mode))
                }
            } catch (t: Throwable) {
                return@withLock TorrentOperationResult.Failure(errorFrom(t))
            }
            records.remove(jobId)
            states.value = states.value - jobId
            TorrentOperationResult.Success(jobId)
        }
    }

    override suspend fun forceRecheck(jobId: String): TorrentOperationResult =
        withContext(dispatcher) {
            mutex.withLock {
                val record = records[jobId] ?: return@withLock jobNotFound()
                val session = runningSession()
                    ?: return@withLock TorrentOperationResult.Failure(requireUnavailable())
                val handle = findHandle(session, record.infoHash)
                    ?: return@withLock TorrentOperationResult.Failure(
                        TorrentError(
                            TorrentErrorCode.INVALID_STATE,
                            "The torrent is not ready for a check yet.",
                            retryable = true,
                        ),
                    )
                try {
                    handle.forceRecheck()
                } catch (t: Throwable) {
                    return@withLock TorrentOperationResult.Failure(errorFrom(t))
                }
                val previous = record.state
                val next = if (TorrentStateMachine.canTransition(previous.status, TorrentJobStatus.CHECKING)) {
                    TorrentJobStatus.CHECKING
                } else {
                    previous.status
                }
                publish(record, withStatus(previous, next, null))
                // A recheck is active work, so make sure the poll loop is running.
                ensureRefreshLoop()
                TorrentOperationResult.Success(jobId)
            }
        }

    // ---- TorrentEngine: per-file priorities (2.10.4, 2.10.5) -------------------------------

    override suspend fun setFilePriorities(
        jobId: String,
        priorities: Map<Int, TorrentPriority>,
    ): TorrentOperationResult = withContext(dispatcher) {
        mutex.withLock {
            val record = records[jobId] ?: return@withLock jobNotFound()
            val previous = record.state
            if (!previous.hasMetadata) {
                return@withLock TorrentOperationResult.Failure(
                    TorrentError(
                        TorrentErrorCode.INVALID_STATE,
                        "The torrent files are not known yet.",
                    ),
                )
            }
            TorrentPiecePolicy.validateFilePriorities(previous.files, priorities)
                ?.let { return@withLock TorrentOperationResult.Failure(it) }
            if (priorities.isEmpty()) return@withLock TorrentOperationResult.Success(jobId)
            val session = runningSession()
                ?: return@withLock TorrentOperationResult.Failure(requireUnavailable())
            val handle = findHandle(session, record.infoHash)
                ?: return@withLock TorrentOperationResult.Failure(
                    TorrentError(
                        TorrentErrorCode.INVALID_STATE,
                        "The torrent is not loaded in the engine.",
                        retryable = true,
                    ),
                )
            try {
                for ((index, priority) in TorrentPiecePolicy.orderedPriorities(priorities)) {
                    handle.filePriority(
                        index,
                        Priority.fromValue(TorrentPiecePolicy.enginePriorityValue(priority)),
                    )
                }
            } catch (t: Throwable) {
                return@withLock TorrentOperationResult.Failure(errorFrom(t))
            }
            val updatedFiles = TorrentPiecePolicy.applyFilePriorities(previous.files, priorities)
            val info = runCatching { handle.torrentFile() }.getOrNull()
            val plan = if (info != null) {
                planFor(updatedFiles, info, record.request.boundaryPriority, record.sequential)
            } else {
                TorrentPiecePolicy.plan(
                    files = updatedFiles,
                    pieceCount = previous.pieceCount,
                    pieceSizeBytes = previous.pieceSizeBytes,
                    boundary = record.request.boundaryPriority,
                    sequential = record.sequential,
                )
            }
            applyPlan(handle, plan)
            publish(record, previous.copy(files = updatedFiles, updatedAt = now()))
            TorrentOperationResult.Success(jobId)
        }
    }

    /**
     * Turns sequential download mode (2.10.12) on or off for a job. Uses the engine's
     * `sequential_download` flag; piece priorities from [TorrentPiecePolicy] are re-applied so
     * the 2.10.6 boundary pieces keep their priority while downloading in order.
     */
    suspend fun setSequentialDownload(jobId: String, enabled: Boolean): TorrentOperationResult =
        withContext(dispatcher) {
            mutex.withLock {
                val record = records[jobId] ?: return@withLock jobNotFound()
                val session = runningSession()
                    ?: return@withLock TorrentOperationResult.Failure(requireUnavailable())
                val handle = findHandle(session, record.infoHash)
                    ?: return@withLock TorrentOperationResult.Failure(
                        TorrentError(
                            TorrentErrorCode.INVALID_STATE,
                            "The torrent is not loaded in the engine.",
                            retryable = true,
                        ),
                    )
                try {
                    if (enabled) {
                        handle.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
                    } else {
                        handle.unsetFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
                    }
                } catch (t: Throwable) {
                    return@withLock TorrentOperationResult.Failure(errorFrom(t))
                }
                record.sequential = enabled
                val previous = record.state
                if (previous.hasMetadata) {
                    val info = runCatching { handle.torrentFile() }.getOrNull()
                    val plan = if (info != null) {
                        planFor(previous.files, info, record.request.boundaryPriority, enabled)
                    } else {
                        TorrentPiecePolicy.plan(
                            files = previous.files,
                            pieceCount = previous.pieceCount,
                            pieceSizeBytes = previous.pieceSizeBytes,
                            boundary = record.request.boundaryPriority,
                            sequential = enabled,
                        )
                    }
                    applyPlan(handle, plan)
                }
                TorrentOperationResult.Success(jobId)
            }
        }

    /**
     * Installs the 2.10.8 IP filter built by `IpFilterParser` (W11-03). Returns null on
     * success, or a typed error when the engine is unavailable or rejected the rule set.
     */
    override suspend fun applyIpFilter(rules: List<IpFilterRule>): TorrentError? = withContext(dispatcher) {
        mutex.withLock {
            val session = runningSession() ?: return@withLock requireUnavailable()
            try {
                val filter = IpFilter()
                for (rule in rules) {
                    when (rule.action) {
                        IpFilterAction.BLOCK -> filter.block(rule.startIp, rule.endIp)
                        IpFilterAction.ALLOW -> filter.addRule(rule.startIp, rule.endIp, false)
                    }
                }
                session.handle.ipFilter(filter)
                null
            } catch (t: Throwable) {
                errorFrom(t)
            }
        }
    }

    // ---- TorrentEngine: observation ---------------------------------------------------------

    override fun observeJob(jobId: String): Flow<TorrentJobState> =
        states.map { snapshot -> snapshot[jobId] }
            .distinctUntilChanged()
            .takeWhile { it != null }
            .filterNotNull()

    override fun observeJobs(): Flow<List<TorrentJobState>> =
        states.map { snapshot -> TorrentJobOrder.sorted(snapshot.values.toList()) }
            .distinctUntilChanged()

    /**
     * Stops the polling loop and the engine session. Safe to call more than once. Pending
     * [observeJob]/[observeJobs] collectors complete.
     *
     * The signature stays non-suspending for existing callers: polling is cancelled first, then
     * the bookkeeping is cleared and the blocking native `stop()` runs on a background scope
     * under [mutex], so a caller on the main thread is never blocked and no tick can race the
     * shutdown.
     */
    fun close() {
        if (!closing.compareAndSet(false, true)) return
        closed = true
        refreshJob?.cancel()
        refreshJob = null
        scope.cancel()
        shutdownScope.launch {
            try {
                mutex.withLock {
                    val session = running
                    running = null
                    records.clear()
                    if (states.value.isNotEmpty()) states.value = emptyMap()
                    if (session != null) {
                        try {
                            session.manager.stop()
                        } catch (_: Throwable) {
                            // Shutdown is best effort; nothing else can be done for a native failure here.
                        }
                    }
                }
            } finally {
                shutdownScope.cancel()
            }
        }
    }

    // ---- polling refresh --------------------------------------------------------------------

    private fun ensureRefreshLoop() {
        if (closed) return
        if (refreshJob?.isActive == true) return
        refreshJob = scope.launch {
            while (isActive) {
                delay(pollIntervalMillis)
                // Stop polling once nothing is queued, downloading, checking or seeding.
                if (!refreshAll()) break
            }
        }
    }

    /** Returns true while at least one torrent still needs polling. */
    private suspend fun refreshAll(): Boolean {
        try {
            mutex.withLock {
                val session = running ?: return false
                if (records.isEmpty()) return false
                runCatching { session.handle.postTorrentUpdates() }
                var active = false
                for (record in records.values.toList()) {
                    val handle = findHandle(session, record.infoHash) ?: continue
                    if (refreshRecord(record, handle)) active = true
                }
                return active
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // A single failed tick never tears the adapter down; the next tick retries.
            return true
        }
    }

    /** Refreshes one job and reports whether the engine still has work for it. */
    private suspend fun refreshRecord(record: JobRecord, handle: TorrentHandle): Boolean {
        val status = runCatching { handle.status() }.getOrNull() ?: return false
        val flags = runCatching { status.flags() }.getOrNull()
        val paused = flags != null && TorrentFlags.has(flags, TorrentFlags.PAUSED)
        val errorCode = runCatching { status.errorCode() }.getOrNull()
        val engineFailed = errorCode != null && errorCode.isError()
        val hasMetadata = runCatching { status.hasMetadata() }.getOrDefault(false)
        val info = if (hasMetadata) runCatching { handle.torrentFile() }.getOrNull() else null

        if (info != null && !record.metadataApplied) {
            applyMetadata(record, handle, info)
        }

        val previous = record.state
        val candidateStatus = engineStatusToJobStatus(status, paused)
        val engineError = if (engineFailed) {
            TorrentError(
                TorrentErrorCode.ENGINE_ERROR,
                "The torrent engine reported a problem with this torrent.",
                retryable = true,
            )
        } else {
            null
        }
        val resolved = resolveStatus(previous, candidateStatus, engineError)

        val storage = info?.let { runCatching { it.files() }.getOrNull() }
        val progress = runCatching { handle.fileProgress() }.getOrNull()
        val filePriorities = runCatching { handle.filePriorities() }.getOrNull()
        val files = if (storage != null) {
            filesOf(storage, progress, filePriorities)
        } else {
            emptyList()
        }
        val pieces = info?.let { pieceGeometryOf(it) } ?: PieceGeometry(0, 0L)
        val wanted = statusLong { status.totalWanted() }
        val wantedDone = statusLong { status.totalWantedDone() }
        val candidate = previous.copy(
            displayName = record.displayName,
            status = resolved.first,
            error = resolved.second,
            totalBytes = wanted,
            downloadedBytes = wantedDone,
            uploadedBytes = statusLong { status.totalUpload() },
            pieceCount = pieces.pieceCount,
            pieceSizeBytes = pieces.pieceSizeBytes,
            files = files,
            trackers = record.trackers,
            downloadRateBytesPerSec = statusInt { status.downloadRate() },
            uploadRateBytesPerSec = statusInt { status.uploadRate() },
            peerCount = statusLong { status.numPeers().toLong() }.toInt().coerceAtLeast(0),
            seedCount = statusLong { status.numSeeds().toLong() }.toInt().coerceAtLeast(0),
            updatedAt = now(),
        )
        publish(record, candidate)
        return engineStatusIsActive(status, paused)
    }

    private suspend fun applyMetadata(record: JobRecord, handle: TorrentHandle, info: TorrentInfo) {
        record.metadataApplied = true
        val storage = runCatching { info.files() }.getOrNull() ?: return
        val available = filesOf(storage, progress = null, enginePriorities = null)
        val known = available.mapTo(HashSet()) { it.index }
        for ((index, priority) in TorrentPiecePolicy.orderedPriorities(record.request.filePriorities)) {
            if (index !in known) continue
            runCatching {
                handle.filePriority(
                    index,
                    Priority.fromValue(TorrentPiecePolicy.enginePriorityValue(priority)),
                )
            }
        }
        val current = TorrentPiecePolicy.applyFilePriorities(available, record.request.filePriorities)
        val plan = planFor(current, info, record.request.boundaryPriority, record.sequential)
        if (record.sequential) runCatching { handle.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD) }
        applyPlan(handle, plan)
        record.trackers = mergeTrackers(record.trackers, trackersOf(info))
        val title = runCatching { info.name() }.getOrNull()?.trim().orEmpty()
        if (record.request.displayName == null && title.isNotEmpty()) {
            record.displayName = title
        }
        autoSaveMetadata(record, info)
    }

    private suspend fun autoSaveMetadata(record: JobRecord, info: TorrentInfo) {
        val policy = record.request.autoSave
        val sink = metainfoSink
        if (!policy.isActive || sink == null || record.autoSaveHandled) return
        record.autoSaveHandled = true
        val bytes = runCatching { info.bencode() }.getOrNull()
        if (bytes == null || bytes.isEmpty()) return
        try {
            sink.save(
                suggestedFileName = suggestedTorrentFileName(record.displayName),
                infoHash = record.infoHash,
                torrentBytes = bytes,
                policy = policy,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // The 2.10.7 sink reports its own failures; auto-save never affects the transfer.
        }
    }

    // ---- job registration and state helpers -------------------------------------------------

    private fun register(
        state: TorrentJobState,
        request: TorrentAddRequest,
        trackers: List<TrackerConfig>,
        metadataKnown: Boolean,
    ): TorrentAddResult {
        val record = JobRecord(
            id = state.id,
            infoHash = state.infoHash,
            request = request,
            addedAt = state.addedAt,
            displayName = state.displayName,
            state = state,
            trackers = trackers,
            metadataApplied = metadataKnown,
        )
        records[record.id] = record
        states.value = states.value + (record.id to state)
        ensureRefreshLoop()
        return TorrentAddResult.Added(state)
    }

    private fun duplicateOf(candidate: TorrentInfoHash): TorrentAddResult.Duplicate? {
        val existing = TorrentDuplicateDetection.findDuplicate(candidate, records.values.map { it.state })
            ?: return null
        return TorrentAddResult.Duplicate(existingJobId = existing.id, infoHash = candidate)
    }

    private fun publish(record: JobRecord, candidate: TorrentJobState) {
        val previous = record.state
        val unchangedContent = candidate.copy(updatedAt = previous.updatedAt) == previous
        val next = if (unchangedContent) previous else candidate.copy(updatedAt = now())
        record.state = next
        if (next != previous) {
            states.value = states.value + (record.id to next)
        }
    }

    private fun withStatus(
        previous: TorrentJobState,
        status: TorrentJobStatus,
        error: TorrentError?,
    ): TorrentJobState {
        val nextError = if (status == TorrentJobStatus.FAILED) {
            error ?: TorrentError(
                TorrentErrorCode.ENGINE_ERROR,
                "The torrent engine reported a problem with this torrent.",
                retryable = true,
            )
        } else {
            null
        }
        return previous.copy(status = status, error = nextError, updatedAt = now())
    }

    private fun resolveStatus(
        previous: TorrentJobState,
        candidate: TorrentJobStatus,
        error: TorrentError?,
    ): Pair<TorrentJobStatus, TorrentError?> {
        if (candidate == TorrentJobStatus.FAILED) {
            val failure = error ?: TorrentError(
                TorrentErrorCode.ENGINE_ERROR,
                "The torrent engine reported a problem with this torrent.",
                retryable = true,
            )
            return TorrentJobStatus.FAILED to failure
        }
        if (candidate == previous.status) return candidate to null
        if (TorrentStateMachine.canTransition(previous.status, candidate)) return candidate to null
        return previous.status to previous.error
    }

    /** True while the engine is still transferring, verifying or seeding this torrent. */
    private fun engineStatusIsActive(status: TorrentStatus, paused: Boolean): Boolean {
        if (paused) return false
        return when (runCatching { status.state() }.getOrNull()) {
            TorrentStatus.State.CHECKING_FILES,
            TorrentStatus.State.CHECKING_RESUME_DATA,
            TorrentStatus.State.DOWNLOADING_METADATA,
            TorrentStatus.State.DOWNLOADING,
            TorrentStatus.State.FINISHED,
            TorrentStatus.State.SEEDING,
            -> true
            else -> false
        }
    }

    private fun engineStatusToJobStatus(status: TorrentStatus, paused: Boolean): TorrentJobStatus {
        val state = runCatching { status.state() }.getOrNull()
        return when (state) {
            TorrentStatus.State.CHECKING_FILES -> TorrentJobStatus.CHECKING
            TorrentStatus.State.CHECKING_RESUME_DATA -> TorrentJobStatus.CHECKING
            TorrentStatus.State.DOWNLOADING_METADATA -> TorrentJobStatus.FETCHING_METADATA
            TorrentStatus.State.DOWNLOADING -> if (paused) TorrentJobStatus.PAUSED else TorrentJobStatus.DOWNLOADING
            TorrentStatus.State.FINISHED -> TorrentJobStatus.COMPLETED
            TorrentStatus.State.SEEDING -> TorrentJobStatus.COMPLETED
            TorrentStatus.State.UNKNOWN -> if (paused) TorrentJobStatus.PAUSED else TorrentJobStatus.QUEUED
            null -> if (paused) TorrentJobStatus.PAUSED else TorrentJobStatus.QUEUED
            else -> if (paused) TorrentJobStatus.PAUSED else TorrentJobStatus.QUEUED
        }
    }

    // ---- engine session management -----------------------------------------------------------

    private fun runningSession(): RunningSession? {
        if (closed) return null
        running?.let { return it }
        if (unavailable != null) return null
        return try {
            val settings = SettingsPack()
            settings.setEnableDht(true)
            settings.setEnableLsd(false)
            settings.connectionsLimit(SESSION_CONNECTION_LIMIT)
            val manager = SessionManager()
            manager.start(SessionParams(settings))
            val session = RunningSession(manager, SessionHandle(manager.swig()))
            running = session
            session
        } catch (t: Throwable) {
            unavailable = errorFrom(t)
            null
        }
    }

    private fun requireUnavailable(): TorrentError = unavailable
        ?: TorrentError(
            TorrentErrorCode.ENGINE_UNAVAILABLE,
            "The torrent engine is not available on this device.",
        )

    private fun findHandle(session: RunningSession, infoHash: TorrentInfoHash): TorrentHandle? {
        infoHash.v1?.let { hex ->
            val handle = runCatching { session.handle.findTorrent(Sha1Hash(hex)) }.getOrNull()
            if (handle != null && runCatching { handle.isValid() }.getOrDefault(false)) return handle
        }
        infoHash.v2?.let { hex ->
            val handle = runCatching { session.manager.find(Sha256Hash(hex)) }.getOrNull()
            if (handle != null && runCatching { handle.isValid() }.getOrDefault(false)) return handle
        }
        return null
    }

    // ---- model mapping -----------------------------------------------------------------------

    private class PieceGeometry(val pieceCount: Int, val pieceSizeBytes: Long)

    private fun pieceGeometryOf(info: TorrentInfo): PieceGeometry {
        val count = runCatching { info.numPieces() }.getOrDefault(0).coerceAtLeast(0)
        val size = runCatching { info.pieceLength() }.getOrDefault(0).toLong().coerceAtLeast(0L)
        return if (count > 0 && size > 0L) PieceGeometry(count, size) else PieceGeometry(0, 0L)
    }

    private fun infoHashOf(info: TorrentInfo): TorrentInfoHash? {
        val v1 = runCatching { info.infoHashV1() }.getOrNull()
            ?.takeUnless { runCatching { it.isAllZeros() }.getOrDefault(true) }
            ?.let { runCatching { it.toHex() }.getOrNull() }
        val v2 = runCatching { info.infoHashV2() }.getOrNull()
            ?.takeUnless { runCatching { it.isAllZeros() }.getOrDefault(true) }
            ?.let { runCatching { it.toHex() }.getOrNull() }
        if (v1 == null && v2 == null) return null
        return TorrentInfoHash.of(v1, v2)
    }

    private fun engineInfoHash(infoHash: TorrentInfoHash): InfoHash {
        val v1 = infoHash.v1?.let { Sha1Hash(it) }
        val v2 = infoHash.v2?.let { Sha256Hash(it) }
        return when {
            v1 != null && v2 != null -> InfoHash(v1, v2)
            v1 != null -> InfoHash(v1)
            v2 != null -> InfoHash(v2)
            else -> throw IllegalArgumentException("At least one info hash is required")
        }
    }

    private fun filesOf(
        storage: FileStorage,
        progress: LongArray?,
        enginePriorities: Array<Priority>?,
    ): List<TorrentFileEntry> {
        val count = runCatching { storage.numFiles() }.getOrDefault(0)
        if (count <= 0) return emptyList()
        val entries = ArrayList<TorrentFileEntry>(count)
        for (index in 0 until count) {
            if (isPadFile(storage, index)) continue
            val size = runCatching { storage.fileSize(index) }.getOrDefault(0L).coerceAtLeast(0L)
            val done = progress?.getOrNull(index)?.coerceAtLeast(0L) ?: 0L
            val boundedDone = if (size > 0L) done.coerceAtMost(size) else done
            val priority = enginePriorities?.getOrNull(index)
                ?.let { TorrentPiecePolicy.priorityForEngineValue(it.value()) }
                ?: TorrentPriority.NORMAL
            entries.add(
                TorrentFileEntry(
                    index = index,
                    path = relativePathOf(storage, index),
                    sizeBytes = size,
                    downloadedBytes = boundedDone,
                    priority = priority,
                ),
            )
        }
        return entries
    }

    private fun isPadFile(storage: FileStorage, index: Int): Boolean =
        runCatching { storage.padFileAt(index) }.getOrDefault(false)

    private fun relativePathOf(storage: FileStorage, index: Int): String {
        val path = runCatching { storage.filePath(index) }.getOrNull()?.trim().orEmpty()
        if (TorrentPathPolicy.isSafeRelative(path)) return path
        val name = runCatching { storage.fileName(index) }.getOrNull()?.trim().orEmpty()
        if (TorrentPathPolicy.isSafeRelative(name)) return name
        return "file-$index"
    }

    private fun offsetsOf(info: TorrentInfo?): Map<Int, Long>? {
        if (info == null) return null
        val storage = runCatching { info.files() }.getOrNull() ?: return null
        val count = runCatching { storage.numFiles() }.getOrDefault(0)
        if (count <= 0) return null
        val offsets = LinkedHashMap<Int, Long>(count)
        for (index in 0 until count) {
            if (isPadFile(storage, index)) continue
            val offset = runCatching { storage.fileOffset(index) }.getOrNull() ?: continue
            if (offset >= 0L) offsets[index] = offset
        }
        return offsets.ifEmpty { null }
    }

    private fun planFor(
        files: List<TorrentFileEntry>,
        info: TorrentInfo,
        boundary: TorrentBoundaryPriorityPolicy,
        sequential: Boolean,
    ): TorrentPiecePlan {
        val geometry = pieceGeometryOf(info)
        if (geometry.pieceCount == 0) {
            return TorrentPiecePolicy.plan(0, 0L, emptyList(), boundary, sequential)
        }
        return TorrentPiecePolicy.plan(
            files = files,
            pieceCount = geometry.pieceCount,
            pieceSizeBytes = geometry.pieceSizeBytes,
            boundary = boundary,
            sequential = sequential,
            offsets = offsetsOf(info),
        )
    }

    private fun engineFilePriorities(
        storage: FileStorage,
        files: List<TorrentFileEntry>,
    ): Array<Priority> {
        val byIndex = files.associateBy { it.index }
        val count = runCatching { storage.numFiles() }.getOrDefault(0)
        return Array(count) { index ->
            if (isPadFile(storage, index)) {
                Priority.IGNORE
            } else {
                val priority = byIndex[index]?.priority ?: TorrentPriority.NORMAL
                Priority.fromValue(TorrentPiecePolicy.enginePriorityValue(priority))
            }
        }
    }

    private fun enginePiecePriorities(plan: TorrentPiecePlan): Array<Priority> =
        Array(plan.pieceCount) { index ->
            Priority.fromValue(TorrentPiecePolicy.enginePriorityValue(plan.piecePriorities[index]))
        }

    private fun applyPlan(handle: TorrentHandle, plan: TorrentPiecePlan) {
        if (!plan.hasPieces) return
        runCatching { handle.prioritizePieces(enginePiecePriorities(plan)) }
    }

    private fun trackersOf(info: TorrentInfo): List<TrackerConfig> {
        val entries = runCatching { info.trackers() }.getOrNull() ?: return emptyList()
        val configs = ArrayList<TrackerConfig>(entries.size)
        for (entry in entries) {
            val url = runCatching { entry.url() }.getOrNull() ?: continue
            val tier = runCatching { entry.tier() }.getOrDefault(0).coerceAtLeast(0)
            TrackerConfig.parse(url, tier = tier, source = TrackerSource.TORRENT)?.let(configs::add)
        }
        return configs
    }

    private fun trackerConfigs(urls: List<String>): List<TrackerConfig> =
        urls.mapNotNull { TrackerConfig.parse(it, tier = 0, source = TrackerSource.TORRENT) }

    private fun mergeTrackers(
        existing: List<TrackerConfig>,
        discovered: List<TrackerConfig>,
    ): List<TrackerConfig> {
        if (discovered.isEmpty()) return existing
        val seen = existing.mapTo(HashSet()) { it.url }
        val merged = ArrayList<TrackerConfig>(existing.size + discovered.size)
        merged.addAll(existing)
        for (tracker in discovered) {
            if (seen.add(tracker.url)) merged.add(tracker)
        }
        return merged
    }

    // ---- add helpers ---------------------------------------------------------------------------

    private fun flagsFor(request: TorrentAddRequest, base: torrent_flags_t?): torrent_flags_t {
        var flags = base ?: torrent_flags_t()
        if (request.startPaused) flags = flags.or_(TorrentFlags.PAUSED)
        return flags
    }

    private fun removeFlagsFor(mode: TorrentRemovalMode): com.frostwire.jlibtorrent.swig.remove_flags_t =
        when (mode) {
            // Stop and forget the job; downloaded data stays on disk.
            TorrentRemovalMode.KEEP_FILES -> com.frostwire.jlibtorrent.swig.remove_flags_t()
            // libtorrent deletes only the files listed by this torrent under its save path.
            TorrentRemovalMode.DELETE_TORRENT_FILES ->
                SessionHandle.DELETE_FILES.or_(SessionHandle.DELETE_PARTFILE)
        }

    private fun resolveDirectory(identifier: String?): File? {
        val directory = try {
            saveDirectories.resolve(identifier)
        } catch (_: Throwable) {
            null
        } ?: return null
        if (!directory.isDirectory || !directory.canWrite()) return null
        return directory
    }

    private fun directoryPath(directory: File): String {
        val absolute = directory.absolutePath
        return if (absolute.endsWith(File.separator)) absolute else absolute + File.separator
    }

    private fun jobIdFor(infoHash: TorrentInfoHash): String = infoHash.canonicalKey

    private fun displayNameFor(
        request: TorrentAddRequest,
        engineName: String?,
        infoHash: TorrentInfoHash,
    ): String {
        request.displayName?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        engineName?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val shortHash = infoHash.v1?.take(8) ?: infoHash.v2?.take(8) ?: "torrent"
        return "Torrent $shortHash"
    }

    private fun suggestedTorrentFileName(displayName: String): String {
        val cleaned = buildString {
            for (ch in displayName) {
                when {
                    ch.isLetterOrDigit() -> append(ch)
                    ch == ' ' || ch == '-' || ch == '_' || ch == '.' -> append(ch)
                    else -> append('_')
                }
            }
        }.trim().trim('.').take(80).ifEmpty { "torrent" }
        return if (cleaned.endsWith(".torrent", ignoreCase = true)) cleaned else "$cleaned.torrent"
    }

    // ---- error helpers ---------------------------------------------------------------------------

    private fun jobNotFound(): TorrentOperationResult = TorrentOperationResult.Failure(
        TorrentError(TorrentErrorCode.JOB_NOT_FOUND, "That torrent job no longer exists."),
    )

    private fun invalidTorrentError(): TorrentError = TorrentError(
        TorrentErrorCode.INVALID_TORRENT_FILE,
        "The torrent file is damaged or not a torrent.",
    )

    private fun saveFolderError(): TorrentError = TorrentError(
        TorrentErrorCode.STORAGE_ERROR,
        "The download folder is not available.",
    )

    private fun engineAddFailure(infoHash: TorrentInfoHash, cause: Throwable): TorrentAddResult {
        if (cause is LinkageError) return TorrentAddResult.Failed(errorFrom(cause))
        if (infoHash.v1 == null) {
            return TorrentAddResult.Rejected(
                TorrentError(
                    TorrentErrorCode.UNSUPPORTED_HASH_VERSION,
                    "This torrent uses a hash version the engine cannot download.",
                ),
            )
        }
        return TorrentAddResult.Failed(errorFrom(cause))
    }

    private fun errorFrom(cause: Throwable): TorrentError = when {
        cause is LinkageError -> TorrentError(
            TorrentErrorCode.ENGINE_UNAVAILABLE,
            "The torrent engine is not available on this device.",
        )
        cause is SecurityException -> TorrentError(
            TorrentErrorCode.PERMISSION_DENIED,
            "HyperDM does not have permission to use that folder.",
        )
        else -> TorrentError(
            TorrentErrorCode.ENGINE_ERROR,
            "The torrent engine could not complete that action.",
            retryable = true,
        )
    }

    private inline fun statusLong(read: () -> Long): Long =
        runCatching(read).getOrDefault(0L).coerceAtLeast(0L)

    private inline fun statusInt(read: () -> Int): Long =
        runCatching(read).getOrDefault(0).toLong().coerceAtLeast(0L)

    private fun now(): Long = System.currentTimeMillis()

    private companion object {
        const val DEFAULT_POLL_INTERVAL_MILLIS = 500L
        const val SESSION_CONNECTION_LIMIT = 200
    }
}
