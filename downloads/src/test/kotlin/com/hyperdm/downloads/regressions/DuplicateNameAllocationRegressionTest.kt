package com.hyperdm.downloads.regressions

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.DownloadFilename
import com.hyperdm.downloads.DuplicateFilename
import java.util.Locale
import org.junit.Test

/**
 * Wave 15 regression tests: duplicate download names must be resolved to distinct names
 * (1DM 2.8.8), both by the queue's [DownloadFilename.autoRename] (case-insensitive, sanitizing)
 * and by [DuplicateFilename.resolve] (overwrite vs keep-both).
 */
class DuplicateNameAllocationRegressionTest {

    @Test
    fun `first download keeps the requested name`() {
        assertThat(DuplicateFilename.resolve("clip.mp4", emptyList(), overwrite = false)).isEqualTo("clip.mp4")
        assertThat(DownloadFilename.autoRename("clip.mp4", emptyList())).isEqualTo("clip.mp4")
    }

    @Test
    fun `keep-both resolution inserts an incrementing suffix before the extension`() {
        assertThat(DuplicateFilename.resolve("clip.mp4", listOf("clip.mp4"), overwrite = false))
            .isEqualTo("clip (2).mp4")
        assertThat(
            DuplicateFilename.resolve("clip.mp4", listOf("clip.mp4", "clip (2).mp4"), overwrite = false),
        ).isEqualTo("clip (3).mp4")
        // A gap in the existing numbers is filled first.
        assertThat(DuplicateFilename.resolve("clip.mp4", listOf("clip.mp4", "clip (3).mp4"), overwrite = false))
            .isEqualTo("clip (2).mp4")
    }

    @Test
    fun `overwrite keeps the requested name even when it already exists`() {
        assertThat(DuplicateFilename.resolve("clip.mp4", listOf("clip.mp4", "clip (2).mp4"), overwrite = true))
            .isEqualTo("clip.mp4")
    }

    @Test
    fun `queue auto rename compares names case-insensitively`() {
        // "CLIP.MP4" already occupies the name on a case-insensitive volume.
        val renamed = DownloadFilename.autoRename("clip.mp4", listOf("CLIP.MP4"))
        assertThat(renamed).isEqualTo("clip (2).mp4")
        assertThat(renamed.lowercase(Locale.ROOT)).isNotEqualTo("clip.mp4")

        assertThat(DownloadFilename.autoRename("clip.mp4", listOf("clip.mp4", "CLIP (2).MP4")))
            .isEqualTo("clip (3).mp4")
    }

    @Test
    fun `queue auto rename sanitizes the requested name before resolving a collision`() {
        // Forbidden path characters must not produce a sub-path name.
        assertThat(DownloadFilename.autoRename("a/b:c.mp4", emptyList())).isEqualTo("a b c.mp4")
        // The sanitized name is the one that is compared against existing names.
        assertThat(DownloadFilename.autoRename("a/b:c.mp4", listOf("a b c.mp4"))).isEqualTo("a b c (2).mp4")
        // Reserved Windows device names are prefixed.
        assertThat(DownloadFilename.autoRename("CON.mp4", emptyList())).isEqualTo("_CON.mp4")
    }

    @Test
    fun `no extension and multiple dots are handled when allocating names`() {
        assertThat(DuplicateFilename.resolve("README", listOf("README"), overwrite = false))
            .isEqualTo("README (2)")
        assertThat(DuplicateFilename.resolve("backup.tar.gz", listOf("backup.tar.gz"), overwrite = false))
            .isEqualTo("backup.tar (2).gz")
        assertThat(DownloadFilename.autoRename("README", listOf("readme"))).isEqualTo("README (2)")
    }

    @Test
    fun `allocating many duplicates yields distinct names with the original extension`() {
        val taken = mutableListOf<String>()
        repeat(20) { index ->
            val name = DownloadFilename.autoRename("Holiday Video.mp4", taken)
            assertThat(taken.map { it.lowercase(Locale.ROOT) }).doesNotContain(name.lowercase(Locale.ROOT))
            assertThat(name).endsWith(".mp4")
            taken += name
            assertThat(taken).hasSize(index + 1)
        }
        assertThat(taken.first()).isEqualTo("Holiday Video.mp4")
        assertThat(taken[1]).isEqualTo("Holiday Video (2).mp4")
        assertThat(taken.last()).isEqualTo("Holiday Video (20).mp4")
        assertThat(taken.map { it.lowercase(Locale.ROOT) }.toSet()).hasSize(20)
    }
}
