package com.hyperdm.downloads

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TransferHardeningTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `partial merge requires strictly more than 95 percent and at most 25 missing`() {
        assertThat(PartialMergePolicy.shouldAllow(totalParts = 100, completedParts = 95)).isFalse()
        assertThat(PartialMergePolicy.shouldAllow(totalParts = 100, completedParts = 96, optionEnabled = true)).isTrue()
        assertThat(PartialMergePolicy.shouldAllow(totalParts = 626, completedParts = 601, optionEnabled = true)).isTrue()
        assertThat(PartialMergePolicy.shouldAllow(totalParts = 627, completedParts = 601, optionEnabled = true)).isFalse()
        assertThat(
            PartialMergePolicy.shouldAllow(totalParts = 100, completedParts = 96, optionEnabled = false),
        ).isFalse()
        assertThat(
            PartialMergePolicy.shouldAllow(totalParts = 100, completedParts = 50, forceMerge = true, optionEnabled = true),
        ).isFalse()
        assertThat(PartialMergePolicy.shouldAllow(totalParts = 0, completedParts = 0, optionEnabled = true, forceMerge = true)).isFalse()
    }

    @Test
    fun `duplicate auto rename is case insensitive and preserves extension`() {
        val taken = listOf("VIDEO.mkv", "video (2).mkv")
        assertThat(DownloadFilename.autoRename("video.mkv", taken)).isEqualTo("video (3).mkv")
        assertThat(DownloadFilename.autoRename("archive", listOf("ARCHIVE", "archive (2)")))
            .isEqualTo("archive (3)")
        assertThat(DownloadFilename.autoRename("new.mp4", taken)).isEqualTo("new.mp4")
    }

    @Test
    fun `filename safety handles reserved names and split extension`() {
        assertThat(DownloadFilename.sanitize("CON.mp4")).isEqualTo("_CON.mp4")
        assertThat(DownloadFilename.sanitize("a/b\\c:d*e?f\"g<h>i|j.mp4"))
            .isEqualTo("a b c d e f g h i j.mp4")
        assertThat(DownloadFilename.splitNameExtension(".nomedia")).isEqualTo(".nomedia" to "")
        assertThat(DownloadFilename.splitNameExtension("movie.final.mkv")).isEqualTo("movie.final" to "mkv")
    }

    @Test
    fun `filename sanitize handles every reserved windows name and utf8 byte limit`() {
        for (reserved in listOf("CON", "PRN", "COM1", "LPT9", "NUL.mp4")) {
            assertThat(DownloadFilename.sanitize(reserved)).startsWith("_")
        }
        val forbidden = "a/b\\c:d*e?f\"g<h>i|j.mp4"
        val cleaned = DownloadFilename.sanitize(forbidden)
        assertThat(cleaned).doesNotContain("\\")
        assertThat(cleaned).doesNotContain("/")
        assertThat(cleaned).doesNotContain(":")
        assertThat(cleaned).isEqualTo("a b c d e f g h i j.mp4")
        val longName = "x".repeat(255) + ".mp4"
        assertThat(DownloadFilename.sanitize(longName).toByteArray(Charsets.UTF_8).size).isAtMost(255)
        val multibyte = "え".repeat(90) + ".mp4"
        assertThat(DownloadFilename.sanitize(multibyte).toByteArray(Charsets.UTF_8).size).isAtMost(255)
    }

    @Test
    fun `filename sort is natural and alphanumeric`() {
        val names = mutableListOf("file10.mkv", "File2.mkv", "file1.mkv")
        names.sortWith(DownloadFilename.naturalComparator())
        assertThat(names).containsExactly("file1.mkv", "File2.mkv", "file10.mkv").inOrder()
    }

    @Test
    fun `FAT32 rejects only sizes above its exact file limit`() {
        val reason = DownloadStoragePolicy.oversizeReason(
            volume = DownloadVolumeKind.FAT32,
            expectedBytes = FAT32_MAX_FILE_BYTES + 1,
        )
        assertThat(reason).contains("FAT32")
        assertThat(reason).contains("4 GB")
        assertThat(
            DownloadStoragePolicy.oversizeReason(DownloadVolumeKind.FAT32, FAT32_MAX_FILE_BYTES),
        ).isNull()
        assertThat(
            DownloadStoragePolicy.oversizeReason(DownloadVolumeKind.OTHER, FAT32_MAX_FILE_BYTES + 1),
        ).isNull()
        assertThat(DownloadStoragePolicy.oversizeReason(DownloadVolumeKind.FAT32, 0)).isNull()
    }

    @Test
    fun `sha256 comparison is streaming case insensitive and honest without reference`() {
        val file = tmp.newFile("bytes.bin").apply { writeBytes(byteArrayOf(0, 1, 2, 3, 4, 5)) }
        // Known SHA-256 for the six test bytes.
        val expected = "17e88db187afd62c16e5debf3e6527cd006bc012bc90b51a810cd80c2d511f43"
        assertThat(DownloadHash.sha256(file)).isEqualTo(expected)
        assertThat(DownloadHash.compare(file, expected.uppercase())).isEqualTo(HashMatchResult.MATCH)
        assertThat(DownloadHash.compare(file, "00".repeat(32))).isEqualTo(HashMatchResult.MISMATCH)
        assertThat(DownloadHash.compare(file, "not-a-sha256")).isEqualTo(HashMatchResult.NO_REFERENCE)
    }

    @Test
    fun `throttle is unlimited at zero and paces scheduled bytes`() = runTest {
        val unlimited = TransferThrottle(0)
        unlimited.beforeWrite(Int.MAX_VALUE)

        var now = 1_000L
        val sleeps = mutableListOf<Long>()
        val throttle = TransferThrottle(
            bytesPerSecond = 1_000,
            nowMillis = { now },
            sleep = { ms -> sleeps += ms; now += ms },
        )
        throttle.beforeWrite(250)
        throttle.beforeWrite(500)
        throttle.beforeWrite(1_000)
        assertThat(sleeps).containsExactly(250L, 500L).inOrder()
        assertThat(now).isEqualTo(1_750L)
    }

    @Test
    fun `diagnostics are disabled by default and redact sensitive transport data`() {
        val diagnostics = InMemoryDownloadDiagnostics()
        diagnostics.record("transfer", "not recorded")
        assertThat(diagnostics.shareText()).isEmpty()

        diagnostics.setEnabled(true)
        diagnostics.record(
            "transfer",
            "GET https://user:pass@example.com/file?token=SECRET Authorization: Bearer ABC Cookie: sid=XYZ",
        )
        val shared = diagnostics.shareText()
        assertThat(shared).contains("transfer")
        assertThat(shared).doesNotContain("https")
        assertThat(shared).doesNotContain("SECRET")
        assertThat(shared).doesNotContain("ABC")
        assertThat(shared).doesNotContain("XYZ")
        assertThat(shared).doesNotContain("user:pass")
        diagnostics.setEnabled(false)
        assertThat(diagnostics.shareText()).isEmpty()
    }
}
