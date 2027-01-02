package com.hyperdm.downloads

import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import com.hyperdm.downloads.transfer.FailureClass
import com.hyperdm.downloads.transfer.FailureClassifier
import com.hyperdm.downloads.transfer.ResumeValidator
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Response
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

sealed class TransferResult {
    data class Completed(val totalBytes: Long) : TransferResult()
    data class Failed(
        val reason: String,
        /** True when the failure is transient and a bounded retry with backoff is warranted. */
        val retryable: Boolean = false,
        /** Server-requested delay (Retry-After) before retrying, when provided. */
        val retryAfterMs: Long? = null,
        /** The server ignored a ranged request and answered with the full resource (HTTP 200). */
        val rangeUnsupported: Boolean = false,
        /** The server rejected the requested byte range (HTTP 416). */
        val rangeNotSatisfiable: Boolean = false,
    ) : TransferResult()
    data class ActionRequired(val reason: String) : TransferResult()
}

/**
 * Fills an app-private file. The queue owns publication and persists transfer progress.
 *
 * Resume uses a strong entity validator (ETag, or Last-Modified when no strong ETag exists)
 * persisted across process death in a checkpoint file next to the partial file. Any signal that
 * the server does not honor the range — a 200 full response, a malformed `Content-Range`, or a
 * 416 — falls back to one full request, and the partial file is rewritten from zero.
 */
