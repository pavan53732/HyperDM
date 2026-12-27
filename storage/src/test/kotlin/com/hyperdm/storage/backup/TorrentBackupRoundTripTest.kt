package com.hyperdm.storage.backup

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.torrent.TorrentAutoSavePolicy
import com.hyperdm.downloads.torrent.TorrentBoundaryPriorityPolicy
import com.hyperdm.downloads.torrent.TorrentError
import com.hyperdm.downloads.torrent.TorrentErrorCode
import com.hyperdm.downloads.torrent.TorrentFileEntry
import com.hyperdm.downloads.torrent.TorrentInfoHash
import com.hyperdm.downloads.torrent.TorrentJobState
import com.hyperdm.downloads.torrent.TorrentJobStatus
import com.hyperdm.downloads.torrent.TorrentPriority
import com.hyperdm.downloads.torrent.TrackerConfig
import com.hyperdm.downloads.torrent.TrackerSource
import com.hyperdm.storage.torrent.TorrentJobPolicy
import com.hyperdm.storage.torrent.TorrentJobRepository
import com.hyperdm.storage.torrent.TorrentJobUpdateResult
import com.hyperdm.storage.torrent.TorrentProgressUpdate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64

/** Synthetic bencode/torrent builders, job fixtures and an in-memory repository. */
internal object TorrentBackupFixtures {

    const val CLOCK = 1_700_000_000_000L

    private val HEX = "0123456789abcdef"

    fun bencode(value: Any?): ByteArray {
        val out = ByteArrayOutputStream()
        write(out, value)
        return out.toByteArray()
    }

    private fun write(out: ByteArrayOutputStream, value: Any?) {
        when (value) {
            is Map<*, *> -> {
                out.write('d'.code)
                val entries = value.entries
                    .map { (it.key as String) to it.value }
                    .sortedBy { it.first }
                for ((key, item) in entries) {
                    writeBytes(out, key.toByteArray(Charsets.UTF_8))
                    write(out, item)
                }
                out.write('e'.code)
            }
            is List<*> -> {
                out.write('l'.code)
                for (item in value) write(out, item)
                out.write('e'.code)
            }
            is Int -> write(out, value.toLong())
            is Long -> {
                out.write('i'.code)
                out.write(value.toString().toByteArray(Charsets.US_ASCII))
                out.write('e'.code)
            }
            is ByteArray -> writeBytes(out, value)
            is String -> writeBytes(out, value.toByteArray(Charsets.UTF_8))
            else -> error("Unsupported bencode value: ${value?.javaClass?.name}")
        }
    }

    private fun writeBytes(out: ByteArrayOutputStream, bytes: ByteArray) {
        out.write(bytes.size.toString().toByteArray(Charsets.US_ASCII))
        out.write(':'.code)
        out.write(bytes)
    }

    private fun pieces(pieceCount: Int): ByteArray =
        ByteArray(pieceCount * 20) { index -> ((index * 7 + 3) and 0xFF).toByte() }

    private fun v1Info(
        name: String,
        files: List<Pair<String, Long>>,
        pieceLength: Long,
        pieceCount: Int,
    ): MutableMap<String, Any> {
        val info = linkedMapOf<String, Any>(
            "name" to name,
            "piece length" to pieceLength,
            "pieces" to pieces(pieceCount),
        )
        if (files.size == 1) {
            info["length"] = files[0].second
        } else {
            info["files"] = files.map { (path, length) ->
                linkedMapOf<String, Any>("length" to length, "path" to path.split('/'))
            }
        }
        return info
    }

    private fun fileTree(files: List<Pair<String, Long>>): Map<String, Any> {
        val root = LinkedHashMap<String, Any>()
        for ((path, size) in files) {
            val segments = path.split('/')
            var node: MutableMap<String, Any> = root
            for (index in segments.indices) {
                val segment = segments[index]
                if (index == segments.lastIndex) {
                    node[segment] = linkedMapOf<String, Any>(
                        "" to linkedMapOf<String, Any>(
                            "length" to size,
                            "pieces root" to ByteArray(32) { 7 },
                        ),
                    )
                } else {
                    @Suppress("UNCHECKED_CAST")
                    var child = node[segment] as? MutableMap<String, Any>
                    if (child == null) {
                        child = LinkedHashMap()
                        node[segment] = child
                    }
                    node = child
                }
            }
        }
        return root
    }

