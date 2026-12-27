package com.hyperdm.downloads.torrent

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test

class TorrentSafPublisherTest {

    private lateinit var staging: Path

    private val treeUri = "content://com.hyperdm.test.documents/tree/primary%3ADownload"

    @Before
    fun setUp() {
        staging = Files.createTempDirectory("hyperdm-w1111-staging-")
    }

    @After
    fun tearDown() {
        deleteTree(staging)
    }

    // ---- happy path --------------------------------------------------------------------------

    @Test
    fun publishesSingleFileWithExactBytesAndMimeType() = runBlocking {
        val bytes = ByteArray(1024) { (it % 251).toByte() }
        stageFile(staging, "movies/clip.mp4", bytes)
        val docs = FakeSafDocuments()

        val result = publisher(docs).publish(
            request(listOf(TorrentSafPublishFile("movies/clip.mp4")), staging),
        )

        val published = published(result)
        assertEquals(listOf(PublishedDocument("clip.mp4", bytes.size.toLong())), published.published)
        assertEquals(emptyList<PublishedDocument>(), published.skipped)
        assertEquals(bytes.size.toLong(), published.totalBytes)
        assertEquals(listOf("clip.mp4"), docs.createNames)
        assertEquals(listOf("video/mp4"), docs.createMimeTypes)
        val document = docs.documents.values.single()
        assertEquals("clip.mp4", document.storedName)
        assertTrue(bytes.contentEquals(document.bytes()))
        assertEquals(0, docs.findCalls)
    }

    @Test
    fun publishesMultipleFilesInRequestOrder() = runBlocking {
        val first = ByteArray(300) { 1 }
        val second = ByteArray(200) { 2 }
        val third = ByteArray(100) { 3 }
        stageFile(staging, "z/one.txt", first)
        stageFile(staging, "a/two.mp4", second)
        stageFile(staging, "m/three.bin", third)
        val docs = FakeSafDocuments()

        val result = publisher(docs).publish(
            request(
                listOf(
                    TorrentSafPublishFile("z/one.txt"),
                    TorrentSafPublishFile("a/two.mp4"),
                    TorrentSafPublishFile("m/three.bin"),
                ),
                staging,
            ),
        )

        val published = published(result)
        assertEquals(listOf("one.txt", "two.mp4", "three.bin"), published.published.map { it.displayName })
        assertEquals(listOf(300L, 200L, 100L), published.published.map { it.sizeBytes })
        assertEquals(600L, published.totalBytes)
        assertEquals(listOf("one.txt", "two.mp4", "three.bin"), docs.createNames)
        assertEquals(listOf("text/plain", "video/mp4", "application/octet-stream"), docs.createMimeTypes)
        assertTrue(first.contentEquals(docs.documents.values.elementAt(0).bytes()))
        assertTrue(second.contentEquals(docs.documents.values.elementAt(1).bytes()))
        assertTrue(third.contentEquals(docs.documents.values.elementAt(2).bytes()))
    }

    @Test
    fun keepBothIsTheDefaultAndReliesOnProviderUniqueNaming() = runBlocking {
        val first = ByteArray(100) { 7 }
        val second = ByteArray(100) { 9 }
        stageFile(staging, "a/clip.mp4", first)
        stageFile(staging, "b/clip.mp4", second)
        val docs = FakeSafDocuments()
        val publishRequest = request(
            listOf(TorrentSafPublishFile("a/clip.mp4"), TorrentSafPublishFile("b/clip.mp4")),
            staging,
        )

        assertEquals(TorrentAutoSaveConflictPolicy.KEEP_BOTH, publishRequest.conflictPolicy)
        val result = publisher(docs).publish(publishRequest)

        val published = published(result)
        assertEquals(listOf("clip.mp4", "clip.mp4"), published.published.map { it.displayName })
        assertEquals(200L, published.totalBytes)
        assertEquals(listOf("clip.mp4", "clip.mp4"), docs.createNames)
        assertEquals(2, docs.documents.size)
        assertEquals(listOf("clip.mp4", "clip (2).mp4"), docs.documents.values.map { it.storedName })
        assertTrue(first.contentEquals(docs.documents.values.elementAt(0).bytes()))
        assertTrue(second.contentEquals(docs.documents.values.elementAt(1).bytes()))
        assertEquals(0, docs.findCalls)
        assertTrue(docs.deletedUris.isEmpty())
    }

    @Test
    fun displayNameOverrideIsSanitizedBeforeReachingThePort() = runBlocking {
        stageFile(staging, "dir/data.bin", ByteArray(8) { 5 })
        val docs = FakeSafDocuments()

        val result = publisher(docs).publish(
            request(
                listOf(TorrentSafPublishFile("dir/data.bin", displayName = "../My:File?.bin")),
                staging,
            ),
        )

        published(result)
        assertEquals(listOf("My_File_.bin"), docs.createNames)
    }

    @Test
    fun zeroByteFilePublishesAsAnEmptyDocument() = runBlocking {
        stageFile(staging, "empty.marker", ByteArray(0))
        val docs = FakeSafDocuments()

        val result = publisher(docs).publish(
            request(listOf(TorrentSafPublishFile("empty.marker")), staging),
        )

        val published = published(result)
        assertEquals(listOf(PublishedDocument("empty.marker", 0L)), published.published)
        assertEquals(0L, published.totalBytes)
        val document = docs.documents.values.single()
        assertEquals(0, document.bytes().size)
        assertEquals(0, document.writeCalls)
        assertTrue(docs.deletedUris.isEmpty())
    }

