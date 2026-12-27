package com.hyperdm.downloads.torrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for the piece/file priority policy (2.10.4, 2.10.5, 2.10.6, 2.10.12).
 * No engine library, no device, no I/O.
 */
class TorrentPiecePolicyTest {

    private val v1 = "0123456789abcdef0123456789abcdef01234567"

    private fun file(
        index: Int,
        sizeBytes: Long,
        priority: TorrentPriority = TorrentPriority.NORMAL,
    ) = TorrentFileEntry(
        index = index,
        path = "dir/file$index.bin",
        sizeBytes = sizeBytes,
        priority = priority,
    )

    @Test
    fun defaultBoundaryPolicyPrioritisesFirstAndLastPieceOnly() {
        val plan = TorrentPiecePolicy.plan(
            files = listOf(file(0, 1_000L)),
            pieceCount = 10,
            pieceSizeBytes = 100L,
        )

        assertEquals(10, plan.pieceCount)
        assertEquals(TorrentPriority.MAXIMUM, plan.priorityOf(0))
        assertEquals(TorrentPriority.MAXIMUM, plan.priorityOf(9))
        for (piece in 1..8) {
            assertEquals(TorrentPriority.NORMAL, plan.priorityOf(piece))
        }
        assertEquals(setOf(0, 9), plan.boundaryPieceIndices)
        assertEquals(10, plan.selectedPieceCount)
        assertFalse(plan.sequential)
    }

    @Test
    fun boundaryPieceCountRaisesLeadingAndTrailingPieces() {
        val plan = TorrentPiecePolicy.plan(
            files = listOf(file(0, 1_000L)),
            pieceCount = 10,
            pieceSizeBytes = 100L,
            boundary = TorrentBoundaryPriorityPolicy(boundaryPieceCount = 2),
        )

        assertEquals(setOf(0, 1, 8, 9), plan.boundaryPieceIndices)
        for (piece in listOf(0, 1, 8, 9)) {
            assertEquals(TorrentPriority.MAXIMUM, plan.priorityOf(piece))
        }
        for (piece in 2..7) {
            assertEquals(TorrentPriority.NORMAL, plan.priorityOf(piece))
        }
    }

    @Test
    fun boundaryPolicyCanTargetOneEndOnlyWithACustomPriority() {
        val firstOnly = TorrentPiecePolicy.plan(
            files = listOf(file(0, 500L)),
            pieceCount = 5,
            pieceSizeBytes = 100L,
            boundary = TorrentBoundaryPriorityPolicy(
                prioritizeFirstPiece = true,
                prioritizeLastPiece = false,
                priority = TorrentPriority.HIGH,
            ),
        )
        assertEquals(setOf(0), firstOnly.boundaryPieceIndices)
        assertEquals(TorrentPriority.HIGH, firstOnly.priorityOf(0))
        for (piece in 1..4) assertEquals(TorrentPriority.NORMAL, firstOnly.priorityOf(piece))

        val lastOnly = TorrentPiecePolicy.plan(
            files = listOf(file(0, 500L)),
            pieceCount = 5,
            pieceSizeBytes = 100L,
            boundary = TorrentBoundaryPriorityPolicy(
                prioritizeFirstPiece = false,
                prioritizeLastPiece = true,
            ),
        )
        assertEquals(setOf(4), lastOnly.boundaryPieceIndices)
        assertEquals(TorrentPriority.MAXIMUM, lastOnly.priorityOf(4))
        assertEquals(TorrentPriority.NORMAL, lastOnly.priorityOf(0))
    }

    @Test
    fun disabledBoundaryPolicyLeavesEverySelectedPieceAtItsFilePriority() {
        val plan = TorrentPiecePolicy.plan(
            files = listOf(file(0, 300L, TorrentPriority.HIGH)),
            pieceCount = 3,
            pieceSizeBytes = 100L,
            boundary = TorrentBoundaryPriorityPolicy(
                prioritizeFirstPiece = false,
                prioritizeLastPiece = false,
            ),
        )

        assertTrue(plan.boundaryPieceIndices.isEmpty())
        assertEquals(
            listOf(TorrentPriority.HIGH, TorrentPriority.HIGH, TorrentPriority.HIGH),
            plan.piecePriorities,
        )
    }