    fun v1SingleFile(
        name: String = "sample.bin",
        length: Long = 1_000_000L,
        pieceLength: Long = 262_144L,
        pieceCount: Int = 4,
    ): ByteArray = bencode(
        linkedMapOf(
            "announce" to "udp://tracker.example:1347/announce",
            "info" to v1Info(name, listOf(name to length), pieceLength, pieceCount),
        ),
    )

    fun v1MultiFile(
        name: String = "pack",
        files: List<Pair<String, Long>> = listOf(
            "docs/readme.txt" to 4_096L,
            "media/clip.mp4" to 2_000_000L,
            "extra/notes.txt" to 512L,
        ),
        pieceLength: Long = 262_144L,
        pieceCount: Int = 10,
    ): ByteArray = bencode(
        linkedMapOf(
            "announce" to "udp://tracker.example:1347/announce",
            "info" to v1Info(name, files, pieceLength, pieceCount),
        ),
    )

    fun hybridSingleFile(
        name: String = "hybrid.bin",
        length: Long = 2_000_000L,
        pieceLength: Long = 262_144L,
        pieceCount: Int = 8,
    ): ByteArray {
        val files = listOf(name to length)
        val info = v1Info(name, files, pieceLength, pieceCount)
        info["meta version"] = 2L
        info["file tree"] = fileTree(files)
        return bencode(linkedMapOf("announce" to "udp://tracker.example:1347/announce", "info" to info))
    }

    fun hybridMultiFile(
        name: String = "hybrid-pack",
        files: List<Pair<String, Long>> = listOf(
            "video/movie.mkv" to 8_000_000L,
            "subs/movie.srt" to 8_192L,
        ),
        pieceLength: Long = 524_288L,
        pieceCount: Int = 16,
    ): ByteArray {
        val info = v1Info(name, files, pieceLength, pieceCount)
        info["meta version"] = 2L
        info["file tree"] = fileTree(files)
        return bencode(linkedMapOf("announce" to "udp://tracker.example:1347/announce", "info" to info))
    }

    fun v2SingleFile(
        name: String = "v2only.bin",
        length: Long = 1_500_000L,
        pieceLength: Long = 262_144L,
    ): ByteArray {
        val files = listOf(name to length)
        val info = linkedMapOf<String, Any>(
            "name" to name,
            "piece length" to pieceLength,
            "meta version" to 2L,
            "file tree" to fileTree(files),
        )
        return bencode(linkedMapOf("info" to info))
    }

    fun v2MultiFile(
        name: String = "v2pack",
        files: List<Pair<String, Long>> = listOf(
            "a/one.bin" to 300_000L,
            "a/two.bin" to 600_000L,
        ),
        pieceLength: Long = 262_144L,
    ): ByteArray {
        val info = linkedMapOf<String, Any>(
            "name" to name,
            "piece length" to pieceLength,
            "meta version" to 2L,
            "file tree" to fileTree(files),
        )
        return bencode(linkedMapOf("info" to info))
    }

    fun infoHashOf(torrent: ByteArray): TorrentInfoHash = TorrentMetainfoDecoder.decode(torrent).infoHash

    fun defaultTrackers(): List<TrackerConfig> = listOf(
        TrackerConfig("udp://tracker.example:6969/announce", tier = 0, enabled = true, source = TrackerSource.TORRENT),
        TrackerConfig("https://tracker.example/announce", tier = 1, enabled = false, source = TrackerSource.USER),
    )

