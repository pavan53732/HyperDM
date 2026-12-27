package com.hyperdm.downloads

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * W15-11 regression tests for [DownloadFilename] (fixes W15-05 findings F1 and F2):
 * format/control characters are stripped from engine-side names, and UTF-8 byte limiting is
 * code-point safe (never splits a surrogate pair, never emits an unpaired surrogate).
 */
class DownloadFilenameUnicodeTest {

    companion object {
        /** Representative invisible characters that must never survive the engine-side sanitizer. */
        private val HIDDEN: List<Pair<String, String>> = listOf(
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
            "LANGUAGE TAG U+E0001" to "\uDB40\uDC01",
            "LINE SEPARATOR U+2028" to "\u2028",
            "PARAGRAPH SEPARATOR U+2029" to "\u2029",
        )
    }

    private fun assertNoHiddenControls(name: String) {
        val offending = name.codePoints().toArray().filter { cp ->
            val type = Character.getType(cp)
            type == Character.FORMAT.toInt() ||
                type == Character.CONTROL.toInt() ||
                type == Character.SURROGATE.toInt() ||
                type == Character.LINE_SEPARATOR.toInt() ||
                type == Character.PARAGRAPH_SEPARATOR.toInt()
        }
        assertThat(offending).isEmpty()
    }

    private fun assertValidUnicode(name: String) {
        var index = 0
        while (index < name.length) {
            val c = name[index]
            if (Character.isHighSurrogate(c)) {
                assertThat(index + 1 < name.length && Character.isLowSurrogate(name[index + 1])).isTrue()
                index += 2
            } else {
                assertThat(Character.isLowSurrogate(c)).isFalse()
                index++
            }
        }
    }

    private fun assertBounded(name: String, extension: String) {
        assertThat(name.toByteArray(Charsets.UTF_8).size).isAtMost(255)
        assertThat(name).endsWith(extension)
        assertThat(name).doesNotContain("\uFFFD")
        assertThat(name.codePoints().toArray().none { it == 0xFFFD }).isTrue()
        assertValidUnicode(name)
    }

    @Test
    fun `format controls are stripped from engine-side names`() {
        for ((label, hidden) in HIDDEN) {
            val sanitized = DownloadFilename.sanitize("receipt${hidden}pdf.exe")
            assertThat(sanitized).isEqualTo("receiptpdf.exe")
            assertThat(sanitized.substringAfterLast('.')).isEqualTo("exe")
            assertNoHiddenControls(sanitized)
        }
    }

    @Test
    fun `right-to-left override cannot disguise extension in the queue name`() {
        assertThat(DownloadFilename.sanitize("invoice\u202Efdp.exe")).isEqualTo("invoicefdp.exe")
        assertThat(DownloadFilename.sanitize("movie.\u202Emp4")).isEqualTo("movie.mp4")
        assertThat(DownloadFilename.sanitize("video.mp4\u202E.exe")).isEqualTo("video.mp4.exe")
        assertThat(DownloadFilename.sanitize("\u202E\u200B\u2066")).isEqualTo("download")
    }

    @Test
    fun `control characters still collapse to spaces`() {
        assertThat(DownloadFilename.sanitize("video\u0000name.mp4")).isEqualTo("video name.mp4")
        assertThat(DownloadFilename.sanitize("video\u0007\u0008name.mp4")).isEqualTo("video name.mp4")
    }

    @Test
    fun `legitimate unicode characters are preserved`() {
        assertThat(DownloadFilename.sanitize("Café 视频 🎬😀.mp4")).isEqualTo("Café 视频 🎬😀.mp4")
        assertThat(DownloadFilename.sanitize("Bücher–2026.pdf")).isEqualTo("Bücher–2026.pdf")
        assertThat(DownloadFilename.sanitize("日本語のファイル.mkv")).isEqualTo("日本語のファイル.mkv")
    }

    @Test
    fun `existing legal filename behavior is preserved`() {
        assertThat(DownloadFilename.sanitize("a/b\\c:d*e?f\"g<h>i|j.mp4"))
            .isEqualTo("a b c d e f g h i j.mp4")
        assertThat(DownloadFilename.sanitize("CON.mp4")).isEqualTo("_CON.mp4")
        assertThat(DownloadFilename.sanitize("movie.final.mkv")).isEqualTo("movie.final.mkv")
        assertThat(DownloadFilename.autoRename("clip\u202E.mp4", listOf("clip.mp4")))
            .isEqualTo("clip (2).mp4")
    }

    @Test
    fun `reserved windows names are still prefixed after stripping`() {
        assertThat(DownloadFilename.sanitize("CON\u200B.mp4")).isEqualTo("_CON.mp4")
        assertThat(DownloadFilename.sanitize("NUL\u202E.")).isEqualTo("_NUL")
    }

