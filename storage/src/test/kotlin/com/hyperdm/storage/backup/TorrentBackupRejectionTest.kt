package com.hyperdm.storage.backup

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.torrent.TorrentInfoHash
import com.hyperdm.downloads.torrent.TorrentJobState
import com.hyperdm.downloads.torrent.TorrentJobStatus
import com.hyperdm.downloads.torrent.TorrentPriority
import com.hyperdm.storage.torrent.TorrentJobPolicy
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.util.Base64

private fun jsonRoot(json: String): LinkedHashMap<String, Any?> {
    @Suppress("UNCHECKED_CAST")
    val parsed = BackupJson.parse(json) as Map<String, Any?>
    return LinkedHashMap(parsed)
}

@Suppress("UNCHECKED_CAST")
private fun jsonObject(value: Any?): LinkedHashMap<String, Any?> =
    LinkedHashMap(value as Map<String, Any?>)

private fun jsonRebuild(root: Map<String, Any?>): String = BackupJson.stringify(root)

private fun jsonEntries(root: MutableMap<String, Any?>): MutableList<Any?> =
    (root["entries"] as List<*>).toMutableList()

class TorrentBackupRejectionTest {

    // ------------------------------------------------------------ version / structure

    @Test
    fun decode_rejectsMalformedJsonAndWrongVersion() {
        assertCode(TorrentBackupErrorCode.MALFORMED_JSON) { TorrentBackupAdapter.decode("not json at all") }
        assertCode(TorrentBackupErrorCode.MALFORMED_JSON) { TorrentBackupAdapter.decode("[]") }
        assertCode(TorrentBackupErrorCode.MALFORMED_JSON) { TorrentBackupAdapter.decode("{}") }

        val torrent = TorrentBackupFixtures.v1SingleFile()
        val state = TorrentBackupFixtures.jobState(torrent)
        val valid = TorrentBackupAdapter.export(
            listOf(TorrentBackupSource(state, TorrentJobPolicy.DEFAULT, torrent)),
            TorrentBackupFixtures.CLOCK,
        ).toJsonString()

        // Missing top-level field.
        val missing = jsonRoot(valid)
        missing.remove("exportedAtEpochMs")
        assertCode(TorrentBackupErrorCode.MALFORMED_JSON) { TorrentBackupAdapter.decode(jsonRebuild(missing)) }

        // Unexpected top-level field.
        val extra = jsonRoot(valid)
        extra["unknownField"] = 1L
        assertCode(TorrentBackupErrorCode.MALFORMED_JSON) { TorrentBackupAdapter.decode(jsonRebuild(extra)) }

        // Wrong schema marker.
        val schema = jsonRoot(valid)
        schema["schema"] = "some.other.backup"
        assertCode(TorrentBackupErrorCode.UNSUPPORTED_VERSION) { TorrentBackupAdapter.decode(jsonRebuild(schema)) }

        // Unsupported (future) format version.
        val version = jsonRoot(valid)
        version["formatVersion"] = 2L
        assertCode(TorrentBackupErrorCode.UNSUPPORTED_VERSION) { TorrentBackupAdapter.decode(jsonRebuild(version)) }

        // Negative exported-at timestamp.
        val negativeTime = jsonRoot(valid)
        negativeTime["exportedAtEpochMs"] = -5L
        assertCode(TorrentBackupErrorCode.MALFORMED_JSON) { TorrentBackupAdapter.decode(jsonRebuild(negativeTime)) }

        // entries not an array.
        val entries = jsonRoot(valid)
        entries["entries"] = "nope"
        assertCode(TorrentBackupErrorCode.MALFORMED_JSON) { TorrentBackupAdapter.decode(jsonRebuild(entries)) }

        // entry not an object.
        val badEntry = jsonRoot(valid)
        badEntry["entries"] = listOf("not-an-object")
        assertCode(TorrentBackupErrorCode.MALFORMED_JSON) { TorrentBackupAdapter.decode(jsonRebuild(badEntry)) }
    }

