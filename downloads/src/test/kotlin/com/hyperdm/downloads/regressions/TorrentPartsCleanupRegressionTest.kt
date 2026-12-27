package com.hyperdm.downloads.regressions

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.torrent.TorrentFileEntry
import com.hyperdm.downloads.torrent.TorrentFileRefusalReason
import com.hyperdm.downloads.torrent.TorrentFileRemovalOutcome
import com.hyperdm.downloads.torrent.TorrentFileScoper
import com.hyperdm.downloads.torrent.TorrentFileSkipReason
import com.hyperdm.downloads.torrent.TorrentInfoHash
import com.hyperdm.downloads.torrent.TorrentJobState
import com.hyperdm.downloads.torrent.TorrentJobStatus
import com.hyperdm.downloads.torrent.TorrentOwnedFileKind
import com.hyperdm.downloads.torrent.TorrentPriority
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Wave 15 regression tests for leftover `.parts` cleanup and scope (catalog 2.10.12), exercised
 * through the real [TorrentFileScoper] plan/execute logic on a real temporary save folder.
 *
 * The scoper owns the `.parts` sidecar (`<file>.parts`, a file or a directory) of each selected
 * torrent file and nothing else: sibling files, look-alike names (`x.parts.bak`, `x.parts2`,
 * `x.parts/../other` style primes), other files' `.parts` sidecars and deselected entries must
 * survive a torrent removal.
 */
class TorrentPartsCleanupRegressionTest {

    private lateinit var root: Path

    @Before
    fun setUp() {
        root = Files.createTempDirectory("hyperdm-w1505-parts-")
    }

    @After
    fun tearDown() {
        deleteTree(root)
    }

    @Test
    fun `leftover parts of the torrent are removed while sibling and look-alike parts survive`() {
        writeFile("Movie/movie.mkv", "finished-movie")
        writeFile("Movie/movie.mkv.parts", "stale-partial-for-movie")
        // Leftover sidecar directory whose finished file was already removed.
        writeFile("Movie/extras.zip.parts/seg0.download", "seg0")
        writeFile("Movie/extras.zip.parts/chunk/seg1.download", "seg1")
        // Siblings that are NOT owned by the torrent, including look-alike names.
        writeFile("Movie/other.mkv.parts", "other-torrent-partial")
        writeFile("Movie/movie.mkv.parts.bak", "backup")
        writeFile("Movie/movie.mkv.parts2", "lookalike-name")
        writeFile("Movie/movie.mkv.parts-old", "lookalike-old")
        writeFile("Movie/extras.zip.parts.keep/kept.bin", "kept")
        writeFile("Movie/notes.txt", "sibling-notes")
        writeFile("unrelated.parts", "root-level-sibling")
        val job = jobWith(
            entry(0, "Movie/movie.mkv"),
            entry(1, "Movie/extras.zip"),
        )

        val plan = TorrentFileScoper.plan(job, root)

        assertThat(plan.filesToDelete.map { it.relativePath to it.kind }).containsExactly(
            "Movie/movie.mkv" to TorrentOwnedFileKind.TORRENT_FILE,
            "Movie/movie.mkv.parts" to TorrentOwnedFileKind.PARTIAL_FILE,
            "Movie/extras.zip.parts/seg0.download" to TorrentOwnedFileKind.PARTIAL_FILE,
            "Movie/extras.zip.parts/chunk/seg1.download" to TorrentOwnedFileKind.PARTIAL_FILE,
        )
        assertThat(plan.refused).isEmpty()

        val report = TorrentFileScoper.execute(plan)

        assertThat(report.failed).isEmpty()
        assertThat(report.refused).isEmpty()
        assertThat(report.removedFiles.map { it.relativePath }).containsExactly(
            "Movie/movie.mkv",
            "Movie/movie.mkv.parts",
            "Movie/extras.zip.parts/seg0.download",
            "Movie/extras.zip.parts/chunk/seg1.download",
        )
        // Owned sidecars are gone, main file is gone, the missing main file of extras.zip is skipped.
        assertFalse(Files.exists(root.resolve("Movie/movie.mkv")))
        assertFalse(Files.exists(root.resolve("Movie/movie.mkv.parts")))
        assertFalse(Files.exists(root.resolve("Movie/extras.zip.parts")))
        assertThat(report.skipped.map { it.relativePath to it.reason }).contains(
            "Movie/extras.zip" to TorrentFileSkipReason.NOT_FOUND,
        )
        // Every sibling and look-alike file survived with its bytes intact.
        assertThat(read("Movie/other.mkv.parts")).isEqualTo("other-torrent-partial")
        assertThat(read("Movie/movie.mkv.parts.bak")).isEqualTo("backup")
        assertThat(read("Movie/movie.mkv.parts2")).isEqualTo("lookalike-name")
        assertThat(read("Movie/movie.mkv.parts-old")).isEqualTo("lookalike-old")
        assertThat(read("Movie/extras.zip.parts.keep/kept.bin")).isEqualTo("kept")
        assertThat(read("Movie/notes.txt")).isEqualTo("sibling-notes")
        assertThat(read("unrelated.parts")).isEqualTo("root-level-sibling")
        // The non-empty torrent directory and the save root itself are never removed.
        assertTrue(Files.isDirectory(root.resolve("Movie")))
        assertTrue(Files.isDirectory(root))
    }

