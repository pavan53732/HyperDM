package com.hyperdm.storage.torrent

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.torrent.TorrentAutoSavePolicy
import com.hyperdm.downloads.torrent.TorrentBoundaryPriorityPolicy
import com.hyperdm.downloads.torrent.TorrentError
import com.hyperdm.downloads.torrent.TorrentErrorCode
import com.hyperdm.downloads.torrent.TorrentFileEntry
import com.hyperdm.downloads.torrent.TorrentInfoHash
import com.hyperdm.downloads.torrent.TorrentJobStatus
import com.hyperdm.downloads.torrent.TorrentPriority
import com.hyperdm.downloads.torrent.TrackerConfig
import com.hyperdm.downloads.torrent.TrackerSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Test

class RoomTorrentJobRepositoryTest {

    private fun repository(
        dao: FakeTorrentDao,
        clock: () -> Long = { 9_999L },
    ): RoomTorrentJobRepository = RoomTorrentJobRepository(dao, clock = clock)

    @Test
    fun `upsert round trips job files trackers and policy by canonical info hash`() = runTest {
        val dao = FakeTorrentDao()
        val repository = repository(dao)
        val hash = TorrentInfoHash(v1 = V1_A, v2 = V2_C)
        val state = sampleState(infoHash = hash)

        repository.upsert(state, samplePolicy)

        assertThat(repository.getByInfoHash(hash)).isEqualTo(state)
        assertThat(repository.getPolicy(hash)).isEqualTo(samplePolicy)

        val stored = dao.jobs.getValue(hash.canonicalKey)
        assertThat(stored.infoHashKey).isEqualTo("v1:$V1_A|v2:$V2_C")
        assertThat(stored.jobId).isEqualTo("torrent-1")
        assertThat(stored.infoHashV1).isEqualTo(V1_A)
        assertThat(stored.infoHashV2).isEqualTo(V2_C)
        assertThat(stored.status).isEqualTo(TorrentJobStatus.DOWNLOADING.name)
        assertThat(stored.errorCode).isNull()
        assertThat(stored.errorMessage).isNull()
        assertThat(dao.filesByJob.getValue(hash.canonicalKey).map { it.fileIndex })
            .containsExactly(0, 1, 2)
        assertThat(dao.filesByJob.getValue(hash.canonicalKey).map { it.priority })
            .containsExactly("SKIP", "LOW", "HIGH")
        assertThat(dao.trackersByJob.getValue(hash.canonicalKey).map { it.position })
            .containsExactly(0, 1, 2)
        assertThat(dao.trackersByJob.getValue(hash.canonicalKey).map { it.source })
            .containsExactly("TORRENT", "USER", "DEFAULT_LIST")
    }

    @Test
    fun `upsert normalizes file order by index and replaces previous child rows`() = runTest {
        val dao = FakeTorrentDao()
        val repository = repository(dao)
        val hash = TorrentInfoHash(v1 = V1_A)
        val unsorted = sampleState(infoHash = hash).let { state ->
            state.copy(files = state.files.reversed())
        }

        repository.upsert(unsorted)

        val storedFiles = repository.getByInfoHash(hash)!!.files
        assertThat(storedFiles.map { it.index }).containsExactly(0, 1, 2).inOrder()
        assertThat(storedFiles).isEqualTo(sampleFiles())

        val replacement = sampleState(infoHash = hash).copy(
            files = listOf(
                TorrentFileEntry(
                    index = 7,
                    path = "new-only.bin",
                    sizeBytes = 10L,
                    downloadedBytes = 5L,
                    priority = TorrentPriority.MAXIMUM,
                ),
            ),
            trackers = emptyList(),
        )
        repository.upsert(replacement)

        val restored = repository.getByInfoHash(hash)!!
        assertThat(restored.files).isEqualTo(replacement.files)
        assertThat(restored.trackers).isEmpty()
        assertThat(dao.filesByJob.getValue(hash.canonicalKey)).hasSize(1)
        assertThat(dao.trackersByJob[hash.canonicalKey]).isNull()
    }