    @Test
    fun boundaryTargetOnSkippedFileIsNotResurrected() {
        val files = listOf(
            file(0, 600L, TorrentPriority.NORMAL),
            file(1, 400L, TorrentPriority.SKIP),
        )
        val plan = TorrentPiecePolicy.plan(
            files = files,
            pieceCount = 5,
            pieceSizeBytes = 200L,
        )

        assertEquals(TorrentPriority.MAXIMUM, plan.priorityOf(0))
        assertEquals(TorrentPriority.NORMAL, plan.priorityOf(1))
        assertEquals(TorrentPriority.NORMAL, plan.priorityOf(2))
        assertEquals(TorrentPriority.SKIP, plan.priorityOf(3))
        assertEquals(TorrentPriority.SKIP, plan.priorityOf(4))
        assertEquals(setOf(0), plan.boundaryPieceIndices)
        assertEquals(3, plan.selectedPieceCount)
    }

    @Test
    fun pieceSharedBySkippedAndSelectedFileFollowsTheSelectedFile() {
        val files = listOf(
            file(0, 500L, TorrentPriority.SKIP),
            file(1, 500L, TorrentPriority.HIGH),
        )
        val plan = TorrentPiecePolicy.plan(
            files = files,
            pieceCount = 5,
            pieceSizeBytes = 200L,
        )

        assertEquals(TorrentPriority.SKIP, plan.priorityOf(0))
        assertEquals(TorrentPriority.SKIP, plan.priorityOf(1))
        assertEquals(TorrentPriority.HIGH, plan.priorityOf(2))
        assertEquals(TorrentPriority.HIGH, plan.priorityOf(3))
        assertEquals(TorrentPriority.MAXIMUM, plan.priorityOf(4))
        assertEquals(setOf(4), plan.boundaryPieceIndices)
    }

    @Test
    fun zeroByteFileContributesNoPieces() {
        val files = listOf(
            file(0, 0L, TorrentPriority.MAXIMUM),
            file(1, 300L, TorrentPriority.LOW),
        )
        val plan = TorrentPiecePolicy.plan(
            files = files,
            pieceCount = 3,
            pieceSizeBytes = 100L,
        )

        assertEquals(3, plan.pieceCount)
        assertEquals(TorrentPriority.MAXIMUM, plan.priorityOf(0))
        assertEquals(TorrentPriority.LOW, plan.priorityOf(1))
        assertEquals(TorrentPriority.MAXIMUM, plan.priorityOf(2))
        assertEquals(setOf(0, 2), plan.boundaryPieceIndices)
    }

    @Test
    fun allFilesSkippedKeepsEveryPieceSkippedEvenAtBoundaries() {
        val files = listOf(
            file(0, 500L, TorrentPriority.SKIP),
            file(1, 500L, TorrentPriority.SKIP),
        )
        val plan = TorrentPiecePolicy.plan(
            files = files,
            pieceCount = 5,
            pieceSizeBytes = 100L,
        )

        assertTrue(plan.piecePriorities.all { it == TorrentPriority.SKIP })
        assertTrue(plan.boundaryPieceIndices.isEmpty())
        assertEquals(0, plan.selectedPieceCount)
    }

    @Test
    fun weakerBoundaryPriorityNeverDowngradesAFilePriority() {
        val plan = TorrentPiecePolicy.plan(
            files = listOf(file(0, 400L, TorrentPriority.MAXIMUM)),
            pieceCount = 4,
            pieceSizeBytes = 100L,
            boundary = TorrentBoundaryPriorityPolicy(priority = TorrentPriority.LOW),
        )

        assertEquals(listOf(TorrentPriority.MAXIMUM, TorrentPriority.MAXIMUM,
            TorrentPriority.MAXIMUM, TorrentPriority.MAXIMUM), plan.piecePriorities)
        assertEquals(setOf(0, 3), plan.boundaryPieceIndices)
    }

    @Test
    fun sequentialModeIsCarriedIntoThePlanWithoutChangingPriorities() {
        val files = listOf(file(0, 1_000L))
        val parallel = TorrentPiecePolicy.plan(files, pieceCount = 10, pieceSizeBytes = 100L)
        val sequential = TorrentPiecePolicy.plan(
            files = files,
            pieceCount = 10,
            pieceSizeBytes = 100L,
            sequential = true,
        )

        assertFalse(parallel.sequential)
        assertTrue(sequential.sequential)
        assertEquals(parallel.piecePriorities, sequential.piecePriorities)
        assertEquals(parallel.boundaryPieceIndices, sequential.boundaryPieceIndices)
    }