    @Test
    fun `stale parts cleanup works when the finished file no longer exists`() {
        writeFile("video.mp4.parts", "leftover-after-main-was-deleted")
        writeFile("keep.txt", "sibling")

        val plan = TorrentFileScoper.plan(jobWith(entry(0, "video.mp4")), root)

        assertThat(plan.filesToDelete.map { it.relativePath to it.kind })
            .containsExactly("video.mp4.parts" to TorrentOwnedFileKind.PARTIAL_FILE)
        assertThat(plan.skipped.map { it.relativePath to it.reason })
            .contains("video.mp4" to TorrentFileSkipReason.NOT_FOUND)

        val report = TorrentFileScoper.execute(plan)

        assertThat(report.failed).isEmpty()
        assertThat(report.removedFiles.map { it.relativePath }).containsExactly("video.mp4.parts")
        assertFalse(Files.exists(root.resolve("video.mp4.parts")))
        assertThat(read("keep.txt")).isEqualTo("sibling")
        assertTrue(report.isComplete)
    }

    @Test
    fun `planning never deletes and execution is what removes the leftover parts`() {
        writeFile("clip.mp4.parts", "partial")

        val plan = TorrentFileScoper.planForPaths(root, listOf("clip.mp4"))

        assertThat(plan.filesToDelete.map { it.relativePath }).contains("clip.mp4.parts")
        // Dry run: the sidecar is still on disk after planning.
        assertThat(read("clip.mp4.parts")).isEqualTo("partial")

        val report = TorrentFileScoper.execute(plan)

        assertThat(report.removedFiles.map { it.relativePath }).containsExactly("clip.mp4.parts")
        assertFalse(Files.exists(root.resolve("clip.mp4.parts")))
    }

    @Test
    fun `parts of a deselected entry are preserved unless deselected files are included`() {
        writeFile("Skip.bin", "user-owned-existing-file")
        writeFile("Skip.bin.parts", "stale-sidecar-of-skipped-entry")
        writeFile("Keep.mkv", "torrent-owned")
        writeFile("Keep.mkv.parts", "torrent-partial")
        val job = jobWith(
            entry(0, "Skip.bin", TorrentPriority.SKIP),
            entry(1, "Keep.mkv"),
        )

        val defaultPlan = TorrentFileScoper.plan(job, root)
        assertThat(defaultPlan.filesToDelete.map { it.relativePath }).containsExactly("Keep.mkv", "Keep.mkv.parts")
        assertThat(defaultPlan.actions.map { it.relativePath }).doesNotContain("Skip.bin")
        assertThat(defaultPlan.actions.map { it.relativePath }).doesNotContain("Skip.bin.parts")

        TorrentFileScoper.execute(defaultPlan)

        assertFalse(Files.exists(root.resolve("Keep.mkv")))
        assertFalse(Files.exists(root.resolve("Keep.mkv.parts")))
        assertThat(read("Skip.bin")).isEqualTo("user-owned-existing-file")
        assertThat(read("Skip.bin.parts")).isEqualTo("stale-sidecar-of-skipped-entry")

        val explicitPlan = TorrentFileScoper.plan(job, root, includeDeselected = true)
        assertThat(explicitPlan.filesToDelete.map { it.relativePath }).containsExactly(
            "Skip.bin",
            "Skip.bin.parts",
        )
        TorrentFileScoper.execute(explicitPlan)
        assertFalse(Files.exists(root.resolve("Skip.bin")))
        assertFalse(Files.exists(root.resolve("Skip.bin.parts")))
    }