    @Test
    fun `upsert preserves stored policy unless a replacement is supplied`() = runTest {
        val dao = FakeTorrentDao()
        val repository = repository(dao)
        val hash = TorrentInfoHash(v1 = V1_A)
        val state = sampleState(infoHash = hash)

        repository.upsert(state)
        assertThat(repository.getPolicy(hash)).isEqualTo(TorrentJobPolicy.DEFAULT)

        assertThat(repository.updatePolicy(hash, samplePolicy, updatedAt = 500L))
            .isEqualTo(TorrentJobUpdateResult.Applied)
        assertThat(repository.getPolicy(hash)).isEqualTo(samplePolicy)

        repository.upsert(state.copy(status = TorrentJobStatus.PAUSED))
        assertThat(repository.getPolicy(hash)).isEqualTo(samplePolicy)
        assertThat(dao.jobs.getValue(hash.canonicalKey).updatedAt).isEqualTo(state.updatedAt)

        repository.upsert(state, TorrentJobPolicy.DEFAULT)
        assertThat(repository.getPolicy(hash)).isEqualTo(TorrentJobPolicy.DEFAULT)

        assertThat(repository.delete(hash)).isTrue()
        repository.upsert(state)
        assertThat(repository.getPolicy(hash)).isEqualTo(TorrentJobPolicy.DEFAULT)
    }

    @Test
    fun `observeAll and observeByInfoHash emit upserts and deletions`() = runTest {
        val dao = FakeTorrentDao()
        val repository = repository(dao)
        val hashA = TorrentInfoHash(v1 = V1_A)
        val hashB = TorrentInfoHash(v2 = V2_C)
        val stateA = sampleState(infoHash = hashA, id = "job-a", addedAt = 10L)
        val stateB = sampleState(infoHash = hashB, id = "job-b", addedAt = 20L)

        assertThat(repository.observeAll().first()).isEmpty()
        assertThat(repository.observeByInfoHash(hashA).first()).isNull()

        repository.upsert(stateA)
        assertThat(repository.observeAll().first()).containsExactly(stateA)
        assertThat(repository.observeByInfoHash(hashA).first()).isEqualTo(stateA)
        assertThat(repository.observeByInfoHash(hashB).first()).isNull()

        val paused = stateA.copy(status = TorrentJobStatus.PAUSED, updatedAt = 150L)
        repository.upsert(paused)
        assertThat(repository.observeByInfoHash(hashA).first()).isEqualTo(paused)

        repository.upsert(stateB)
        assertThat(repository.observeAll().first()).containsExactly(stateB, paused).inOrder()

        repository.delete(hashA)
        assertThat(repository.observeByInfoHash(hashA).first()).isNull()
        assertThat(repository.observeAll().first()).containsExactly(stateB)
    }

    @Test
    fun `getAll orders newest added first and getById resolves the stored job id`() = runTest {
        val dao = FakeTorrentDao()
        val repository = repository(dao)
        val older = sampleState(infoHash = TorrentInfoHash(v1 = V1_A), id = "job-older", addedAt = 100L)
        val newer = sampleState(infoHash = TorrentInfoHash(v2 = V2_C), id = "job-newer", addedAt = 200L)

        repository.upsert(older)
        repository.upsert(newer)

        assertThat(repository.getAll()).containsExactly(newer, older).inOrder()
        assertThat(repository.getById("job-older")).isEqualTo(older)
        assertThat(repository.getById("missing")).isNull()
        assertThat(repository.getByInfoHash(TorrentInfoHash(v1 = V1_B))).isNull()
    }