    @Test
    fun `emoji stem truncates on a code point boundary without unpaired surrogates`() {
        val emoji = DownloadFilename.sanitize("😀".repeat(100) + ".mp4")
        // Budget is 255 - 4 (".mp4") = 251 bytes; 62 emoji = 248 bytes, a 63rd needs 252.
        assertThat(emoji).isEqualTo("😀".repeat(62) + ".mp4")
        assertThat(emoji.toByteArray(Charsets.UTF_8).size).isEqualTo(252)
        assertBounded(emoji, ".mp4")

        val exact = DownloadFilename.sanitize("😀".repeat(100) + ".m4")
        // Budget is 255 - 3 = 252 bytes, exactly 63 emoji.
        assertThat(exact).isEqualTo("😀".repeat(63) + ".m4")
        assertThat(exact.toByteArray(Charsets.UTF_8).size).isEqualTo(255)
        assertBounded(exact, ".m4")
    }

    @Test
    fun `mixed ascii astral multibyte and exact limit boundaries`() {
        val mixed = DownloadFilename.sanitize("a".repeat(250) + "😀".repeat(5) + ".mp4")
        assertThat(mixed).isEqualTo("a".repeat(250) + ".mp4")
        assertThat(mixed.toByteArray(Charsets.UTF_8).size).isEqualTo(254)
        assertBounded(mixed, ".mp4")

        val threeByte = DownloadFilename.sanitize("視".repeat(100) + ".mp4")
        assertThat(threeByte).isEqualTo("視".repeat(83) + ".mp4")
        assertThat(threeByte.toByteArray(Charsets.UTF_8).size).isEqualTo(253)
        assertBounded(threeByte, ".mp4")

        val twoByte = DownloadFilename.sanitize("é".repeat(200) + ".pdf")
        assertThat(twoByte).isEqualTo("é".repeat(125) + ".pdf")
        assertThat(twoByte.toByteArray(Charsets.UTF_8).size).isEqualTo(254)
        assertBounded(twoByte, ".pdf")

        val exact = "a".repeat(251) + ".mp4"
        assertThat(exact.toByteArray(Charsets.UTF_8).size).isEqualTo(255)
        assertThat(DownloadFilename.sanitize(exact)).isEqualTo(exact)
        assertThat(DownloadFilename.sanitize("a".repeat(252) + ".mp4"))
            .isEqualTo("a".repeat(251) + ".mp4")
    }

    @Test
    fun `truncation drops trailing dots and spaces and input edges are trimmed`() {
        val spaced = DownloadFilename.sanitize("a".repeat(250) + " " + "b".repeat(20) + ".mp4")
        assertThat(spaced).isEqualTo("a".repeat(250) + ".mp4")
        assertBounded(spaced, ".mp4")

        assertThat(DownloadFilename.sanitize("movie.mp4....")).isEqualTo("movie.mp4")
        assertThat(DownloadFilename.sanitize("movie.mp4 ")).isEqualTo("movie.mp4")
        assertThat(DownloadFilename.sanitize(" . movie.mp4 . ")).isEqualTo("movie.mp4")
        assertThat(DownloadFilename.sanitize("...")).isEqualTo("download")
        assertThat(DownloadFilename.sanitize("   ")).isEqualTo("download")
    }

    @Test
    fun `unpaired surrogates are removed from input`() {
        assertThat(DownloadFilename.sanitize("bad\uD83Dname.mp4")).isEqualTo("badname.mp4")
        assertThat(DownloadFilename.sanitize("bad\uDE00name.mp4")).isEqualTo("badname.mp4")
        assertThat(DownloadFilename.sanitize("\uD83D")).isEqualTo("download")
        assertThat(DownloadFilename.sanitize("😀.mp4")).isEqualTo("😀.mp4")
        assertValidUnicode(DownloadFilename.sanitize("x\uD83D.mp4"))
    }

    @Test
    fun `oversized extension falls back to the sanitized fallback`() {
        assertThat(DownloadFilename.sanitize("a." + "x".repeat(260))).isEqualTo("download")
        assertThat(DownloadFilename.sanitize("a." + "x".repeat(260), "clip.mp4")).isEqualTo("clip.mp4")
    }

    @Test
    fun `sanitize is idempotent for legal and truncated names`() {
        val inputs = listOf(
            "Holiday Video.mp4",
            "Café 视频 🎬.mp4",
            "a".repeat(300) + ".mp4",
            "😀".repeat(100) + ".mp4",
        )
        for (input in inputs) {
            val once = DownloadFilename.sanitize(input)
            assertThat(DownloadFilename.sanitize(once)).isEqualTo(once)
        }
    }
}
