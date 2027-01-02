package com.hyperdm.downloads.transfer

import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.EffectiveTransferOptions
import com.hyperdm.downloads.TransferPreferencesModel
import com.hyperdm.downloads.TransferPreferencesProvider
import com.hyperdm.downloads.TransferThrottle
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Response
import java.io.File
import java.io.IOException

/** Outcome of fetching one segment into a local file. */
data class SegmentFetchOutcome(
    val success: Boolean,
    val failureClass: FailureClass? = null,
    val bytesTransferred: Long = 0L,
    /** The server answered a ranged request with the full resource (HTTP 200). */
    val rangeUnsupported: Boolean = false,
    /** The server rejected the requested range (HTTP 416); the partial is at/after the end. */
    val rangeNotSatisfiable: Boolean = false,
)

/**
 * Fetches a segment (or init segment) into a target file through the shared [HttpClient] with
 * the job's authorized request context. Segment byte ranges are requested explicitly; a server
 * that answers a ranged request with a 200 (full resource) is reported as
 * [SegmentFetchOutcome.rangeUnsupported] because appending it would misalign the output, and a
 * 416 as [SegmentFetchOutcome.rangeNotSatisfiable]. Both signals let the caller fall back to a
 * single stream.
 */
class HttpSegmentFetcher(
    private val http: HttpClient,
    private val job: DownloadJob,
    private val preferences: TransferPreferencesProvider? = null,
) : SegmentFetcher {
    private val effective = EffectiveTransferOptions.resolve(
        preferences?.current() ?: TransferPreferencesModel(),
        job.options,
    )
    private val throttle = TransferThrottle(effective.downloadLimitKbps * 1024L)
    override suspend fun fetch(request: SegmentRequest, target: File): SegmentFetchOutcome {
        val ctx = RequestContext(request.uri, job.headers, referrer = job.referrer, useProxy = effective.useProxy)
        return try {
            http.withTransferResponse(
                ctx,
                offset = request.byteRangeOffset ?: 0L,
                rangeLength = request.byteRangeLength,
            ) { response ->
                val requestedRange = (request.byteRangeLength ?: 0L) > 0
                when {
                    // A server without range support answers the ranged request with the whole
                    // resource; appending it would misalign the output, so report it distinctly
                    // and let the caller fall back to a single stream.
                    response.code == 200 && requestedRange ->
                        SegmentFetchOutcome(false, FailureClass.PERMANENT, rangeUnsupported = true)
                    response.code == 416 ->
                        SegmentFetchOutcome(false, FailureClassifier.classify(416), rangeNotSatisfiable = true)
                    response.code == 200 || response.code == 206 ->
                        copyToTarget(
                            response,
                            target,
                            expectedStart = if (requestedRange) request.byteRangeOffset ?: 0L else null,
                            expectedLength = if (requestedRange) request.byteRangeLength else null,
                            ranged = response.code == 206,
                        )
                    else -> SegmentFetchOutcome(false, FailureClassifier.classify(response.code))
                }
            }
        } catch (e: IOException) {
            SegmentFetchOutcome(false, FailureClassifier.classify(e))
        } catch (e: IllegalArgumentException) {
            SegmentFetchOutcome(false, FailureClass.PERMANENT)
        }
    }

    private suspend fun copyToTarget(
        response: okhttp3.Response,
        target: File,
        expectedStart: Long?,
        expectedLength: Long?,
        ranged: Boolean,
    ): SegmentFetchOutcome {
        // A segment is stored verbatim, so a compressed body would corrupt the output, and an
        // HTML login or error page must never be appended as media. Reject both before a single
        // byte reaches the target file.
        if (!response.isIdentityEncoded() || !response.isMedia()) {
            return SegmentFetchOutcome(false, FailureClass.PERMANENT)
        }
        val body = response.body ?: return SegmentFetchOutcome(false, FailureClass.PERMANENT)
        val range = if (ranged) ResumeValidator.parseContentRange(response.header("Content-Range")) else null
        // A ranged response must describe exactly the range that was asked for; otherwise the
        // segment would be appended at the wrong offset.
        if (ranged) {
            if (range == null) return SegmentFetchOutcome(false, FailureClass.PERMANENT)
            if (expectedStart != null && range.start != expectedStart) {
                return SegmentFetchOutcome(false, FailureClass.PERMANENT)
            }
            // A truncated or oversized span can never be committed as part of a segmented file.
            if (expectedLength != null && range.end - range.start + 1 != expectedLength) {
                return SegmentFetchOutcome(false, FailureClass.PERMANENT)
            }
        }
        val coroutine = currentCoroutineContext()
        var written = 0L
        target.outputStream().use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                coroutine.ensureActive()
                val count = body.byteStream().read(buffer)
                if (count == -1) break
                throttle.beforeWrite(count)
                output.write(buffer, 0, count)
                written += count
            }
        }
        val expected = when {
            ranged -> range?.let { it.end - it.start + 1 }
            else -> body.contentLength().takeIf { it >= 0 }
        }
        if (expected != null && written != expected) {
            return SegmentFetchOutcome(false, FailureClass.PERMANENT)
        }
        return SegmentFetchOutcome(true, bytesTransferred = written)
    }

    /** True when the body is raw bytes: no Content-Encoding, or an explicit `identity`. */
    private fun Response.isIdentityEncoded(): Boolean {
        val encoding = header("Content-Encoding")?.trim().orEmpty()
        return encoding.isEmpty() || encoding.equals("identity", ignoreCase = true)
    }

    /**
     * True when the response looks like a downloadable payload rather than an HTML error or
     * login page. Every non-HTML content type is accepted; a missing Content-Type is allowed
     * because many CDNs omit it for direct file links.
     */
    private fun Response.isMedia(): Boolean {
        val type = header("Content-Type")?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (type.isEmpty()) return true
        return type !in HTML_CONTENT_TYPES
    }

    private companion object {
        /** Content types that indicate an HTML error or login page rather than a file. */
        val HTML_CONTENT_TYPES = setOf("text/html", "application/xhtml+xml")
    }
}

/** Fetches a segment into [target]; implemented over [HttpSegmentFetcher] in production. */
fun interface SegmentFetcher {
    suspend fun fetch(request: SegmentRequest, target: File): SegmentFetchOutcome
}