    @Test
    fun `findDuplicate and findOverlapping match shared v1 and v2 hashes oldest first`() = runTest {
        val dao = FakeTorrentDao()
        val repository = repository(dao)
        val v1Job = sampleState(infoHash = TorrentInfoHash(v1 = V1_A), id = "v1", addedAt = 100L)
        val hybridJob = sampleState(
            infoHash = TorrentInfoHash(v1 = V1_A, v2 = V2_C),
            id = "hybrid",
            addedAt = 200L,
        )
        val v2Job = sampleState(infoHash = TorrentInfoHash(v2 = V2_C), id = "v2", addedAt = 300L)
        val unrelated = sampleState(infoHash = TorrentInfoHash(v1 = V1_B, v2 = V2_D), id = "other", addedAt = 50L)

        repository.upsert(hybridJob)
        repository.upsert(v2Job)
        repository.upsert(unrelated)
        repository.upsert(v1Job)

        val candidate = TorrentInfoHash(v1 = V1_A, v2 = V2_C)
        assertThat(repository.findOverlapping(candidate)).containsExactly(v1Job, hybridJob, v2Job).inOrder()
        assertThat(repository.findDuplicate(candidate)).isEqualTo(v1Job)
        assertThat(repository.getByInfoHash(candidate)).isEqualTo(hybridJob)

        assertThat(repository.findDuplicate(TorrentInfoHash(v2 = V2_C))).isEqualTo(hybridJob)
        assertThat(repository.findOverlapping(TorrentInfoHash(v2 = V2_D))).containsExactly(unrelated)
        assertThat(repository.findDuplicate(TorrentInfoHash(v1 = "9".repeat(40)))).isNull()
        assertThat(repository.findOverlapping(TorrentInfoHash(v2 = "8".repeat(64)))).isEmpty()
    }

    @Test
    fun `updateStatus enforces error invariants and state machine transitions`() = runTest {
        val dao = FakeTorrentDao()
        val repository = repository(dao, clock = { 1_234L })
        val hash = TorrentInfoHash(v1 = V1_A)
        repository.upsert(sampleState(infoHash = hash, status = TorrentJobStatus.QUEUED))

        val missingError = repository.updateStatus(hash, TorrentJobStatus.FAILED)
        assertThat(missingError).isInstanceOf(TorrentJobUpdateResult.Rejected::class.java)
        assertThat((missingError as TorrentJobUpdateResult.Rejected).error.code)
            .isEqualTo(TorrentErrorCode.INVALID_STATE)

        val unexpectedError = repository.updateStatus(
            hash,
            TorrentJobStatus.DOWNLOADING,
            TorrentError(TorrentErrorCode.ENGINE_ERROR, "Engine reported a failure."),
        )
        assertThat((unexpectedError as TorrentJobUpdateResult.Rejected).error.code)
            .isEqualTo(TorrentErrorCode.INVALID_STATE)

        assertThat(repository.updateStatus(hash, TorrentJobStatus.QUEUED))
            .isEqualTo(TorrentJobUpdateResult.Applied)
        assertThat(repository.getByInfoHash(hash)!!.updatedAt).isEqualTo(1_234L)

        assertThat(repository.updateStatus(hash, TorrentJobStatus.DOWNLOADING, updatedAt = 2_000L))
            .isEqualTo(TorrentJobUpdateResult.Applied)
        val downloading = repository.getByInfoHash(hash)!!
        assertThat(downloading.status).isEqualTo(TorrentJobStatus.DOWNLOADING)
        assertThat(downloading.error).isNull()
        assertThat(downloading.updatedAt).isEqualTo(2_000L)

        assertThat(repository.updateStatus(TorrentInfoHash(v1 = V1_B), TorrentJobStatus.QUEUED))
            .isEqualTo(TorrentJobUpdateResult.NotFound)

        val completedHash = TorrentInfoHash(v2 = V2_C)
        repository.upsert(sampleState(infoHash = completedHash, status = TorrentJobStatus.COMPLETED))
        val forbidden = repository.updateStatus(completedHash, TorrentJobStatus.QUEUED)
        assertThat((forbidden as TorrentJobUpdateResult.Rejected).error.code)
            .isEqualTo(TorrentErrorCode.INVALID_STATE)
        assertThat(repository.getByInfoHash(completedHash)!!.status)
            .isEqualTo(TorrentJobStatus.COMPLETED)
        assertThat(repository.updateStatus(completedHash, TorrentJobStatus.CHECKING))
            .isEqualTo(TorrentJobUpdateResult.Applied)
    }

