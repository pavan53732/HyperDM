package com.hyperdm.app.downloads.torrent

import com.hyperdm.downloads.torrent.TorrentAddRequest
import com.hyperdm.downloads.torrent.TorrentAddResult
import com.hyperdm.downloads.torrent.TorrentEngine
import com.hyperdm.downloads.torrent.TorrentError
import com.hyperdm.downloads.torrent.TorrentErrorCode
import com.hyperdm.downloads.torrent.TorrentInfoHash
import com.hyperdm.downloads.torrent.TorrentJobState
import com.hyperdm.downloads.torrent.TorrentJobStatus
import com.hyperdm.downloads.torrent.TorrentOperationResult
import com.hyperdm.downloads.torrent.TorrentPriority
import com.hyperdm.downloads.torrent.TorrentRemovalMode
import com.hyperdm.storage.torrent.TorrentJobPolicy
import com.hyperdm.storage.torrent.TorrentJobRepository
import com.hyperdm.storage.torrent.TorrentJobUpdateResult
import com.hyperdm.storage.torrent.TorrentProgressUpdate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TorrentPersistenceCoordinatorTest {

    private val hashA = TorrentInfoHash(v1 = "a".repeat(40))
    private val hashB = TorrentInfoHash(v1 = "b".repeat(40))

    @Test
    fun `adding a torrent persists it to the repository`() = runTest {
        val repository = FakeTorrentJobRepository()
        val engine = FakeTorrentEngine()
        val coordinator = TorrentPersistenceCoordinator(engine, repository)
        coordinator.startObserving(backgroundScope)

        val job = jobState(hashA, "Alpha")
        engine.emit(listOf(job))
        advanceUntilIdle()

        assertEquals(listOf(job), repository.getAll())
    }

    @Test
    fun `progress-only updates are debounced but still persisted`() = runTest {
        val repository = FakeTorrentJobRepository()
        val engine = FakeTorrentEngine()
        val coordinator = TorrentPersistenceCoordinator(engine, repository)
        coordinator.startObserving(backgroundScope)

        val job = jobState(hashA, "Alpha")
        engine.emit(listOf(job))
        advanceUntilIdle()
        assertEquals(0L, repository.getByInfoHash(hashA)?.downloadedBytes)

        engine.emit(listOf(job.copy(downloadedBytes = 512L, downloadRateBytesPerSec = 64L)))
        advanceTimeBy(100L)
        assertEquals(0L, repository.getByInfoHash(hashA)?.downloadedBytes)

        advanceUntilIdle()
        assertEquals(512L, repository.getByInfoHash(hashA)?.downloadedBytes)
    }

    @Test
    fun `status transitions are persisted immediately`() = runTest {
        val repository = FakeTorrentJobRepository()
        val engine = FakeTorrentEngine()
        val coordinator = TorrentPersistenceCoordinator(engine, repository)
        coordinator.startObserving(backgroundScope)

        val job = jobState(hashA, "Alpha")
        engine.emit(listOf(job))
        advanceUntilIdle()

        engine.emit(listOf(job.copy(status = TorrentJobStatus.COMPLETED)))
        advanceUntilIdle()

        assertEquals(TorrentJobStatus.COMPLETED, repository.getByInfoHash(hashA)?.status)
    }

    @Test
    fun `removing a torrent deletes it from the repository`() = runTest {
        val repository = FakeTorrentJobRepository()
        val engine = FakeTorrentEngine()
        val coordinator = TorrentPersistenceCoordinator(engine, repository)
        coordinator.startObserving(backgroundScope)

        engine.emit(listOf(jobState(hashA, "Alpha"), jobState(hashB, "Beta")))
        advanceUntilIdle()
        assertNotNull(repository.getByInfoHash(hashA))
        assertNotNull(repository.getByInfoHash(hashB))

        engine.emit(listOf(jobState(hashB, "Beta")))
        advanceUntilIdle()

        assertNull(repository.getByInfoHash(hashA))
        assertNotNull(repository.getByInfoHash(hashB))
    }

    @Test
    fun `restore re-registers persisted jobs without duplicating live ones`() = runTest {
        val repository = FakeTorrentJobRepository()
        val engine = FakeTorrentEngine()
        val paused = jobState(hashA, "Alpha", TorrentJobStatus.PAUSED)
        val running = jobState(hashB, "Beta", TorrentJobStatus.DOWNLOADING)
        repository.upsert(paused)
        repository.upsert(running)
        // The engine already knows Beta, e.g. it was re-added before restore ran.
        engine.emit(listOf(running))

        val coordinator = TorrentPersistenceCoordinator(engine, repository)
        coordinator.restore()

        assertEquals(listOf(hashA), engine.addedInfoHashes)
        assertTrue(engine.pausedJobIds.contains(paused.id))
        assertEquals(2, engine.observeJobs().first().size)

        // A second restore (simulated restart) must not add anything again.
        coordinator.restore()
        assertEquals(listOf(hashA), engine.addedInfoHashes)
        assertEquals(2, engine.observeJobs().first().size)
    }

    @Test
    fun `restore keeps per-file priorities and the paused state`() = runTest {
        val repository = FakeTorrentJobRepository()
        val engine = FakeTorrentEngine()
        val skipped = jobState(hashA, "Alpha", TorrentJobStatus.PAUSED).copy(
            files = listOf(
                com.hyperdm.downloads.torrent.TorrentFileEntry(
                    index = 0,
                    path = "video.mkv",
                    sizeBytes = 1_024L,
                    priority = TorrentPriority.SKIP,
                ),
            ),
        )
        repository.upsert(skipped)

        TorrentPersistenceCoordinator(engine, repository).restore()

        val request = engine.addedRequests.single()
        assertTrue(request.startPaused)
        assertEquals(mapOf(0 to TorrentPriority.SKIP), request.filePriorities)
    }

    private fun jobState(
        infoHash: TorrentInfoHash,
        name: String,
        status: TorrentJobStatus = TorrentJobStatus.DOWNLOADING,
    ): TorrentJobState = TorrentJobState(
        id = "job-${infoHash.canonicalKey}",
        infoHash = infoHash,
        displayName = name,
        status = status,
    )

    private class FakeTorrentEngine : TorrentEngine {
        private val jobs = MutableStateFlow<List<TorrentJobState>>(emptyList())
        val addedInfoHashes = mutableListOf<TorrentInfoHash>()
        val addedRequests = mutableListOf<TorrentAddRequest>()
        val pausedJobIds = mutableListOf<String>()

        fun emit(states: List<TorrentJobState>) {
            jobs.value = states
        }

        override suspend fun addMagnet(magnetUri: String, request: TorrentAddRequest): TorrentAddResult =
            TorrentAddResult.Rejected(
                TorrentError(TorrentErrorCode.NOT_A_MAGNET_URI, "Not supported by this fake."),
            )

        override suspend fun addTorrentFile(
            torrentBytes: ByteArray,
            request: TorrentAddRequest,
        ): TorrentAddResult = TorrentAddResult.Rejected(
            TorrentError(TorrentErrorCode.INVALID_TORRENT_FILE, "Not supported by this fake."),
        )

        override suspend fun addInfoHash(
            infoHash: TorrentInfoHash,
            request: TorrentAddRequest,
        ): TorrentAddResult {
            jobs.value.firstOrNull { it.infoHash.overlaps(infoHash) }?.let { existing ->
                return TorrentAddResult.Duplicate(existing.id, infoHash)
            }
            addedInfoHashes += infoHash
            addedRequests += request
            val state = TorrentJobState(
                id = "job-${infoHash.canonicalKey}",
                infoHash = infoHash,
                displayName = request.displayName ?: "Restored torrent",
                status = if (request.startPaused) {
                    TorrentJobStatus.PAUSED
                } else {
                    TorrentJobStatus.DOWNLOADING
                },
                saveDirectory = request.saveDirectory,
            )
            jobs.value = jobs.value + state
            return TorrentAddResult.Added(state)
        }

        override suspend fun pause(jobId: String): TorrentOperationResult {
            pausedJobIds += jobId
            jobs.value = jobs.value.map { job ->
                if (job.id == jobId) job.copy(status = TorrentJobStatus.PAUSED) else job
            }
            return TorrentOperationResult.Success(jobId)
        }

        override suspend fun resume(jobId: String): TorrentOperationResult =
            TorrentOperationResult.Success(jobId)

        override suspend fun remove(
            jobId: String,
            mode: TorrentRemovalMode,
        ): TorrentOperationResult {
            jobs.value = jobs.value.filterNot { it.id == jobId }
            return TorrentOperationResult.Success(jobId)
        }

        override suspend fun forceRecheck(jobId: String): TorrentOperationResult =
            TorrentOperationResult.Success(jobId)

        override suspend fun setFilePriorities(
            jobId: String,
            priorities: Map<Int, TorrentPriority>,
        ): TorrentOperationResult = TorrentOperationResult.Success(jobId)

        override fun observeJob(jobId: String): Flow<TorrentJobState> =
            jobs.map { states -> states.first { it.id == jobId } }

        override fun observeJobs(): Flow<List<TorrentJobState>> = jobs
    }

    private class FakeTorrentJobRepository : TorrentJobRepository {
        private val stored = LinkedHashMap<String, TorrentJobState>()
        private val policies = HashMap<String, TorrentJobPolicy>()

        override suspend fun upsert(state: TorrentJobState, policy: TorrentJobPolicy?) {
            stored[state.infoHash.canonicalKey] = state
            if (policy != null) policies[state.infoHash.canonicalKey] = policy
        }

        override suspend fun getByInfoHash(infoHash: TorrentInfoHash): TorrentJobState? =
            stored[infoHash.canonicalKey]

        override suspend fun getById(jobId: String): TorrentJobState? =
            stored.values.firstOrNull { it.id == jobId }

        override suspend fun getAll(): List<TorrentJobState> = stored.values.toList()

        override fun observeAll(): Flow<List<TorrentJobState>> = flowOf(stored.values.toList())

        override fun observeByInfoHash(infoHash: TorrentInfoHash): Flow<TorrentJobState?> =
            flowOf(stored[infoHash.canonicalKey])

        override suspend fun findOverlapping(infoHash: TorrentInfoHash): List<TorrentJobState> =
            stored.values.filter { it.infoHash.overlaps(infoHash) }

        override suspend fun findDuplicate(infoHash: TorrentInfoHash): TorrentJobState? =
            findOverlapping(infoHash).firstOrNull()

        override suspend fun delete(infoHash: TorrentInfoHash): Boolean =
            stored.remove(infoHash.canonicalKey) != null

        override suspend fun updateStatus(
            infoHash: TorrentInfoHash,
            status: TorrentJobStatus,
            error: TorrentError?,
            updatedAt: Long?,
        ): TorrentJobUpdateResult = TorrentJobUpdateResult.NotFound

        override suspend fun updateProgress(
            infoHash: TorrentInfoHash,
            update: TorrentProgressUpdate,
            updatedAt: Long?,
        ): TorrentJobUpdateResult = TorrentJobUpdateResult.NotFound

        override suspend fun getPolicy(infoHash: TorrentInfoHash): TorrentJobPolicy? =
            policies[infoHash.canonicalKey]

        override suspend fun updatePolicy(
            infoHash: TorrentInfoHash,
            policy: TorrentJobPolicy,
            updatedAt: Long?,
        ): TorrentJobUpdateResult = TorrentJobUpdateResult.NotFound
    }
}