    @Test
    fun decode_invalidEntryFieldsAreRejectedPerEntry_andValidEntriesStillRestore() = runBlocking {
        val torrentA = TorrentBackupFixtures.v1SingleFile(name = "good.bin")
        val stateA = TorrentBackupFixtures.jobState(torrentA, id = "good", displayName = "Good")
        val torrentB = TorrentBackupFixtures.v1SingleFile(name = "bad.bin", length = 500_000L, pieceCount = 2)
        val stateB = TorrentBackupFixtures.jobState(torrentB, id = "bad", displayName = "Bad")
        val exported = TorrentBackupAdapter.export(
            listOf(
                TorrentBackupSource(stateA, TorrentJobPolicy.DEFAULT, torrentA),
                TorrentBackupSource(stateB, TorrentJobPolicy.DEFAULT, torrentB),
            ),
            TorrentBackupFixtures.CLOCK,
        ).toJsonString()

        data class Case(val name: String, val mutate: (LinkedHashMap<String, Any?>) -> Unit, val expected: TorrentBackupErrorCode)

        val cases = listOf(
            Case("unknown status", { entry -> entry["status"] = "TELEPORTING" }, TorrentBackupErrorCode.INVALID_FIELD),
            Case("failed without error", { entry ->
                entry["status"] = "FAILED"
                entry["error"] = null
            }, TorrentBackupErrorCode.INVALID_FIELD),
            Case("negative total", { entry -> entry["totalBytes"] = -1L }, TorrentBackupErrorCode.INVALID_FIELD),
            Case("not a hash", { entry -> entry["infoHash"] = linkedMapOf("v1" to "zz") }, TorrentBackupErrorCode.INVALID_INFO_HASH),
            Case("no hash part", { entry -> entry["infoHash"] = linkedMapOf("v1" to null, "v2" to null) }, TorrentBackupErrorCode.INVALID_INFO_HASH),
            Case("unknown field", { entry -> entry["mystery"] = true }, TorrentBackupErrorCode.MALFORMED_ENTRY),
            Case("bad priority", { entry ->
                @Suppress("UNCHECKED_CAST")
                val files = (entry["files"] as List<*>).toMutableList()
                val first = jsonObject(files[0])
                first["priority"] = "ULTRA"
                files[0] = first
                entry["files"] = files
            }, TorrentBackupErrorCode.INVALID_FIELD),
            Case("path traversal", { entry ->
                @Suppress("UNCHECKED_CAST")
                val files = (entry["files"] as List<*>).toMutableList()
                val first = jsonObject(files[0])
                first["path"] = "../escape.bin"
                files[0] = first
                entry["files"] = files
            }, TorrentBackupErrorCode.INVALID_FIELD),
            Case("negative file index", { entry ->
                @Suppress("UNCHECKED_CAST")
                val files = (entry["files"] as List<*>).toMutableList()
                val first = jsonObject(files[0])
                first["index"] = -1L
                files[0] = first
                entry["files"] = files
            }, TorrentBackupErrorCode.INVALID_FIELD),
            Case("invalid boundary policy", { entry ->
                val policy = jsonObject(entry["policy"])
                val boundary = jsonObject(policy["boundaryPriority"])
                boundary["priority"] = "SKIP"
                policy["boundaryPriority"] = boundary
                entry["policy"] = policy
            }, TorrentBackupErrorCode.INVALID_POLICY),
            Case("auto-save enabled without folder", { entry ->
                val policy = jsonObject(entry["policy"])
                val autoSave = jsonObject(policy["autoSave"])
                autoSave["enabled"] = true
                autoSave["folderUri"] = null
                policy["autoSave"] = autoSave
                entry["policy"] = policy
            }, TorrentBackupErrorCode.INVALID_POLICY),
            Case("unsupported torrent encoding", { entry ->
                val file = jsonObject(entry["torrentFile"])
                file["encoding"] = "hex"
                entry["torrentFile"] = file
            }, TorrentBackupErrorCode.MALFORMED_ENTRY),
        )

        for (case in cases) {
            val root = jsonRoot(exported)
            val entries = jsonEntries(root)
            val badIndex = entries.indexOfFirst { jsonObject(it)["jobId"] == "bad" }
            assertThat(badIndex).isAtLeast(0)
            val bad = jsonObject(entries[badIndex])
            case.mutate(bad)
            entries[badIndex] = bad
            root["entries"] = entries
            val decoded = TorrentBackupAdapter.decode(jsonRebuild(root))
            assertThat(decoded.rejectedEntries).hasSize(1)
            assertThat(decoded.rejectedEntries.single().entryIndex).isEqualTo(badIndex)
            assertThat(decoded.rejectedEntries.single().code).isEqualTo(case.expected)
            assertThat(decoded.entries).hasSize(1)
            assertThat(decoded.entries.single().state.id).isEqualTo("good")

            val plan = TorrentBackupAdapter.planRestore(decoded, existingJobs = emptyList())
            assertThat(plan.totalCount).isEqualTo(2)
            assertThat(plan.importedCount).isEqualTo(1)
            assertThat(plan.rejectedCount).isEqualTo(1)
            assertThat(plan.isFullSuccess).isFalse()
            val rejectedItem = plan.items.single { it.outcome == TorrentBackupItemOutcome.REJECTED }
            assertThat(rejectedItem.reason).isEqualTo(case.expected)

            val repository = FakeTorrentJobRepository()
            val result = TorrentBackupAdapter.restore(decoded, repository)
            assertThat(result.applied).isTrue()
            assertThat(result.isFullSuccess).isFalse()
            assertThat(repository.getAll().map { it.id }).containsExactly("good")
        }

        // Metadata-less entry (no `.torrent` block) is a valid metadata-only import.
        val root = jsonRoot(exported)
        val entries = jsonEntries(root)
        val badIndex = entries.indexOfFirst { jsonObject(it)["jobId"] == "bad" }
        val noTorrent = jsonObject(entries[badIndex])
        noTorrent["torrentFile"] = null
        entries[badIndex] = noTorrent
        root["entries"] = entries
        val decoded = TorrentBackupAdapter.decode(jsonRebuild(root))
        assertThat(decoded.rejectedEntries).isEmpty()
        val plan = TorrentBackupAdapter.planRestore(decoded, existingJobs = emptyList())
        assertThat(plan.importedCount).isEqualTo(2)
        assertThat(plan.imports.count { it.torrentBytes == null }).isEqualTo(1)
        assertThat(plan.imports.single { it.torrentBytes == null }.state.id).isEqualTo("bad")
    }