    fun customPolicy(): TorrentJobPolicy = TorrentJobPolicy(
        boundaryPriority = TorrentBoundaryPriorityPolicy(
            prioritizeFirstPiece = false,
            prioritizeLastPiece = true,
            boundaryPieceCount = 2,
            priority = TorrentPriority.HIGH,
        ),
        autoSave = TorrentAutoSavePolicy(enabled = true, folderUri = "content://com.hyperdm.test/tree/torrents"),
    )

    fun jobState(
        torrent: ByteArray,
        id: String = "job-1",
        displayName: String = "Sample Torrent",
        status: TorrentJobStatus = TorrentJobStatus.DOWNLOADING,
        trackers: List<TrackerConfig> = defaultTrackers(),
        filePriorities: Map<Int, TorrentPriority> = emptyMap(),
        fileDownloaded: Map<Int, Long> = emptyMap(),
        downloadedBytes: Long = 0L,
        error: TorrentError? = null,
        saveDirectory: String? = "Downloads/Torrents",
        addedAt: Long = CLOCK - 10_000L,
        updatedAt: Long = CLOCK - 5_000L,
    ): TorrentJobState {
        val meta = TorrentMetainfoDecoder.decode(torrent)
        val files = meta.files.mapIndexed { index, file ->
            TorrentFileEntry(
                index = index,
                path = file.path,
                sizeBytes = file.sizeBytes,
                downloadedBytes = fileDownloaded[index] ?: 0L,
                priority = filePriorities[index] ?: TorrentPriority.NORMAL,
            )
        }
        val selectedTotal = files.filter { it.isSelected }.sumOf { it.sizeBytes }
        return TorrentJobState(
            id = id,
            infoHash = meta.infoHash,
            displayName = displayName,
            status = status,
            saveDirectory = saveDirectory,
            totalBytes = selectedTotal,
            downloadedBytes = downloadedBytes.coerceIn(0L, selectedTotal),
            uploadedBytes = 0L,
            pieceCount = meta.pieceCount,
            pieceSizeBytes = meta.pieceSizeBytes,
            files = files,
            trackers = trackers,
            downloadRateBytesPerSec = 1_234L,
            uploadRateBytesPerSec = 56L,
            peerCount = 3,
            seedCount = 5,
            error = error,
            addedAt = addedAt,
            updatedAt = updatedAt,
        )
    }
}

/** In-memory [TorrentJobRepository] mirroring the canonical-key semantics of the Room repository. */
internal class FakeTorrentJobRepository(
    initial: List<Pair<TorrentJobState, TorrentJobPolicy>> = emptyList(),
) : TorrentJobRepository {

    private val jobs = LinkedHashMap<String, Pair<TorrentJobState, TorrentJobPolicy>>()
    val deleteCalls = ArrayList<String>()

    init {
        for ((state, policy) in initial) {
            jobs[state.infoHash.canonicalKey] = state to policy
        }
    }

    override suspend fun upsert(state: TorrentJobState, policy: TorrentJobPolicy?) {
        val resolved = policy ?: jobs[state.infoHash.canonicalKey]?.second ?: TorrentJobPolicy.DEFAULT
        jobs[state.infoHash.canonicalKey] = state to resolved
    }

    override suspend fun getByInfoHash(infoHash: TorrentInfoHash): TorrentJobState? =
        jobs[infoHash.canonicalKey]?.first

    override suspend fun getById(jobId: String): TorrentJobState? =
        jobs.values.firstOrNull { it.first.id == jobId }?.first

    override suspend fun getAll(): List<TorrentJobState> = jobs.values.map { it.first }

    override fun observeAll(): Flow<List<TorrentJobState>> = flowOf(jobs.values.map { it.first })

    override fun observeByInfoHash(infoHash: TorrentInfoHash): Flow<TorrentJobState?> =
        flowOf(jobs[infoHash.canonicalKey]?.first)

    override suspend fun findOverlapping(infoHash: TorrentInfoHash): List<TorrentJobState> =
        jobs.values.map { it.first }.filter { it.infoHash.overlaps(infoHash) }

    override suspend fun findDuplicate(infoHash: TorrentInfoHash): TorrentJobState? =
        findOverlapping(infoHash).firstOrNull()

    override suspend fun delete(infoHash: TorrentInfoHash): Boolean {
        deleteCalls += infoHash.canonicalKey
        return jobs.remove(infoHash.canonicalKey) != null
    }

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
        jobs[infoHash.canonicalKey]?.second

    override suspend fun updatePolicy(
        infoHash: TorrentInfoHash,
        policy: TorrentJobPolicy,
        updatedAt: Long?,
    ): TorrentJobUpdateResult = TorrentJobUpdateResult.NotFound
}