    @Test
    fun `removing a parts directory prunes its empty ancestors but keeps sibling folders`() {
        writeFile("A/video.mkv.parts/p0.bin", "p0")
        writeFile("A/video.mkv.parts/Inner/p1.bin", "p1")
        Files.createDirectories(root.resolve("OtherEmpty"))

        val plan = TorrentFileScoper.planForPaths(root, listOf("A/video.mkv"))
        assertThat(plan.directoriesToPrune.map { it.relativePath }).containsAtLeast(
            "A/video.mkv.parts/Inner",
            "A/video.mkv.parts",
            "A",
        )

        val report = TorrentFileScoper.execute(plan)

        assertThat(report.failed).isEmpty()
        assertFalse(Files.exists(root.resolve("A")))
        // An unrelated empty directory is not an ancestor of a removed file: it is left alone.
        assertTrue(Files.isDirectory(root.resolve("OtherEmpty")))
        assertTrue(Files.isDirectory(root))
    }

    @Test
    fun `custom partial suffix only scopes the matching leftover`() {
        writeFile("clip.mp4.part", "matching-custom-suffix")
        writeFile("clip.mp4.parts", "other-suffix")

        val plan = TorrentFileScoper.planForPaths(root, listOf("clip.mp4"), partialSuffix = ".part")
        assertThat(plan.filesToDelete.map { it.relativePath to it.kind })
            .containsExactly("clip.mp4.part" to TorrentOwnedFileKind.PARTIAL_FILE)

        val report = TorrentFileScoper.execute(plan)

        assertThat(report.removedFiles.map { it.relativePath }).containsExactly("clip.mp4.part")
        assertFalse(Files.exists(root.resolve("clip.mp4.part")))
        assertThat(read("clip.mp4.parts")).isEqualTo("other-suffix")
    }

    @Test
    fun `sidecar cleanup can be disabled entirely`() {
        writeFile("movie.mkv", "movie")
        writeFile("movie.mkv.parts", "keep-me-when-sidecars-disabled")

        val plan = TorrentFileScoper.planForPaths(root, listOf("movie.mkv"), includePartialSidecars = false)

        assertThat(plan.filesToDelete.map { it.relativePath }).containsExactly("movie.mkv")
        assertThat(plan.actions.map { it.relativePath }).doesNotContain("movie.mkv.parts")

        val report = TorrentFileScoper.execute(plan)

        assertThat(report.removedFiles.map { it.relativePath }).containsExactly("movie.mkv")
        assertThat(read("movie.mkv.parts")).isEqualTo("keep-me-when-sidecars-disabled")
    }

    @Test
    fun `unsafe partial suffixes are rejected before touching the filesystem`() {
        writeFile("movie.mkv", "movie")

        for (bad in listOf("", ".parts/x", ".parts\\x", ".parts\u0000y", ".parts.", ".parts ")) {
            assertThrows("suffix=[$bad]", IllegalArgumentException::class.java) {
                TorrentFileScoper.planForPaths(root, listOf("movie.mkv"), partialSuffix = bad)
            }
        }
        assertThat(read("movie.mkv")).isEqualTo("movie")
    }

    @Test
    fun `traversal paths are refused without deleting anything outside the save folder`() {
        val outside = Files.createTempDirectory("hyperdm-w1505-parts-outside-")
        try {
            val victim = outside.resolve("victim.parts")
            Files.writeString(victim, "do-not-touch")
            val relativeVictim = "../" + outside.fileName.toString() + "/victim.parts"

            val plan = TorrentFileScoper.planForPaths(root, listOf(relativeVictim))

            assertThat(plan.filesToDelete).isEmpty()
            assertThat(plan.refused.map { it.relativePath to it.reason })
                .containsExactly(relativeVictim to TorrentFileRefusalReason.UNSAFE_RELATIVE_PATH)

            val report = TorrentFileScoper.execute(plan)
            assertThat(report.removedFiles).isEmpty()
            assertThat(report.refused.map { it.relativePath }).containsExactly(relativeVictim)
            assertThat(report.outcomes.none { it is TorrentFileRemovalOutcome.Removed }).isTrue()
            assertThat(Files.readString(victim)).isEqualTo("do-not-touch")
        } finally {
            deleteTree(outside)
        }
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
        id = "job-w1505",
        infoHash = TorrentInfoHash(v1 = "b".repeat(40)),
        displayName = "W15-05 Parts Regression",
        status = TorrentJobStatus.DOWNLOADING,
        files = files.toList(),
    )

    private fun writeFile(relativePath: String, content: String) {
        val target = root.resolve(relativePath)
        Files.createDirectories(target.parent)
        Files.writeString(target, content)
    }

    private fun read(relativePath: String): String = Files.readString(root.resolve(relativePath))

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