    // ------------------------------------------------------------ torrent bytes / metadata

    @Test
    fun restore_rejectsInfoHashMismatchAndMetadataTampering() {
        val torrent = TorrentBackupFixtures.v1SingleFile(name = "real.bin", length = 1_000_000L, pieceCount = 4)
        val otherTorrent = TorrentBackupFixtures.v1SingleFile(name = "other.bin", length = 2_000_000L, pieceCount = 8)
        val state = TorrentBackupFixtures.jobState(torrent, id = "job")
        val payload = TorrentBackupAdapter.export(
            listOf(TorrentBackupSource(state, TorrentJobPolicy.DEFAULT, torrent)),
            TorrentBackupFixtures.CLOCK,
        )
        val entry = payload.entries.single()
        val otherHash = TorrentBackupFixtures.infoHashOf(otherTorrent)

        // Entry claims another job's info hash but carries this torrent's bytes.
        val wrongHashPayload = payload.copy(entries = listOf(entry.copy(state = state.copy(infoHash = otherHash))))
        assertRejected(wrongHashPayload, TorrentBackupErrorCode.INFO_HASH_MISMATCH)

        // JSON path: hostile backup rewritten with a different info hash.
        val root = jsonRoot(payload.toJsonString())
        val entries = jsonEntries(root)
        val hostile = jsonObject(entries[0])
        hostile["infoHash"] = linkedMapOf("v1" to otherHash.v1, "v2" to null)
        entries[0] = hostile
        root["entries"] = entries
        val hostilePayload = TorrentBackupAdapter.decode(jsonRebuild(root))
        val hostilePlan = TorrentBackupAdapter.planRestore(hostilePayload, existingJobs = emptyList())
        assertThat(hostilePlan.rejectedCount).isEqualTo(1)
        assertThat(hostilePlan.items.single().reason).isEqualTo(TorrentBackupErrorCode.INFO_HASH_MISMATCH)
        assertThat(hostilePlan.imports).isEmpty()

        // Inflated file size in the payload (does not match decoded metainfo).
        val inflatedFile = state.files.single().copy(sizeBytes = state.files.single().sizeBytes + 1L)
        val inflated = state.copy(
            files = listOf(inflatedFile),
            totalBytes = inflatedFile.sizeBytes,
        )
        assertRejected(payload.copy(entries = listOf(entry.copy(state = inflated))), TorrentBackupErrorCode.TORRENT_METADATA_MISMATCH)

        // Inflated total size beyond the torrent's real length.
        val inflatedTotal = state.copy(totalBytes = state.totalBytes + 1L)
        assertRejected(payload.copy(entries = listOf(entry.copy(state = inflatedTotal))), TorrentBackupErrorCode.TORRENT_METADATA_MISMATCH)

        // Piece geometry tampering.
        val badPieces = state.copy(pieceCount = state.pieceCount + 1)
        assertRejected(payload.copy(entries = listOf(entry.copy(state = badPieces))), TorrentBackupErrorCode.TORRENT_METADATA_MISMATCH)
        val badPieceSize = state.copy(pieceSizeBytes = state.pieceSizeBytes * 2L)
        assertRejected(payload.copy(entries = listOf(entry.copy(state = badPieceSize))), TorrentBackupErrorCode.TORRENT_METADATA_MISMATCH)
    }