private fun assertBytesEqual(actual: ByteArray?, expected: ByteArray) {
    assertThat(actual).isNotNull()
    assertThat(actual!!.toList()).isEqualTo(expected.toList())
}

class TorrentBackupRoundTripTest {

    @Test
    fun roundTrip_preservesStatesPoliciesTrackersAndTorrentBytes() = runBlocking {
        val v1Torrent = TorrentBackupFixtures.v1MultiFile()
        val v1State = TorrentBackupFixtures.jobState(
            torrent = v1Torrent,
            id = "job-v1",
            displayName = "Pack v1",
            status = TorrentJobStatus.DOWNLOADING,
            filePriorities = mapOf(
                0 to TorrentPriority.SKIP,
                1 to TorrentPriority.MAXIMUM,
                2 to TorrentPriority.LOW,
            ),
            fileDownloaded = mapOf(1 to 500_000L),
            downloadedBytes = 900_000L,
        )
        val v1Policy = TorrentBackupFixtures.customPolicy()

        val v2Torrent = TorrentBackupFixtures.v2MultiFile()
        val v2State = TorrentBackupFixtures.jobState(
            torrent = v2Torrent,
            id = "job-v2",
            displayName = "V2 pack",
            status = TorrentJobStatus.FAILED,
            error = TorrentError(TorrentErrorCode.ENGINE_ERROR, "The torrent engine stopped.", retryable = true),
            trackers = listOf(
                TrackerConfig("udp://tracker.example:6969/announce", tier = 0, enabled = true, source = TrackerSource.FETCHED),
            ),
            filePriorities = mapOf(1 to TorrentPriority.HIGH),
        )

        val hybridTorrent = TorrentBackupFixtures.hybridMultiFile()
        val hybridState = TorrentBackupFixtures.jobState(
            torrent = hybridTorrent,
            id = "job-hybrid",
            displayName = "Hybrid pack",
            status = TorrentJobStatus.COMPLETED,
            trackers = emptyList(),
        )

        val sources = listOf(
            TorrentBackupSource(v1State, v1Policy, v1Torrent),
            TorrentBackupSource(v2State, TorrentJobPolicy.DEFAULT, v2Torrent),
            TorrentBackupSource(hybridState, TorrentJobPolicy.DEFAULT, hybridTorrent),
        )

        val exported = TorrentBackupAdapter.export(sources, TorrentBackupFixtures.CLOCK)
        val json = exported.toJsonString()
        val decoded = TorrentBackupAdapter.decode(json)

        assertThat(decoded).isEqualTo(exported)
        assertThat(decoded.entries).hasSize(3)
        assertThat(decoded.rejectedEntries).isEmpty()

        val byKey = decoded.entries.associateBy { it.state.infoHash.canonicalKey }
        val decodedV1 = byKey.getValue(v1State.infoHash.canonicalKey)
        assertThat(decodedV1.state).isEqualTo(v1State)
        assertThat(decodedV1.policy).isEqualTo(v1Policy)
        assertBytesEqual(decodedV1.decodeTorrentFile(), v1Torrent)
        assertThat(decodedV1.torrentFileSizeBytes).isEqualTo(v1Torrent.size.toLong())
        assertThat(decodedV1.torrentFileSha256).isEqualTo(sha256Hex(v1Torrent))

        val decodedV2 = byKey.getValue(v2State.infoHash.canonicalKey)
        assertThat(decodedV2.state).isEqualTo(v2State)
        assertThat(decodedV2.state.error?.retryable).isTrue()
        assertBytesEqual(decodedV2.decodeTorrentFile(), v2Torrent)

        val decodedHybrid = byKey.getValue(hybridState.infoHash.canonicalKey)
        assertThat(decodedHybrid.state).isEqualTo(hybridState)
        assertThat(decodedHybrid.state.infoHash.isHybrid).isTrue()
        assertBytesEqual(decodedHybrid.decodeTorrentFile(), hybridTorrent)

        val plan = TorrentBackupAdapter.planRestore(decoded, existingJobs = emptyList())
        assertThat(plan.importedCount).isEqualTo(3)
        assertThat(plan.rejectedCount).isEqualTo(0)
        assertThat(plan.skippedCount).isEqualTo(0)
        assertThat(plan.isFullSuccess).isTrue()

        val importedByKey = plan.imports.associateBy { it.state.infoHash.canonicalKey }
        assertThat(importedByKey.getValue(v1State.infoHash.canonicalKey).state).isEqualTo(v1State)
        assertThat(importedByKey.getValue(v1State.infoHash.canonicalKey).policy).isEqualTo(v1Policy)
        assertBytesEqual(importedByKey.getValue(v1State.infoHash.canonicalKey).torrentBytes, v1Torrent)
        assertBytesEqual(importedByKey.getValue(v2State.infoHash.canonicalKey).torrentBytes, v2Torrent)
        assertBytesEqual(importedByKey.getValue(hybridState.infoHash.canonicalKey).torrentBytes, hybridTorrent)

        val repository = FakeTorrentJobRepository()
        val result = TorrentBackupAdapter.restore(decoded, repository)
        assertThat(result.applied).isTrue()
        assertThat(result.isFullSuccess).isTrue()
        assertThat(repository.getAll()).containsExactly(v1State, v2State, hybridState)
        assertThat(repository.getPolicy(v1State.infoHash)).isEqualTo(v1Policy)
        assertThat(repository.getPolicy(v2State.infoHash)).isEqualTo(TorrentJobPolicy.DEFAULT)
    }

