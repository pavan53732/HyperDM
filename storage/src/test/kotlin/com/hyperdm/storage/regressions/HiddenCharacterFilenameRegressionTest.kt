package com.hyperdm.storage.regressions

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.hyperdm.downloads.DownloadFilename
import com.hyperdm.storage.media.FilenameSanitizer
import com.hyperdm.storage.savedpages.SavedPageFilenamePolicy
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Wave 15 regression tests: hidden Unicode characters must never disguise the real extension of
 * a name that is shown to the user or published to storage (catalog 2.5.15 / 2.8.20).
 *
 * [FilenameSanitizer] is the publish-gate policy used by both SAF tree and MediaStore
 * destinations, saved pages and backups; [SavedPageFilenamePolicy] builds page/PDF names through
 * it. The tests use the real policy code and check the resulting name, its final extension and
 * the absence of every spoofing code point.
 */
class HiddenCharacterFilenameRegressionTest {

    companion object {
        /** One representative of each invisible class that can disguise a real extension. */
        private val HIDDEN_CODE_POINTS: List<Pair<String, String>> = listOf(
            "RIGHT-TO-LEFT OVERRIDE U+202E" to "\u202E",
            "LEFT-TO-RIGHT OVERRIDE U+202D" to "\u202D",
            "LEFT-TO-RIGHT EMBEDDING U+202A" to "\u202A",
            "RIGHT-TO-LEFT EMBEDDING U+202B" to "\u202B",
            "POP DIRECTIONAL FORMATTING U+202C" to "\u202C",
            "LEFT-TO-RIGHT ISOLATE U+2066" to "\u2066",
            "RIGHT-TO-LEFT ISOLATE U+2067" to "\u2067",
            "FIRST STRONG ISOLATE U+2068" to "\u2068",
            "POP DIRECTIONAL ISOLATE U+2069" to "\u2069",
            "LEFT-TO-RIGHT MARK U+200E" to "\u200E",
            "RIGHT-TO-LEFT MARK U+200F" to "\u200F",
            "ARABIC LETTER MARK U+061C" to "\u061C",
            "ZERO WIDTH SPACE U+200B" to "\u200B",
            "ZERO WIDTH NON-JOINER U+200C" to "\u200C",
            "ZERO WIDTH JOINER U+200D" to "\u200D",
            "WORD JOINER U+2060" to "\u2060",
            "ZERO WIDTH NO-BREAK SPACE U+FEFF" to "\uFEFF",
            "SOFT HYPHEN U+00AD" to "\u00AD",
            "VARIATION SELECTOR-1 U+FE00" to "\uFE00",
            "VARIATION SELECTOR-16 U+FE0F" to "\uFE0F",
            "LANGUAGE TAG U+E0001" to "\uDB40\uDC01",
            "LINE SEPARATOR U+2028" to "\u2028",
            "PARAGRAPH SEPARATOR U+2029" to "\u2029",
        )

        /** True when [name] contains any invisible formatting or separator code point. */
        private fun containsHiddenCodePoint(name: String): Boolean {
            val codePoints = name.codePoints().toArray()
            return codePoints.any { codePoint ->
                when {
                    Character.getType(codePoint) == Character.FORMAT.toInt() -> true
                    Character.getType(codePoint) == Character.CONTROL.toInt() -> true
                    Character.getType(codePoint) == Character.LINE_SEPARATOR.toInt() -> true
                    Character.getType(codePoint) == Character.PARAGRAPH_SEPARATOR.toInt() -> true
                    codePoint in 0xFE00..0xFE0F -> true
                    codePoint in 0xE0000..0xE00FF -> true
                    else -> false
                }
            }
        }
    }

    @Test
    fun `every hidden formatting character is removed from a published name`() {
        for ((label, hidden) in HIDDEN_CODE_POINTS) {
            val sanitized = FilenameSanitizer.sanitize("report${hidden}notes.pdf")
            assertFalse("$label survived in [$sanitized]", containsHiddenCodePoint(sanitized))
            assertThat(sanitized).isEqualTo("reportnotes.pdf")
            assertThat(sanitized.substringAfterLast('.')).isEqualTo("pdf")
        }
    }

    @Test
    fun `right-to-left override cannot turn an executable into a displayed document`() {
        // On screen "invoice\u202Efdp.exe" reads as "invoiceexe.pdf", but the real extension is exe.
        val disguised = "invoice\u202Efdp.exe"
        assertThat(disguised.substringAfterLast('.')).isEqualTo("exe")

        val sanitized = FilenameSanitizer.sanitize(disguised)

        assertThat(sanitized).isEqualTo("invoicefdp.exe")
        assertThat(sanitized.substringAfterLast('.')).isEqualTo("exe")
        assertThat(sanitized).doesNotContain("\u202E")
    }

    @Test
    fun `hidden characters between dot and extension are removed without losing the extension`() {
        assertThat(FilenameSanitizer.sanitize("movie.\u202Emp4")).isEqualTo("movie.mp4")
        assertThat(FilenameSanitizer.sanitize("movie.\u200Bmp4")).isEqualTo("movie.mp4")
        assertThat(FilenameSanitizer.sanitize("movie\uFEFF.mp4")).isEqualTo("movie.mp4")
        assertThat(FilenameSanitizer.sanitize("archive.tar\u202E.gz").substringAfterLast('.'))
            .isEqualTo("gz")
    }