    @Test
    fun engineReportedOffsetsLeaveUncoveredGapsSkipped() {
        val files = listOf(file(0, 300L), file(1, 200L))
        val plan = TorrentPiecePolicy.plan(
            files = files,
            pieceCount = 6,
            pieceSizeBytes = 100L,
            offsets = mapOf(0 to 0L, 1 to 400L),
        )

        assertEquals(TorrentPriority.MAXIMUM, plan.priorityOf(0))
        assertEquals(TorrentPriority.NORMAL, plan.priorityOf(1))
        assertEquals(TorrentPriority.NORMAL, plan.priorityOf(2))
        assertEquals(TorrentPriority.SKIP, plan.priorityOf(3))
        assertEquals(TorrentPriority.NORMAL, plan.priorityOf(4))
        assertEquals(TorrentPriority.MAXIMUM, plan.priorityOf(5))
        assertEquals(setOf(0, 5), plan.boundaryPieceIndices)
    }

    @Test
    fun spansUseEngineOffsetsAndFallBackToContiguousPlacement() {
        val files = listOf(file(0, 300L), file(1, 200L))
        val contiguous = TorrentPiecePolicy.contiguousSpans(files.reversed())
        assertEquals(
            listOf(
                TorrentFileSpan(0, 0L, 300L, TorrentPriority.NORMAL),
                TorrentFileSpan(1, 300L, 200L, TorrentPriority.NORMAL),
            ),
            contiguous,
        )

        val withOffsets = TorrentPiecePolicy.spansWithOffsets(files, mapOf(1 to 900L))
        assertEquals(0L, withOffsets[0].startByte)
        assertEquals(900L, withOffsets[1].startByte)
        assertEquals(1_100L, withOffsets[1].endByteExclusive)
    }

    @Test
    fun pieceBeyondTheReportedPieceCountIsIgnored() {
        val files = listOf(file(0, 1_000L))
        val plan = TorrentPiecePolicy.plan(
            files = files,
            pieceCount = 2,
            pieceSizeBytes = 100L,
        )

        assertEquals(2, plan.pieceCount)
        assertEquals(
            listOf(TorrentPriority.MAXIMUM, TorrentPriority.MAXIMUM),
            plan.piecePriorities,
        )
    }

    @Test
    fun emptyTorrentHasNoPiecesAndNoBoundaryTargets() {
        val plan = TorrentPiecePolicy.plan(
            files = emptyList(),
            pieceCount = 0,
            pieceSizeBytes = 0L,
        )

        assertFalse(plan.hasPieces)
        assertTrue(plan.piecePriorities.isEmpty())
        assertTrue(plan.boundaryPieceIndices.isEmpty())
        assertTrue(plan.priorityMap().isEmpty())
    }