    @Test
    fun `updateStatus persists failed error taxonomy and clears it on recovery`() = runTest {
        val dao = FakeTorrentDao()
        val repository = repository(dao)
        val hash = TorrentInfoHash(v1 = V1_A)
        val error = TorrentError(
            code = TorrentErrorCode.ENGINE_UNAVAILABLE,
            message = "No torrent engine is available.",
            retryable = true,
        )
        repository.upsert(sampleState(infoHash = hash, status = TorrentJobStatus.DOWNLOADING))

        assertThat(repository.updateStatus(hash, TorrentJobStatus.FAILED, error, updatedAt = 2_000L))
            .isEqualTo(TorrentJobUpdateResult.Applied)

        val failed = repository.getByInfoHash(hash)!!
        assertThat(failed.status).isEqualTo(TorrentJobStatus.FAILED)
        assertThat(failed.error).isEqualTo(error)
        val stored = dao.jobs.getValue(hash.canonicalKey)
        assertThat(stored.errorCode).isEqualTo("ENGINE_UNAVAILABLE")
        assertThat(stored.errorMessage).isEqualTo("No torrent engine is available.")
        assertThat(stored.errorRetryable).isTrue()

        val notAllowed = repository.updateStatus(hash, TorrentJobStatus.DOWNLOADING)
        assertThat((notAllowed as TorrentJobUpdateResult.Rejected).error.code)
            .isEqualTo(TorrentErrorCode.INVALID_STATE)
        assertThat(repository.getByInfoHash(hash)!!.error).isEqualTo(error)

        assertThat(repository.updateStatus(hash, TorrentJobStatus.QUEUED, updatedAt = 3_000L))
            .isEqualTo(TorrentJobUpdateResult.Applied)
        val recovered = repository.getByInfoHash(hash)!!
        assertThat(recovered.status).isEqualTo(TorrentJobStatus.QUEUED)
        assertThat(recovered.error).isNull()
        val recoveredRow = dao.jobs.getValue(hash.canonicalKey)
        assertThat(recoveredRow.errorCode).isNull()
        assertThat(recoveredRow.errorMessage).isNull()
        assertThat(recoveredRow.errorRetryable).isFalse()
    }

    @Test
    fun `updateStatus reports concurrent modification and concurrent deletion`() = runTest {
        val dao = FakeTorrentDao()
        val repository = repository(dao)
        val hash = TorrentInfoHash(v1 = V1_A)
        repository.upsert(sampleState(infoHash = hash, status = TorrentJobStatus.QUEUED))

        dao.beforeConditionalStatusUpdate = {
            val key = hash.canonicalKey
            dao.jobs[key] = dao.jobs.getValue(key).copy(status = TorrentJobStatus.PAUSED.name)
        }
        val concurrent = repository.updateStatus(hash, TorrentJobStatus.DOWNLOADING)
        assertThat(concurrent).isEqualTo(
            TorrentJobUpdateResult.Rejected(
                TorrentError(
                    TorrentErrorCode.INVALID_STATE,
                    "The torrent changed while it was being updated.",
                    retryable = true,
                ),
            ),
        )
        assertThat(repository.getByInfoHash(hash)!!.status).isEqualTo(TorrentJobStatus.PAUSED)

        dao.beforeConditionalStatusUpdate = { dao.jobs.remove(hash.canonicalKey) }
        assertThat(repository.updateStatus(hash, TorrentJobStatus.QUEUED))
            .isEqualTo(TorrentJobUpdateResult.NotFound)
        dao.beforeConditionalStatusUpdate = null
    }

