package com.hyperdm.downloads.torrent

import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class TorrentFileScoperTest {

    private lateinit var root: Path
    private lateinit var outside: Path

    @Before
    fun setUp() {
        root = Files.createTempDirectory("hyperdm-w1104-scoper-root-")
        outside = Files.createTempDirectory("hyperdm-w1104-scoper-outside-")
    }

    @After
    fun tearDown() {
        deleteTree(root)
        deleteTree(outside)
    }

    @Test
    fun planIsDryRunAndListsOnlyOwnedTargets() {
        writeFile("Movie/movie.mkv", "movie-bytes")
        writeFile("Movie/sub.srt", "subtitle-bytes")
        writeFile("Movie/notes.txt", "sibling in torrent folder")
        writeFile("other.mp4", "unrelated sibling")
        val job = jobWith(
            entry(0, "Movie/movie.mkv"),
            entry(1, "Movie/sub.srt"),
        )

        val plan = TorrentFileScoper.plan(job, root)

        assertEquals(
            listOf(
                "Movie/movie.mkv" to TorrentOwnedFileKind.TORRENT_FILE,
                "Movie/sub.srt" to TorrentOwnedFileKind.TORRENT_FILE,
            ),
            plan.filesToDelete.map { it.relativePath to it.kind },
        )
        assertEquals(listOf("Movie"), plan.directoriesToPrune.map { it.relativePath })
        assertEquals(
            listOf(
                "Movie/movie.mkv.parts" to TorrentFileSkipReason.NOT_FOUND,
                "Movie/sub.srt.parts" to TorrentFileSkipReason.NOT_FOUND,
            ),
            plan.skipped.map { it.relativePath to it.reason },
        )
        assertTrue(plan.refused.isEmpty())
        assertTrue(plan.hasRemovals)
        assertTrue(plan.actions.none { it.relativePath == "other.mp4" || it.relativePath == "Movie/notes.txt" })

        // Dry run: nothing was removed.
        assertTrue(Files.isRegularFile(root.resolve("Movie/movie.mkv")))
        assertTrue(Files.isRegularFile(root.resolve("Movie/sub.srt")))
        assertTrue(Files.isRegularFile(root.resolve("Movie/notes.txt")))
        assertTrue(Files.isRegularFile(root.resolve("other.mp4")))
    }

    @Test
    fun executeRemovesOwnedFilesAndKeepsSiblingsAndNonEmptyDirectory() {
        writeFile("Movie/movie.mkv", "movie-bytes")
        writeFile("Movie/sub.srt", "subtitle-bytes")
        writeFile("Movie/notes.txt", "sibling in torrent folder")
        writeFile("other.mp4", "unrelated sibling")
        val job = jobWith(
            entry(0, "Movie/movie.mkv"),
            entry(1, "Movie/sub.srt"),
        )

        val report = TorrentFileScoper.execute(TorrentFileScoper.plan(job, root))

        assertEquals(
            listOf(
                "Movie/movie.mkv" to TorrentOwnedFileKind.TORRENT_FILE,
                "Movie/sub.srt" to TorrentOwnedFileKind.TORRENT_FILE,
            ),
            report.removedFiles.map { it.relativePath to it.kind },
        )
        assertEquals(listOf("Movie" to TorrentFileSkipReason.DIRECTORY_NOT_EMPTY), report.skipped.filter {
            it.reason == TorrentFileSkipReason.DIRECTORY_NOT_EMPTY
        }.map { it.relativePath to it.reason })
        assertTrue(report.refused.isEmpty())
        assertTrue(report.failed.isEmpty())
        assertFalse(report.cancelled)
        assertEquals(0, report.remaining.size)
        assertTrue(report.isComplete)

        assertFalse(Files.exists(root.resolve("Movie/movie.mkv")))
        assertFalse(Files.exists(root.resolve("Movie/sub.srt")))
        assertTrue(Files.isRegularFile(root.resolve("Movie/notes.txt")))
        assertTrue(Files.isRegularFile(root.resolve("other.mp4")))
        assertTrue(Files.isDirectory(root.resolve("Movie")))
        assertTrue(Files.isDirectory(root))
    }

    @Test
    fun removesEmptyOwnedDirectoriesButNeverTheSaveRoot() {
        writeFile("Pack/ep1.mkv", "one")
        writeFile("Pack/Extras/ep2.srt", "two")
        writeFile("solo.bin", "solo")
        val job = jobWith(
            entry(0, "Pack/ep1.mkv"),
            entry(1, "Pack/Extras/ep2.srt"),
            entry(2, "solo.bin"),
        )

        val plan = TorrentFileScoper.plan(job, root)
        assertEquals(
            listOf("Pack", "Pack/Extras"),
            plan.directoriesToPrune.map { it.relativePath }.sorted(),
        )

        val report = TorrentFileScoper.execute(plan)

        assertEquals(
            listOf("Pack/Extras", "Pack"),
            report.removedDirectories.map { it.relativePath },
        )
        assertEquals(
            listOf("Pack/Extras/ep2.srt", "Pack/ep1.mkv", "solo.bin"),
            report.removedFiles.map { it.relativePath }.sorted(),
        )
        assertFalse(Files.exists(root.resolve("Pack")))
        assertFalse(Files.exists(root.resolve("solo.bin")))
        assertTrue(Files.isDirectory(root))
        assertTrue(report.isComplete)
    }

    @Test
    fun cleansUpPartsSidecarsAsFileAndDirectory() {
        writeFile("Movie/movie.mkv", "movie-bytes")
        writeFile("Movie/movie.mkv.parts", "partial-bytes")
        writeFile("Movie/extras.zip", "zip-bytes")
        writeFile("Movie/extras.zip.parts/seg0.download", "seg0")
        writeFile("Movie/extras.zip.parts/chunk/seg1.download", "seg1")
        writeFile("Movie/notes.txt", "sibling in torrent folder")
        val job = jobWith(
            entry(0, "Movie/movie.mkv"),
            entry(1, "Movie/extras.zip"),
        )

        val plan = TorrentFileScoper.plan(job, root)

        assertEquals(
            listOf(
                "Movie/extras.zip" to TorrentOwnedFileKind.TORRENT_FILE,
                "Movie/extras.zip.parts/chunk/seg1.download" to TorrentOwnedFileKind.PARTIAL_FILE,
                "Movie/extras.zip.parts/seg0.download" to TorrentOwnedFileKind.PARTIAL_FILE,
                "Movie/movie.mkv" to TorrentOwnedFileKind.TORRENT_FILE,
                "Movie/movie.mkv.parts" to TorrentOwnedFileKind.PARTIAL_FILE,
            ),
            plan.filesToDelete.map { it.relativePath to it.kind },
        )
        assertEquals(
            listOf("Movie", "Movie/extras.zip.parts", "Movie/extras.zip.parts/chunk"),
            plan.directoriesToPrune.map { it.relativePath }.sorted(),
        )
        assertTrue(plan.refused.isEmpty())
        // The planned prune list carries no duplicates.
        assertEquals(
            plan.directoriesToPrune.size,
            plan.directoriesToPrune.map { it.relativePath }.distinct().size,
        )

        val report = TorrentFileScoper.execute(plan)

        assertTrue(report.failed.isEmpty())
        assertTrue(report.refused.isEmpty())
        assertEquals(5, report.removedFileCount)
        assertEquals(
            listOf("Movie/extras.zip.parts/chunk", "Movie/extras.zip.parts"),
            report.removedDirectories.map { it.relativePath },
        )
        assertEquals(
            listOf("Movie" to TorrentFileSkipReason.DIRECTORY_NOT_EMPTY),
            report.skipped.filter { it.reason == TorrentFileSkipReason.DIRECTORY_NOT_EMPTY }
                .map { it.relativePath to it.reason },
        )
        assertFalse(Files.exists(root.resolve("Movie/extras.zip")))
        assertFalse(Files.exists(root.resolve("Movie/extras.zip.parts")))
        assertFalse(Files.exists(root.resolve("Movie/movie.mkv")))
        assertFalse(Files.exists(root.resolve("Movie/movie.mkv.parts")))
        assertTrue(Files.isRegularFile(root.resolve("Movie/notes.txt")))
        assertTrue(Files.isDirectory(root.resolve("Movie")))
    }

    @Test
    fun toleratesMissingFilesAndDirectories() {
        writeFile("sibling.txt", "keep me")
        val job = jobWith(
            entry(0, "Ghost/one.bin"),
            entry(1, "ghost2.bin"),
        )

        val plan = TorrentFileScoper.plan(job, root)
        assertTrue(plan.filesToDelete.isEmpty())
        assertTrue(plan.directoriesToPrune.isEmpty())
        assertTrue(plan.refused.isEmpty())
        assertEquals(
            listOf(
                "Ghost/one.bin" to TorrentFileSkipReason.NOT_FOUND,
                "Ghost/one.bin.parts" to TorrentFileSkipReason.NOT_FOUND,
                "ghost2.bin" to TorrentFileSkipReason.NOT_FOUND,
                "ghost2.bin.parts" to TorrentFileSkipReason.NOT_FOUND,
            ),
            plan.skipped.map { it.relativePath to it.reason },
        )

        val report = TorrentFileScoper.execute(plan)
        assertTrue(report.removedFiles.isEmpty())
        assertTrue(report.removedDirectories.isEmpty())
        assertTrue(report.refused.isEmpty())
        assertTrue(report.failed.isEmpty())
        assertTrue(report.isComplete)
        assertFalse(Files.exists(root.resolve("Ghost")))
        assertTrue(Files.isRegularFile(root.resolve("sibling.txt")))
    }

    @Test
    fun refusesTraversalAbsoluteAndAliasPaths() {
        writeFile(outside, "victim.txt", "do not touch")
        val outsideFile = outside.resolve("victim.txt")
        val unsafePaths = listOf(
            "../" + outside.fileName.toString() + "/victim.txt",
            "../victim.txt",
            outsideFile.toString(),
            outsideFile.toString().replace('\\', '/'),
            "/etc/evil.txt",
            "C:/Windows/evil.txt",
            "C:evil.txt",
            "a\\b.txt",
            "a\u0000b.txt",
            "a/./b.txt",
            "a/../b.txt",
            "",
            "file.txt:stream",
            "trailing.",
            "trailing ",
            "CON",
            "sub/NUL.txt",
            "com1.txt",
        )
        val jobRoot = root

        val plan = TorrentFileScoper.planForPaths(jobRoot, unsafePaths)

        assertTrue(plan.filesToDelete.isEmpty())
        assertTrue(plan.directoriesToPrune.isEmpty())
        assertEquals(unsafePaths.size, plan.refused.size)
        assertEquals(
            unsafePaths,
            plan.refused.map { it.relativePath },
        )
        assertTrue(plan.refused.all { it.reason == TorrentFileRefusalReason.UNSAFE_RELATIVE_PATH })

        val report = TorrentFileScoper.execute(plan)
        assertTrue(report.removedFiles.isEmpty())
        assertTrue(report.removedDirectories.isEmpty())
        assertTrue(report.failed.isEmpty())
        assertEquals(unsafePaths.size, report.refused.size)
        assertTrue(Files.isRegularFile(outsideFile))
        assertEquals("do not touch", Files.readString(outsideFile))
        assertTrue(Files.isDirectory(root))
    }

    @Test
    fun acceptsOrdinaryNestedRelativePaths() {
        writeFile("Movie/2024/movie.name-1080p.mkv", "bytes")
        val plan = TorrentFileScoper.planForPaths(root, listOf("Movie/2024/movie.name-1080p.mkv"))
        assertEquals(
            listOf("Movie/2024/movie.name-1080p.mkv"),
            plan.filesToDelete.map { it.relativePath },
        )
        assertTrue(plan.refused.isEmpty())
    }

    @Test
    fun refusesWhenSaveRootIsMissingOrNotADirectory() {
        val missing = root.resolve("does-not-exist")
        val missingPlan = TorrentFileScoper.planForPaths(missing, listOf("a.txt"))
        assertTrue(missingPlan.filesToDelete.isEmpty())
        assertTrue(missingPlan.refused.isNotEmpty())
        assertTrue(
            missingPlan.refused.all { it.reason == TorrentFileRefusalReason.SAVE_ROOT_UNAVAILABLE },
        )
        val missingReport = TorrentFileScoper.execute(missingPlan)
        assertTrue(missingReport.refused.all { it.reason == TorrentFileRefusalReason.SAVE_ROOT_UNAVAILABLE })
        assertFalse(Files.exists(missing))

        val notADirectory = root.resolve("plain-file.txt")
        writeFile(root, "plain-file.txt", "file")
        val filePlan = TorrentFileScoper.planForPaths(notADirectory, listOf("a.txt"))
        assertTrue(
            filePlan.refused.all { it.reason == TorrentFileRefusalReason.SAVE_ROOT_UNAVAILABLE },
        )
        val fileReport = TorrentFileScoper.execute(filePlan)
        assertTrue(fileReport.removedFiles.isEmpty())
        assertTrue(Files.isRegularFile(notADirectory))
    }

    @Test
    fun refusesWhenSaveRootDisappearsBetweenPlanAndExecution() {
        writeFile("Movie/movie.mkv", "movie-bytes")
        val job = jobWith(entry(0, "Movie/movie.mkv"))
        val plan = TorrentFileScoper.plan(job, root)
        deleteTree(root)

        val report = TorrentFileScoper.execute(plan)

        assertTrue(report.removedFiles.isEmpty())
        assertTrue(report.removedDirectories.isEmpty())
        assertTrue(report.refused.isNotEmpty())
        assertTrue(
            report.refused.all { it.reason == TorrentFileRefusalReason.SAVE_ROOT_UNAVAILABLE },
        )
        assertFalse(Files.exists(root))
    }

    @Test
    fun deselectedFilesAreLeftAloneUnlessExplicitlyIncluded() {
        writeFile("SkipMe.bin", "user already had this file")
        writeFile("Keep.mkv", "torrent output")
        writeFile("SkipMe.bin.parts", "stale partial for skipped file")
        val job = jobWith(
            entry(0, "SkipMe.bin", TorrentPriority.SKIP),
            entry(1, "Keep.mkv"),
        )

        val defaultPlan = TorrentFileScoper.plan(job, root)
        assertEquals(listOf("Keep.mkv"), defaultPlan.filesToDelete.map { it.relativePath })
        assertTrue(defaultPlan.actions.none { it.relativePath.startsWith("SkipMe.bin") })

        val defaultReport = TorrentFileScoper.execute(defaultPlan)
        assertTrue(defaultReport.failed.isEmpty())
        assertFalse(Files.exists(root.resolve("Keep.mkv")))
        assertTrue(Files.isRegularFile(root.resolve("SkipMe.bin")))
        assertTrue(Files.isRegularFile(root.resolve("SkipMe.bin.parts")))

        val explicitPlan = TorrentFileScoper.plan(job, root, includeDeselected = true)
        assertEquals(
            listOf("SkipMe.bin", "SkipMe.bin.parts"),
            explicitPlan.filesToDelete.map { it.relativePath }.sorted(),
        )
        val explicitReport = TorrentFileScoper.execute(explicitPlan)
        assertTrue(explicitReport.failed.isEmpty())
        assertFalse(Files.exists(root.resolve("SkipMe.bin")))
        assertFalse(Files.exists(root.resolve("SkipMe.bin.parts")))
    }

    @Test
    fun cancellationStopsBetweenActionsAndReportsRemaining() {
        writeFile("a.bin", "a")
        writeFile("b.bin", "b")
        writeFile("c.bin", "c")
        val job = jobWith(
            entry(0, "a.bin"),
            entry(1, "b.bin"),
            entry(2, "c.bin"),
        )
        val plan = TorrentFileScoper.plan(job, root)

        var checks = 0
        val report = TorrentFileScoper.execute(plan) {
            checks++
            checks > 2
        }

        assertTrue(report.cancelled)
        assertEquals(listOf("a.bin"), report.removedFiles.map { it.relativePath })
        assertFalse(Files.exists(root.resolve("a.bin")))
        assertTrue(Files.isRegularFile(root.resolve("b.bin")))
        assertTrue(Files.isRegularFile(root.resolve("c.bin")))
        assertEquals(plan.actions.size - 2, report.remaining.size)
        assertEquals(
            TorrentFileRemovalAction.DeleteFile("b.bin", TorrentOwnedFileKind.TORRENT_FILE),
            report.remaining.first(),
        )
        assertFalse(report.isComplete)
        assertTrue(report.failed.isEmpty())
    }

    @Test
    fun directoryInPlaceOfOwnedFileIsSkippedNotDeletedRecursively() {
        writeFile("video.mp4/inner.txt", "user folder content")
        val job = jobWith(entry(0, "video.mp4"))

        val plan = TorrentFileScoper.plan(job, root)
        assertTrue(plan.filesToDelete.isEmpty())
        assertTrue(
            plan.skipped.any {
                it.relativePath == "video.mp4" && it.reason == TorrentFileSkipReason.NOT_A_REGULAR_FILE
            },
        )

        val report = TorrentFileScoper.execute(plan)
        assertTrue(report.removedFiles.isEmpty())
        assertTrue(report.removedDirectories.isEmpty())
        assertTrue(report.failed.isEmpty())
        assertTrue(Files.isDirectory(root.resolve("video.mp4")))
        assertTrue(Files.isRegularFile(root.resolve("video.mp4/inner.txt")))
    }

    @Test
    fun symlinkTargetIsRefusedWithoutFollowingIt() {
        requireSymlinkSupport()
        writeFile(outside, "victim.txt", "do not touch")
        val link = root.resolve("link.txt")
        Files.createSymbolicLink(link, outside.resolve("victim.txt"))

        val plan = TorrentFileScoper.planForPaths(root, listOf("link.txt"))
        assertTrue(
            plan.refused.any {
                it.relativePath == "link.txt" && it.reason == TorrentFileRefusalReason.SYMLINK_ESCAPE
            },
        )
        assertTrue(plan.filesToDelete.isEmpty())

        val report = TorrentFileScoper.execute(plan)
        assertTrue(report.removedFiles.isEmpty())
        assertTrue(report.failed.isEmpty())
        assertTrue(Files.isSymbolicLink(link))
        assertEquals("do not touch", Files.readString(outside.resolve("victim.txt")))
    }

    @Test
    fun symlinkAncestorDirectoryIsRefusedWithoutFollowingIt() {
        requireSymlinkSupport()
        writeFile(outside, "victim.txt", "do not touch")
        val linkDir = root.resolve("linkdir")
        Files.createSymbolicLink(linkDir, outside)

        val plan = TorrentFileScoper.planForPaths(root, listOf("linkdir/victim.txt"))
        assertTrue(plan.filesToDelete.isEmpty())
        assertTrue(
            plan.refused.any {
                it.relativePath == "linkdir/victim.txt" && it.reason == TorrentFileRefusalReason.SYMLINK_ESCAPE
            },
        )

        val report = TorrentFileScoper.execute(plan)
        assertTrue(report.removedFiles.isEmpty())
        assertTrue(report.failed.isEmpty())
        assertTrue(Files.isSymbolicLink(linkDir))
        assertEquals("do not touch", Files.readString(outside.resolve("victim.txt")))
    }

    @Test
    fun partsDirectoryContainingASymlinkIsRefusedAsAWhole() {
        requireSymlinkSupport()
        writeFile(outside, "victim.txt", "do not touch")
        writeFile("Movie/x.mkv", "x")
        writeFile("Movie/x.mkv.parts/seg0.download", "seg0")
        val link = root.resolve("Movie/x.mkv.parts/escape")
        Files.createSymbolicLink(link, outside.resolve("victim.txt"))

        val plan = TorrentFileScoper.plan(jobWith(entry(0, "Movie/x.mkv")), root)
        assertTrue(
            plan.refused.any {
                it.relativePath == "Movie/x.mkv.parts" && it.reason == TorrentFileRefusalReason.SYMLINK_ESCAPE
            },
        )
        assertEquals(listOf("Movie/x.mkv"), plan.filesToDelete.map { it.relativePath })

        val report = TorrentFileScoper.execute(plan)
        assertTrue(report.failed.isEmpty())
        assertFalse(Files.exists(root.resolve("Movie/x.mkv")))
        assertTrue(Files.isSymbolicLink(link))
        assertTrue(Files.isRegularFile(root.resolve("Movie/x.mkv.parts/seg0.download")))
        assertEquals("do not touch", Files.readString(outside.resolve("victim.txt")))
    }

    @Test
    fun symlinkSwappedInAfterPlanningIsRefusedAtExecution() {
        requireSymlinkSupport()
        writeFile(outside, "victim.txt", "do not touch")
        writeFile("file.bin", "original")
        val plan = TorrentFileScoper.planForPaths(root, listOf("file.bin"), includePartialSidecars = false)
        assertEquals(listOf("file.bin"), plan.filesToDelete.map { it.relativePath })

        val target = root.resolve("file.bin")
        Files.delete(target)
        Files.createSymbolicLink(target, outside.resolve("victim.txt"))

        val report = TorrentFileScoper.execute(plan)
        assertTrue(report.removedFiles.isEmpty())
        assertTrue(report.failed.isEmpty())
        assertTrue(
            report.refused.any {
                it.relativePath == "file.bin" && it.reason == TorrentFileRefusalReason.SYMLINK_ESCAPE
            },
        )
        assertTrue(Files.isSymbolicLink(target))
        assertEquals("do not touch", Files.readString(outside.resolve("victim.txt")))
    }

    @Test
    fun partialSidecarsCanBeSkippedAndUseACustomSuffix() {
        writeFile("movie.mkv", "movie")
        writeFile("movie.mkv.part", "partial")
        writeFile("movie.mkv.parts", "other partial")

        val customPlan = TorrentFileScoper.planForPaths(root, listOf("movie.mkv"), partialSuffix = ".part")
        assertEquals(
            listOf("movie.mkv" to TorrentOwnedFileKind.TORRENT_FILE, "movie.mkv.part" to TorrentOwnedFileKind.PARTIAL_FILE),
            customPlan.filesToDelete.map { it.relativePath to it.kind },
        )

        val noSidecars = TorrentFileScoper.planForPaths(
            root,
            listOf("movie.mkv"),
            includePartialSidecars = false,
        )
        assertEquals(listOf("movie.mkv"), noSidecars.filesToDelete.map { it.relativePath })

        assertThrows(IllegalArgumentException::class.java) {
            TorrentFileScoper.planForPaths(root, listOf("movie.mkv"), partialSuffix = "")
        }
        assertThrows(IllegalArgumentException::class.java) {
            TorrentFileScoper.planForPaths(root, listOf("movie.mkv"), partialSuffix = ".parts/x")
        }
        assertThrows(IllegalArgumentException::class.java) {
            TorrentFileScoper.planForPaths(root, listOf("movie.mkv"), partialSuffix = ".parts.")
        }
    }

    @Test
    fun reportPathsAreTorrentRelativeOnly() {
        writeFile("Movie/movie.mkv", "movie-bytes")
        val report = TorrentFileScoper.remove(jobWith(entry(0, "Movie/movie.mkv")), root)
        val rootText = root.toAbsolutePath().toString()
        assertTrue(report.outcomes.isNotEmpty())
        for (outcome in report.outcomes) {
            assertFalse(outcome.relativePath.contains(rootText))
            assertFalse(outcome.relativePath.startsWith("/"))
            assertFalse(outcome.relativePath.contains("\\"))
        }
        assertTrue(report.removedFiles.any { it.relativePath == "Movie/movie.mkv" })
    }

    private fun entry(
        index: Int,
        path: String,
        priority: TorrentPriority = TorrentPriority.NORMAL,
    ): TorrentFileEntry = TorrentFileEntry(
        index = index,
        path = path,
        sizeBytes = 100L,
        downloadedBytes = 50L,
        priority = priority,
    )

    private fun jobWith(vararg files: TorrentFileEntry): TorrentJobState = TorrentJobState(
        id = "job-w1104",
        infoHash = TorrentInfoHash(v1 = "a".repeat(40)),
        displayName = "Scoper Test Torrent",
        status = TorrentJobStatus.DOWNLOADING,
        files = files.toList(),
    )

    private fun writeFile(relativePath: String, content: String) {
        writeFile(root, relativePath, content)
    }

    private fun writeFile(base: Path, relativePath: String, content: String) {
        val target = base.resolve(relativePath)
        Files.createDirectories(target.parent)
        Files.writeString(target, content)
    }

    private fun requireSymlinkSupport() {
        val probe = root.resolve("symlink-probe")
        val created = try {
            Files.createSymbolicLink(probe, outside)
            true
        } catch (_: UnsupportedOperationException) {
            false
        } catch (_: FileSystemException) {
            false
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (created) {
            Files.deleteIfExists(probe)
        }
        assumeTrue("Symbolic links are not available in this environment", created)
    }

    private fun deleteTree(path: Path) {
        try {
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
            Files.walk(path).use { stream ->
                stream.sorted(Comparator.reverseOrder()).forEach { candidate ->
                    try {
                        Files.deleteIfExists(candidate)
                    } catch (_: IOException) {
                        // Best effort test cleanup.
                    }
                }
            }
        } catch (_: IOException) {
            // Best effort test cleanup.
        }
    }
}