    @Test
    fun restore_rejectsOversizedTruncatedAndCorruptTorrentBytes() {
        val torrent = TorrentBackupFixtures.v1MultiFile()
        val state = TorrentBackupFixtures.jobState(torrent, id = "job")
        val payload = TorrentBackupAdapter.export(
            listOf(TorrentBackupSource(state, TorrentJobPolicy.DEFAULT, torrent)),
            TorrentBackupFixtures.CLOCK,
        )
        val entry = payload.entries.single()

        // Declared size above the limit: rejected while decoding JSON.
        val root = jsonRoot(payload.toJsonString())
        val entries = jsonEntries(root)
        val oversized = jsonObject(entries[0])
        val torrentFile = jsonObject(oversized["torrentFile"])
        torrentFile["sizeBytes"] = TorrentBackupFormat.MAX_TORRENT_FILE_BYTES + 1L
        oversized["torrentFile"] = torrentFile
        entries[0] = oversized
        root["entries"] = entries
        val oversizedDecoded = TorrentBackupAdapter.decode(jsonRebuild(root))
        assertThat(oversizedDecoded.entries).isEmpty()
        assertThat(oversizedDecoded.rejectedEntries.single().code).isEqualTo(TorrentBackupErrorCode.TORRENT_TOO_LARGE)

        // Oversized declared size on a typed payload.
        assertRejected(
            payload.copy(entries = listOf(entry.copy(torrentFileSizeBytes = TorrentBackupFormat.MAX_TORRENT_FILE_BYTES + 1L))),
            TorrentBackupErrorCode.TORRENT_TOO_LARGE,
        )

        // Invalid base64.
        assertRejected(
            payload.copy(entries = listOf(entry.copy(torrentFileBase64 = "%%%% not base64 %%%%"))),
            TorrentBackupErrorCode.INVALID_TORRENT_BASE64,
        )

        // Declared size does not match the encoded bytes.
        assertRejected(
            payload.copy(entries = listOf(entry.copy(torrentFileSizeBytes = entry.torrentFileSizeBytes!! + 1L))),
            TorrentBackupErrorCode.TORRENT_SIZE_MISMATCH,
        )

        // Declared content hash does not match the bytes.
        assertRejected(
            payload.copy(entries = listOf(entry.copy(torrentFileSha256 = sha256Hex(byteArrayOf(1, 2, 3))))),
            TorrentBackupErrorCode.TORRENT_HASH_MISMATCH,
        )

        // Truncated torrent with self-consistent size and SHA-256: bencode decoding must fail.
        val truncated = torrent.copyOf(torrent.size / 2)
        val truncatedEntry = entry.copy(
            torrentFileBase64 = Base64.getEncoder().encodeToString(truncated),
            torrentFileSizeBytes = truncated.size.toLong(),
            torrentFileSha256 = sha256Hex(truncated),
        )
        assertRejected(payload.copy(entries = listOf(truncatedEntry)), TorrentBackupErrorCode.TORRENT_DECODE_FAILED)

        // Empty torrent bytes with self-consistent size and SHA-256.
        val emptyEntry = entry.copy(
            torrentFileBase64 = "",
            torrentFileSizeBytes = 0L,
            torrentFileSha256 = sha256Hex(ByteArray(0)),
        )
        assertRejected(payload.copy(entries = listOf(emptyEntry)), TorrentBackupErrorCode.TORRENT_DECODE_FAILED)

        // Trailing garbage after a valid bencode document.
        val trailing = torrent + "garbage".toByteArray(Charsets.US_ASCII)
        val trailingEntry = entry.copy(
            torrentFileBase64 = Base64.getEncoder().encodeToString(trailing),
            torrentFileSizeBytes = trailing.size.toLong(),
            torrentFileSha256 = sha256Hex(trailing),
        )
        assertRejected(payload.copy(entries = listOf(trailingEntry)), TorrentBackupErrorCode.TORRENT_DECODE_FAILED)

        // Export refuses mismatched or corrupt `.torrent` bytes up front.
        val otherTorrent = TorrentBackupFixtures.v1SingleFile(name = "different.bin")
        assertCode(TorrentBackupErrorCode.INFO_HASH_MISMATCH) {
            TorrentBackupAdapter.export(
                listOf(TorrentBackupSource(state, TorrentJobPolicy.DEFAULT, otherTorrent)),
                TorrentBackupFixtures.CLOCK,
            )
        }
        assertCode(TorrentBackupErrorCode.TORRENT_DECODE_FAILED) {
            TorrentBackupAdapter.export(
                listOf(TorrentBackupSource(state, TorrentJobPolicy.DEFAULT, truncated)),
                TorrentBackupFixtures.CLOCK,
            )
        }
    }

    // ------------------------------------------------------------ overlap / merge modes

