package com.hyperdm.downloads.torrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentPolicyTest {

    @Test
    fun priorityOrderingIsMonotonic() {
        val ordered = TorrentPriority.values().toList()
        assertEquals(
            listOf(
                TorrentPriority.SKIP,
                TorrentPriority.LOW,
                TorrentPriority.NORMAL,
                TorrentPriority.HIGH,
                TorrentPriority.MAXIMUM,
            ),
            ordered,
        )
        for (index in 0 until ordered.lastIndex) {
            assertTrue(ordered[index].ordinal < ordered[index + 1].ordinal)
        }
    }

    @Test
    fun boundaryPriorityDefaultsToFirstAndLastPiece() {
        val policy = TorrentBoundaryPriorityPolicy()
        assertTrue(policy.prioritizeFirstPiece)
        assertTrue(policy.prioritizeLastPiece)
        assertEquals(1, policy.boundaryPieceCount)
        assertEquals(TorrentPriority.MAXIMUM, policy.priority)
        assertTrue(policy.isActive)
        assertEquals(setOf(0, 99), policy.prioritizedPieceIndices(100))
        assertEquals(setOf(0), policy.prioritizedPieceIndices(1))
        assertTrue(policy.prioritizedPieceIndices(0).isEmpty())
    }

    @Test
    fun boundaryPriorityHandlesCountsAndOneSidedFlags() {
        val twoPieces = TorrentBoundaryPriorityPolicy(boundaryPieceCount = 2)
        assertEquals(setOf(0, 1, 98, 99), twoPieces.prioritizedPieceIndices(100))
        assertEquals(setOf(0, 1, 2), twoPieces.prioritizedPieceIndices(3))
        assertEquals(listOf(0, 1, 2), twoPieces.prioritizedPieceIndices(3).toList())

        assertEquals(
            setOf(0),
            TorrentBoundaryPriorityPolicy(prioritizeFirstPiece = true, prioritizeLastPiece = false)
                .prioritizedPieceIndices(50),
        )
        assertEquals(
            setOf(49),
            TorrentBoundaryPriorityPolicy(prioritizeFirstPiece = false, prioritizeLastPiece = true)
                .prioritizedPieceIndices(50),
        )
        val disabled = TorrentBoundaryPriorityPolicy(prioritizeFirstPiece = false, prioritizeLastPiece = false)
        assertFalse(disabled.isActive)
        assertTrue(disabled.prioritizedPieceIndices(50).isEmpty())
    }

    @Test
    fun boundaryPriorityRejectsInvalidConfiguration() {
        assertThrows(IllegalArgumentException::class.java) {
            TorrentBoundaryPriorityPolicy(boundaryPieceCount = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TorrentBoundaryPriorityPolicy(priority = TorrentPriority.SKIP)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TorrentBoundaryPriorityPolicy().prioritizedPieceIndices(-1)
        }
    }

    @Test
    fun autoSaveIsOffByDefaultAndRequiresAFolderWhenEnabled() {
        val off = TorrentAutoSavePolicy()
        assertFalse(off.enabled)
        assertNull(off.folderUri)
        assertFalse(off.isActive)
        assertEquals(TorrentAutoSavePolicy.OFF, off)

        val disabledWithFolder = TorrentAutoSavePolicy(enabled = false, folderUri = "content://tree/autosave")
        assertFalse(disabledWithFolder.isActive)

        val on = TorrentAutoSavePolicy(enabled = true, folderUri = "content://tree/autosave")
        assertTrue(on.isActive)

        assertThrows(IllegalArgumentException::class.java) { TorrentAutoSavePolicy(enabled = true) }
        assertThrows(IllegalArgumentException::class.java) { TorrentAutoSavePolicy(enabled = true, folderUri = "  ") }
        assertThrows(IllegalArgumentException::class.java) { TorrentAutoSavePolicy(folderUri = " ") }
    }

    @Test
    fun trackerConfigValidatesUrlsAndDefaults() {
        val defaults = TrackerConfig("udp://tracker.example:1337/announce")
        assertEquals(0, defaults.tier)
        assertTrue(defaults.enabled)
        assertEquals(TrackerSource.TORRENT, defaults.source)

        val parsed = TrackerConfig.parse("  https://tracker.example/announce  ", tier = 2, source = TrackerSource.FETCHED)
        assertEquals("https://tracker.example/announce", parsed!!.url)
        assertEquals(2, parsed.tier)
        assertEquals(TrackerSource.FETCHED, parsed.source)

        assertNull(TrackerConfig.parse("ftp://tracker.example/announce"))
        assertNull(TrackerConfig.parse("   "))
        assertThrows(IllegalArgumentException::class.java) { TrackerConfig("  udp://tracker.example/announce ") }
        assertThrows(IllegalArgumentException::class.java) { TrackerConfig("udp://tracker.example/announce", tier = -1) }
        assertThrows(IllegalArgumentException::class.java) { TrackerConfig("not a tracker") }
    }

    @Test
    fun ipFilterRuleDefaultsAndInvariants() {
        val single = IpFilterRule(startIp = "203.0.113.7")
        assertEquals("203.0.113.7", single.endIp)
        assertEquals(IpFilterAction.BLOCK, single.action)

        val range = IpFilterRule(startIp = "198.51.100.0", endIp = "198.51.100.255", action = IpFilterAction.ALLOW)
        assertEquals("198.51.100.255", range.endIp)
        assertEquals(IpFilterAction.ALLOW, range.action)

        assertThrows(IllegalArgumentException::class.java) { IpFilterRule(startIp = " ") }
        assertThrows(IllegalArgumentException::class.java) { IpFilterRule(startIp = "10.0.0.1", endIp = "") }
        assertThrows(IllegalArgumentException::class.java) { IpFilterRule(startIp = " 10.0.0.1") }
    }

    @Test
    fun safeRelativeTorrentPathsOnly() {
        assertTrue(TorrentPathPolicy.isSafeRelative("movie.mkv"))
        assertTrue(TorrentPathPolicy.isSafeRelative("Season 1/Episode 01.mkv"))
        assertTrue(TorrentPathPolicy.isSafeRelative("dir/sub/file with spaces.mp4"))

        val unsafe = listOf(
            "",
            "/absolute/path",
            "../escape",
            "dir/../../escape",
            "dir/./file",
            "dir//file",
            "dir/",
            "C:/windows/file",
            "dir\\file",
            "dir/file\u0000name",
        )
        for (path in unsafe) {
            assertFalse("expected unsafe: $path", TorrentPathPolicy.isSafeRelative(path))
        }
    }

    @Test
    fun fileEntryDefaultsSelectionAndProgress() {
        val entry = TorrentFileEntry(index = 0, path = "movie.mkv", sizeBytes = 1_000L)
        assertEquals(0L, entry.downloadedBytes)
        assertEquals(TorrentPriority.NORMAL, entry.priority)
        assertTrue(entry.isSelected)
        assertFalse(entry.isComplete)
        assertEquals(0f, entry.progress, 0.0001f)

        val partial = sampleFile(sizeBytes = 1_000L, downloadedBytes = 250L)
        assertEquals(0.25f, partial.progress, 0.0001f)

        val skipped = sampleFile(priority = TorrentPriority.SKIP)
        assertFalse(skipped.isSelected)

        val complete = sampleFile(sizeBytes = 1_000L, downloadedBytes = 1_000L)
        assertTrue(complete.isComplete)
        assertEquals(1f, complete.progress, 0.0001f)

        val empty = sampleFile(sizeBytes = 0L, downloadedBytes = 0L)
        assertTrue(empty.isComplete)
        assertEquals(0f, empty.progress, 0.0001f)

        assertThrows(IllegalArgumentException::class.java) { sampleFile(index = -1) }
        assertThrows(IllegalArgumentException::class.java) { sampleFile(sizeBytes = -1L) }
        assertThrows(IllegalArgumentException::class.java) { sampleFile(downloadedBytes = -1L) }
        assertThrows(IllegalArgumentException::class.java) { sampleFile(path = "../other/file") }
    }

    @Test
    fun addRequestDefaultsKeepAutoSaveOffAndBoundaryPolicyOn() {
        val request = TorrentAddRequest()
        assertNull(request.saveDirectory)
        assertNull(request.displayName)
        assertFalse(request.startPaused)
        assertTrue(request.filePriorities.isEmpty())
        assertEquals(TorrentBoundaryPriorityPolicy(), request.boundaryPriority)
        assertFalse(request.autoSave.enabled)
        assertEquals(TorrentAutoSavePolicy.OFF, request.autoSave)

        val paused = TorrentAddRequest(
            saveDirectory = "content://tree/downloads",
            displayName = "Custom name",
            startPaused = true,
            filePriorities = mapOf(0 to TorrentPriority.HIGH, 1 to TorrentPriority.SKIP),
            autoSave = TorrentAutoSavePolicy(enabled = true, folderUri = "content://tree/torrents"),
        )
        assertTrue(paused.startPaused)
        assertTrue(paused.autoSave.isActive)

        assertThrows(IllegalArgumentException::class.java) { TorrentAddRequest(displayName = " ") }
        assertThrows(IllegalArgumentException::class.java) { TorrentAddRequest(saveDirectory = " ") }
        assertThrows(IllegalArgumentException::class.java) {
            TorrentAddRequest(filePriorities = mapOf(-1 to TorrentPriority.HIGH))
        }
    }

    @Test
    fun parseResultHelpersExposeTypedOutcome() {
        val success: TorrentParseResult<TorrentInfoHash> = TorrentParseResult.Success(TorrentInfoHash(v1 = V1_A))
        assertTrue(success.isValid)
        assertEquals(V1_A, success.getOrNull()!!.v1)
        assertNull(success.errorOrNull())

        val failure: TorrentParseResult<TorrentInfoHash> =
            TorrentParseResult.Invalid(TorrentError(TorrentErrorCode.MISSING_INFO_HASH, "No info hash."))
        assertFalse(failure.isValid)
        assertNull(failure.getOrNull())
        assertEquals(TorrentErrorCode.MISSING_INFO_HASH, failure.errorOrNull()!!.code)
    }
}
