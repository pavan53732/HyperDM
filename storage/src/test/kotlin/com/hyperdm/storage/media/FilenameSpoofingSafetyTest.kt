package com.hyperdm.storage.media

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse

class FilenameSpoofingSafetyTest {
    @Test fun `bidi zero width and invisible Unicode cannot spoof extension`() {
        val actual = FilenameSanitizer.sanitize("safe\u202E\u200B\u2067.exe\u2069.mp4")
        assertEquals("safe.exe.mp4", actual)
        assertFalse(actual.any { Character.getType(it) == Character.FORMAT.toInt() })
    }

    @Test fun `tag variation hidden and leading dot characters are stripped`() {
        val actual = FilenameSanitizer.sanitize("\uFEFF.photo\uFE0F\uDB40\uDC00.mp4")
        assertEquals("photo.mp4", actual)
    }

    @Test fun `fallback is redacted and bounded even for invisible names`() {
        assertEquals("video.mp4", FilenameSanitizer.sanitize("\u200D\u2060"))
        assertEquals("clip (2).mp4", FilenameSanitizer.unique("clip.mp4", listOf("clip.mp4")))
    }
}
