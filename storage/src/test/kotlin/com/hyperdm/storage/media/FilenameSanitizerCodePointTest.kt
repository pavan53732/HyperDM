package com.hyperdm.storage.media

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * W15-11 regression tests for [FilenameSanitizer] (fixes W15-05 findings F1 and F2):
 * code-point-safe UTF-8 byte limiting (no split surrogate pairs, no unpaired surrogates in
 * the output), hidden formatting/control removal, and boundary cases (exact 255-byte limit,
 * multibyte UTF-8, emoji/surrogate pairs, trailing dots and spaces).
 */
class FilenameSanitizerCodePointTest {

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
    fun `astral stem truncates on a code point boundary without dangling surrogates`() {
        val emoji = FilenameSanitizer.sanitize("😀".repeat(100) + ".mp4")
        // Budget is 255 - 4 (".mp4") = 251 bytes; 62 emoji = 248 bytes, a 63rd needs 252.
        assertThat(emoji).isEqualTo("😀".repeat(62) + ".mp4")
        assertThat(emoji.toByteArray(Charsets.UTF_8).size).isEqualTo(252)
        assertBounded(emoji, ".mp4")

        val exact = FilenameSanitizer.sanitize("😀".repeat(100) + ".m4")
        // Budget is 255 - 3 = 252 bytes, exactly 63 emoji.
        assertThat(exact).isEqualTo("😀".repeat(63) + ".m4")
        assertThat(exact.toByteArray(Charsets.UTF_8).size).isEqualTo(255)
        assertBounded(exact, ".m4")
    }

    @Test
    fun `mixed ascii and astral stem stops before the code point that would not fit`() {
        val mixed = FilenameSanitizer.sanitize("a".repeat(250) + "😀".repeat(5) + ".mp4")
        // 250 ASCII bytes fit the 251-byte budget; the next emoji needs 4 more.
        assertThat(mixed).isEqualTo("a".repeat(250) + ".mp4")
        assertThat(mixed.toByteArray(Charsets.UTF_8).size).isEqualTo(254)
        assertBounded(mixed, ".mp4")
    }

    @Test
    fun `three and two byte utf8 characters are truncated without partial sequences`() {
        val threeByte = FilenameSanitizer.sanitize("視".repeat(100) + ".mp4")
        // Budget 251 bytes: 83 * 3 = 249 bytes; the 84th character would reach 252.
        assertThat(threeByte).isEqualTo("視".repeat(83) + ".mp4")
        assertThat(threeByte.toByteArray(Charsets.UTF_8).size).isEqualTo(253)
        assertBounded(threeByte, ".mp4")

        val twoByte = FilenameSanitizer.sanitize("é".repeat(200) + ".pdf")
        // Budget 251 bytes: 125 * 2 = 250 bytes.
        assertThat(twoByte).isEqualTo("é".repeat(125) + ".pdf")
        assertThat(twoByte.toByteArray(Charsets.UTF_8).size).isEqualTo(254)
        assertBounded(twoByte, ".pdf")
    }

    @Test
    fun `exact byte limit is kept unchanged and one byte over truncates`() {
        val exact = "a".repeat(251) + ".mp4"
        assertThat(exact.toByteArray(Charsets.UTF_8).size).isEqualTo(255)
        assertThat(FilenameSanitizer.sanitize(exact)).isEqualTo(exact)

        val over = "a".repeat(252) + ".mp4"
        val sanitized = FilenameSanitizer.sanitize(over)
        assertThat(sanitized).isEqualTo("a".repeat(251) + ".mp4")
        assertThat(sanitized.toByteArray(Charsets.UTF_8).size).isEqualTo(255)
        assertBounded(sanitized, ".mp4")
    }

    @Test
    fun `oversized extension falls back to the sanitized fallback`() {
        assertThat(FilenameSanitizer.sanitize("a." + "x".repeat(260))).isEqualTo("video.mp4")
        assertThat(FilenameSanitizer.sanitize("a." + "x".repeat(260), "fallback.bin"))
            .isEqualTo("fallback.bin")
    }

    @Test
    fun `truncated stem drops trailing dots and spaces before the extension`() {
        val spaced = FilenameSanitizer.sanitize("a".repeat(250) + " " + "b".repeat(20) + ".mp4")
        // 250 ASCII bytes + the space would hit the 251-byte budget; the space is trimmed.
        assertThat(spaced).isEqualTo("a".repeat(250) + ".mp4")
        assertBounded(spaced, ".mp4")

        assertThat(FilenameSanitizer.sanitize("report.pdf...")).isEqualTo("report.pdf")
        assertThat(FilenameSanitizer.sanitize("report.pdf ")).isEqualTo("report.pdf")
        assertThat(FilenameSanitizer.sanitize(" . report.pdf . ")).isEqualTo("report.pdf")
        assertThat(FilenameSanitizer.sanitize("report.pdf \t\n")).isEqualTo("report.pdf")
    }

    @Test
    fun `unpaired surrogates in the input are removed and valid pairs survive`() {
        assertThat(FilenameSanitizer.sanitize("bad\uD83Dname.mp4")).isEqualTo("badname.mp4")
        assertThat(FilenameSanitizer.sanitize("bad\uDE00name.mp4")).isEqualTo("badname.mp4")
        assertThat(FilenameSanitizer.sanitize("\uD83D")).isEqualTo("video.mp4")
        assertThat(FilenameSanitizer.sanitize("😀.mp4")).isEqualTo("😀.mp4")
        assertValidUnicode(FilenameSanitizer.sanitize("x\uD83D.mp4"))
    }

    @Test
    fun `bidi and zero width controls are stripped while legal characters stay`() {
        assertThat(FilenameSanitizer.sanitize("invoice\u202Efdp.exe")).isEqualTo("invoicefdp.exe")
        assertThat(FilenameSanitizer.sanitize("movie.\u202Emp4")).isEqualTo("movie.mp4")
        assertThat(FilenameSanitizer.sanitize("movie\u200B.\u2066mp4\u2069")).isEqualTo("movie.mp4")
        assertThat(FilenameSanitizer.sanitize("\u202E\u200B\u2066\u2069")).isEqualTo("video.mp4")
        assertThat(FilenameSanitizer.sanitize("Café 视频 🎬.mp4")).isEqualTo("Café 视频 🎬.mp4")
    }

    @Test
    fun `repeated sanitize is stable for legal and truncated names`() {
        val names = listOf(
            "Holiday Video.mp4",
            "archive.tar.gz",
            "Café 视频 🎬.mp4",
            "a".repeat(300) + ".mp4",
            "😀".repeat(100) + ".mp4",
        )
        for (name in names) {
            val once = FilenameSanitizer.sanitize(name)
            assertThat(FilenameSanitizer.sanitize(once)).isEqualTo(once)
        }
    }
}