    @Test
    fun largeFileIsCopiedInBoundedChunks() = runBlocking {
        val size = 6 * 1024 * 1024
        val bytes = ByteArray(size) { (it % 251).toByte() }
        stageFile(staging, "payload/large.iso", bytes)
        val docs = FakeSafDocuments()

        val result = publisher(docs).publish(
            request(listOf(TorrentSafPublishFile("payload/large.iso")), staging),
        )

        val published = published(result)
        assertEquals(size.toLong(), published.totalBytes)
        assertEquals(listOf(PublishedDocument("large.iso", size.toLong())), published.published)
        val document = docs.documents.values.single()
        assertEquals("application/x-iso9660-image", document.mimeType)
        assertEquals(size, document.bytes().size)
        assertTrue(bytes.contentEquals(document.bytes()))
        val minimumChunks = size / TorrentSafPublisher.DEFAULT_CHUNK_SIZE
        assertTrue("writeCalls=${document.writeCalls}", document.writeCalls >= minimumChunks)
        assertTrue("writeCalls=${document.writeCalls}", document.writeCalls < minimumChunks + 64)
        assertTrue(document.maxWriteChunk <= TorrentSafPublisher.DEFAULT_CHUNK_SIZE)
    }

    @Test
    fun customChunkSizeIsHonored() = runBlocking {
        val bytes = ByteArray(20_000) { (it % 13).toByte() }
        stageFile(staging, "chunked.bin", bytes)
        val docs = FakeSafDocuments()

        val result = publisher(docs, chunkSize = 4096).publish(
            request(listOf(TorrentSafPublishFile("chunked.bin")), staging),
        )

        published(result)
        val document = docs.documents.values.single()
        val minimumChunks = (bytes.size + 4096 - 1) / 4096
        assertTrue("writeCalls=${document.writeCalls}", document.writeCalls >= minimumChunks)
        assertTrue("writeCalls=${document.writeCalls}", document.writeCalls < minimumChunks + 16)
        assertTrue(document.maxWriteChunk <= 4096)
        assertTrue(bytes.contentEquals(document.bytes()))
    }

    // ---- SKIP_EXISTING / OVERWRITE -----------------------------------------------------------

    @Test
    fun skipExistingSkipsAnAlreadyPresentDocumentWithoutWriting() = runBlocking {
        val bytes = ByteArray(64) { 4 }
        stageFile(staging, "movie.mkv", bytes)
        val docs = FakeSafDocuments()
        val existingUri = docs.addExisting(treeUri, "movie.mkv", "existing".toByteArray())

        val result = publisher(docs).publish(
            request(
                listOf(TorrentSafPublishFile("movie.mkv")),
                staging,
                policy = TorrentAutoSaveConflictPolicy.SKIP_EXISTING,
            ),
        )

        val published = published(result)
        assertEquals(emptyList<PublishedDocument>(), published.published)
        assertEquals(listOf(PublishedDocument("movie.mkv", 64L)), published.skipped)
        assertEquals(0L, published.totalBytes)
        assertEquals(1, docs.findCalls)
        assertEquals("movie.mkv", docs.lastFindName)
        assertTrue(docs.createNames.isEmpty())
        assertEquals("existing", String(docs.documents.getValue(existingUri).bytes()))
    }

    @Test
    fun skipExistingPublishesMissingFilesAndSkipsPresentOnes() = runBlocking {
        stageFile(staging, "movie.mkv", ByteArray(10) { 1 })
        stageFile(staging, "subs/extra.srt", ByteArray(20) { 2 })
        val docs = FakeSafDocuments()
        docs.addExisting(treeUri, "movie.mkv")

        val result = publisher(docs).publish(
            request(
                listOf(TorrentSafPublishFile("movie.mkv"), TorrentSafPublishFile("subs/extra.srt")),
                staging,
                policy = TorrentAutoSaveConflictPolicy.SKIP_EXISTING,
            ),
        )

        val published = published(result)
        assertEquals(listOf(PublishedDocument("extra.srt", 20L)), published.published)
        assertEquals(listOf(PublishedDocument("movie.mkv", 10L)), published.skipped)
        assertEquals(20L, published.totalBytes)
        assertEquals(listOf("extra.srt"), docs.createNames)
        assertEquals(2, docs.findCalls)
    }

    @Test
    fun skipExistingLookupSecurityExceptionMapsToPermissionDenied() = runBlocking {
        stageFile(staging, "movie.mkv", ByteArray(10) { 1 })
        val docs = FakeSafDocuments()
        docs.onFind = { _, _ -> throw SecurityException("revoked") }

        val result = publisher(docs).publish(
            request(
                listOf(TorrentSafPublishFile("movie.mkv")),
                staging,
                policy = TorrentAutoSaveConflictPolicy.SKIP_EXISTING,
            ),
        )

        val failed = failed(result)
        assertEquals(TorrentErrorCode.PERMISSION_DENIED, failed.error.code)
        assertFalse(failed.error.retryable)
        assertTrue(failed.publishedSoFar.isEmpty())
        assertTrue(failed.skippedSoFar.isEmpty())
        assertEquals(1, failed.remainingCount)
        assertTrue(docs.createNames.isEmpty())
    }

