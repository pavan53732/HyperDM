package com.hyperdm.downloads.torrent

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentEngineContractTest {

    private val magnet = "magnet:?xt=urn:btih:$V1_A&dn=Example&tr=udp%3A%2F%2Ftracker.example%3A1337%2Fannounce"

    @Test
    fun addMagnetDuplicatePauseResumeRecheckAndRemove() = runTest {
        val engine = FakeTorrentEngine()
        val added = engine.addMagnet(magnet)
        assertTrue(added is TorrentAddResult.Added)
        val state = (added as TorrentAddResult.Added).state
        assertEquals(TorrentJobStatus.FETCHING_METADATA, state.status)
        assertEquals("Example", state.displayName)
        assertEquals(V1_A, state.infoHash.v1)
        assertEquals(listOf("udp://tracker.example:1337/announce"), state.trackers.map { it.url })

        val duplicate = engine.addMagnet("magnet:?xt=urn:btih:${V1_A.uppercase()}")
        assertTrue(duplicate is TorrentAddResult.Duplicate)
        val duplicateResult = duplicate as TorrentAddResult.Duplicate
        assertEquals(state.id, duplicateResult.existingJobId)
        assertEquals(V1_A, duplicateResult.infoHash.v1)

        val hashDuplicate = engine.addInfoHash(TorrentInfoHash(v1 = V1_A))
        assertTrue(hashDuplicate is TorrentAddResult.Duplicate)
        assertEquals(1, engine.observeJobs().first().size)

        assertEquals(state.id, engine.observeJob(state.id).first().id)

        assertTrue(engine.pause(state.id) is TorrentOperationResult.Success)
        assertEquals(TorrentJobStatus.PAUSED, engine.observeJob(state.id).first().status)

        assertTrue(engine.resume(state.id) is TorrentOperationResult.Success)
        assertEquals(TorrentJobStatus.DOWNLOADING, engine.observeJob(state.id).first().status)

        assertTrue(engine.forceRecheck(state.id) is TorrentOperationResult.Success)
        assertEquals(TorrentJobStatus.CHECKING, engine.observeJob(state.id).first().status)

        assertEquals(listOf(state.id), engine.observeJobs().first().map { it.id })

        assertTrue(engine.remove(state.id, TorrentRemovalMode.DELETE_TORRENT_FILES) is TorrentOperationResult.Success)
        assertTrue(engine.observeJobs().first().isEmpty())

        val missing = engine.pause(state.id)
        assertTrue(missing is TorrentOperationResult.Failure)
        assertEquals(TorrentErrorCode.JOB_NOT_FOUND, (missing as TorrentOperationResult.Failure).error.code)
    }

    @Test
    fun invalidMagnetIsRejectedWithTypedError() = runTest {
        val engine = FakeTorrentEngine()
        val result = engine.addMagnet("https://example.com/not-a-magnet")
        assertTrue(result is TorrentAddResult.Rejected)
        assertEquals(TorrentErrorCode.NOT_A_MAGNET_URI, (result as TorrentAddResult.Rejected).error.code)
        assertTrue(engine.observeJobs().first().isEmpty())
    }

    @Test
    fun addTorrentFileStartsPausedWhenRequestedAndRejectsEmptyBytes() = runTest {
        val engine = FakeTorrentEngine()
        val empty = engine.addTorrentFile(ByteArray(0))
        assertTrue(empty is TorrentAddResult.Rejected)
        assertEquals(TorrentErrorCode.INVALID_TORRENT_FILE, (empty as TorrentAddResult.Rejected).error.code)

        val paused = engine.addTorrentFile(byteArrayOf(1, 2, 3), TorrentAddRequest(startPaused = true))
        assertTrue(paused is TorrentAddResult.Added)
        val state = (paused as TorrentAddResult.Added).state
        assertEquals(TorrentJobStatus.PAUSED, state.status)
        assertTrue(state.hasMetadata)
        assertEquals(700L, state.totalBytes)
        assertEquals(2, state.files.size)

        val duplicate = engine.addTorrentFile(byteArrayOf(4, 5, 6))
        assertTrue(duplicate is TorrentAddResult.Duplicate)
        assertEquals(state.id, (duplicate as TorrentAddResult.Duplicate).existingJobId)
    }

    @Test
    fun infoHashAddWithoutExistingJobCreatesFetchingMetadataJob() = runTest {
        val engine = FakeTorrentEngine()
        val result = engine.addInfoHash(TorrentInfoHash(v2 = V2_A), TorrentAddRequest(displayName = "Hash only"))
        assertTrue(result is TorrentAddResult.Added)
        val state = (result as TorrentAddResult.Added).state
        assertEquals(TorrentJobStatus.FETCHING_METADATA, state.status)
        assertEquals("Hash only", state.displayName)
        assertEquals(V2_A, state.infoHash.v2)
    }

    @Test
    fun setFilePrioritiesRequiresMetadataAndKnownIndices() = runTest {
        val engine = FakeTorrentEngine()
        val magnetState = (engine.addMagnet("magnet:?xt=urn:btih:$V1_C") as TorrentAddResult.Added).state
        val noMetadata = engine.setFilePriorities(magnetState.id, mapOf(0 to TorrentPriority.HIGH))
        assertTrue(noMetadata is TorrentOperationResult.Failure)
        assertEquals(TorrentErrorCode.INVALID_STATE, (noMetadata as TorrentOperationResult.Failure).error.code)

        val fileState = (engine.addTorrentFile(byteArrayOf(1)) as TorrentAddResult.Added).state
        val badIndex = engine.setFilePriorities(fileState.id, mapOf(99 to TorrentPriority.HIGH))
        assertTrue(badIndex is TorrentOperationResult.Failure)
        assertEquals(TorrentErrorCode.INVALID_FILE_INDEX, (badIndex as TorrentOperationResult.Failure).error.code)

        val negative = engine.setFilePriorities(fileState.id, mapOf(-1 to TorrentPriority.HIGH))
        assertTrue(negative is TorrentOperationResult.Failure)
        assertEquals(TorrentErrorCode.INVALID_FILE_INDEX, (negative as TorrentOperationResult.Failure).error.code)

        val applied = engine.setFilePriorities(
            fileState.id,
            mapOf(0 to TorrentPriority.SKIP, 1 to TorrentPriority.HIGH),
        )
        assertTrue(applied is TorrentOperationResult.Success)
        val updated = engine.observeJob(fileState.id).first()
        assertEquals(TorrentPriority.SKIP, updated.files[0].priority)
        assertEquals(TorrentPriority.HIGH, updated.files[1].priority)
        assertEquals(listOf(1), updated.selectedFiles.map { it.index })
    }

    @Test
    fun metainfoSinkContractIsCallable() = runTest {
        val policy = TorrentAutoSavePolicy(enabled = true, folderUri = "content://tree/autosave")
        val sink = TorrentMetainfoSink { name, hash, bytes, passedPolicy ->
            assertEquals("Example.torrent", name)
            assertEquals(V1_A, hash.v1)
            assertEquals(3, bytes.size)
            assertEquals(policy, passedPolicy)
            TorrentMetainfoSinkResult.Saved
        }
        assertEquals(
            TorrentMetainfoSinkResult.Saved,
            sink.save("Example.torrent", TorrentInfoHash(v1 = V1_A), byteArrayOf(1, 2, 3), policy),
        )
        assertEquals(TorrentMetainfoSinkResult.Disabled, TorrentMetainfoSinkResult.Disabled)
        val failure = TorrentMetainfoSinkResult.Failed(TorrentError(TorrentErrorCode.STORAGE_ERROR, "Folder is unavailable."))
        assertEquals(TorrentErrorCode.STORAGE_ERROR, (failure as TorrentMetainfoSinkResult.Failed).error.code)
    }

    @Test
    fun resultTypesEnforceTheirInvariants() {
        assertThrows(IllegalArgumentException::class.java) {
            TorrentAddResult.Added(
                sampleState(status = TorrentJobStatus.FAILED, error = TorrentError(TorrentErrorCode.ENGINE_ERROR, "Boom")),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            TorrentAddResult.Duplicate(existingJobId = " ", infoHash = TorrentInfoHash(v1 = V1_A))
        }
        assertThrows(IllegalArgumentException::class.java) {
            TorrentOperationResult.Success(jobId = " ")
        }
        assertTrue(TorrentAddResult.Rejected(TorrentError(TorrentErrorCode.INVALID_TORRENT_FILE, "Bad file.")) is TorrentAddResult)
    }

    /**
     * In-memory reference implementation of [TorrentEngine] used only to prove the contract is
     * implementable without any engine library type. It never touches the network or disk.
     */
    private class FakeTorrentEngine : TorrentEngine {
        private val jobs = MutableStateFlow<List<TorrentJobState>>(emptyList())
        private var nextId = 1

        override suspend fun addMagnet(magnetUri: String, request: TorrentAddRequest): TorrentAddResult {
            val link = when (val parsed = TorrentInputParser.parseMagnet(magnetUri)) {
                is TorrentParseResult.Success -> parsed.value
                is TorrentParseResult.Invalid -> return TorrentAddResult.Rejected(parsed.error)
            }
            return add(
                infoHash = link.infoHash,
                defaultName = link.displayName ?: "Magnet ${link.infoHash.canonicalKey.take(10)}",
                status = TorrentJobStatus.FETCHING_METADATA,
                request = request,
                trackers = link.trackers.mapNotNull { TrackerConfig.parse(it, source = TrackerSource.TORRENT) },
            )
        }

        override suspend fun addTorrentFile(torrentBytes: ByteArray, request: TorrentAddRequest): TorrentAddResult {
            if (torrentBytes.isEmpty()) {
                return TorrentAddResult.Rejected(TorrentError(TorrentErrorCode.INVALID_TORRENT_FILE, "The torrent file is empty."))
            }
            return add(
                infoHash = TorrentInfoHash(v1 = V1_B),
                defaultName = "File Torrent",
                status = TorrentJobStatus.QUEUED,
                request = request,
                files = listOf(
                    sampleFile(index = 0, path = "movie.mkv", sizeBytes = 600L),
                    sampleFile(index = 1, path = "movie.srt", sizeBytes = 100L),
                ),
                totalBytes = 700L,
                pieceCount = 2,
                pieceSizeBytes = 262_144L,
            )
        }

        override suspend fun addInfoHash(infoHash: TorrentInfoHash, request: TorrentAddRequest): TorrentAddResult =
            add(
                infoHash = infoHash,
                defaultName = "Hash ${infoHash.canonicalKey.take(10)}",
                status = TorrentJobStatus.FETCHING_METADATA,
                request = request,
            )

        private fun add(
            infoHash: TorrentInfoHash,
            defaultName: String,
            status: TorrentJobStatus,
            request: TorrentAddRequest,
            files: List<TorrentFileEntry> = emptyList(),
            totalBytes: Long = 0L,
            pieceCount: Int = 0,
            pieceSizeBytes: Long = 0L,
            trackers: List<TrackerConfig> = emptyList(),
        ): TorrentAddResult {
            val existing = TorrentDuplicateDetection.findDuplicate(infoHash, jobs.value)
            if (existing != null) return TorrentAddResult.Duplicate(existing.id, existing.infoHash)
            val id = "job-${nextId++}"
            val initialStatus = if (request.startPaused) TorrentJobStatus.PAUSED else status
            val state = TorrentJobState(
                id = id,
                infoHash = infoHash,
                displayName = request.displayName ?: defaultName,
                status = initialStatus,
                totalBytes = totalBytes,
                pieceCount = pieceCount,
                pieceSizeBytes = pieceSizeBytes,
                files = files.map { file -> request.filePriorities[file.index]?.let { file.copy(priority = it) } ?: file },
                trackers = trackers,
                addedAt = nextId.toLong(),
                updatedAt = nextId.toLong(),
            )
            jobs.value = jobs.value + state
            return TorrentAddResult.Added(state)
        }

        override suspend fun pause(jobId: String): TorrentOperationResult =
            transition(jobId, TorrentJobStatus.PAUSED)

        override suspend fun resume(jobId: String): TorrentOperationResult {
            val current = jobs.value.firstOrNull { it.id == jobId }
                ?: return failure(TorrentErrorCode.JOB_NOT_FOUND, "Torrent job was not found.")
            if (current.status == TorrentJobStatus.COMPLETED) {
                return failure(TorrentErrorCode.INVALID_STATE, "A finished torrent is already complete.")
            }
            return transition(jobId, TorrentJobStatus.DOWNLOADING)
        }

        override suspend fun forceRecheck(jobId: String): TorrentOperationResult =
            transition(jobId, TorrentJobStatus.CHECKING)

        private fun transition(jobId: String, target: TorrentJobStatus): TorrentOperationResult {
            val current = jobs.value.firstOrNull { it.id == jobId }
                ?: return failure(TorrentErrorCode.JOB_NOT_FOUND, "Torrent job was not found.")
            if (!TorrentStateMachine.canTransition(current.status, target)) {
                return failure(TorrentErrorCode.INVALID_STATE, "The torrent cannot change to that state now.")
            }
            val next = current.copy(status = target, updatedAt = current.updatedAt + 1L)
            jobs.value = jobs.value.map { if (it.id == jobId) next else it }
            return TorrentOperationResult.Success(jobId)
        }

        override suspend fun remove(jobId: String, mode: TorrentRemovalMode): TorrentOperationResult {
            if (jobs.value.none { it.id == jobId }) {
                return failure(TorrentErrorCode.JOB_NOT_FOUND, "Torrent job was not found.")
            }
            jobs.value = jobs.value.filterNot { it.id == jobId }
            return TorrentOperationResult.Success(jobId)
        }

        override suspend fun setFilePriorities(
            jobId: String,
            priorities: Map<Int, TorrentPriority>,
        ): TorrentOperationResult {
            val current = jobs.value.firstOrNull { it.id == jobId }
                ?: return failure(TorrentErrorCode.JOB_NOT_FOUND, "Torrent job was not found.")
            if (!current.hasMetadata) {
                return failure(TorrentErrorCode.INVALID_STATE, "Torrent metadata is not available yet.")
            }
            if (priorities.keys.any { key -> key < 0 || current.files.none { it.index == key } }) {
                return failure(TorrentErrorCode.INVALID_FILE_INDEX, "The selected file does not exist.")
            }
            val next = current.copy(
                files = current.files.map { file ->
                    priorities[file.index]?.let { file.copy(priority = it) } ?: file
                },
                updatedAt = current.updatedAt + 1L,
            )
            jobs.value = jobs.value.map { if (it.id == jobId) next else it }
            return TorrentOperationResult.Success(jobId)
        }

        override fun observeJob(jobId: String): Flow<TorrentJobState> =
            jobs.map { list -> list.firstOrNull { it.id == jobId } }
                .filterNotNull()
                .distinctUntilChanged()

        override fun observeJobs(): Flow<List<TorrentJobState>> = jobs

        private fun failure(code: TorrentErrorCode, message: String): TorrentOperationResult.Failure =
            TorrentOperationResult.Failure(TorrentError(code, message))
    }
}