    @Test
    fun v1SingleFileAndV2SingleFile_roundTrip() {
        val v1Torrent = TorrentBackupFixtures.v1SingleFile()
        val v1State = TorrentBackupFixtures.jobState(
            torrent = v1Torrent,
            id = "single-v1",
            status = TorrentJobStatus.PAUSED,
        )
        val v2Torrent = TorrentBackupFixtures.v2SingleFile()
        val v2State = TorrentBackupFixtures.jobState(
            torrent = v2Torrent,
            id = "single-v2",
            status = TorrentJobStatus.QUEUED,
        )
        val exported = TorrentBackupAdapter.export(
            listOf(
                TorrentBackupSource(v1State, TorrentJobPolicy.DEFAULT, v1Torrent),
                TorrentBackupSource(v2State, TorrentBackupFixtures.customPolicy(), v2Torrent),
            ),
            TorrentBackupFixtures.CLOCK,
        )
        val decoded = TorrentBackupAdapter.decode(exported.toJsonString())
        assertThat(decoded).isEqualTo(exported)
        val plan = TorrentBackupAdapter.planRestore(decoded, emptyList())
        assertThat(plan.isFullSuccess).isTrue()
        val imported = plan.imports.associateBy { it.state.id }
        assertThat(imported.getValue("single-v1").state).isEqualTo(v1State)
        assertBytesEqual(imported.getValue("single-v1").torrentBytes, v1Torrent)
        assertThat(imported.getValue("single-v2").state).isEqualTo(v2State)
        assertBytesEqual(imported.getValue("single-v2").torrentBytes, v2Torrent)
        assertThat(imported.getValue("single-v2").state.infoHash.isV2).isTrue()
        assertThat(imported.getValue("single-v2").state.infoHash.isV1).isFalse()
    }