open class DirectTransfer(
    private val http: HttpClient,
    private val preferences: TransferPreferencesProvider? = null,
) {

    /** Shared client used to derive ranged segment fetchers for the same authorized request. */
    internal val httpClient: HttpClient get() = http

    open suspend fun run(
        job: DownloadJob,
        file: File,
        onProgress: suspend (downloaded: Long, total: Long) -> Unit,
    ): TransferResult {
        val effective = EffectiveTransferOptions.resolve(
            preferences?.current() ?: TransferPreferencesModel(),
            job.options,
        )
        val context = RequestContext(job.url, job.headers, referrer = job.referrer, useProxy = effective.useProxy)
        val throttle = TransferThrottle(effective.downloadLimitKbps * 1024L)
        val checkpoint = validatorFile(file)
        return try {
            val offset = file.length()
            val saved = if (offset > 0) readValidator(checkpoint) else null

            val resumed = if (saved != null) {
                http.withTransferResponse(context, offset, saved.ifRangeValue) { response ->
                    when {
                        response.code == 200 -> writeFull(response, file, checkpoint, onProgress, throttle)
                        response.code == 206 -> {
                            val total = validatePartial(response, offset, saved)
                            val body = response.body
                            if (total == null || body == null) null
                            else copy(body.byteStream(), file, offset, total, onProgress, throttle)
                        }
                        response.code == 416 -> null
                        else -> failure(response)
                    }
                }
            } else {
                null
            }
            resumed ?: http.withTransferResponse(context) { response ->
                if (response.code == 200) writeFull(response, file, checkpoint, onProgress, throttle)
                else failure(response)
            }
        } catch (e: OversizeFileException) {
            throw e
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            TransferResult.Failed("Transfer interrupted. Check your connection or storage and retry.", retryable = true)
        } catch (_: IllegalArgumentException) {
            TransferResult.Failed("Invalid download source")
        }
    }

    private suspend fun writeFull(
        response: Response,
        file: File,
        checkpoint: File,
        onProgress: suspend (Long, Long) -> Unit,
        throttle: TransferThrottle,
    ): TransferResult {
        val body = response.body ?: return TransferResult.Failed("Empty response")
        val encoding = ContentDecoding.encodingOf(response.header("Content-Encoding"))
        if (!response.isMedia() || encoding == ContentEncoding.UNSUPPORTED) {
            return TransferResult.Failed("The server did not return a supported media file")
        }
        file.outputStream().use { /* Discard a previous representation before updating its validator. */ }
        checkpoint.delete()
        saveValidator(checkpoint, response)
        return if (encoding == ContentEncoding.IDENTITY) {
            copy(body.byteStream(), file, 0L, body.contentLength(), onProgress, throttle)
        } else {
            writeDecoded(ContentDecoding.wrap(body.byteStream(), encoding), file, onProgress, throttle)
        }
    }

    /**
     * Writes an already-decoded stream whose final length is unknown. The reported total is -1 so a
     * compressed `Content-Length` (encoded bytes) is never compared with decoded byte counts.
     */
    private suspend fun writeDecoded(
        decoded: InputStream,
        file: File,
        onProgress: suspend (Long, Long) -> Unit,
        throttle: TransferThrottle,
    ): TransferResult {
        val total = -1L
        val result = decoded.use { copy(it, file, 0L, total, onProgress, throttle) }
        if (result is TransferResult.Completed && result.totalBytes != file.length()) {
            return TransferResult.Failed("The server delivered an incomplete file")
        }
        return result
    }

    /**
     * Returns the total size when the 206 is a valid continuation, else null (fall back to full).
     * Byte-range offsets are only meaningful on raw bytes, so a compressed 206 is never resumed.
     */
    private fun validatePartial(response: Response, offset: Long, saved: Validator): Long? {
        if (ContentDecoding.encodingOf(response.header("Content-Encoding")) != ContentEncoding.IDENTITY) return null
        if (!response.isMedia()) return null
        if (!saved.matches(response)) return null
        val bodyLength = response.body?.contentLength() ?: return null
        return ResumeValidator.validatePartial(response.header("Content-Range"), offset, bodyLength)
    }

    private suspend fun copy(
        input: InputStream,
        file: File,
        start: Long,
        total: Long,
        onProgress: suspend (Long, Long) -> Unit,
        throttle: TransferThrottle,
    ): TransferResult {
        val coroutine = currentCoroutineContext()
        var written = start
        onProgress(written, total)
        java.io.FileOutputStream(file, start > 0).use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                coroutine.ensureActive()
                val count = input.read(buffer)
                if (count == -1) break
                val next = written + count
                if (total >= 0 && next > total) throw IOException("Response exceeded its advertised size")
                throttle.beforeWrite(count)
                output.write(buffer, 0, count)
                written = next
                onProgress(written, total)
            }
        }
        coroutine.ensureActive()
        return if (written > 0 && (total < 0 || written == total)) TransferResult.Completed(written)
        else TransferResult.Failed("The server delivered an incomplete file")
    }

    private fun failure(response: Response): TransferResult {
        val code = response.code
        val cls = FailureClassifier.classify(code)
        val retryAfterMs = FailureClassifier.retryAfterSeconds(response.headers.toMap())?.times(1_000L)
        val reason = when (cls) {
            FailureClass.ACTION_REQUIRED ->
                "The source refused access. Reopen the page and detect the video again (HTTP $code)."
            FailureClass.TRANSIENT -> {
                val hint = retryAfterMs?.let { " Retry in ${it / 1000}s." } ?: " Retry later."
                "The server is busy (HTTP $code).$hint"
            }
            FailureClass.PERMANENT -> "The server returned HTTP $code"
        }
        // Action-required outcomes are their own result type: the queue surfaces them as
        // ACTION_REQUIRED (it stops retrying) instead of a retryable/permanent failure.
        return when (cls) {
            FailureClass.ACTION_REQUIRED -> TransferResult.ActionRequired(reason)
            else -> TransferResult.Failed(
                reason,
                retryable = cls == FailureClass.TRANSIENT,
                retryAfterMs = retryAfterMs,
            )
        }
    }

    private data class Validator(val resourceKey: String, val etag: String?, val lastModified: String?) {
        fun matches(response: Response): Boolean {
            if (keyOf(response) != resourceKey) return false
            if (etag != null) return response.header("ETag") == etag
            if (lastModified != null) {
                val lm = response.header("Last-Modified")
                return lm != null && lm == lastModified
            }
            return false
        }

        val ifRangeValue: String?
            get() = etag ?: lastModified
    }

    private fun saveValidator(checkpoint: File, response: Response) {
        val etag = response.header("ETag")?.takeIf { ResumeValidator.isStrongEtag(it) }
        val lastModified = response.header("Last-Modified")?.takeIf { ResumeValidator.isHttpDate(it) }
        val token = when {
            etag != null -> etag
            lastModified != null -> "last-modified:$lastModified"
            else -> return
        }
        writeAtomically(checkpoint, (keyOf(response) + "\n" + token).toByteArray(Charsets.UTF_8))
    }

    private fun readValidator(checkpoint: File): Validator? {
        return try {
            if (!checkpoint.exists()) return null
            val parts = checkpoint.readText().split('\n', limit = 2)
            if (parts.size != 2 || parts[0].isBlank()) return null
            val token = parts[1]
            if (token.startsWith("last-modified:")) {
                val lm = token.removePrefix("last-modified:")
                if (ResumeValidator.isHttpDate(lm)) Validator(parts[0], etag = null, lastModified = lm) else return null
            } else {
                if (ResumeValidator.isStrongEtag(token)) Validator(parts[0], etag = token, lastModified = null) else return null
            }
        } catch (_: IOException) {
            null
        }
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val tmp = File(target.path + ".tmp")
        tmp.writeBytes(bytes)
        try {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun Response.isIdentityEncoded(): Boolean =
        header("Content-Encoding")?.equals("identity", ignoreCase = true) ?: true

    /**
     * True when the response looks like a downloadable payload rather than an HTML error or
     * login page. Every non-HTML content type is accepted (video, audio, image, PDF, ZIP, APK,
     * octet-stream, …); only HTML documents are rejected. A missing Content-Type is allowed
     * because many CDNs omit it for direct file links.
     */
    private fun Response.isMedia(): Boolean {
        val type = header("Content-Type")?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (type.isEmpty()) return true
        return type !in HTML_CONTENT_TYPES
    }

    companion object {
        /** Content types that indicate an HTML error or login page rather than a file. */
        private val HTML_CONTENT_TYPES = setOf("text/html", "application/xhtml+xml")

        internal fun validatorFile(partial: File) = File(partial.path + ".etag")

        /** Stable key of the response's URL, used to pair a checkpoint with its resource. */
        internal fun keyOf(response: Response): String = MessageDigest.getInstance("SHA-256")
            .digest(response.request.url.toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