    @Test
    fun restore_handlesHybridV1V2OverlapInEveryMergeMode(): Unit = runBlocking {
        val hybridTorrent = TorrentBackupFixtures.hybridMultiFile()
        val hybridState = TorrentBackupFixtures.jobState(
            torrent = hybridTorrent,
            id = "hybrid-job",
            displayName = "Hybrid",
        )
        val hybridMeta = TorrentMetainfoDecoder.decode(hybridTorrent)
        val hybridHash = hybridMeta.infoHash
        assertThat(hybridHash.isHybrid).isTrue()

        val payload = TorrentBackupAdapter.export(
            listOf(TorrentBackupSource(hybridState, TorrentBackupFixtures.customPolicy(), hybridTorrent)),
            TorrentBackupFixtures.CLOCK,
        )

        // Existing v1-only job shares the hybrid's v1 hash.
        val v1OnlyHash = TorrentInfoHash(v1 = hybridHash.v1)
        val existingV1 = TorrentJobState(
            id = "existing-v1",
            infoHash = v1OnlyHash,
            displayName = "Existing v1",
            status = TorrentJobStatus.COMPLETED,
        )
        // Existing v2-only job shares the hybrid's v2 hash.
        val v2OnlyHash = TorrentInfoHash(v2 = hybridHash.v2)
        val existingV2 = TorrentJobState(
            id = "existing-v2",
            infoHash = v2OnlyHash,
            displayName = "Existing v2",
            status = TorrentJobStatus.PAUSED,
        )

        // SKIP_EXISTING: overlap is skipped; existing job untouched.
        run {
            val repository = FakeTorrentJobRepository(listOf(existingV1 to TorrentJobPolicy.DEFAULT))
            val result = TorrentBackupAdapter.restore(payload, repository, TorrentBackupMergeMode.SKIP_EXISTING)
            assertThat(result.applied).isTrue()
            assertThat(result.plan.alreadyExistingCount).isEqualTo(1)
            assertThat(result.plan.importedCount).isEqualTo(0)
            assertThat(result.isFullSuccess).isFalse()
            assertThat(result.plan.items.single().reason).isEqualTo(TorrentBackupErrorCode.ALREADY_EXISTS)
            assertThat(repository.getAll()).containsExactly(existingV1)
            assertThat(repository.deleteCalls).isEmpty()
        }
        run {
            val repository = FakeTorrentJobRepository(listOf(existingV2 to TorrentJobPolicy.DEFAULT))
            val result = TorrentBackupAdapter.restore(payload, repository, TorrentBackupMergeMode.SKIP_EXISTING)
            assertThat(result.plan.alreadyExistingCount).isEqualTo(1)
            assertThat(repository.getAll()).containsExactly(existingV2)
        }

        // FAIL_ON_CONFLICT: typed conflict, nothing written at all.
        run {
            val repository = FakeTorrentJobRepository(listOf(existingV1 to TorrentJobPolicy.DEFAULT))
            val result = TorrentBackupAdapter.restore(payload, repository, TorrentBackupMergeMode.FAIL_ON_CONFLICT)
            assertThat(result.applied).isFalse()
            assertThat(result.plan.isApplicable).isFalse()
            assertThat(result.plan.hasConflicts).isTrue()
            assertThat(result.plan.conflictCount).isEqualTo(1)
            assertThat(result.plan.importedCount).isEqualTo(0)
            assertThat(result.plan.items.single().outcome).isEqualTo(TorrentBackupItemOutcome.CONFLICT_EXISTING)
            assertThat(result.plan.items.single().reason).isEqualTo(TorrentBackupErrorCode.CONFLICT_EXISTING)
            assertThat(result.isFullSuccess).isFalse()
            assertThat(repository.getAll()).containsExactly(existingV1)
            assertThat(repository.deleteCalls).isEmpty()
        }

        // REPLACE_EXISTING: deletes the overlapping v1-only and v2-only jobs, upserts the hybrid.
        run {
            val repository = FakeTorrentJobRepository(
                listOf(
                    existingV1 to TorrentJobPolicy.DEFAULT,
                    existingV2 to TorrentJobPolicy.DEFAULT,
                ),
            )
            val result = TorrentBackupAdapter.restore(payload, repository, TorrentBackupMergeMode.REPLACE_EXISTING)
            assertThat(result.applied).isTrue()
            assertThat(result.plan.replacedCount).isEqualTo(1)
            assertThat(result.plan.importedCount).isEqualTo(1)
            assertThat(result.plan.items.single().replacesExisting)
                .containsExactly(v1OnlyHash, v2OnlyHash)
            assertThat(repository.deleteCalls).containsExactly(v1OnlyHash.canonicalKey, v2OnlyHash.canonicalKey)
            assertThat(repository.getAll()).containsExactly(hybridState)
            assertThat(repository.getPolicy(hybridHash)).isEqualTo(TorrentBackupFixtures.customPolicy())
        }

        // Reverse direction: existing hybrid job, incoming v1-only entry sharing the v1 hash,
        // then a v2-only entry sharing the v2 hash. Both must be recognised as duplicates.
        val v1OnHybrid = TorrentJobState(
            id = "v1-on-hybrid",
            infoHash = v1OnlyHash,
            displayName = "v1 on hybrid",
            status = TorrentJobStatus.COMPLETED,
            totalBytes = hybridState.totalBytes,
            pieceCount = hybridState.pieceCount,
            pieceSizeBytes = hybridState.pieceSizeBytes,
            files = hybridState.files,
        )
        val hybridEntry = payload.entries.single()
        val incomingV1Payload = payload.copy(entries = listOf(hybridEntry.copy(state = v1OnHybrid)))
        val existingHybridRepo = FakeTorrentJobRepository(listOf(hybridState to TorrentJobPolicy.DEFAULT))
        val skipV1 = TorrentBackupAdapter.restore(incomingV1Payload, existingHybridRepo, TorrentBackupMergeMode.SKIP_EXISTING)
        assertThat(skipV1.plan.alreadyExistingCount).isEqualTo(1)
        assertThat(skipV1.plan.importedCount).isEqualTo(0)
        assertThat(existingHybridRepo.getAll()).containsExactly(hybridState)

        val v2OnHybrid = v1OnHybrid.copy(id = "v2-on-hybrid", infoHash = v2OnlyHash)
        val v2Payload = payload.copy(entries = listOf(hybridEntry.copy(state = v2OnHybrid)))
        val v2Repo = FakeTorrentJobRepository(listOf(hybridState to TorrentJobPolicy.DEFAULT))
        val skipV2 = TorrentBackupAdapter.restore(v2Payload, v2Repo, TorrentBackupMergeMode.SKIP_EXISTING)
        assertThat(skipV2.plan.alreadyExistingCount).isEqualTo(1)
        assertThat(skipV2.plan.importedCount).isEqualTo(0)

        // A job with no overlapping hash is imported normally.
        val unrelatedTorrent = TorrentBackupFixtures.v1SingleFile(name = "unrelated.bin")
        val unrelatedState = TorrentBackupFixtures.jobState(unrelatedTorrent, id = "unrelated")
        val unrelatedPayload = TorrentBackupAdapter.export(
            listOf(TorrentBackupSource(unrelatedState, TorrentJobPolicy.DEFAULT, unrelatedTorrent)),
            TorrentBackupFixtures.CLOCK,
        )
        val unrelatedRepo = FakeTorrentJobRepository(listOf(hybridState to TorrentJobPolicy.DEFAULT))
        val unrelatedResult = TorrentBackupAdapter.restore(unrelatedPayload, unrelatedRepo, TorrentBackupMergeMode.SKIP_EXISTING)
        assertThat(unrelatedResult.plan.importedCount).isEqualTo(1)
        assertThat(unrelatedResult.isFullSuccess).isTrue()
        assertThat(unrelatedRepo.getAll()).containsExactly(hybridState, unrelatedState)
    }