    @Test
    fun `a name made only of hidden characters falls back to a safe default`() {
        for ((label, hidden) in HIDDEN_CODE_POINTS) {
            val sanitized = FilenameSanitizer.sanitize(hidden + hidden + hidden)
            assertWithMessage("$label -> [$sanitized]").that(sanitized).isEqualTo("video.mp4")
        }
        assertThat(SavedPageFilenamePolicy.htmlFilename("\u202E\u200B\uFEFF")).isEqualTo("saved-page.html")
        assertThat(SavedPageFilenamePolicy.pdfFilename("\u2066\u2069")).isEqualTo("saved-page.pdf")
    }

    @Test
    fun `saved page names strip spoofing characters and keep the requested extension`() {
        assertThat(SavedPageFilenamePolicy.htmlFilename("Budget\u202E2026")).isEqualTo("Budget2026.html")
        assertThat(SavedPageFilenamePolicy.pdfFilename("Report\u200B")).isEqualTo("Report.pdf")
        // A title that already ends in the requested extension is not doubled.
        assertThat(SavedPageFilenamePolicy.htmlFilename("Budget.html")).isEqualTo("Budget.html")
        assertThat(SavedPageFilenamePolicy.pdfFilename("Budget.PDF")).isEqualTo("Budget.pdf")
        // Separate calls with spoofed titles converge on the same clean name before unique() runs.
        assertThat(SavedPageFilenamePolicy.pdfFilename("Invoice\u202E"))
            .isEqualTo(SavedPageFilenamePolicy.pdfFilename("Invoice"))
    }

    @Test
    fun `path separators and traversal markers never survive sanitization`() {
        val cases = listOf(
            "../../etc/passwd" to "etc passwd",
            "..\\..\\Windows\\system32\\cmd.exe" to "Windows system32 cmd.exe",
            "folder/sub/file.mp4" to "folder sub file.mp4",
            "C:\\Users\\me\\video.mp4" to "C Users me video.mp4",
        )
        for ((raw, expected) in cases) {
            val sanitized = FilenameSanitizer.sanitize(raw)
            assertThat(sanitized).isEqualTo(expected)
            assertThat(sanitized).doesNotContain("/")
            assertThat(sanitized).doesNotContain("\\")
            assertThat(sanitized).isNotEqualTo(".")
            assertThat(sanitized).isNotEqualTo("..")
            assertThat(sanitized).doesNotContain("..")
        }
    }

    @Test
    fun `control characters and trailing dots or spaces are removed`() {
        val withNul = FilenameSanitizer.sanitize("video\u0000\u0007.mp4")
        assertThat(withNul.codePoints().toArray().none { Character.isISOControl(it) }).isTrue()
        assertThat(withNul.substringAfterLast('.')).isEqualTo("mp4")

        assertThat(FilenameSanitizer.sanitize("report.pdf...")).isEqualTo("report.pdf")
        assertThat(FilenameSanitizer.sanitize("report.pdf ")).isEqualTo("report.pdf")
        assertThat(FilenameSanitizer.sanitize(" . report.pdf . ")).isEqualTo("report.pdf")
        assertThat(FilenameSanitizer.sanitize(".")).isEqualTo("video.mp4")
        assertThat(FilenameSanitizer.sanitize("..")).isEqualTo("video.mp4")
    }

    @Test
    fun `long names are cut on a character boundary and keep their final extension`() {
        val longAscii = "a".repeat(300) + ".mp4"
        val ascii = FilenameSanitizer.sanitize(longAscii)
        assertThat(ascii.toByteArray(Charsets.UTF_8).size).isAtMost(255)
        assertThat(ascii).endsWith(".mp4")
        assertThat(ascii.length).isEqualTo(255)

        val longMultibyte = "é".repeat(200) + ".pdf"
        val multibyte = FilenameSanitizer.sanitize(longMultibyte)
        assertThat(multibyte.toByteArray(Charsets.UTF_8).size).isAtMost(255)
        assertThat(multibyte).endsWith(".pdf")
        assertThat(multibyte.substringAfterLast('.')).isEqualTo("pdf")

        // Astral characters are two UTF-16 chars / four UTF-8 bytes: they must never be split.
        val emoji = FilenameSanitizer.sanitize("😀".repeat(100) + ".mp4")
        assertThat(emoji.toByteArray(Charsets.UTF_8).size).isAtMost(255)
        assertThat(emoji).endsWith(".mp4")
        assertThat(emoji.codePoints().toArray().none { it == 0xFFFD }).isTrue()
        assertThat(containsHiddenCodePoint(emoji)).isFalse()
    }

    @Test
    fun `an engine name still carrying hidden characters is neutralized by the publish gate`() {
        // The engine layer may hand a name with an RLO to storage; the destination policy must
        // strip it before anything is written to the user-visible folder.
        for ((label, hidden) in HIDDEN_CODE_POINTS) {
            val engineName = DownloadFilename.sanitize("receipt${hidden}pdf.exe")
            val published = FilenameSanitizer.sanitize(engineName)
            assertFalse("$label leaked through the composition: [$published]", containsHiddenCodePoint(published))
            assertThat(published.substringAfterLast('.')).isEqualTo("exe")
        }
        // A sidecar-style double extension remains visibly what it is.
        val published = FilenameSanitizer.sanitize(DownloadFilename.sanitize("video.mp4\u202E.exe"))
        assertThat(published).isEqualTo("video.mp4.exe")
    }
}
