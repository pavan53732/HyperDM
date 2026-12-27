package com.hyperdm.downloads.torrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentStateMachineTest {

    @Test
    fun typicalLifecycleTransitionsAreAllowed() {
        val path = listOf(
            TorrentJobStatus.QUEUED,
            TorrentJobStatus.FETCHING_METADATA,
            TorrentJobStatus.CHECKING,
            TorrentJobStatus.DOWNLOADING,
            TorrentJobStatus.COMPLETED,
        )
        for (index in 0 until path.lastIndex) {
            assertTrue("${path[index]} -> ${path[index + 1]}", TorrentStateMachine.canTransition(path[index], path[index + 1]))
        }
        assertTrue(TorrentStateMachine.canTransition(TorrentJobStatus.DOWNLOADING, TorrentJobStatus.PAUSED))
        assertTrue(TorrentStateMachine.canTransition(TorrentJobStatus.PAUSED, TorrentJobStatus.QUEUED))
        assertTrue(TorrentStateMachine.canTransition(TorrentJobStatus.PAUSED, TorrentJobStatus.DOWNLOADING))
        assertTrue(TorrentStateMachine.canTransition(TorrentJobStatus.DOWNLOADING, TorrentJobStatus.FAILED))
        assertTrue(TorrentStateMachine.canTransition(TorrentJobStatus.FAILED, TorrentJobStatus.QUEUED))
        assertTrue(TorrentStateMachine.canTransition(TorrentJobStatus.COMPLETED, TorrentJobStatus.CHECKING))
        assertTrue(TorrentStateMachine.canTransition(TorrentJobStatus.CHECKING, TorrentJobStatus.COMPLETED))
        assertTrue(TorrentStateMachine.canTransition(TorrentJobStatus.QUEUED, TorrentJobStatus.COMPLETED))
    }

    @Test
    fun sameStateRefreshIsAlwaysAllowed() {
        for (status in TorrentJobStatus.values()) {
            assertTrue("$status -> $status", TorrentStateMachine.canTransition(status, status))
        }
    }

    @Test
    fun invalidTransitionsAreRejected() {
        assertFalse(TorrentStateMachine.canTransition(TorrentJobStatus.COMPLETED, TorrentJobStatus.PAUSED))
        assertFalse(TorrentStateMachine.canTransition(TorrentJobStatus.COMPLETED, TorrentJobStatus.FAILED))
        assertFalse(TorrentStateMachine.canTransition(TorrentJobStatus.FAILED, TorrentJobStatus.DOWNLOADING))
        assertFalse(TorrentStateMachine.canTransition(TorrentJobStatus.FAILED, TorrentJobStatus.COMPLETED))
        assertFalse(TorrentStateMachine.canTransition(TorrentJobStatus.PAUSED, TorrentJobStatus.COMPLETED))
        assertFalse(TorrentStateMachine.canTransition(TorrentJobStatus.PAUSED, TorrentJobStatus.FETCHING_METADATA))
        assertFalse(TorrentStateMachine.canTransition(TorrentJobStatus.CHECKING, TorrentJobStatus.FETCHING_METADATA))
        assertFalse(TorrentStateMachine.canTransition(TorrentJobStatus.DOWNLOADING, TorrentJobStatus.QUEUED))
    }

    @Test
    fun activeAndTerminalClassification() {
        val active = setOf(
            TorrentJobStatus.QUEUED,
            TorrentJobStatus.FETCHING_METADATA,
            TorrentJobStatus.CHECKING,
            TorrentJobStatus.DOWNLOADING,
        )
        for (status in TorrentJobStatus.values()) {
            assertEquals("active $status", status in active, TorrentStateMachine.isActive(status))
            assertEquals(
                "terminal $status",
                status == TorrentJobStatus.COMPLETED || status == TorrentJobStatus.FAILED,
                TorrentStateMachine.isTerminal(status),
            )
        }
    }

    @Test
    fun jobStateProgressAndDerivedFields() {
        val files = listOf(
            sampleFile(index = 0, path = "a.mkv", sizeBytes = 600L, downloadedBytes = 300L),
            sampleFile(index = 1, path = "b.srt", sizeBytes = 100L, priority = TorrentPriority.SKIP),
        )
        val state = TorrentJobState(
            id = "job-1",
            infoHash = TorrentInfoHash(v1 = V1_A),
            displayName = "Sample",
            status = TorrentJobStatus.DOWNLOADING,
            totalBytes = 700L,
            downloadedBytes = 350L,
            pieceCount = 2,
            pieceSizeBytes = 262_144L,
            files = files,
        )
        assertTrue(state.hasMetadata)
        assertEquals(0.5f, state.progress, 0.0001f)
        assertEquals(listOf(0), state.selectedFiles.map { it.index })
        assertTrue(state.isActive)
        assertFalse(state.isTerminal)

        val fetching = sampleState(status = TorrentJobStatus.FETCHING_METADATA)
        assertFalse(fetching.hasMetadata)
        assertEquals(0f, fetching.progress, 0.0001f)

        val completed = sampleState(status = TorrentJobStatus.COMPLETED, totalBytes = 0L, downloadedBytes = 0L)
        assertEquals(1f, completed.progress, 0.0001f)
        assertTrue(completed.isTerminal)

        val overReported = sampleState(totalBytes = 100L, downloadedBytes = 200L)
        assertEquals(1f, overReported.progress, 0.0001f)
    }

    @Test
    fun jobStateInvariantsRejectImpossibleSnapshots() {
        assertThrows(IllegalArgumentException::class.java) { sampleState(id = " ") }
        assertThrows(IllegalArgumentException::class.java) { sampleState(displayName = " ") }
        assertThrows(IllegalArgumentException::class.java) { sampleState(status = TorrentJobStatus.FAILED) }
        assertThrows(IllegalArgumentException::class.java) {
            sampleState(error = TorrentError(TorrentErrorCode.ENGINE_ERROR, "Boom"))
        }
        assertThrows(IllegalArgumentException::class.java) { sampleState(totalBytes = -1L) }
        assertThrows(IllegalArgumentException::class.java) { sampleState(downloadedBytes = -1L) }
        assertThrows(IllegalArgumentException::class.java) {
            sampleState(pieceCount = 4, pieceSizeBytes = 0L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            sampleState(
                files = listOf(
                    sampleFile(index = 0, path = "a.bin"),
                    sampleFile(index = 0, path = "b.bin"),
                ),
            )
        }
        val failed = sampleState(
            status = TorrentJobStatus.FAILED,
            error = TorrentError(TorrentErrorCode.STORAGE_ERROR, "Storage is full.", retryable = true),
        )
        assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error!!.code)
        assertTrue(failed.isTerminal)
    }
}