    @Test
    fun export_isDeterministicForSameInputsAndClock() {
        val torrentA = TorrentBackupFixtures.v1SingleFile(name = "a.bin", length = 100_000L, pieceCount = 2)
        val torrentB = TorrentBackupFixtures.hybridSingleFile(name = "b.bin")
        val stateA = TorrentBackupFixtures.jobState(torrentA, id = "a", displayName = "A")
        val stateB = TorrentBackupFixtures.jobState(torrentB, id = "b", displayName = "B")
        val sourceA = TorrentBackupSource(stateA, TorrentJobPolicy.DEFAULT, torrentA)
        val sourceB = TorrentBackupSource(stateB, TorrentBackupFixtures.customPolicy(), torrentB)

        val first = TorrentBackupAdapter.export(listOf(sourceA, sourceB), TorrentBackupFixtures.CLOCK).toJsonString()
        val second = TorrentBackupAdapter.export(listOf(sourceB, sourceA), TorrentBackupFixtures.CLOCK).toJsonString()
        val third = TorrentBackupAdapter.export(listOf(sourceA, sourceB), TorrentBackupFixtures.CLOCK).toJsonString()

        assertThat(first).isEqualTo(second)
        assertThat(first).isEqualTo(third)
        assertThat(first.toByteArray(Charsets.UTF_8).toList()).isEqualTo(third.toByteArray(Charsets.UTF_8).toList())
    }

    @Test
    fun export_ordersEntriesByCanonicalInfoHashAndRejectsOverlappingSources() {
        val v1Torrent = TorrentBackupFixtures.v1SingleFile()
        val hybridTorrent = TorrentBackupFixtures.hybridSingleFile()
        val v1State = TorrentBackupFixtures.jobState(v1Torrent, id = "v1")
        val hybridState = TorrentBackupFixtures.jobState(hybridTorrent, id = "hybrid")

        val exported = TorrentBackupAdapter.export(
            listOf(
                TorrentBackupSource(hybridState, TorrentJobPolicy.DEFAULT, hybridTorrent),
                TorrentBackupSource(v1State, TorrentJobPolicy.DEFAULT, v1Torrent),
            ),
            TorrentBackupFixtures.CLOCK,
        )
        assertThat(exported.entries.map { it.entryIndex }).containsExactly(0, 1).inOrder()
        val keys = exported.entries.map { it.state.infoHash.canonicalKey }
        assertThat(keys).isEqualTo(keys.sorted())
        assertThat(keys.toSet()).hasSize(keys.size)

        // Two sources whose v1 hashes overlap violate 2.10.2 duplicate detection.
        val overlapTorrent = TorrentBackupFixtures.hybridSingleFile()
        val v1Meta = TorrentMetainfoDecoder.decode(v1Torrent)
        val hybridMeta = TorrentMetainfoDecoder.decode(overlapTorrent)
        val hybridWithV1Overlap = TorrentJobState(
            id = "overlap",
            infoHash = TorrentInfoHash(v1 = v1Meta.infoHash.v1, v2 = hybridMeta.infoHash.v2),
            displayName = "Overlap",
            status = TorrentJobStatus.DOWNLOADING,
            pieceCount = 0,
            pieceSizeBytes = 0L,
        )
        val error = runCatching {
            TorrentBackupAdapter.export(
                listOf(
                    TorrentBackupSource(v1State, TorrentJobPolicy.DEFAULT, torrentBytes = null),
                    TorrentBackupSource(hybridWithV1Overlap, TorrentJobPolicy.DEFAULT, torrentBytes = null),
                ),
                TorrentBackupFixtures.CLOCK,
            )
        }.exceptionOrNull()
        assertThat(error).isInstanceOf(TorrentBackupFormatException::class.java)
        assertThat((error as TorrentBackupFormatException).code)
            .isEqualTo(TorrentBackupErrorCode.DUPLICATE_IN_BACKUP)
    }

