package com.hyperdm.downloads.transfer

import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import com.hyperdm.downloads.DownloadJob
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
)

/**
 * Fetches a segment (or init segment) into a target file through the shared [HttpClient] with
 * the job's authorized request context. Segment byte ranges are requested explicitly; a server
 * that answers a ranged request with a 200 (full resource) is treated as a permanent failure
 * because appending it would misalign the output.
 */
class HttpSegmentFetcher(
    private val http: HttpClient,
    private val job: DownloadJob,
) {
    suspend fun fetch(request: SegmentRequest, target: File): SegmentFetchOutcome {
        val ctx = RequestContext(request.uri, job.headers, referrer = job.referrer)
        return try {
            http.withTransferResponse(
                ctx,
                offset = request.byteRangeOffset ?: 0L,
                rangeLength = request.byteRangeLength,
            ) { response ->
                when {
                    response.code == 200 && request.byteRangeOffset != null ->
                        SegmentFetchOutcome(false, FailureClass.PERMANENT)
                    response.code == 200 || response.code == 206 ->
                        copyToTarget(response, target, response.code == 206)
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
        ranged: Boolean,
    ): SegmentFetchOutcome {
        val body = response.body ?: return SegmentFetchOutcome(false, FailureClass.PERMANENT)
        val coroutine = currentCoroutineContext()
        var written = 0L
        target.outputStream().use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                coroutine.ensureActive()
                val count = body.byteStream().read(buffer)
                if (count == -1) break
                output.write(buffer, 0, count)
                written += count
            }
        }
        val expected = when {
            ranged -> ResumeValidator.parseContentRange(response.header("Content-Range"))
                ?.let { it.end - it.start + 1 }
            else -> body.contentLength().takeIf { it >= 0 }
        }
        if (expected != null && written != expected) {
            return SegmentFetchOutcome(false, FailureClass.PERMANENT)
        }
        return SegmentFetchOutcome(true, bytesTransferred = written)
    }
}

/** Fetches a segment into [target]; implemented over [HttpSegmentFetcher] in production. */
fun interface SegmentFetcher {
    suspend fun fetch(request: SegmentRequest, target: File): SegmentFetchOutcome
}