    @Test
    fun restore_skipsEntryDuplicatingEarlierEntryInSameBackup() {
        val hybridTorrent = TorrentBackupFixtures.hybridMultiFile()
        val hybridState = TorrentBackupFixtures.jobState(hybridTorrent, id = "hybrid", displayName = "Hybrid")
        val hybridHash = TorrentBackupFixtures.infoHashOf(hybridTorrent)
        val v1State = hybridState.copy(
            id = "hybrid-v1",
            infoHash = TorrentInfoHash(v1 = hybridHash.v1),
        )
        // Export refuses overlapping sources, so a hand-edited/corrupt backup carrying a
        // duplicate entry is modelled by duplicating an exported entry.
        val exported = TorrentBackupAdapter.export(
            listOf(TorrentBackupSource(hybridState, TorrentJobPolicy.DEFAULT, hybridTorrent)),
            TorrentBackupFixtures.CLOCK,
        )
        val hybridEntry = exported.entries.single()
        val payload = exported.copy(
            entries = listOf(hybridEntry, hybridEntry.copy(state = v1State, policy = TorrentJobPolicy.DEFAULT)),
        )
        assertThat(payload.entries).hasSize(2)
        val plan = TorrentBackupAdapter.planRestore(payload, existingJobs = emptyList())
        assertThat(plan.totalCount).isEqualTo(2)
        assertThat(plan.importedCount).isEqualTo(1)
        assertThat(plan.duplicateInBackupCount).isEqualTo(1)
        assertThat(plan.skippedCount).isEqualTo(1)
        assertThat(plan.items.map { it.outcome }).containsExactly(
            TorrentBackupItemOutcome.IMPORTED,
            TorrentBackupItemOutcome.SKIPPED_DUPLICATE_IN_BACKUP,
        ).inOrder()
        assertThat(plan.items[1].reason).isEqualTo(TorrentBackupErrorCode.DUPLICATE_IN_BACKUP)
    }