    @Test
    fun overwritePolicyIsRejectedAsUnsupportedWithoutTouchingThePort() = runBlocking {
        stageFile(staging, "movie.mkv", ByteArray(10) { 1 })
        val docs = FakeSafDocuments()
        val files = listOf(TorrentSafPublishFile("movie.mkv"))

        val result = publisher(docs).publish(
            request(files, staging, policy = TorrentAutoSaveConflictPolicy.OVERWRITE),
        )

        val failed = failed(result)
        assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
        assertFalse(failed.error.retryable)
        assertEquals(files, failed.remaining)
        assertTrue(failed.publishedSoFar.isEmpty())
        assertTrue(docs.createNames.isEmpty())
        assertTrue(docs.deletedUris.isEmpty())
    }

    // ---- port failure mapping ----------------------------------------------------------------

    @Test
    fun securityExceptionOnCreateMapsToPermissionDeniedNonRetryable() = runBlocking {
        stageFile(staging, "clip.mp4", ByteArray(32) { 1 })
        val docs = FakeSafDocuments()
        docs.onCreate = { _, _, _ -> throw SecurityException("revoked") }

        val result = publisher(docs).publish(
            request(listOf(TorrentSafPublishFile("clip.mp4")), staging),
        )

        val failed = failed(result)
        assertEquals(TorrentErrorCode.PERMISSION_DENIED, failed.error.code)
        assertFalse(failed.error.retryable)
        assertTrue(failed.publishedSoFar.isEmpty())
        assertEquals(1, failed.remainingCount)
        assertTrue(docs.documents.isEmpty())
        assertTrue(docs.deletedUris.isEmpty())
    }

    @Test
    fun securityExceptionOnStreamOpenDeletesTheCreatedDocument() = runBlocking {
        stageFile(staging, "clip.mp4", ByteArray(32) { 1 })
        val docs = FakeSafDocuments()
        docs.onOpen = { throw SecurityException("revoked") }

        val result = publisher(docs).publish(
            request(listOf(TorrentSafPublishFile("clip.mp4")), staging),
        )

        val failed = failed(result)
        assertEquals(TorrentErrorCode.PERMISSION_DENIED, failed.error.code)
        assertFalse(failed.error.retryable)
        assertTrue(failed.publishedSoFar.isEmpty())
        assertEquals(1, failed.remainingCount)
        assertEquals(1, docs.deletedUris.size)
        assertTrue(docs.documents.isEmpty())
    }

    @Test
    fun securityExceptionDuringWriteDeletesThePartialDocumentAndKeepsEarlierProgress() = runBlocking {
        stageFile(staging, "first.bin", ByteArray(100) { 1 })
        stageFile(staging, "second.bin", ByteArray(100_000) { 2 })
        val docs = FakeSafDocuments()
        docs.onWrite = { uri, _, _ ->
            if (docs.documents.getValue(uri).requestedName == "second.bin") {
                throw SecurityException("revoked")
            }
        }

        val result = publisher(docs).publish(
            request(
                listOf(TorrentSafPublishFile("first.bin"), TorrentSafPublishFile("second.bin")),
                staging,
            ),
        )

        val failed = failed(result)
        assertEquals(TorrentErrorCode.PERMISSION_DENIED, failed.error.code)
        assertFalse(failed.error.retryable)
        assertEquals(listOf(PublishedDocument("first.bin", 100L)), failed.publishedSoFar)
        assertEquals(listOf("second.bin"), failed.remaining.map { it.relativePath })
        assertEquals(1, docs.deletedUris.size)
        assertEquals(listOf("first.bin"), docs.documents.values.map { it.storedName })
        assertTrue(ByteArray(100) { 1 }.contentEquals(docs.documents.values.single().bytes()))
    }

    @Test
    fun ioExceptionOnCreateMapsToRetryableStorageErrorAndReportsProgress() = runBlocking {
        stageFile(staging, "first.bin", ByteArray(50) { 1 })
        stageFile(staging, "second.bin", ByteArray(60) { 2 })
        val docs = FakeSafDocuments()
        docs.onCreate = { _, _, name -> if (name == "second.bin") throw IOException("provider died") }

        val result = publisher(docs).publish(
            request(
                listOf(TorrentSafPublishFile("first.bin"), TorrentSafPublishFile("second.bin")),
                staging,
            ),
        )

        val failed = failed(result)
        assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
        assertTrue(failed.error.retryable)
        assertEquals(listOf(PublishedDocument("first.bin", 50L)), failed.publishedSoFar)
        assertEquals(listOf("second.bin"), failed.remaining.map { it.relativePath })
        assertEquals(listOf("first.bin"), docs.documents.values.map { it.storedName })
        // The failing create produced no document, so there is nothing to delete.
        assertTrue(docs.deletedUris.isEmpty())
    }

    @Test
    fun ioExceptionOnStreamWriteDeletesThePartialDocumentAndReportsPublishedSoFar() = runBlocking {
        val firstBytes = ByteArray(1000) { 3 }
        stageFile(staging, "first.bin", firstBytes)
        stageFile(staging, "second.bin", ByteArray(100_000) { 4 })
        val docs = FakeSafDocuments()
        docs.onWrite = { uri, _, _ ->
            if (docs.documents.getValue(uri).requestedName == "second.bin") {
                throw IOException("disk full")
            }
        }

        val result = publisher(docs).publish(
            request(
                listOf(TorrentSafPublishFile("first.bin"), TorrentSafPublishFile("second.bin")),
                staging,
            ),
        )

        val failed = failed(result)
        assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
        assertTrue(failed.error.retryable)
        assertEquals(listOf(PublishedDocument("first.bin", 1000L)), failed.publishedSoFar)
        assertEquals(listOf("second.bin"), failed.remaining.map { it.relativePath })
        assertEquals(1, failed.remainingCount)
        assertEquals(1, docs.deletedUris.size)
        val survivor = docs.documents.values.single()
        assertEquals("first.bin", survivor.storedName)
        assertTrue(firstBytes.contentEquals(survivor.bytes()))
    }

