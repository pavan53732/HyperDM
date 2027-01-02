package com.hyperdm.app.diagnostics

import android.content.Context
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local, redacted crash reporter.
 *
 * The report never leaves the device: it is written to `filesDir/last_crash.txt` from the
 * uncaught-exception handler and can be copied by hand from the About screen. Anything that
 * looks like a URL, a bearer token, a cookie header or a `token=`/`key=` parameter is redacted
 * before the text is stored, and the result is capped at [MAX_REPORT_BYTES] UTF-8 bytes.
 */
object CrashReportStore {

    /** Hard cap on the stored report, in UTF-8 bytes. */
    const val MAX_REPORT_BYTES: Int = 32 * 1024

    private const val FILE_NAME = "last_crash.txt"
    private const val TEMP_FILE_NAME = "$FILE_NAME.tmp"
    private const val TRUNCATION_MARKER = "\n…[truncated]"

    private const val REDACTED_URL = "[redacted-url]"
    private const val REDACTED_BEARER = "Bearer [redacted]"
    private const val REDACTED_COOKIE = "Cookie: [redacted]"

    private val installed = AtomicBoolean(false)

    private val URL_REGEX = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val BEARER_REGEX = Regex("""\bBearer\s+[A-Za-z0-9._~+/=\-]+""", RegexOption.IGNORE_CASE)
    private val COOKIE_REGEX = Regex("""\bCookie:\s*[^\r\n]*""", RegexOption.IGNORE_CASE)
    private val SECRET_PARAM_REGEX =
        Regex("""\b(token|key)\s*=\s*[^\s&;,"']+""", RegexOption.IGNORE_CASE)

    /**
     * Builds the stored report text: header facts, exception class, message and stack trace,
     * with secrets redacted and the whole thing truncated to [MAX_REPORT_BYTES] UTF-8 bytes.
     *
     * Pure function: no Android APIs are touched, so it is unit-testable on the JVM.
     */
    fun formatAndRedact(
        throwable: Throwable,
        versionName: String,
        sdkInt: Int,
        timestampIso: String,
    ): String {
        val raw = buildString {
            append("timestamp: ").append(timestampIso).append('\n')
            append("versionName: ").append(versionName).append('\n')
            append("sdkInt: ").append(sdkInt).append('\n')
            append("exception: ").append(throwable.javaClass.name).append('\n')
            append("message: ").append(throwable.message ?: "").append('\n')
            append('\n')
            append("stacktrace:\n")
            append(throwable.stackTraceToString())
        }
        return truncateUtf8(redact(raw), MAX_REPORT_BYTES)
    }

    /**
     * Installs a default uncaught-exception handler that stores a redacted report and then
     * always delegates to the previously installed handler. Calling this more than once is a
     * no-op, so the handler chain cannot grow.
     */
    fun install(context: Context, versionName: String) {
        if (!installed.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                // A failure while reporting must never mask the original crash.
                runCatching { writeReport(appContext, versionName, throwable) }
            } finally {
                previous?.uncaughtException(thread, throwable)
            }
        }
    }

    /** Returns the stored report, or `null` when nothing (or only whitespace) is stored. */
    fun readLastCrash(context: Context): String? = readLastCrash(context.filesDir)

    /** Deletes the stored report, if any. */
    fun clearLastCrash(context: Context) = clearLastCrash(context.filesDir)

    internal fun readLastCrash(dir: File): String? {
        val file = File(dir, FILE_NAME)
        if (!file.isFile) return null
        return runCatching { file.readText() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    internal fun clearLastCrash(dir: File) {
        runCatching { File(dir, FILE_NAME).delete() }
        runCatching { File(dir, TEMP_FILE_NAME).delete() }
    }

    private fun writeReport(context: Context, versionName: String, throwable: Throwable) {
        val report = formatAndRedact(
            throwable = throwable,
            versionName = versionName,
            sdkInt = Build.VERSION.SDK_INT,
            timestampIso = isoTimestamp(),
        )
        val dir = context.filesDir
        val target = File(dir, FILE_NAME)
        val temp = File(dir, TEMP_FILE_NAME)
        try {
            // Write-then-rename keeps a half-written report from ever being read back.
            FileOutputStream(temp).use { out ->
                out.write(report.toByteArray(StandardCharsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            if (!temp.renameTo(target)) {
                target.writeText(report)
                temp.delete()
            }
        } catch (ignored: Throwable) {
            runCatching { target.writeText(report) }
            runCatching { temp.delete() }
        }
    }

    private fun redact(text: String): String {
        var out = text
        out = COOKIE_REGEX.replace(out, REDACTED_COOKIE)
        out = BEARER_REGEX.replace(out, REDACTED_BEARER)
        out = SECRET_PARAM_REGEX.replace(out) { match ->
            "${match.groupValues[1]}=[redacted]"
        }
        out = URL_REGEX.replace(out, REDACTED_URL)
        return out
    }

    /**
     * Truncates to at most [maxBytes] UTF-8 bytes without splitting a multi-byte character,
     * appending [TRUNCATION_MARKER] so a clipped report is recognisable.
     */
    private fun truncateUtf8(text: String, maxBytes: Int): String {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size <= maxBytes) return text
        val marker = TRUNCATION_MARKER.toByteArray(StandardCharsets.UTF_8)
        val budget = (maxBytes - marker.size).coerceAtLeast(0)
        var end = budget
        // Back off continuation bytes (10xxxxxx) so the cut lands on a character boundary.
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
        return String(bytes, 0, end, StandardCharsets.UTF_8) +
            String(marker, StandardCharsets.UTF_8)
    }

    private fun isoTimestamp(): String {
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(Date())
    }
}
