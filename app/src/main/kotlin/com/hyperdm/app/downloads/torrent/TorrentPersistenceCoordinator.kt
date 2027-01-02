package com.hyperdm.app.downloads.torrent

import com.hyperdm.downloads.torrent.TorrentAddRequest
import com.hyperdm.downloads.torrent.TorrentAddResult
import com.hyperdm.downloads.torrent.TorrentAutoSavePolicy
import com.hyperdm.downloads.torrent.TorrentBoundaryPriorityPolicy
import com.hyperdm.downloads.torrent.TorrentEngine
import com.hyperdm.downloads.torrent.TorrentInfoHash
import com.hyperdm.downloads.torrent.TorrentJobState
import com.hyperdm.downloads.torrent.TorrentJobStatus
import com.hyperdm.downloads.torrent.TorrentPriority
import com.hyperdm.storage.torrent.TorrentJobRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the persisted torrent job table in sync with the live [TorrentEngine] and re-registers
 * persisted jobs after process death (W11-05).
 *
 * Two responsibilities:
 * 1. [startObserving] mirrors `engine.observeJobs()` into [repository]. Structural changes
 *    (job added/removed, status transition, metadata arrival) are written immediately; pure
 *    progress/rate/peer ticks are coalesced behind a [PROGRESS_DEBOUNCE_MS] debounce so a
 *    fast-moving transfer does not hammer the database. Jobs that disappear from the engine
 *    are deleted from the repository.
 * 2. [restore] re-registers every persisted job with the engine at startup, skipping info
 *    hashes the engine already knows so a restore is idempotent and never duplicates a job.
 *
 * Nothing here logs: magnet URIs, tracker URLs, info hashes and SAF folder URIs are all
 * sensitive and the models already redact their `toString()`.
 */
@Singleton
class TorrentPersistenceCoordinator @Inject constructor(
    private val engine: TorrentEngine,
    private val repository: TorrentJobRepository,
) {

    /** Guards [startObserving] so a second call (e.g. a re-created Activity) is a no-op. */
    private val started = AtomicBoolean(false)

    /** Serialises repository writes between the immediate and the debounced path. */
    private val persistMutex = Mutex()

    /** Info hashes this coordinator has already written, keyed by [TorrentInfoHash.canonicalKey]. */
    private val known = LinkedHashMap<String, TorrentInfoHash>()

    /** Last structural fingerprint; null until the first emission. */
    private var lastStructuralSignature: List<String>? = null

    private var pendingPersist: Job? = null

    /**
     * Starts mirroring the engine job list into the repository. Safe to call once; later calls
     * are ignored. The observation runs until [scope] is cancelled.
     */
    fun startObserving(scope: CoroutineScope) {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            try {
                engine.observeJobs().collect { jobs -> onJobs(scope, jobs) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A broken engine stream must not crash the app; the next process start re-syncs.
            }
        }
    }

    /**
     * Re-registers persisted jobs with the engine. Jobs whose info hash the engine already
     * reports are skipped, so calling this twice (or after a partial restore) never duplicates
     * a job. Jobs persisted as [TorrentJobStatus.PAUSED] are added paused and paused again
     * defensively so they never start transferring behind the user's back.
     */
    suspend fun restore() {
        val persisted = try {
            repository.getAll()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        if (persisted.isEmpty()) return

        val activeKeys = try {
            engine.observeJobs().first().mapTo(HashSet()) { job -> job.infoHash.canonicalKey }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptySet()
        }

        for (state in persisted.sortedBy { it.addedAt }) {
            if (state.infoHash.canonicalKey in activeKeys) continue
            restoreOne(state)
        }
    }

    private suspend fun restoreOne(state: TorrentJobState) {
        val policy = try {
            repository.getPolicy(state.infoHash)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val wasPaused = state.status == TorrentJobStatus.PAUSED
        val request = TorrentAddRequest(
            saveDirectory = state.saveDirectory,
            displayName = state.displayName,
            startPaused = wasPaused,
            filePriorities = state.files
                .filter { entry -> entry.priority != TorrentPriority.NORMAL }
                .associate { entry -> entry.index to entry.priority },
            boundaryPriority = policy?.boundaryPriority ?: TorrentBoundaryPriorityPolicy(),
            autoSave = policy?.autoSave ?: TorrentAutoSavePolicy.OFF,
        )
        val result = try {
            engine.addInfoHash(state.infoHash, request)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        val jobId = when (result) {
            is TorrentAddResult.Added -> result.state.id
            is TorrentAddResult.Duplicate -> result.existingJobId
            is TorrentAddResult.Rejected, is TorrentAddResult.Failed -> return
        }
        if (!wasPaused) return
        try {
            engine.pause(jobId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The job was already added paused; a failed pause is retried by the user.
        }
    }

    private suspend fun onJobs(scope: CoroutineScope, jobs: List<TorrentJobState>) {
        val signature = structuralSignature(jobs)
        val structuralChange = signature != lastStructuralSignature
        lastStructuralSignature = signature
        pendingPersist?.cancel()
        if (structuralChange) {
            pendingPersist = null
            persist(jobs)
        } else {
            pendingPersist = scope.launch {
                delay(PROGRESS_DEBOUNCE_MS)
                persist(jobs)
            }
        }
    }

    private suspend fun persist(jobs: List<TorrentJobState>) = persistMutex.withLock {
        val current = LinkedHashMap<String, TorrentInfoHash>()
        for (job in jobs) {
            current[job.infoHash.canonicalKey] = job.infoHash
            writeSafely { repository.upsert(job) }
        }
        val removed = known.filterKeys { key -> key !in current }
        for ((key, infoHash) in removed) {
            if (writeSafely { repository.delete(infoHash) }) known.remove(key)
        }
        known.putAll(current)
    }

    /** Runs a repository write, swallowing storage failures so the observation loop survives. */
    private suspend fun writeSafely(block: suspend () -> Unit): Boolean = try {
        block()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    /**
     * Fingerprint that changes only when the job set, a job's identity or its lifecycle state
     * changes — never for progress/rate/peer ticks.
     */
    private fun structuralSignature(jobs: List<TorrentJobState>): List<String> =
        jobs.map { job ->
            "${job.id}|${job.infoHash.canonicalKey}|${job.status.name}|${job.files.size}"
        }.sorted()

    private companion object {
        const val PROGRESS_DEBOUNCE_MS = 500L
    }
}