    @Test
    fun illegalArgumentExceptionFromPortMapsToNonRetryableStorageError() = runBlocking {
        stageFile(staging, "clip.mp4", ByteArray(16) { 1 })
        val docs = FakeSafDocuments()
        docs.onCreate = { _, _, _ -> throw IllegalArgumentException("not a tree uri") }

        val result = publisher(docs).publish(
            request(listOf(TorrentSafPublishFile("clip.mp4")), staging),
        )

        val failed = failed(result)
        assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
        assertFalse(failed.error.retryable)
        assertEquals(1, failed.remainingCount)
    }

    @Test
    fun unexpectedRuntimeExceptionFromPortMapsToRetryableStorageError() = runBlocking {
        stageFile(staging, "clip.mp4", ByteArray(16) { 1 })
        val docs = FakeSafDocuments()
        docs.onOpen = { throw IllegalStateException("binder proxy died") }

        val result = publisher(docs).publish(
            request(listOf(TorrentSafPublishFile("clip.mp4")), staging),
        )

        val failed = failed(result)
        assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
        assertTrue(failed.error.retryable)
        assertEquals(1, docs.deletedUris.size)
        assertTrue(docs.documents.isEmpty())
    }

    @Test
    fun createDocumentReturningNullIsRetryableStorageError() = runBlocking {
        stageFile(staging, "clip.mp4", ByteArray(16) { 1 })
        val docs = FakeSafDocuments()
        docs.createReturnsNull = true

        val result = publisher(docs).publish(
            request(listOf(TorrentSafPublishFile("clip.mp4")), staging),
        )

        val failed = failed(result)
        assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
        assertTrue(failed.error.retryable)
        assertTrue(failed.publishedSoFar.isEmpty())
        assertEquals(1, failed.remainingCount)
        assertEquals(1, docs.createNames.size)
        assertTrue(docs.deletedUris.isEmpty())
    }

    @Test
    fun openOutputStreamReturningNullDeletesTheCreatedDocument() = runBlocking {
        stageFile(staging, "clip.mp4", ByteArray(16) { 1 })
        val docs = FakeSafDocuments()
        docs.openReturnsNull = true

        val result = publisher(docs).publish(
            request(listOf(TorrentSafPublishFile("clip.mp4")), staging),
        )

        val failed = failed(result)
        assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
        assertTrue(failed.error.retryable)
        assertEquals(1, failed.remainingCount)
        assertEquals(1, docs.deletedUris.size)
        assertTrue(docs.documents.isEmpty())
    }

    // ---- request validation ------------------------------------------------------------------

    @Test
    fun blankTreeUriIsRejectedWithoutTouchingThePort() = runBlocking {
        stageFile(staging, "clip.mp4", ByteArray(16) { 1 })
        val docs = FakeSafDocuments()
        val files = listOf(TorrentSafPublishFile("clip.mp4"))

        val result = publisher(docs).publish(request(files, staging, tree = "   "))

        val failed = failed(result)
        assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
        assertFalse(failed.error.retryable)
        assertEquals(files, failed.remaining)
        assertTrue(docs.createNames.isEmpty())
        assertTrue(docs.findCalls == 0)
    }

    @Test
    fun nonContentTreeUriIsRejectedWithoutTouchingThePort() = runBlocking {
        stageFile(staging, "clip.mp4", ByteArray(16) { 1 })
        for (badTree in listOf("/tmp/hyperdm", "file:///tmp/hyperdm", "content://", "content://with space")) {
            val docs = FakeSafDocuments()
            val result = publisher(docs).publish(
                request(listOf(TorrentSafPublishFile("clip.mp4")), staging, tree = badTree),
            )
            val failed = failed(result)
            assertEquals("tree=$badTree", TorrentErrorCode.STORAGE_ERROR, failed.error.code)
            assertFalse(failed.error.retryable)
            assertTrue(docs.createNames.isEmpty())
        }
    }

    @Test
    fun emptyFileListIsRejectedAsInvalidState() = runBlocking {
        val docs = FakeSafDocuments()

        val result = publisher(docs).publish(request(emptyList(), staging))

        val failed = failed(result)
        assertEquals(TorrentErrorCode.INVALID_STATE, failed.error.code)
        assertFalse(failed.error.retryable)
        assertEquals(0, failed.remainingCount)
        assertTrue(docs.createNames.isEmpty())
    }

    @Test
    fun absentStagingDirectoryIsRejectedTyped() = runBlocking {
        val docs = FakeSafDocuments()
        val files = listOf(TorrentSafPublishFile("clip.mp4"))

        val result = publisher(docs).publish(
            request(files, staging.resolve("missing-folder")),
        )

        val failed = failed(result)
        assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
        assertFalse(failed.error.retryable)
        assertEquals(files, failed.remaining)
        assertTrue(docs.createNames.isEmpty())
    }

    @Test
    fun stagingRootThatIsAFileIsRejectedTyped() = runBlocking {
        val fileRoot = staging.resolve("not-a-folder")
        Files.write(fileRoot, byteArrayOf(1))
        val docs = FakeSafDocuments()

        val result = publisher(docs).publish(
            request(listOf(TorrentSafPublishFile("clip.mp4")), fileRoot),
        )

        val failed = failed(result)
        assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
        assertFalse(failed.error.retryable)
        assertTrue(docs.createNames.isEmpty())
    }

