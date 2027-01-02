package com.hyperdm.app.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class CrashReportStoreTest {

    private fun format(
        message: String,
        throwable: Throwable = IllegalStateException(message),
    ): String = CrashReportStore.formatAndRedact(
        throwable = throwable,
        versionName = "1.2.3",
        sdkInt = 34,
        timestampIso = "2027-01-02T00:00:00Z",
    )

    @Test
    fun `report contains header facts and exception class`() {
        val report = format("boom")

        assertTrue(report.contains("timestamp: 2027-01-02T00:00:00Z"))
        assertTrue(report.contains("versionName: 1.2.3"))
        assertTrue(report.contains("sdkInt: 34"))
        assertTrue(report.contains("exception: java.lang.IllegalStateException"))
        assertTrue(report.contains("boom"))
        assertTrue(report.contains("stacktrace:"))
    }

    @Test
    fun `http and https urls are redacted`() {
        val report = format("GET https://example.com/private/path?q=1 failed, see http://a.test/x")

        assertFalse(report.contains("example.com"))
        assertFalse(report.contains("private/path"))
        assertFalse(report.contains("a.test"))
        assertTrue(report.contains("[redacted-url]"))
    }

    @Test
    fun `bearer tokens are redacted`() {
        val report = format("Authorization: Bearer abc123.def-456")

        assertFalse(report.contains("abc123"))
        assertFalse(report.contains("def-456"))
        assertTrue(report.contains("Bearer [redacted]"))
    }

    @Test
    fun `cookie headers are redacted`() {
        val report = format("Cookie: session=deadbeef; theme=dark")

        assertFalse(report.contains("deadbeef"))
        assertFalse(report.contains("theme=dark"))
        assertTrue(report.contains("Cookie: [redacted]"))
    }

    @Test
    fun `token and key parameters are redacted`() {
        val report = format("request failed for ?token=supersecret&key=anothersecret")

        assertFalse(report.contains("supersecret"))
        assertFalse(report.contains("anothersecret"))
        assertTrue(report.contains("token=[redacted]"))
        assertTrue(report.contains("key=[redacted]"))
    }

    @Test
    fun `huge stack traces are capped at the byte limit`() {
        val huge = IllegalStateException("x".repeat(200_000))

        val report = CrashReportStore.formatAndRedact(huge, "1.0", 34, "2027-01-02T00:00:00Z")

        assertTrue(report.toByteArray(StandardCharsets.UTF_8).size <= CrashReportStore.MAX_REPORT_BYTES)
        assertTrue(report.endsWith("[truncated]"))
    }

    @Test
    fun `truncation never splits a multi byte character`() {
        val huge = IllegalStateException("é".repeat(100_000))

        val report = CrashReportStore.formatAndRedact(huge, "1.0", 34, "2027-01-02T00:00:00Z")

        assertTrue(report.toByteArray(StandardCharsets.UTF_8).size <= CrashReportStore.MAX_REPORT_BYTES)
        assertFalse(report.contains('\uFFFD'))
    }

    @Test
    fun `read and clear round trip`() {
        val dir: File = Files.createTempDirectory("crash-report").toFile()
        try {
            assertNull(CrashReportStore.readLastCrash(dir))

            dir.resolve("last_crash.txt").writeText("report body")
            assertEquals("report body", CrashReportStore.readLastCrash(dir))

            CrashReportStore.clearLastCrash(dir)
            assertNull(CrashReportStore.readLastCrash(dir))
            assertFalse(dir.resolve("last_crash.txt").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `blank report reads as absent`() {
        val dir: File = Files.createTempDirectory("crash-report").toFile()
        try {
            dir.resolve("last_crash.txt").writeText("   \n")
            assertNull(CrashReportStore.readLastCrash(dir))
        } finally {
            dir.deleteRecursively()
        }
    }
}
