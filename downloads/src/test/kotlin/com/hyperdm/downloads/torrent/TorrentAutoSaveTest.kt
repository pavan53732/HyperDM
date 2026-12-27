package com.hyperdm.downloads.torrent

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TorrentAutoSaveTest {

    private lateinit var folder: Path

    private val infoHash = TorrentInfoHash(v1 = "0123456789abcdef0123456789abcdef01234567")
    private val torrentBytes = "d4:infod4:name8:sample!!e".toByteArray()
    private val otherBytes = "d4:infod4:name5:other!!e".toByteArray()

    @Before
    fun setUp() {
        folder = Files.createTempDirectory("hyperdm-w1104-autosave-")
    }

    @After
    fun tearDown() {
        deleteTree(folder)
    }

    private fun folderUri(): String = folder.toUri().toString()

    private fun activePolicy() = TorrentAutoSavePolicy(enabled = true, folderUri = folderUri())

    @Test
    fun defaultPolicyIsOffAndWritesNothing() = runBlocking {
        val sink = TorrentAutoSave()

        val result = sink.save("Sample.torrent", infoHash, torrentBytes, TorrentAutoSavePolicy.OFF)

        assertEquals(TorrentMetainfoSinkResult.Disabled, result)
        assertFalse(TorrentAutoSavePolicy.OFF.enabled)
        assertFalse(TorrentAutoSavePolicy.OFF.isActive)
        assertEquals(emptyList<String>(), listing())
    }

    @Test
    fun disabledPolicyWithAFolderStillWritesNothing() = runBlocking {
        val sink = TorrentAutoSave()
        val policy = TorrentAutoSavePolicy(enabled = false, folderUri = folderUri())

        val result = sink.save("Sample.torrent", infoHash, torrentBytes, policy)

        assertEquals(TorrentMetainfoSinkResult.Disabled, result)
        assertEquals(emptyList<String>(), listing())
    }

    @Test
    fun enabledPolicyWritesTheExactBytesUnderTheSanitizedTorrentName() = runBlocking {
        val sink = TorrentAutoSave()

        val result = sink.save("Sample.torrent", infoHash, torrentBytes, activePolicy())

        assertEquals(TorrentMetainfoSinkResult.Saved, result)
        assertEquals(listOf("Sample.torrent"), listing())
        assertTrue(Files.readAllBytes(folder.resolve("Sample.torrent")).contentEquals(torrentBytes))
        assertTrue(Files.isRegularFile(folder.resolve("Sample.torrent")))
    }

    @Test
    fun freshTorrentWithoutAnExtensionStillGetsTheTorrentExtension() = runBlocking {
        val sink = TorrentAutoSave()

        val result = sink.save("Sample", infoHash, torrentBytes, activePolicy())

        assertEquals(TorrentMetainfoSinkResult.Saved, result)
        assertEquals(listOf("Sample.torrent"), listing())
    }

    @Test
    fun absoluteFolderPathIsAlsoAccepted() = runBlocking {
        val sink = TorrentAutoSave()
        val policy = TorrentAutoSavePolicy(enabled = true, folderUri = folder.toAbsolutePath().toString())

        val result = sink.save("Sample.torrent", infoHash, torrentBytes, policy)

        assertEquals(TorrentMetainfoSinkResult.Saved, result)
        assertEquals(listOf("Sample.torrent"), listing())
    }

    @Test
    fun traversalInTheSuggestedNameCannotEscapeTheFolder() = runBlocking {
        val sink = TorrentAutoSave()

        val result = sink.save("../../escape/../Sample.torrent", infoHash, torrentBytes, activePolicy())

        assertEquals(TorrentMetainfoSinkResult.Saved, result)
        val written = listing()
        assertEquals(1, written.size)
        val name = written.single()
        assertTrue("expected a .torrent name: $name", name.endsWith(".torrent"))
        assertFalse(name.contains('/'))
        assertFalse(name.contains('\\'))
        assertFalse(Files.exists(folder.parent.resolve("escape")))
        assertFalse(Files.exists(folder.parent.resolve("Sample.torrent")))
    }

    @Test
    fun sanitizeRejectsSeparatorsControlCharactersAndTraversal() {
        val cases = listOf(
            "../evil.torrent",
            "..\\evil.torrent",
            "/abs/path/evil.torrent",
            "C:\\Windows\\evil.torrent",
            "sub/dir/evil.torrent",
            "evil\u0000name.torrent",
            "evil:stream.torrent",
            "line\nbreak.torrent",
        )
        for (raw in cases) {
            val name = TorrentAutoSaveNaming.sanitize(raw, infoHash)
            assertTrue("unsafe name for '$raw': $name", name.endsWith(".torrent"))
            assertFalse("separator in '$name'", name.contains('/'))
            assertFalse("backslash in '$name'", name.contains('\\'))
            assertFalse("colon in '$name'", name.contains(':'))
            assertFalse("dot run in '$name'", name.contains(".."))
            assertFalse("control in '$name'", name.any { it.isISOControl() })
            assertTrue("traversal in '$name'", name.removeSuffix(".torrent") != "." && name != "..torrent")
            assertEquals("path element count for '$name'", 1, name.split('/').size)
        }
    }

    @Test
    fun sanitizeStripsOnlyTheTrailingTorrentExtensions() {
        assertEquals("Sample.torrent", TorrentAutoSaveNaming.sanitize("Sample.torrent", infoHash))
        assertEquals("Sample.torrent", TorrentAutoSaveNaming.sanitize("Sample.TORRENT", infoHash))
        assertEquals("Sample.torrent", TorrentAutoSaveNaming.sanitize("Sample.torrent.torrent", infoHash))
        assertEquals("Sample.torrent", TorrentAutoSaveNaming.sanitize("  Sample.torrent  ", infoHash))
    }

    @Test
    fun sanitizeGuardsWindowsDeviceNames() {
        for (device in listOf("CON", "prn", "Aux", "NUL", "com1", "LPT9")) {
            val name = TorrentAutoSaveNaming.sanitize(device, infoHash)
            val base = name.removeSuffix(".torrent").uppercase()
            assertFalse("reserved device name leaked for '$device': $name", base in RESERVED)
            assertTrue(name.endsWith(".torrent"))
        }
    }

    @Test
    fun sanitizeUsesADeterministicHashNameWhenNothingUsableRemains() {
        val fallback = TorrentAutoSaveNaming.sanitize("///...\\\u0000", infoHash)
        val fallbackHash = "0123456789abcdef0123456789abcdef01234567".take(16)

        assertEquals("torrent-$fallbackHash.torrent", fallback)
        assertEquals(fallback, TorrentAutoSaveNaming.sanitize("", infoHash))
        assertEquals(fallback, TorrentAutoSaveNaming.sanitize("   ", infoHash))
        assertEquals(fallback, TorrentAutoSaveNaming.sanitize("...", infoHash))
        assertEquals(fallback, TorrentAutoSaveNaming.sanitize("___", infoHash))
    }

    @Test
    fun sanitizeFallbackPrefersTheV1HashAndSupportsV2OnlyTorrents() {
        val v2 = TorrentInfoHash(v2 = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210")
        assertEquals(
            "torrent-0123456789abcdef.torrent",
            TorrentAutoSaveNaming.sanitize("", infoHash),
        )
        assertEquals(
            "torrent-fedcba9876543210.torrent",
            TorrentAutoSaveNaming.sanitize("", v2),
        )
    }

    @Test
    fun sanitizeTruncatesVeryLongNamesWithoutBreakingTheExtensionOrSplittingSurrogates() {
        val longName = "A".repeat(500) + ".torrent"
        val name = TorrentAutoSaveNaming.sanitize(longName, infoHash)
        assertEquals(TorrentAutoSaveNaming.MAX_BASE_LENGTH + ".torrent".length, name.length)
        assertTrue(name.endsWith(".torrent"))

        val emoji = "\uD83D\uDE00".repeat(200)
        val emojiName = TorrentAutoSaveNaming.sanitize(emoji, infoHash)
        assertTrue(emojiName.endsWith(".torrent"))
        val base = emojiName.removeSuffix(".torrent")
        assertEquals("unpaired surrogate in '$base'", 0, base.count { it.isSurrogate() } % 2)
        assertFalse(Character.isHighSurrogate(base.last()))
    }

    @Test
    fun sanitizeKeepsOrdinaryNamesReadable() {
        assertEquals("Big Buck Bunny (2008).torrent", TorrentAutoSaveNaming.sanitize("Big Buck Bunny (2008)", infoHash))
        assertEquals("Episode 01 - Pilot.mkv.torrent", TorrentAutoSaveNaming.sanitize("Episode 01 - Pilot.mkv", infoHash))
        assertEquals("Caf\u00E9 \u65E5\u672C\u8A9E.torrent", TorrentAutoSaveNaming.sanitize("Caf\u00E9 \u65E5\u672C\u8A9E", infoHash))
    }

    @Test
    fun keepBothPolicyNeverOverwritesExistingDifferentContent() = runBlocking {
        val sink = TorrentAutoSave(conflictPolicy = TorrentAutoSaveConflictPolicy.KEEP_BOTH)
        Files.write(folder.resolve("Sample.torrent"), otherBytes)

        val result = sink.save("Sample.torrent", infoHash, torrentBytes, activePolicy())

        assertEquals(TorrentMetainfoSinkResult.Saved, result)
        assertEquals(listOf("Sample (2).torrent", "Sample.torrent"), listing())
        assertTrue(Files.readAllBytes(folder.resolve("Sample.torrent")).contentEquals(otherBytes))
        assertTrue(Files.readAllBytes(folder.resolve("Sample (2).torrent")).contentEquals(torrentBytes))
    }

    @Test
    fun keepBothPolicyReusesTheExistingFileWhenTheContentIsIdentical() = runBlocking {
        val sink = TorrentAutoSave(conflictPolicy = TorrentAutoSaveConflictPolicy.KEEP_BOTH)
        Files.write(folder.resolve("Sample.torrent"), torrentBytes)

        val result = sink.save("Sample.torrent", infoHash, torrentBytes, activePolicy())

        assertEquals(TorrentMetainfoSinkResult.Saved, result)
        assertEquals(listOf("Sample.torrent"), listing())
        assertTrue(Files.readAllBytes(folder.resolve("Sample.torrent")).contentEquals(torrentBytes))
    }

    @Test
    fun keepBothPolicyFailsWhenNoCandidateNameIsFree() = runBlocking {
        val sink = TorrentAutoSave(
            conflictPolicy = TorrentAutoSaveConflictPolicy.KEEP_BOTH,
            maxNameAttempts = 2,
        )
        Files.write(folder.resolve("Sample.torrent"), otherBytes)
        Files.write(folder.resolve("Sample (2).torrent"), otherBytes)

        val result = sink.save("Sample.torrent", infoHash, torrentBytes, activePolicy())

        val failed = result as TorrentMetainfoSinkResult.Failed
        assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
        assertEquals(listOf("Sample (2).torrent", "Sample.torrent"), listing())
        assertTrue(Files.readAllBytes(folder.resolve("Sample.torrent")).contentEquals(otherBytes))
        assertTrue(Files.readAllBytes(folder.resolve("Sample (2).torrent")).contentEquals(otherBytes))
    }

    @Test
    fun overwritePolicyReplacesExistingContentAtomically() = runBlocking {
        val sink = TorrentAutoSave(conflictPolicy = TorrentAutoSaveConflictPolicy.OVERWRITE)
        Files.write(folder.resolve("Sample.torrent"), otherBytes)

        val result = sink.save("Sample.torrent", infoHash, torrentBytes, activePolicy())

        assertEquals(TorrentMetainfoSinkResult.Saved, result)
        assertEquals(listOf("Sample.torrent"), listing())
        assertTrue(Files.readAllBytes(folder.resolve("Sample.torrent")).contentEquals(torrentBytes))
    }

    @Test
    fun overwritePolicyFailsWhenTheDestinationIsADirectory() = runBlocking {
        val sink = TorrentAutoSave(conflictPolicy = TorrentAutoSaveConflictPolicy.OVERWRITE)
        Files.createDirectory(folder.resolve("Sample.torrent"))
        Files.writeString(folder.resolve("Sample.torrent").resolve("inner.txt"), "keep")

        val result = sink.save("Sample.torrent", infoHash, torrentBytes, activePolicy())

        val failed = result as TorrentMetainfoSinkResult.Failed
        assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
        assertTrue(Files.isDirectory(folder.resolve("Sample.torrent")))
        assertEquals("keep", Files.readString(folder.resolve("Sample.torrent").resolve("inner.txt")))
    }

    @Test
    fun skipExistingPolicyKeepsDifferentContentAndReportsFailure() = runBlocking {
        val sink = TorrentAutoSave(conflictPolicy = TorrentAutoSaveConflictPolicy.SKIP_EXISTING)
        Files.write(folder.resolve("Sample.torrent"), otherBytes)

        val result = sink.save("Sample.torrent", infoHash, torrentBytes, activePolicy())

        val failed = result as TorrentMetainfoSinkResult.Failed
        assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
        assertEquals(listOf("Sample.torrent"), listing())
        assertTrue(Files.readAllBytes(folder.resolve("Sample.torrent")).contentEquals(otherBytes))
    }

    @Test
    fun skipExistingPolicyAcceptsIdenticalContent() = runBlocking {
        val sink = TorrentAutoSave(conflictPolicy = TorrentAutoSaveConflictPolicy.SKIP_EXISTING)
        Files.write(folder.resolve("Sample.torrent"), torrentBytes)

        val result = sink.save("Sample.torrent", infoHash, torrentBytes, activePolicy())

        assertEquals(TorrentMetainfoSinkResult.Saved, result)
        assertEquals(listOf("Sample.torrent"), listing())
    }

    @Test
    fun missingFolderIsReportedAsATypedFailure() = runBlocking {
        val sink = TorrentAutoSave()
        val missing = folder.resolve("no-such-folder")
        val policy = TorrentAutoSavePolicy(enabled = true, folderUri = missing.toUri().toString())

        val result = sink.save("Sample.torrent", infoHash, torrentBytes, policy)

        val failed = result as TorrentMetainfoSinkResult.Failed
        assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
        assertFalse(Files.exists(missing))
    }

    @Test
    fun fileInsteadOfFolderIsReportedAsATypedFailure() = runBlocking {
        val sink = TorrentAutoSave()
        val notAFolder = folder.resolve("plain.txt")
        Files.writeString(notAFolder, "not a folder")
        val policy = TorrentAutoSavePolicy(enabled = true, folderUri = notAFolder.toUri().toString())

        val result = sink.save("Sample.torrent", infoHash, torrentBytes, policy)

        val failed = result as TorrentMetainfoSinkResult.Failed
        assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
        assertEquals("not a folder", Files.readString(notAFolder))
        assertEquals(listOf("plain.txt"), listing())
    }

    @Test
    fun safContentUriIsRefusedByTheLocalPathResolverInsteadOfGuessing() = runBlocking {
        val sink = TorrentAutoSave()
        val policy = TorrentAutoSavePolicy(
            enabled = true,
            folderUri = "content://com.android.externalstorage.documents/tree/primary%3ADownload",
        )

        val result = sink.save("Sample.torrent", infoHash, torrentBytes, policy)

        val failed = result as TorrentMetainfoSinkResult.Failed
        assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
        assertEquals(emptyList<String>(), listing())
    }

    @Test
    fun aCustomResolverRoutesSafFoldersAndAHostileUriNeverReachesTheFilesystem() = runBlocking {
        val requested = ArrayList<String>()
        val resolver = TorrentAutoSaveDirectoryResolver { uri ->
            requested.add(uri)
            if (uri.startsWith("content://")) folder else null
        }
        val sink = TorrentAutoSave(directoryResolver = resolver)
        val policy = TorrentAutoSavePolicy(enabled = true, folderUri = "content://picker/tree/abc")

        val result = sink.save("Sample.torrent", infoHash, torrentBytes, policy)

        assertEquals(TorrentMetainfoSinkResult.Saved, result)
        assertEquals(listOf("content://picker/tree/abc"), requested)
        assertEquals(listOf("Sample.torrent"), listing())
    }

    @Test
    fun aResolverThatThrowsIsReportedAsATypedFailure() = runBlocking {
        val resolver = TorrentAutoSaveDirectoryResolver { throw IllegalStateException("resolver failed") }
        val sink = TorrentAutoSave(directoryResolver = resolver)

        val result = sink.save("Sample.torrent", infoHash, torrentBytes, activePolicy())

        val failed = result as TorrentMetainfoSinkResult.Failed
        assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
        assertEquals(emptyList<String>(), listing())
    }

    @Test
    fun refusingAResolverNullKeepsTheFolderUntouched() = runBlocking {
        val sink = TorrentAutoSave(directoryResolver = TorrentAutoSaveDirectoryResolver { null })

        val result = sink.save("Sample.torrent", infoHash, torrentBytes, activePolicy())

        val failed = result as TorrentMetainfoSinkResult.Failed
        assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
        assertEquals(emptyList<String>(), listing())
    }

    @Test
    fun emptyMetainfoIsRejectedWithoutWriting() = runBlocking {
        val sink = TorrentAutoSave()

        val result = sink.save("Sample.torrent", infoHash, ByteArray(0), activePolicy())

        val failed = result as TorrentMetainfoSinkResult.Failed
        assertEquals(TorrentErrorCode.INVALID_TORRENT_FILE, failed.error.code)
        assertEquals(emptyList<String>(), listing())
    }

    @Test
    fun oversizedMetainfoIsRejectedWithoutWriting() = runBlocking {
        val sink = TorrentAutoSave()
        val oversized = ByteArray(TorrentAutoSave.MAX_TORRENT_BYTES + 1) { 1 }

        val result = sink.save("Sample.torrent", infoHash, oversized, activePolicy())

        val failed = result as TorrentMetainfoSinkResult.Failed
        assertEquals(TorrentErrorCode.INVALID_TORRENT_FILE, failed.error.code)
        assertEquals(emptyList<String>(), listing())
    }

    @Test
    fun successfulWritesLeaveNoTemporaryFilesBehind() = runBlocking {
        val sink = TorrentAutoSave()

        repeat(3) { index ->
            val result = sink.save("Sample$index.torrent", infoHash, torrentBytes, activePolicy())
            assertEquals(TorrentMetainfoSinkResult.Saved, result)
        }

        assertEquals(
            listOf("Sample0.torrent", "Sample1.torrent", "Sample2.torrent"),
            listing(),
        )
        assertTrue(listing().none { it.endsWith(".tmp") })
    }

    @Test
    fun failedWritesLeaveNoTemporaryFilesBehind() = runBlocking {
        val sink = TorrentAutoSave(
            conflictPolicy = TorrentAutoSaveConflictPolicy.SKIP_EXISTING,
            maxNameAttempts = 1,
        )
        Files.write(folder.resolve("Sample.torrent"), otherBytes)

        val result = sink.save("Sample.torrent", infoHash, torrentBytes, activePolicy())

        assertTrue(result is TorrentMetainfoSinkResult.Failed)
        assertEquals(listOf("Sample.torrent"), listing())
        assertTrue(listing().none { it.endsWith(".tmp") })
    }

    @Test
    fun theSinkIsUsableThroughTheFrozenMetainfoSinkContract() = runBlocking {
        val sink = TorrentAutoSave() as TorrentMetainfoSink

        val result = sink.save("Sample", infoHash, torrentBytes, activePolicy())

        assertEquals(TorrentMetainfoSinkResult.Saved, result)
        assertEquals(listOf("Sample.torrent"), listing())
    }

    @Test
    fun errorMessagesNeverContainTheFolderPathOrTheMetainfoBytes() = runBlocking {
        val sink = TorrentAutoSave()
        val secret = "PRIVATE-PASSKEY-0123456789"
        val badBytes = ByteArray(0)
        val secretFolder = Path.of(folder.toAbsolutePath().toString())

        val result = sink.save(secret, infoHash, badBytes, activePolicy())

        val failed = result as TorrentMetainfoSinkResult.Failed
        assertFalse(failed.error.message.contains(secretFolder.toString()))
        assertFalse(failed.error.message.contains(secret))
    }

    private fun listing(): List<String> {
        Files.list(folder).use { stream ->
            return stream
                .map { it.fileName.toString() }
                .sorted()
                .collect(java.util.stream.Collectors.toList())
        }
    }

    private fun deleteTree(directory: Path) {
        if (!Files.exists(directory)) return
        Files.walk(directory).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { path ->
                try {
                    Files.deleteIfExists(path)
                } catch (_: java.io.IOException) {
                    // Best-effort cleanup of the test sandbox.
                }
            }
        }
    }

    private companion object {
        private val RESERVED: Set<String> = setOf("CON", "PRN", "AUX", "NUL") +
            (1..9).flatMap { listOf("COM$it", "LPT$it") }
    }
}