    @Test
    fun missingStagedFileIsRejectedBeforeAnyDocumentIsCreated() = runBlocking {
        stageFile(staging, "first.bin", ByteArray(16) { 1 })
        val docs = FakeSafDocuments()
        val files = listOf(TorrentSafPublishFile("first.bin"), TorrentSafPublishFile("sub/missing.bin"))

        val result = publisher(docs).publish(request(files, staging))

        val failed = failed(result)
        assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
        assertFalse(failed.error.retryable)
        assertTrue(failed.publishedSoFar.isEmpty())
        assertEquals(files, failed.remaining)
        assertTrue(docs.createNames.isEmpty())
    }

    @Test
    fun directoryAtStagedPathIsRejected() = runBlocking {
        Files.createDirectories(staging.resolve("folder.bin"))
        val docs = FakeSafDocuments()

        val result = publisher(docs).publish(
            request(listOf(TorrentSafPublishFile("folder.bin")), staging),
        )

        val failed = failed(result)
        assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
        assertFalse(failed.error.retryable)
        assertTrue(docs.createNames.isEmpty())
    }

    @Test
    fun traversalRelativePathIsRejectedAndOutsideFileUntouched() = runBlocking {
        val base = Files.createTempDirectory("hyperdm-w1111-traversal-")
        try {
            val stage = Files.createDirectory(base.resolve("stage"))
            val outside = base.resolve("outside.bin")
            Files.write(outside, "outside".toByteArray())
            stageFile(stage, "ok.bin", ByteArray(4) { 1 })
            val docs = FakeSafDocuments()

            val result = publisher(docs).publish(
                request(listOf(TorrentSafPublishFile("../outside.bin")), stage),
            )

            val failed = failed(result)
            assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
            assertFalse(failed.error.retryable)
            assertTrue(docs.createNames.isEmpty())
            assertEquals("outside", String(Files.readAllBytes(outside)))
        } finally {
            deleteTree(base)
        }
    }

    @Test
    fun unsafeRelativePathsAreRejected() = runBlocking {
        val unsafePaths = listOf(
            "",
            "/abs.bin",
            "a\\b.bin",
            "a/../b.bin",
            "a/./b.bin",
            "../escape.bin",
            "C:/x.bin",
            "a//b.bin",
            "a/\u0001b.bin",
            "trailing.",
            "trailing /b.bin",
            "CON",
            "folder/CON.txt",
        )
        for (path in unsafePaths) {
            val docs = FakeSafDocuments()
            val result = publisher(docs).publish(
                request(listOf(TorrentSafPublishFile(path)), staging),
            )
            val failed = failed(result)
            assertEquals("path=$path", TorrentErrorCode.STORAGE_ERROR, failed.error.code)
            assertFalse("path=$path", failed.error.retryable)
            assertTrue("path=$path", docs.createNames.isEmpty())
        }
    }

    @Test
    fun symlinkStagedFileIsRejected() = runBlocking {
        val victim = Files.createTempDirectory("hyperdm-w1111-victim-")
        try {
            val outside = victim.resolve("outside.bin")
            Files.write(outside, "outside-secret".toByteArray())
            val link = staging.resolve("link.bin")
            try {
                Files.createSymbolicLink(link, outside)
            } catch (error: Exception) {
                Assume.assumeNoException(error)
            }
            val docs = FakeSafDocuments()

            val result = publisher(docs).publish(
                request(listOf(TorrentSafPublishFile("link.bin")), staging),
            )

            val failed = failed(result)
            assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
            assertFalse(failed.error.retryable)
            assertTrue(docs.createNames.isEmpty())
            assertEquals("outside-secret", String(Files.readAllBytes(outside)))
        } finally {
            deleteTree(victim)
        }
    }

    @Test
    fun symlinkedAncestorDirectoryIsRejected() = runBlocking {
        val victim = Files.createTempDirectory("hyperdm-w1111-victim-")
        try {
            val outsideDir = Files.createDirectory(victim.resolve("outsideDir"))
            Files.write(outsideDir.resolve("victim.bin"), "outside-secret".toByteArray())
            val link = staging.resolve("linkedDir")
            try {
                Files.createSymbolicLink(link, outsideDir)
            } catch (error: Exception) {
                Assume.assumeNoException(error)
            }
            val docs = FakeSafDocuments()

            val result = publisher(docs).publish(
                request(listOf(TorrentSafPublishFile("linkedDir/victim.bin")), staging),
            )

            val failed = failed(result)
            assertEquals(TorrentErrorCode.STORAGE_ERROR, failed.error.code)
            assertFalse(failed.error.retryable)
            assertTrue(docs.createNames.isEmpty())
            assertEquals("outside-secret", String(Files.readAllBytes(outsideDir.resolve("victim.bin"))))
        } finally {
            deleteTree(victim)
        }
    }

    // ---- cancellation ------------------------------------------------------------------------

    @Test
    fun cancellationCleansUpInFlightDocumentAndRethrows() = runBlocking {
        stageFile(staging, "big.bin", ByteArray(200_000) { 1 })
        val docs = FakeSafDocuments()
        val cancelPublisher = TorrentSafPublisher(docs, Dispatchers.Default, chunkSize = 4096)
        val result = CompletableDeferred<TorrentSafPublishResult>()

        val job: Job = launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
            result.complete(
                cancelPublisher.publish(request(listOf(TorrentSafPublishFile("big.bin")), staging)),
            )
        }
        docs.onWrite = { _, _, _ -> job.cancel() }
        job.start()
        job.join()

