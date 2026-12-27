package com.hyperdm.storage.regressions

import com.google.common.truth.Truth.assertThat
import com.hyperdm.storage.media.FilenameSanitizer
import com.hyperdm.storage.savedpages.SavedPageFilenamePolicy
import org.junit.Test

/**
 * Wave 15 regression tests: two publications with the same (or same-looking) name must always
 * receive distinct destination names, keeping the original extension (catalog 2.8.8 / 2.25.x).
 *
 * Uses the real [FilenameSanitizer.unique] allocator and the real saved-page policy that feeds
 * it. Every allocation is verified to be unique inside the taken set, to keep its extension and
 * to be a fixed point of the publish sanitizer.
 */
class DuplicateFilenameCollisionRegressionTest {

    @Test
    fun `a free name is returned unchanged`() {
        assertThat(FilenameSanitizer.unique("clip.mp4", emptyList())).isEqualTo("clip.mp4")
        assertThat(FilenameSanitizer.unique("clip.mp4", listOf("other.mp4", "Clip.mp4"))).isEqualTo("clip.mp4")
    }

    @Test
    fun `the suffix is inserted before the extension and the first free number is used`() {
        assertThat(FilenameSanitizer.unique("clip.mp4", listOf("clip.mp4"))).isEqualTo("clip (2).mp4")
        assertThat(FilenameSanitizer.unique("clip.mp4", listOf("clip.mp4", "clip (2).mp4")))
            .isEqualTo("clip (3).mp4")
        // A gap is filled before a higher number.
        assertThat(FilenameSanitizer.unique("clip.mp4", listOf("clip.mp4", "clip (3).mp4")))
            .isEqualTo("clip (2).mp4")
        assertThat(FilenameSanitizer.unique("clip.mp4", listOf("clip.mp4", "clip (2).mp4", "clip (4).mp4")))
            .isEqualTo("clip (3).mp4")
    }

    @Test
    fun `names without an extension and dotfiles still get a distinct suffix`() {
        assertThat(FilenameSanitizer.unique("README", listOf("README"))).isEqualTo("README (2)")
        assertThat(FilenameSanitizer.unique(".gitignore", listOf(".gitignore"))).isEqualTo(".gitignore (2)")
        // Only the final extension is treated as the extension.
        assertThat(FilenameSanitizer.unique("backup.tar.gz", listOf("backup.tar.gz")))
            .isEqualTo("backup.tar (2).gz")
        // A trailing dot is not treated as an extension, so the suffix goes at the end.
        assertThat(FilenameSanitizer.unique("clip.", listOf("clip."))).isEqualTo("clip (2)")
    }

    @Test
    fun `spoofed and plain names that sanitize identically never collide`() {
        val plain = FilenameSanitizer.sanitize("clip.mp4")
        val spoofed = FilenameSanitizer.sanitize("clip\u202E.mp4")
        assertThat(spoofed).isEqualTo(plain)

        val first = FilenameSanitizer.unique(plain, emptyList())
        val second = FilenameSanitizer.unique(spoofed, listOf(first))

        assertThat(first).isEqualTo("clip.mp4")
        assertThat(second).isEqualTo("clip (2).mp4")
        assertThat(second).isNotEqualTo(first)
        assertThat(second.substringAfterLast('.')).isEqualTo("mp4")
    }

    @Test
    fun `repeated allocation of the same requested name stays unique and keeps the extension`() {
        val taken = mutableListOf<String>()
        repeat(25) { index ->
            val candidate = FilenameSanitizer.unique("album bonus track.mp4", taken)
            assertThat(taken).doesNotContain(candidate)
            assertThat(candidate.substringAfterLast('.')).isEqualTo("mp4")
            assertThat(candidate).startsWith("album bonus track")
            // Every allocated name is already publish-safe.
            assertThat(FilenameSanitizer.sanitize(candidate)).isEqualTo(candidate)
            taken += candidate
            assertThat(taken).hasSize(index + 1)
        }
        assertThat(taken.first()).isEqualTo("album bonus track.mp4")
        assertThat(taken.last()).isEqualTo("album bonus track (25).mp4")
    }

    @Test
    fun `saved page names get distinct html and pdf names for repeated titles`() {
        val htmlTaken = mutableListOf<String>()
        val pdfTaken = mutableListOf<String>()
        repeat(3) {
            htmlTaken += SavedPageFilenamePolicy.htmlFilename("Meeting Notes", htmlTaken)
            pdfTaken += SavedPageFilenamePolicy.pdfFilename("Meeting Notes", pdfTaken)
        }
        assertThat(htmlTaken).containsExactly("Meeting Notes.html", "Meeting Notes (2).html", "Meeting Notes (3).html")
        assertThat(pdfTaken).containsExactly("Meeting Notes.pdf", "Meeting Notes (2).pdf", "Meeting Notes (3).pdf")

        // A title ending in the extension is normalized first, so it collides with the plain title.
        assertThat(SavedPageFilenamePolicy.htmlFilename("Meeting Notes.html", listOf("Meeting Notes.html")))
            .isEqualTo("Meeting Notes (2).html")
        // A spoofed title also collides with the plain title it sanitizes to.
        assertThat(SavedPageFilenamePolicy.pdfFilename("Notes\u202E", listOf("Notes.pdf")))
            .isEqualTo("Notes (2).pdf")
    }
}