    @Test
    fun `updateProgress updates only supplied fields and reports missing jobs`() = runTest {
        val dao = FakeTorrentDao()
        val repository = repository(dao, clock = { 777L })
        val hash = TorrentInfoHash(v1 = V1_A)
        val state = sampleState(infoHash = hash)
        repository.upsert(state)

        assertThat(
            repository.updateProgress(
                hash,
                TorrentProgressUpdate(
                    downloadedBytes = 900L,
                    downloadRateBytesPerSec = 42_000L,
                    peerCount = 7,
                ),
                updatedAt = 3_000L,
            ),
        ).isEqualTo(TorrentJobUpdateResult.Applied)

        val updated = repository.getByInfoHash(hash)!!
        assertThat(updated.downloadedBytes).isEqualTo(900L)
        assertThat(updated.downloadRateBytesPerSec).isEqualTo(42_000L)
        assertThat(updated.peerCount).isEqualTo(7)
        assertThat(updated.totalBytes).isEqualTo(state.totalBytes)
        assertThat(updated.uploadedBytes).isEqualTo(state.uploadedBytes)
        assertThat(updated.uploadRateBytesPerSec).isEqualTo(state.uploadRateBytesPerSec)
        assertThat(updated.seedCount).isEqualTo(state.seedCount)
        assertThat(updated.updatedAt).isEqualTo(3_000L)

        assertThat(repository.updateProgress(hash, TorrentProgressUpdate(seedCount = 9)))
            .isEqualTo(TorrentJobUpdateResult.Applied)
        val clocked = repository.getByInfoHash(hash)!!
        assertThat(clocked.seedCount).isEqualTo(9)
        assertThat(clocked.downloadedBytes).isEqualTo(900L)
        assertThat(clocked.updatedAt).isEqualTo(777L)

        assertThat(repository.updateProgress(TorrentInfoHash(v1 = V1_B), TorrentProgressUpdate()))
            .isEqualTo(TorrentJobUpdateResult.NotFound)
        assertThat(repository.updatePolicy(TorrentInfoHash(v1 = V1_B), samplePolicy))
            .isEqualTo(TorrentJobUpdateResult.NotFound)
        assertThat(repository.getPolicy(TorrentInfoHash(v1 = V1_B))).isNull()
    }