    @Test
    fun emptyBackup_roundTripsAndRestoresCleanly() = runBlocking {
        val exported = TorrentBackupAdapter.export(emptyList(), TorrentBackupFixtures.CLOCK)
        assertThat(exported.entries).isEmpty()
        val decoded = TorrentBackupAdapter.decode(exported.toJsonString())
        assertThat(decoded).isEqualTo(exported)
        assertThat(decoded.rejectedEntries).isEmpty()

        val plan = TorrentBackupAdapter.planRestore(decoded, existingJobs = emptyList())
        assertThat(plan.totalCount).isEqualTo(0)
        assertThat(plan.importedCount).isEqualTo(0)
        assertThat(plan.isFullSuccess).isTrue()

        val repository = FakeTorrentJobRepository()
        val result = TorrentBackupAdapter.restoreFromJson(exported.toJsonString(), repository)
        assertThat(result.applied).isTrue()
        assertThat(result.isFullSuccess).isTrue()
        assertThat(repository.getAll()).isEmpty()
    }

    @Test
    fun exportFromRepository_readsJobsPoliciesAndProvidedTorrentBytes() = runBlocking {
        val torrentA = TorrentBackupFixtures.v1SingleFile(name = "one.bin", length = 200_000L, pieceCount = 1)
        val torrentB = TorrentBackupFixtures.v2SingleFile(name = "two.bin", length = 300_000L, pieceLength = 262_144L)
        val stateA = TorrentBackupFixtures.jobState(torrentA, id = "one")
        val stateB = TorrentBackupFixtures.jobState(torrentB, id = "two", trackers = emptyList())
        val policyA = TorrentBackupFixtures.customPolicy()
        val repository = FakeTorrentJobRepository(
            listOf(stateA to policyA, stateB to TorrentJobPolicy.DEFAULT),
        )
        val bytesByKey = mapOf(
            stateA.infoHash.canonicalKey to torrentA,
            stateB.infoHash.canonicalKey to torrentB,
        )

        val exported = TorrentBackupAdapter.exportFromRepository(
            repository = repository,
            exportedAtEpochMs = TorrentBackupFixtures.CLOCK,
            torrentBytesProvider = { state -> bytesByKey[state.infoHash.canonicalKey] },
        )
        val expected = TorrentBackupAdapter.export(
            listOf(
                TorrentBackupSource(stateA, policyA, torrentA),
                TorrentBackupSource(stateB, TorrentJobPolicy.DEFAULT, torrentB),
            ),
            TorrentBackupFixtures.CLOCK,
        )
        assertThat(exported.toJsonString()).isEqualTo(expected.toJsonString())

        val decoded = TorrentBackupAdapter.decode(exported.toJsonString())
        val plan = TorrentBackupAdapter.planRestore(decoded, existingJobs = repository.getAll())
        assertThat(plan.skippedCount).isEqualTo(2)
        assertThat(plan.importedCount).isEqualTo(0)
        assertThat(plan.isFullSuccess).isFalse()
    }

    @Test
    fun entryDecodeToBase64_isStrictAndMatchesExport() {
        val torrent = TorrentBackupFixtures.v1SingleFile()
        val state = TorrentBackupFixtures.jobState(torrent)
        val payload = TorrentBackupAdapter.export(
            listOf(TorrentBackupSource(state, TorrentJobPolicy.DEFAULT, torrent)),
            TorrentBackupFixtures.CLOCK,
        )
        val entry = payload.entries.single()
        assertThat(entry.torrentFileBase64).isEqualTo(Base64.getEncoder().encodeToString(torrent))
        assertBytesEqual(entry.decodeTorrentFile(), torrent)

        val broken = entry.copy(torrentFileBase64 = "not base64!!")
        val error = runCatching { broken.decodeTorrentFile() }.exceptionOrNull()
        assertThat(error).isInstanceOf(TorrentBackupFormatException::class.java)
        assertThat((error as TorrentBackupFormatException).code)
            .isEqualTo(TorrentBackupErrorCode.INVALID_TORRENT_BASE64)
    }
}