    @Test
    fun restore_intoNonEmptyRepository_addsNewJobsAndPreservesExistingOnes(): Unit = runBlocking {
        val existingTorrent = TorrentBackupFixtures.v1SingleFile(name = "existing.bin", length = 50_000L, pieceCount = 1)
        val existingState = TorrentBackupFixtures.jobState(
            existingTorrent,
            id = "existing",
            displayName = "Existing",
            status = TorrentJobStatus.COMPLETED,
        )
        val existingPolicy = TorrentBackupFixtures.customPolicy()
        val repository = FakeTorrentJobRepository(listOf(existingState to existingPolicy))

        val newTorrentA = TorrentBackupFixtures.v1SingleFile(name = "new-a.bin", length = 400_000L, pieceCount = 2)
        val newTorrentB = TorrentBackupFixtures.v2SingleFile(name = "new-b.bin", length = 700_000L)
        val stateA = TorrentBackupFixtures.jobState(newTorrentA, id = "new-a", displayName = "New A")
        val stateB = TorrentBackupFixtures.jobState(newTorrentB, id = "new-b", displayName = "New B")
        val payload = TorrentBackupAdapter.export(
            listOf(
                TorrentBackupSource(stateA, TorrentBackupFixtures.customPolicy(), newTorrentA),
                TorrentBackupSource(stateB, TorrentJobPolicy.DEFAULT, newTorrentB),
            ),
            TorrentBackupFixtures.CLOCK,
        )

        val result = TorrentBackupAdapter.restore(payload, repository, TorrentBackupMergeMode.SKIP_EXISTING)
        assertThat(result.applied).isTrue()
        assertThat(result.isFullSuccess).isTrue()
        assertThat(result.plan.importedCount).isEqualTo(2)
        assertThat(repository.getAll()).containsExactly(existingState, stateA, stateB)
        assertThat(repository.getPolicy(existingState.infoHash)).isEqualTo(existingPolicy)
        assertThat(repository.deleteCalls).isEmpty()

        // Re-importing the same backup now skips everything.
        val second = TorrentBackupAdapter.restoreFromJson(payload.toJsonString(), repository)
        assertThat(second.applied).isTrue()
        assertThat(second.plan.importedCount).isEqualTo(0)
        assertThat(second.plan.alreadyExistingCount).isEqualTo(2)
        assertThat(second.isFullSuccess).isFalse()
        assertThat(repository.getAll()).containsExactly(existingState, stateA, stateB)
    }

    // ------------------------------------------------------------ secret hygiene