    @Test
    fun `progress update rejects negative values`() {
        assertThrows(IllegalArgumentException::class.java) {
            TorrentProgressUpdate(downloadedBytes = -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TorrentProgressUpdate(uploadedBytes = -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TorrentProgressUpdate(totalBytes = -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TorrentProgressUpdate(downloadRateBytesPerSec = -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TorrentProgressUpdate(uploadRateBytesPerSec = -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TorrentProgressUpdate(peerCount = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TorrentProgressUpdate(seedCount = -1)
        }
    }

    @Test
    fun `delete removes the job with its children and reports existence`() = runTest {
        val dao = FakeTorrentDao()
        val repository = repository(dao)
        val hash = TorrentInfoHash(v1 = V1_A)
        repository.upsert(sampleState(infoHash = hash))

        assertThat(repository.delete(hash)).isTrue()
        assertThat(repository.getByInfoHash(hash)).isNull()
        assertThat(repository.getAll()).isEmpty()
        assertThat(dao.jobs).isEmpty()
        assertThat(dao.filesByJob).isEmpty()
        assertThat(dao.trackersByJob).isEmpty()

        assertThat(repository.delete(hash)).isFalse()
    }

    @Test
    fun `enum columns persist by name and every status priority and tracker source round trips`() = runTest {
        val dao = FakeTorrentDao()
        val repository = repository(dao)
        val hash = TorrentInfoHash(v1 = V1_A)
        var addedAt = 1L
        for (status in TorrentJobStatus.values()) {
            val state = if (status == TorrentJobStatus.FAILED) {
                failedState(infoHash = hash, error = TorrentError(TorrentErrorCode.NETWORK_UNAVAILABLE, "Offline."))
                    .copy(addedAt = addedAt, updatedAt = addedAt + 1)
            } else {
                sampleState(infoHash = hash, status = status, addedAt = addedAt, updatedAt = addedAt + 1)
            }
            repository.upsert(state)
            assertThat(dao.jobs.getValue(hash.canonicalKey).status).isEqualTo(status.name)
            assertThat(repository.getByInfoHash(hash)).isEqualTo(state)
            addedAt += 10
        }

        val priorityHash = TorrentInfoHash(v1 = V1_B)
        val priorities = TorrentPriority.values().toList()
        val sources = TrackerSource.values().toList()
        val files = priorities.mapIndexed { index, priority ->
            TorrentFileEntry(
                index = index,
                path = "files/$index.bin",
                sizeBytes = 1_000L + index,
                downloadedBytes = index.toLong(),
                priority = priority,
            )
        }
        val trackers = sources.mapIndexed { index, source ->
            TrackerConfig(
                url = "https://tracker$index.example/announce",
                tier = index,
                enabled = index % 2 == 0,
                source = source,
            )
        }
        val state = sampleState(infoHash = priorityHash, id = "priority-job").copy(
            files = files,
            trackers = trackers,
        )
        repository.upsert(state)

        val restored = repository.getByInfoHash(priorityHash)!!
        assertThat(restored).isEqualTo(state)
        val fileRows = dao.filesByJob.getValue(priorityHash.canonicalKey)
            .associate { row -> row.fileIndex to row.priority }
        assertThat(fileRows).containsExactlyEntriesIn(
            priorities.mapIndexed { index, priority -> index to priority.name }.toMap(),
        )
        val trackerRows = dao.trackersByJob.getValue(priorityHash.canonicalKey)
            .associate { row -> row.position to row.source }
        assertThat(trackerRows).containsExactlyEntriesIn(
            sources.mapIndexed { index, source -> index to source.name }.toMap(),
        )
        assertThat(state.files.first().isSelected).isFalse()
        assertThat(state.files.last().isSelected).isTrue()
    }

    @Test
    fun `corrupt rows are normalized or skipped on read`() = runTest {
        val dao = FakeTorrentDao()
        val repository = repository(dao)
        val hash = TorrentInfoHash(v1 = V1_A)
        val key = hash.canonicalKey

        dao.jobs[key] = TorrentJobEntity(
            infoHashKey = key,
            jobId = " ",
            infoHashV1 = V1_A,
            infoHashV2 = null,
            displayName = " ",
            status = "DOWNLOADING",
            saveDirectory = " ",
            totalBytes = -5L,
            downloadedBytes = 10L,
            uploadedBytes = -1L,
            pieceCount = 3,
            pieceSizeBytes = 0L,
            downloadRateBytesPerSec = -1L,
            uploadRateBytesPerSec = 0L,
            peerCount = -1,
            seedCount = 2,
            errorCode = "ENGINE_ERROR",
            errorMessage = "stale",
            errorRetryable = true,
            addedAt = 1L,
            updatedAt = 2L,
            boundaryPrioritizeFirstPiece = true,
            boundaryPrioritizeLastPiece = false,
            boundaryPieceCount = 0,
            boundaryPriority = "SKIP",
            autoSaveEnabled = true,
            autoSaveFolderUri = " ",
        )
        dao.filesByJob[key] = mutableListOf(
            TorrentFileEntity(key, fileIndex = 1, path = "safe/duplicate.bin", sizeBytes = 5L, downloadedBytes = 0L, priority = "HIGH"),
            TorrentFileEntity(key, fileIndex = 1, path = "safe/file.bin", sizeBytes = 10L, downloadedBytes = 20L, priority = "BOGUS"),
            TorrentFileEntity(key, fileIndex = 0, path = "../escape.txt", sizeBytes = 10L, downloadedBytes = 0L, priority = "NORMAL"),
            TorrentFileEntity(key, fileIndex = -1, path = "negative.bin", sizeBytes = 1L, downloadedBytes = 0L, priority = "HIGH"),
        )
        dao.trackersByJob[key] = mutableListOf(
            TorrentTrackerEntity(key, position = 2, url = "https://ok.example/announce", tier = 1, enabled = false, source = "BOGUS"),
            TorrentTrackerEntity(key, position = 1, url = "ftp://unsupported.example/announce", tier = 0, enabled = true, source = "TORRENT"),
            TorrentTrackerEntity(key, position = 0, url = "udp://tracker.example:80/announce", tier = -1, enabled = true, source = "TORRENT"),
            TorrentTrackerEntity(key, position = 3, url = "not a url", tier = 0, enabled = true, source = "USER"),
        )

        val state = repository.getByInfoHash(hash)!!
        assertThat(state.id).isEqualTo(key)
        assertThat(state.displayName).isEqualTo("Untitled torrent")
        assertThat(state.saveDirectory).isNull()
        assertThat(state.totalBytes).isEqualTo(0L)
        assertThat(state.downloadedBytes).isEqualTo(10L)
        assertThat(state.uploadedBytes).isEqualTo(0L)
        assertThat(state.pieceCount).isEqualTo(0)
        assertThat(state.pieceSizeBytes).isEqualTo(0L)
        assertThat(state.downloadRateBytesPerSec).isEqualTo(0L)
        assertThat(state.uploadRateBytesPerSec).isEqualTo(0L)
        assertThat(state.peerCount).isEqualTo(0)
        assertThat(state.seedCount).isEqualTo(2)
        assertThat(state.status).isEqualTo(TorrentJobStatus.DOWNLOADING)
        assertThat(state.error).isNull()
        assertThat(state.files).containsExactly(
            TorrentFileEntry(
                index = 1,
                path = "safe/duplicate.bin",
                sizeBytes = 5L,
                downloadedBytes = 0L,
                priority = TorrentPriority.HIGH,
            ),
        )
        assertThat(state.trackers).containsExactly(
            TrackerConfig(
                url = "https://ok.example/announce",
                tier = 1,
                enabled = false,
                source = TrackerSource.TORRENT,
            ),
        )

        val policy = repository.getPolicy(hash)!!
        assertThat(policy.boundaryPriority).isEqualTo(
            TorrentBoundaryPriorityPolicy(
                prioritizeFirstPiece = true,
                prioritizeLastPiece = false,
                boundaryPieceCount = 1,
                priority = TorrentPriority.MAXIMUM,
            ),
        )
        assertThat(policy.autoSave).isEqualTo(TorrentAutoSavePolicy.OFF)
    }

    @Test
    fun `corrupt failed rows unknown statuses and hashless rows are handled on read`() = runTest {
        val dao = FakeTorrentDao()
        val repository = repository(dao)

        val failedHash = TorrentInfoHash(v1 = V1_A)
        val failedKey = failedHash.canonicalKey
        dao.jobs[failedKey] = validEntity(failedKey).copy(
            status = "FAILED",
            errorCode = "NOT_A_REAL_CODE",
            errorMessage = " ",
            errorRetryable = false,
        )
        val failed = repository.getByInfoHash(failedHash)!!
        assertThat(failed.status).isEqualTo(TorrentJobStatus.FAILED)
        assertThat(failed.error).isEqualTo(
            TorrentError(TorrentErrorCode.STORAGE_ERROR, "Torrent failed.", retryable = false),
        )

        val unknownHash = TorrentInfoHash(v2 = V2_C)
        val unknownKey = unknownHash.canonicalKey
        dao.jobs[unknownKey] = validEntity(unknownKey).copy(
            infoHashV1 = null,
            infoHashV2 = V2_C,
            status = "NOT_A_STATUS",
        )
        val unknown = repository.getByInfoHash(unknownHash)!!
        assertThat(unknown.status).isEqualTo(TorrentJobStatus.QUEUED)

        dao.jobs["broken"] = validEntity("broken").copy(infoHashV1 = null, infoHashV2 = null)
        assertThat(repository.getByInfoHash(TorrentInfoHash(v1 = V1_B))).isNull()
        assertThat(repository.getAll().map { it.infoHash }).containsExactly(failedHash, unknownHash)
    }

    private fun validEntity(key: String) = TorrentJobEntity(
        infoHashKey = key,
        jobId = "job-$key",
        infoHashV1 = V1_A,
        infoHashV2 = null,
        displayName = "Valid",
        status = TorrentJobStatus.DOWNLOADING.name,
        saveDirectory = null,
        totalBytes = 10L,
        downloadedBytes = 5L,
        uploadedBytes = 0L,
        pieceCount = 1,
        pieceSizeBytes = 16L,
        downloadRateBytesPerSec = 0L,
        uploadRateBytesPerSec = 0L,
        peerCount = 0,
        seedCount = 0,
        errorCode = null,
        errorMessage = null,
        errorRetryable = false,
        addedAt = 1L,
        updatedAt = 2L,
        boundaryPrioritizeFirstPiece = true,
        boundaryPrioritizeLastPiece = true,
        boundaryPieceCount = 1,
        boundaryPriority = TorrentPriority.MAXIMUM.name,
        autoSaveEnabled = false,
        autoSaveFolderUri = null,
    )
}
