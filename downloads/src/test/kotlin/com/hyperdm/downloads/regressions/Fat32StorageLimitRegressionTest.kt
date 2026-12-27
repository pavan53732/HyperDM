package com.hyperdm.downloads.regressions

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.DownloadStoragePolicy
import com.hyperdm.downloads.DownloadVolumeKind
import com.hyperdm.downloads.FAT32_MAX_FILE_BYTES
import com.hyperdm.downloads.Fat32Guard
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 15 regression tests for the FAT32 4 GB single-file limit (catalog 2.5.19).
 *
 * The engine decides oversize rejection through two real, JVM-testable entry points:
 *  - [DownloadStoragePolicy.oversizeReason] — volume-aware decision used by the storage
 *    destinations (SAF/media) before a transfer or publication starts. Only a volume
 *    positively identified as FAT32 is rejected; OTHER and UNKNOWN are never guessed.
 *  - [Fat32Guard] — the engine's standalone size guard and user-facing message.
 *
 * Boundary is exact: FAT32 stores at most 4 GiB - 1 byte (4,294,967,295 bytes) per file.
 */
class Fat32StorageLimitRegressionTest {

    companion object {
        /** 4 GiB in bytes; one byte more than a FAT32 file may hold. */
        private const val FOUR_GIB = 4L * 1024L * 1024L * 1024L
        private const val FIVE_GIB = 5L * 1024L * 1024L * 1024L
    }

    @Test
    fun `fat32 file limit is exactly four gibibytes minus one byte in both guards`() {
        assertThat(FOUR_GIB).isEqualTo(4_294_967_296L)
        assertThat(FAT32_MAX_FILE_BYTES).isEqualTo(4_294_967_295L)
        assertThat(FAT32_MAX_FILE_BYTES).isEqualTo(FOUR_GIB - 1L)
        // Both engine entry points must agree on the limit, or a file could pass one and fail the other.
        assertThat(Fat32Guard.FAT32_MAX_FILE_BYTES).isEqualTo(FAT32_MAX_FILE_BYTES)
    }

    @Test
    fun `fat32 destination accepts everything up to the exact limit`() {
        for (size in listOf(0L, 1L, 1024L, FOUR_GIB / 2, FOUR_GIB - 2L, FAT32_MAX_FILE_BYTES)) {
            assertThat(DownloadStoragePolicy.oversizeReason(DownloadVolumeKind.FAT32, size)).isNull()
            assertFalse("size=$size", Fat32Guard.exceedsFat32Limit(size))
            assertThat(Fat32Guard.errorMessage(size)).isNull()
        }
    }

    @Test
    fun `fat32 destination rejects the first byte above the limit with actionable guidance`() {
        val firstRejected = DownloadStoragePolicy.oversizeReason(DownloadVolumeKind.FAT32, FOUR_GIB)
        assertThat(firstRejected).isNotNull()
        assertThat(firstRejected).contains("4 GB")
        assertThat(firstRejected).contains("FAT32")
        // The message must tell the user what to do instead of only refusing.
        assertThat(firstRejected).contains("exFAT")
        assertThat(firstRejected).contains("internal-storage")
    }

    @Test
    fun `fat32 guard rejects every size above the limit including extreme values`() {
        for (size in listOf(FOUR_GIB, FAT32_MAX_FILE_BYTES + 2L, FIVE_GIB, 1024L * 1024L * 1024L * 1024L, Long.MAX_VALUE)) {
            assertThat(DownloadStoragePolicy.oversizeReason(DownloadVolumeKind.FAT32, size)).isNotNull()
            assertTrue("size=$size", Fat32Guard.exceedsFat32Limit(size))
            val message = Fat32Guard.errorMessage(size)
            assertThat(message).isNotNull()
            assertThat(message).contains("4 GB")
            assertThat(message).contains("FAT32")
        }
    }

    @Test
    fun `guard error message is stable and names the filesystem limit`() {
        assertThat(Fat32Guard.errorMessage(FOUR_GIB))
            .isEqualTo("File is larger than 4 GB and cannot be saved on FAT32 storage.")
        assertThat(Fat32Guard.errorMessage(Long.MAX_VALUE))
            .isEqualTo(Fat32Guard.errorMessage(FOUR_GIB))
    }

    @Test
    fun `non fat32 and unknown volumes are never rejected as fat32`() {
        for (size in listOf(FOUR_GIB, FIVE_GIB, Long.MAX_VALUE)) {
            // A filesystem positively identified as something other than FAT32 stores the file.
            assertThat(DownloadStoragePolicy.oversizeReason(DownloadVolumeKind.OTHER, size)).isNull()
            // An unidentified volume must not be guessed as FAT32; the write itself decides.
            assertThat(DownloadStoragePolicy.oversizeReason(DownloadVolumeKind.UNKNOWN, size)).isNull()
        }
        // The same decision holds well below the limit on every volume kind.
        for (volume in DownloadVolumeKind.values()) {
            assertThat(DownloadStoragePolicy.oversizeReason(volume, FOUR_GIB - 1L)).isNull()
        }
    }

    @Test
    fun `unknown or negative expected size never triggers the fat32 rejection`() {
        // -1 is the "size not known yet" sentinel used by the publication request.
        assertThat(DownloadStoragePolicy.oversizeReason(DownloadVolumeKind.FAT32, -1L)).isNull()
        assertFalse(Fat32Guard.exceedsFat32Limit(-1L))
        assertThat(Fat32Guard.errorMessage(-1L)).isNull()
        assertFalse(Fat32Guard.exceedsFat32Limit(Long.MIN_VALUE))
        assertThat(Fat32Guard.errorMessage(Long.MIN_VALUE)).isNull()
    }

    @Test
    fun `multi gigabyte sizes are compared in 64 bit arithmetic without overflow`() {
        // 8 GiB cannot be represented in a 32-bit Int byte count; the check must use Long.
        val eightGib = 8L * 1024L * 1024L * 1024L
        assertThat(eightGib.toInt()).isNotEqualTo(eightGib)
        assertThat(DownloadStoragePolicy.oversizeReason(DownloadVolumeKind.FAT32, eightGib)).isNotNull()
        assertThat(DownloadStoragePolicy.oversizeReason(DownloadVolumeKind.OTHER, eightGib)).isNull()
        assertTrue(Fat32Guard.exceedsFat32Limit(eightGib))
    }
}
