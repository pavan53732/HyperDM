package com.hyperdm.browser.userscript

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Log buffer tests: bounded ring buffer, per-script attribution, redaction of page URLs with
 * query secrets and credential-looking tokens, and clear-with-data.
 */
class UserscriptLogBufferTest {
    @Test
    fun `redactor strips query strings fragments and userinfo from urls`() {
        val redacted = UserscriptRedactor.redact(
            "GET https://user:pass@news.example.com/story?id=42&token=abc123#section ok",
        )
        assertTrue(redacted.startsWith("GET https://news.example.com/story?…"))
        assertFalse(redacted.contains("id=42"))
        assertFalse(redacted.contains("token=abc123"))
        assertFalse(redacted.contains("section"))
        assertFalse(redacted.contains("user:pass"))
        assertTrue(redacted.endsWith(" ok"))
    }

    @Test
    fun `redactor masks bearer jwt secret pairs and long tokens`() {
        assertFalse(UserscriptRedactor.redact("Authorization: Bearer abcdef123456").contains("abcdef123456"))
        assertEquals("Authorization: [redacted]", UserscriptRedactor.redact("Authorization: Bearer abcdef123456"))
        val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.c2lnbmF0dXJlLXZhbHVl"
        assertFalse(UserscriptRedactor.redact("jwt=$jwt").contains("eyJhbGciOiJIUzI1NiJ9"))
        val pair = UserscriptRedactor.redact("api_key=sk-live-123456 password: hunter2")
        assertFalse(pair.contains("sk-live-123456"))
        assertFalse(pair.contains("hunter2"))
        assertTrue(pair.contains("api_key=[redacted]"))
        assertTrue(pair.contains("password: [redacted]"))
        assertFalse(UserscriptRedactor.redact("token deadbeefdeadbeefdeadbeefdeadbeefdeadbeef").contains("deadbeefdeadbeefdeadbeefdeadbeefdeadbeef"))
        assertFalse(UserscriptRedactor.redact("contact me@example.com").contains("me@example.com"))
    }

    @Test
    fun `redaction is idempotent and removes control characters`() {
        val raw = "line\u0001 with https://a.example.com/p?x=1 and password=secret"
        val once = UserscriptRedactor.redact(raw)
        assertEquals(once, UserscriptRedactor.redact(once))
        assertFalse(once.contains('\u0001'))
    }

    @Test
    fun `append attributes entries to scripts in sequence order`() {
        val buffer = UserscriptLogBuffer(maxEntries = 10, maxLineChars = 200)
        val first = buffer.append("script-a", UserscriptLogLevel.INFO, "hello from a")
        val second = buffer.append("script-b", UserscriptLogLevel.WARN, "hello from b")
        assertNotNull(first)
        assertNotNull(second)
        assertEquals(0L, first!!.seq)
        assertEquals(1L, second!!.seq)
        assertEquals(listOf("script-a"), buffer.entriesFor("script-a").map { it.scriptId })
        assertEquals(2, buffer.size)
        assertEquals(1, buffer.countFor("script-b"))
        assertEquals(UserscriptLogLevel.WARN, second.level)
        assertEquals(0, buffer.dropped)
    }

    @Test
    fun `append rejects empty or redacted-empty lines and invalid script ids`() {
        val buffer = UserscriptLogBuffer()
        assertNull(buffer.append("script-a", UserscriptLogLevel.LOG, "   \n  "))
        assertNull(buffer.append("bad id!", UserscriptLogLevel.LOG, "hello"))
        assertNull(buffer.append("", UserscriptLogLevel.LOG, "hello"))
        assertEquals(0, buffer.size)
    }

    @Test
    fun `long lines are truncated to the line cap and flagged`() {
        val buffer = UserscriptLogBuffer(maxLineChars = 32)
        val entry = buffer.append("script-a", UserscriptLogLevel.LOG, "line ".repeat(40))
        assertNotNull(entry)
        assertTrue(entry!!.truncated)
        assertTrue(entry.message.length <= 32)
        assertTrue(entry.message.endsWith("…"))
        val short = buffer.append("script-a", UserscriptLogLevel.LOG, "short line")
        assertFalse(short!!.truncated)
    }

    @Test
    fun `global entry cap drops the oldest lines first`() {
        val buffer = UserscriptLogBuffer(maxEntries = 3, maxEntriesPerScript = 10, maxTotalChars = 1_000)
        for (i in 1..5) buffer.append("script-a", UserscriptLogLevel.LOG, "line $i")
        assertEquals(3, buffer.size)
        assertEquals(listOf("line 3", "line 4", "line 5"), buffer.entries().map { it.message })
        assertEquals(2L, buffer.dropped)
        assertEquals(listOf(2L, 3L, 4L), buffer.entries().map { it.seq })
    }

    @Test
    fun `per-script cap drops that script's oldest lines without touching others`() {
        val buffer = UserscriptLogBuffer(maxEntries = 20, maxEntriesPerScript = 2, maxTotalChars = 1_000)
        buffer.append("shared", UserscriptLogLevel.LOG, "keep me")
        buffer.append("script-a", UserscriptLogLevel.LOG, "a1")
        buffer.append("script-a", UserscriptLogLevel.LOG, "a2")
        buffer.append("script-a", UserscriptLogLevel.LOG, "a3")
        assertEquals(listOf("a2", "a3"), buffer.entriesFor("script-a").map { it.message })
        assertEquals(listOf("keep me"), buffer.entriesFor("shared").map { it.message })
        assertEquals(1L, buffer.dropped)
    }

    @Test
    fun `total character cap drops oldest entries until the buffer fits`() {
        val buffer = UserscriptLogBuffer(maxEntries = 50, maxEntriesPerScript = 50, maxTotalChars = 20)
        buffer.append("script-a", UserscriptLogLevel.LOG, "1234567890")
        buffer.append("script-a", UserscriptLogLevel.LOG, "abcdefghij")
        buffer.append("script-a", UserscriptLogLevel.LOG, "klmnopqrst")
        assertTrue(buffer.retainedChars <= 20)
        assertEquals(listOf("abcdefghij", "klmnopqrst"), buffer.entries().map { it.message })
        assertEquals(20, buffer.retainedChars)
        assertEquals(1L, buffer.dropped)
    }

    @Test
    fun `stored lines never retain raw query secrets`() {
        val buffer = UserscriptLogBuffer()
        buffer.append("script-a", UserscriptLogLevel.LOG, "opened https://example.com/path?session=supersecret#frag")
        val line = buffer.entries().single().message
        assertFalse(line.contains("supersecret"))
        assertFalse(line.contains("frag"))
        assertTrue(line.contains("https://example.com/path?…"))
    }

    @Test
    fun `clearFor removes only one script and clear removes everything`() {
        val buffer = UserscriptLogBuffer()
        buffer.append("script-a", UserscriptLogLevel.LOG, "a")
        buffer.append("script-b", UserscriptLogLevel.LOG, "b")
        buffer.append("script-a", UserscriptLogLevel.LOG, "a2")
        assertEquals(2, buffer.clearFor("script-a"))
        assertEquals(listOf("script-b"), buffer.entries().map { it.scriptId })
        assertEquals(0, buffer.clearFor("script-a"))
        assertEquals(1, buffer.clear())
        assertEquals(0, buffer.size)
        assertEquals(0, buffer.retainedChars)
    }
}