    @Test
    fun errorsAndToString_neverLeakTrackerUrlsOrTorrentBytes() {
        val secretUrl = "https://tracker.example/announce?passkey=SUPERSECRETPASSKEY"
        val secretToken = "SUPERSECRETPASSKEY"
        val torrent = TorrentBackupFixtures.v1SingleFile(name = "secret.bin")
        val state = TorrentBackupFixtures.jobState(
            torrent,
            id = "secret-job",
            displayName = "Secret",
            trackers = listOf(
                com.hyperdm.downloads.torrent.TrackerConfig(secretUrl, tier = 0, enabled = true),
            ),
        )
        val payload = TorrentBackupAdapter.export(
            listOf(TorrentBackupSource(state, TorrentJobPolicy.DEFAULT, torrent)),
            TorrentBackupFixtures.CLOCK,
        )
        val base64Head = payload.entries.single().torrentFileBase64!!.take(32)

        // Payload, entry, source and import toString never echo trackers or torrent bytes.
        assertThat(payload.toString()).doesNotContain(secretToken)
        assertThat(payload.toString()).doesNotContain("tracker.example")
        assertThat(payload.toString()).doesNotContain(base64Head)
        assertThat(payload.entries.single().toString()).doesNotContain(secretToken)
        assertThat(payload.entries.single().toString()).doesNotContain(base64Head)
        assertThat(TorrentBackupSource(state, TorrentJobPolicy.DEFAULT, torrent).toString()).doesNotContain(secretToken)
        assertThat(TorrentBackupSource(state, TorrentJobPolicy.DEFAULT, torrent).toString()).doesNotContain(base64Head)

        // Hostile tracker URL with credentials/unsupported scheme is rejected without echoing it.
        val badUrl = "ftp://user:SUPERSECRETPASSKEY@tracker.example/announce"
        val root = jsonRoot(payload.toJsonString())
        val entries = jsonEntries(root)
        val entry = jsonObject(entries[0])
        @Suppress("UNCHECKED_CAST")
        val trackers = (entry["trackers"] as List<*>).toMutableList()
        val tracker = jsonObject(trackers[0])
        tracker["url"] = badUrl
        trackers[0] = tracker
        entry["trackers"] = trackers
        entries[0] = entry
        root["entries"] = entries
        val decoded = TorrentBackupAdapter.decode(jsonRebuild(root))
        val rejected = decoded.rejectedEntries.single()
        assertThat(rejected.code).isEqualTo(TorrentBackupErrorCode.INVALID_FIELD)
        assertThat(rejected.detail).doesNotContain(secretToken)
        assertThat(rejected.detail).doesNotContain("tracker.example")
        assertThat(rejected.toString()).doesNotContain(secretToken)
        assertThat(decoded.toString()).doesNotContain(secretToken)

        // Untrimmed tracker URL is rejected with a fixed message.
        val root2 = jsonRoot(payload.toJsonString())
        val entries2 = jsonEntries(root2)
        val entry2 = jsonObject(entries2[0])
        @Suppress("UNCHECKED_CAST")
        val trackers2 = (entry2["trackers"] as List<*>).toMutableList()
        val tracker2 = jsonObject(trackers2[0])
        tracker2["url"] = " udp://tracker.example:6969/announce?passkey=SUPERSECRETPASSKEY "
        trackers2[0] = tracker2
        entry2["trackers"] = trackers2
        entries2[0] = entry2
        root2["entries"] = entries2
        val rejected2 = TorrentBackupAdapter.decode(jsonRebuild(root2)).rejectedEntries.single()
        assertThat(rejected2.detail).doesNotContain(secretToken)
        assertThat(rejected2.detail).doesNotContain("tracker.example")

        // Rejection of tampered torrent bytes never echoes base64 or payload blobs.
        val entryObj = payload.entries.single()
        val truncated = torrent.copyOf(torrent.size / 2)
        val tamperedEntry = entryObj.copy(
            torrentFileBase64 = Base64.getEncoder().encodeToString(truncated),
            torrentFileSizeBytes = truncated.size.toLong(),
            torrentFileSha256 = sha256Hex(truncated),
        )
        val tamperedPayload = payload.copy(entries = listOf(tamperedEntry))
        val plan = TorrentBackupAdapter.planRestore(tamperedPayload, existingJobs = emptyList())
        val planItem = plan.items.single()
        assertThat(planItem.reason).isEqualTo(TorrentBackupErrorCode.TORRENT_DECODE_FAILED)
        assertThat(planItem.toString()).doesNotContain(secretToken)
        assertThat(planItem.toString()).doesNotContain(base64Head)
        assertThat(planItem.detail ?: "").doesNotContain(base64Head)
        assertThat(plan.toString()).doesNotContain(base64Head)
        assertThat(plan.toString()).doesNotContain(secretToken)
        assertThat(TorrentBackupRestoreResult(plan, applied = true).toString()).doesNotContain(base64Head)

        // A per-entry malformed entry is rejected per entry (2.18.12) without echoing its URL.
        val badEntryJson = """{"schema":"hyperdm.torrent-backup","formatVersion":1,"exportedAtEpochMs":0,"entries":[{"trackers":[{"url":"$secretUrl"}]}]}"""
        val badEntryDecoded = TorrentBackupAdapter.decode(badEntryJson)
        assertThat(badEntryDecoded.entries).isEmpty()
        val badEntryRejected = badEntryDecoded.rejectedEntries.single()
        assertThat(badEntryRejected.code).isEqualTo(TorrentBackupErrorCode.MALFORMED_ENTRY)
        assertThat(badEntryRejected.toString()).doesNotContain(secretToken)
        assertThat(badEntryRejected.toString()).doesNotContain("tracker.example")
        assertThat(badEntryDecoded.toString()).doesNotContain(secretToken)

        // Typed format exceptions never embed input values.
        val malformedJson = """{"schema":"hyperdm.torrent-backup","entries":[{"trackers":[{"url":"$secretUrl"}]}]"""
        val exception = runCatching { TorrentBackupAdapter.decode(malformedJson) }.exceptionOrNull()
        assertThat(exception).isInstanceOf(TorrentBackupFormatException::class.java)
        exception as TorrentBackupFormatException
        assertThat(exception.code).isEqualTo(TorrentBackupErrorCode.MALFORMED_JSON)
        assertThat(exception.toString()).doesNotContain(secretToken)
        assertThat(exception.message ?: "").doesNotContain(secretToken)
        assertThat(exception.toString()).doesNotContain(base64Head)

        val oversized = runCatching {
            TorrentBackupAdapter.decode("{\"schema\":\"hyperdm.torrent-backup\",\"formatVersion\":999,\"exportedAtEpochMs\":0,\"entries\":[]}")
        }.exceptionOrNull() as TorrentBackupFormatException
        assertThat(oversized.code).isEqualTo(TorrentBackupErrorCode.UNSUPPORTED_VERSION)
        assertThat(oversized.toString()).doesNotContain(secretToken)
    }

    // ------------------------------------------------------------ helpers

    private fun assertCode(code: TorrentBackupErrorCode, block: () -> Unit) {
        val failure = runCatching(block).exceptionOrNull()
        assertThat(failure).isInstanceOf(TorrentBackupFormatException::class.java)
        assertThat((failure as TorrentBackupFormatException).code).isEqualTo(code)
    }

    private fun assertRejected(payload: TorrentBackupPayload, code: TorrentBackupErrorCode) {
        val plan = TorrentBackupAdapter.planRestore(payload, existingJobs = emptyList())
        assertThat(plan.importedCount).isEqualTo(0)
        assertThat(plan.rejectedCount).isEqualTo(payload.entries.size)
        assertThat(plan.imports).isEmpty()
        assertThat(plan.items.map { it.reason }).contains(code)
        assertThat(plan.isFullSuccess).isFalse()
    }
}