        assertTrue(job.isCancelled)
        assertFalse(result.isCompleted)
        assertEquals(1, docs.createNames.size)
        assertEquals(1, docs.deletedUris.size)
        assertTrue(docs.documents.isEmpty())
    }

    // ---- privacy -----------------------------------------------------------------------------

    @Test
    fun errorMessagesNeverContainRawUrisPathsOrFileNames() = runBlocking {
        stageFile(staging, "secret-video.mp4", ByteArray(32) { 1 })
        val messages = ArrayList<String>()

        val invalidTree = publisher(FakeSafDocuments()).publish(
            request(listOf(TorrentSafPublishFile("secret-video.mp4")), staging, tree = "  "),
        )
        messages.add(failed(invalidTree).error.message)

        val missing = publisher(FakeSafDocuments()).publish(
            request(listOf(TorrentSafPublishFile("secret-video.mp4")), staging.resolve("gone")),
        )
        messages.add(failed(missing).error.message)

        val traversal = publisher(FakeSafDocuments()).publish(
            request(listOf(TorrentSafPublishFile("../secret-video.mp4")), staging),
        )
        messages.add(failed(traversal).error.message)

        val securityDocs = FakeSafDocuments()
        securityDocs.onCreate = { _, _, _ -> throw SecurityException("revoked $treeUri") }
        val denied = publisher(securityDocs).publish(
            request(listOf(TorrentSafPublishFile("secret-video.mp4")), staging),
        )
        messages.add(failed(denied).error.message)

        val ioDocs = FakeSafDocuments()
        ioDocs.onCreate = { _, _, _ -> throw IOException("failed ${staging}") }
        val ioFailure = publisher(ioDocs).publish(
            request(listOf(TorrentSafPublishFile("secret-video.mp4")), staging),
        )
        messages.add(failed(ioFailure).error.message)

        val overwrite = publisher(FakeSafDocuments()).publish(
            request(
                listOf(TorrentSafPublishFile("secret-video.mp4")),
                staging,
                policy = TorrentAutoSaveConflictPolicy.OVERWRITE,
            ),
        )
        messages.add(failed(overwrite).error.message)

        assertEquals(6, messages.size)
        for (message in messages) {
            assertTrue(message.isNotBlank())
            assertFalse(message.contains(treeUri))
            assertFalse(message.contains(staging.toString()))
            assertFalse(message.contains("content://"))
            assertFalse(message.contains("secret-video.mp4"))
            assertFalse(message.contains("primary%3ADownload"))
        }
    }

    // ---- naming ------------------------------------------------------------------------------

    @Test
    fun sanitizeStripsSeparatorsTraversalAndControlCharacters() {
        assertEquals("passwd", TorrentSafNaming.sanitize("../../etc/passwd"))
        assertEquals("evil_name.mp4", TorrentSafNaming.sanitize("../../evil\u0001name.mp4"))
        assertEquals("clip.mkv", TorrentSafNaming.sanitize("a\\b\\clip.mkv"))
        assertEquals("report_v2.txt", TorrentSafNaming.sanitize("report:v2.txt"))
        assertEquals("a b.txt", TorrentSafNaming.sanitize("a\tb.txt"))
        assertEquals("safe.name.bin", TorrentSafNaming.sanitize("safe..name.bin"))
        assertEquals("_CON.txt", TorrentSafNaming.sanitize("CON.txt"))
        assertEquals("_nul", TorrentSafNaming.sanitize("nul"))
        for (raw in listOf("../../etc/passwd", "evil\u0001name.mp4", "a/b", "..", " ", "a:b")) {
            val sanitized = TorrentSafNaming.sanitize(raw)
            assertFalse("raw=$raw", sanitized.contains('/'))
            assertFalse("raw=$raw", sanitized.contains('\\'))
            assertFalse("raw=$raw", sanitized.contains(':'))
            assertFalse("raw=$raw", sanitized.contains(".."))
            assertFalse("raw=$raw", sanitized.any { it.isISOControl() })
            assertTrue("raw=$raw", sanitized.isNotBlank())
            assertNotEquals("raw=$raw", ".", sanitized)
            assertNotEquals("raw=$raw", "..", sanitized)
        }
    }

    @Test
    fun sanitizeUsesDeterministicHashFallbackWhenNothingUsableRemains() {
        for (raw in listOf("", "   ", "..", "/", "///", ".", "\u0001\u0002")) {
            val sanitized = TorrentSafNaming.sanitize(raw)
            assertTrue("raw=$raw", sanitized.startsWith("file-"))
            assertEquals("raw=$raw", 5 + 8, sanitized.length)
            assertEquals("raw=$raw", sanitized, TorrentSafNaming.sanitize(raw))
        }
        assertNotEquals(TorrentSafNaming.sanitize("..a"), TorrentSafNaming.sanitize("..b"))
    }

    @Test
    fun sanitizeTruncatesLongNamesWithoutSilentCollisions() {
        val prefix = "x".repeat(200)
        val first = TorrentSafNaming.sanitize("$prefix.one.bin")
        val second = TorrentSafNaming.sanitize("$prefix.two.bin")
        val same = TorrentSafNaming.sanitize("$prefix.one.bin")

        assertEquals(first, same)
        assertNotEquals(first, second)
        assertTrue(first.endsWith(".bin"))
        assertTrue(second.endsWith(".bin"))
        assertTrue(first.length <= TorrentSafNaming.MAX_BASE_CODE_POINTS + 1 + TorrentSafNaming.MAX_EXTENSION_LENGTH)
        assertTrue(second.length <= TorrentSafNaming.MAX_BASE_CODE_POINTS + 1 + TorrentSafNaming.MAX_EXTENSION_LENGTH)
        assertTrue(first.contains("~"))
        assertTrue(second.contains("~"))
    }

    @Test
    fun sanitizeDoesNotSplitSurrogatePairsOnTruncation() {
        val emoji = "\uD83D\uDE00"
        val raw = emoji.repeat(120) + ".txt"
        val sanitized = TorrentSafNaming.sanitize(raw)

        assertTrue(sanitized.endsWith(".txt"))
        for (index in sanitized.indices) {
            val ch = sanitized[index]
            if (ch.isHighSurrogate()) {
                assertTrue(index + 1 < sanitized.length && sanitized[index + 1].isLowSurrogate())
            }
            if (ch.isLowSurrogate()) {
                assertTrue(index > 0 && sanitized[index - 1].isHighSurrogate())
            }
        }
        val base = sanitized.removeSuffix(".txt")
        assertTrue(base.isNotEmpty())
    }

    @Test
    fun mimeTypeIsResolvedFromASmallClosedExtensionMap() {
        assertEquals("video/mp4", TorrentSafNaming.mimeTypeFor("clip.MP4"))
        assertEquals("video/x-matroska", TorrentSafNaming.mimeTypeFor("Movie 1080p.mkv"))
        assertEquals("audio/mpeg", TorrentSafNaming.mimeTypeFor("track.mp3"))
        assertEquals("image/jpeg", TorrentSafNaming.mimeTypeFor("poster.jpeg"))
        assertEquals("text/plain", TorrentSafNaming.mimeTypeFor("notes.txt"))
        assertEquals("application/zip", TorrentSafNaming.mimeTypeFor("archive.zip"))
        assertEquals("application/octet-stream", TorrentSafNaming.mimeTypeFor("payload.xyz"))
        assertEquals("application/octet-stream", TorrentSafNaming.mimeTypeFor("noextension"))
        assertEquals("application/octet-stream", TorrentSafNaming.mimeTypeFor(".mp4"))
        assertEquals(TorrentSafNaming.DEFAULT_MIME_TYPE, TorrentSafNaming.mimeTypeFor("file."))
    }

    // ---- plan helper -------------------------------------------------------------------------

    @Test
    fun planSelectsOnlyCompletedSelectedFilesInIndexOrder() {
        val job = TorrentJobState(
            id = "job-1",
            infoHash = TorrentInfoHash(v1 = "0123456789abcdef0123456789abcdef01234567"),
            displayName = "Sample Torrent",
            status = TorrentJobStatus.COMPLETED,
            files = listOf(
                TorrentFileEntry(index = 2, path = "dir/second.mp4", sizeBytes = 100, downloadedBytes = 100),
                TorrentFileEntry(index = 0, path = "first.txt", sizeBytes = 10, downloadedBytes = 10),
                TorrentFileEntry(
                    index = 1,
                    path = "skipped.bin",
                    sizeBytes = 50,
                    downloadedBytes = 50,
                    priority = TorrentPriority.SKIP,
                ),
                TorrentFileEntry(index = 3, path = "partial.bin", sizeBytes = 100, downloadedBytes = 99),
                TorrentFileEntry(index = 4, path = "empty.marker", sizeBytes = 0, downloadedBytes = 0),
            ),
        )

        val files = TorrentSafPublishPlan.publishableFiles(job)
        assertEquals(
            listOf("first.txt", "dir/second.mp4", "empty.marker"),
            files.map { it.relativePath },
        )
        assertTrue(files.all { it.displayName == null })

        val built = TorrentSafPublishPlan.request(job, staging, treeUri)
        assertEquals(treeUri, built.treeUri)
        assertEquals(staging, built.stagingRoot)
        assertEquals(TorrentAutoSaveConflictPolicy.KEEP_BOTH, built.conflictPolicy)
        assertEquals(files, built.files)

        val withPolicy = TorrentSafPublishPlan.request(
            job,
            staging,
            treeUri,
            TorrentAutoSaveConflictPolicy.SKIP_EXISTING,
        )
        assertEquals(TorrentAutoSaveConflictPolicy.SKIP_EXISTING, withPolicy.conflictPolicy)
    }

    @Test
    fun planOfAJobWithoutCompletedFilesProducesAnEmptyRequest() {
        val job = TorrentJobState(
            id = "job-2",
            infoHash = TorrentInfoHash(v2 = "a".repeat(64)),
            displayName = "Nothing Ready",
            status = TorrentJobStatus.DOWNLOADING,
            files = listOf(
                TorrentFileEntry(index = 0, path = "a.bin", sizeBytes = 100, downloadedBytes = 10),
                TorrentFileEntry(
                    index = 1,
                    path = "b.bin",
                    sizeBytes = 100,
                    downloadedBytes = 100,
                    priority = TorrentPriority.SKIP,
                ),
            ),
        )

        assertTrue(TorrentSafPublishPlan.publishableFiles(job).isEmpty())
        assertTrue(TorrentSafPublishPlan.request(job, staging, treeUri).files.isEmpty())
    }

    // ---- helpers -----------------------------------------------------------------------------

    private fun publisher(
        documents: TorrentSafDocuments,
        chunkSize: Int = TorrentSafPublisher.DEFAULT_CHUNK_SIZE,
    ): TorrentSafPublisher = TorrentSafPublisher(documents, Dispatchers.IO, chunkSize)

    private fun request(
        files: List<TorrentSafPublishFile>,
        stagingRoot: Path,
        tree: String = treeUri,
        policy: TorrentAutoSaveConflictPolicy = TorrentAutoSaveConflictPolicy.KEEP_BOTH,
    ): TorrentSafPublishRequest = TorrentSafPublishRequest(
        treeUri = tree,
        stagingRoot = stagingRoot,
        files = files,
        conflictPolicy = policy,
    )

    private fun published(result: TorrentSafPublishResult): TorrentSafPublishResult.Published {
        assertTrue("Expected Published but was $result", result is TorrentSafPublishResult.Published)
        return result as TorrentSafPublishResult.Published
    }

    private fun failed(result: TorrentSafPublishResult): TorrentSafPublishResult.Failed {
        assertTrue("Expected Failed but was $result", result is TorrentSafPublishResult.Failed)
        return result as TorrentSafPublishResult.Failed
    }

    private fun stageFile(root: Path, relativePath: String, bytes: ByteArray): Path {
        val target = root.resolve(relativePath)
        Files.createDirectories(target.parent)
        Files.write(target, bytes)
        return target
    }

    private fun deleteTree(root: Path) {
        if (!Files.exists(root)) return
        Files.walk(root).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { path ->
                try {
                    Files.deleteIfExists(path)
                } catch (_: IOException) {
                    // Best-effort test cleanup.
                }
            }
        }
    }

    /**
     * In-memory SAF provider stand-in. It behaves like a real documents provider on create:
     * duplicate display names inside one tree receive a unique `Name (n).ext` stored name while
     * the requested name is still recorded. Hooks let tests inject SecurityException /
     * IOException, return nulls, or observe writes.
     */
    private class FakeSafDocuments : TorrentSafDocuments {
        class StoredDocument(
            val documentUri: String,
            val treeUri: String,
            val mimeType: String,
            val requestedName: String,
            val storedName: String,
        ) {
            private val content = ByteArrayOutputStream()
            var written: Long = 0L
            var writeCalls: Int = 0
            var maxWriteChunk: Int = 0

            fun bytes(): ByteArray = content.toByteArray()

            fun write(bytes: ByteArray, offset: Int, length: Int) {
                content.write(bytes, offset, length)
                written += length
                writeCalls++
                maxWriteChunk = maxOf(maxWriteChunk, length)
            }
        }

        val documents = LinkedHashMap<String, StoredDocument>()
        val createNames = ArrayList<String>()
        val createMimeTypes = ArrayList<String>()
        val deletedUris = ArrayList<String>()
        var findCalls = 0
        var lastFindName: String? = null
        var createReturnsNull = false
        var openReturnsNull = false
        var onCreate: ((String, String, String) -> Unit)? = null
        var onOpen: ((String) -> Unit)? = null
        var onWrite: ((String, Long, Int) -> Unit)? = null
        var onFind: ((String, String) -> Unit)? = null
        private var nextId = 1

        override fun createDocument(treeUri: String, mimeType: String, displayName: String): String? {
            createNames.add(displayName)
            createMimeTypes.add(mimeType)
            onCreate?.invoke(treeUri, mimeType, displayName)
            if (createReturnsNull) return null
            val id = nextId++
            val uri = "content://fake.test/tree/primary/document/$id"
            documents[uri] = StoredDocument(
                documentUri = uri,
                treeUri = treeUri,
                mimeType = mimeType,
                requestedName = displayName,
                storedName = uniqueName(treeUri, displayName),
            )
            return uri
        }

        override fun openOutputStream(documentUri: String): OutputStream? {
            onOpen?.invoke(documentUri)
            if (openReturnsNull) return null
            val document = documents[documentUri] ?: throw IOException("missing document")
            return object : OutputStream() {
                override fun write(b: Int) {
                    write(byteArrayOf(b.toByte()), 0, 1)
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (len == 0) return
                    onWrite?.invoke(documentUri, document.written + len, len)
                    document.write(b, off, len)
                }
            }
        }

        override fun deleteDocument(documentUri: String): Boolean {
            deletedUris.add(documentUri)
            return documents.remove(documentUri) != null
        }

        override fun findDocument(treeUri: String, displayName: String): String? {
            findCalls++
            lastFindName = displayName
            onFind?.invoke(treeUri, displayName)
            return documents.values
                .firstOrNull { it.treeUri == treeUri && it.storedName == displayName }
                ?.documentUri
        }

        fun addExisting(treeUri: String, displayName: String, content: ByteArray = ByteArray(0)): String {
            val id = nextId++
            val uri = "content://fake.test/tree/primary/document/$id"
            val document = StoredDocument(
                documentUri = uri,
                treeUri = treeUri,
                mimeType = TorrentSafNaming.DEFAULT_MIME_TYPE,
                requestedName = displayName,
                storedName = displayName,
            )
            if (content.isNotEmpty()) document.write(content, 0, content.size)
            documents[uri] = document
            return uri
        }

        private fun uniqueName(treeUri: String, requested: String): String {
            val taken = documents.values.filter { it.treeUri == treeUri }.map { it.storedName }.toSet()
            if (requested !in taken) return requested
            val dot = requested.lastIndexOf('.')
            val base = if (dot > 0) requested.substring(0, dot) else requested
            val extension = if (dot > 0) requested.substring(dot) else ""
            var counter = 2
            while (true) {
                val candidate = "$base ($counter)$extension"
                if (candidate !in taken) return candidate
                counter++
            }
        }
    }
}