    @Test
    fun planIsDeterministicAndExposesAscendingPriorityMap() {
        val files = listOf(
            file(2, 250L, TorrentPriority.LOW),
            file(0, 250L, TorrentPriority.HIGH),
            file(1, 250L, TorrentPriority.NORMAL),
        )
        val first = TorrentPiecePolicy.plan(files, pieceCount = 6, pieceSizeBytes = 125L)
        val second = TorrentPiecePolicy.plan(files.reversed(), pieceCount = 6, pieceSizeBytes = 125L)

        assertEquals(first, second)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), first.priorityMap().keys.toList())
        assertEquals(
            listOf(
                TorrentPriority.MAXIMUM,
                TorrentPriority.HIGH,
                TorrentPriority.NORMAL,
                TorrentPriority.NORMAL,
                TorrentPriority.LOW,
                TorrentPriority.MAXIMUM,
            ),
            first.piecePriorities,
        )
    }

    @Test
    fun planRejectsInconsistentInputs() {
        assertThrows(IllegalArgumentException::class.java) {
            TorrentPiecePolicy.plan(files = listOf(file(0, 10L)), pieceCount = 2, pieceSizeBytes = 0L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TorrentPiecePolicy.plan(files = emptyList(), pieceCount = -1, pieceSizeBytes = 10L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TorrentPiecePlan(
                pieceCount = 2,
                pieceSizeBytes = 10L,
                sequential = false,
                piecePriorities = listOf(TorrentPriority.NORMAL),
                boundaryPieceIndices = emptySet(),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            TorrentPiecePlan(
                pieceCount = 1,
                pieceSizeBytes = 10L,
                sequential = false,
                piecePriorities = listOf(TorrentPriority.NORMAL),
                boundaryPieceIndices = setOf(1),
            )
        }
        val plan = TorrentPiecePolicy.plan(listOf(file(0, 10L)), pieceCount = 1, pieceSizeBytes = 10L)
        assertThrows(IllegalArgumentException::class.java) { plan.priorityOf(1) }
        assertThrows(IllegalArgumentException::class.java) { plan.priorityOf(-1) }
    }

    @Test
    fun validateFilePrioritiesAcceptsKnownIndicesAndRejectsTheRest() {
        val files = listOf(file(0, 10L), file(1, 20L), file(2, 30L))

        assertNull(TorrentPiecePolicy.validateFilePriorities(files, emptyMap()))
        assertNull(
            TorrentPiecePolicy.validateFilePriorities(
                files,
                mapOf(0 to TorrentPriority.SKIP, 2 to TorrentPriority.HIGH),
            ),
        )

        val negative = TorrentPiecePolicy.validateFilePriorities(files, mapOf(-1 to TorrentPriority.HIGH))
        assertEquals(TorrentErrorCode.INVALID_FILE_INDEX, negative?.code)

        val unknown = TorrentPiecePolicy.validateFilePriorities(files, mapOf(3 to TorrentPriority.HIGH))
        assertEquals(TorrentErrorCode.INVALID_FILE_INDEX, unknown?.code)
        assertTrue(unknown?.message?.contains("file") == true)
    }

    @Test
    fun applyFilePrioritiesOnlyTouchesListedIndices() {
        val files = listOf(
            file(0, 10L, TorrentPriority.NORMAL),
            file(1, 20L, TorrentPriority.LOW),
            file(2, 30L, TorrentPriority.NORMAL),
        )
        val applied = TorrentPiecePolicy.applyFilePriorities(
            files,
            mapOf(0 to TorrentPriority.SKIP, 2 to TorrentPriority.MAXIMUM),
        )

        assertEquals(listOf(0, 1, 2), applied.map { it.index })
        assertEquals(TorrentPriority.SKIP, applied[0].priority)
        assertEquals(TorrentPriority.LOW, applied[1].priority)
        assertEquals(TorrentPriority.MAXIMUM, applied[2].priority)
        assertEquals(listOf("dir/file0.bin", "dir/file1.bin", "dir/file2.bin"), applied.map { it.path })
        assertEquals(listOf(false, true, true), applied.map { it.isSelected })
    }

    @Test
    fun orderedPrioritiesAreAscendingByIndex() {
        val ordered = TorrentPiecePolicy.orderedPriorities(
            mapOf(7 to TorrentPriority.HIGH, 0 to TorrentPriority.SKIP, 3 to TorrentPriority.LOW),
        )

        assertEquals(
            listOf(
                0 to TorrentPriority.SKIP,
                3 to TorrentPriority.LOW,
                7 to TorrentPriority.HIGH,
            ),
            ordered,
        )
    }

    @Test
    fun priorityRankFollowsTheDocumentedScale() {
        val ranks = TorrentPriority.values().map { TorrentPiecePolicy.rank(it) }
        assertEquals(listOf(0, 1, 2, 3, 4), ranks)
    }

    @Test
    fun jobQueueOrderIsByAddedAtThenId() {
        val states = listOf(
            job("job-c", addedAt = 200L),
            job("job-b", addedAt = 100L),
            job("job-a", addedAt = 100L),
            job("job-d", addedAt = 300L),
        )

        assertEquals(
            listOf("job-a", "job-b", "job-c", "job-d"),
            TorrentJobOrder.sorted(states).map { it.id },
        )
        assertTrue(TorrentJobOrder.sorted(emptyList()).isEmpty())
    }

    private fun job(id: String, addedAt: Long) = TorrentJobState(
        id = id,
        infoHash = TorrentInfoHash(v1 = v1),
        displayName = "Torrent $id",
        status = TorrentJobStatus.DOWNLOADING,
        addedAt = addedAt,
        updatedAt = addedAt,
    )
}
