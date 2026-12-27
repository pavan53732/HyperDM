package com.hyperdm.app.sdk

import com.hyperdm.core.sdk.SdkContentProtection
import com.hyperdm.core.sdk.SdkDestination
import com.hyperdm.core.sdk.SdkDownloadRequest
import com.hyperdm.core.sdk.SdkDownloadState
import com.hyperdm.core.sdk.SdkDownloadStatus
import com.hyperdm.core.sdk.SdkProgressUpdate
import com.hyperdm.core.sdk.SdkResponse
import com.hyperdm.core.sdk.SdkResultCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for [SdkOperationDispatcher] and [UnavailableSdkDownloadGateway]: request
 * validation runs before the gateway, YouTube/DRM requests are rejected without touching the
 * queue, gateway failures become typed codes, and completed-file handles are confined to the
 * app's own FileProvider.
 */
class SdkOperationDispatcherTest {

    private val authority = "com.hyperdm.app.fileprovider"
    private val validRequest = SdkDownloadRequest(
        url = "https://cdn.example/video.mp4?token=secret-signature",
        fileName = "clip.mp4",
    )

    private fun dispatcher(gateway: SdkDownloadGateway) = SdkOperationDispatcher(gateway, authority)

    @Test
    fun `valid request reaches the gateway and keeps the accepted status`() = runTest {
        val gateway = FakeSdkDownloadGateway()
        val response = dispatcher(gateway).start(validRequest, SdkContentProtection.NONE)

        assertTrue(response is SdkResponse.Success<*>)
        assertEquals(SdkResultCode.ACCEPTED, response.code)
        assertEquals(1, gateway.startCalls.size)
        assertEquals(validRequest, gateway.startCalls.single().request)
        assertEquals(SdkContentProtection.NONE, gateway.startCalls.single().protection)
        assertEquals(SdkDownloadState.QUEUED, (response as SdkResponse.Success<SdkDownloadStatus>).value.state)
    }

    @Test
    fun `validator rejects blank and malformed input before the gateway is called`() = runTest {
        val gateway = FakeSdkDownloadGateway()
        val ops = dispatcher(gateway)

        val blank = ops.start(validRequest.copy(url = "   "), SdkContentProtection.NONE)
        assertEquals(SdkResultCode.INVALID_URL, blank.code)

        val scheme = ops.start(validRequest.copy(url = "ftp://cdn.example/video.mp4"), SdkContentProtection.NONE)
        assertEquals(SdkResultCode.UNSUPPORTED_SCHEME, scheme.code)

        val credentials = ops.start(
            validRequest.copy(url = "https://user:pass@cdn.example/video.mp4"),
            SdkContentProtection.NONE,
        )
        assertEquals(SdkResultCode.INVALID_URL, credentials.code)

        val fileName = ops.start(validRequest.copy(fileName = "../escape.mp4"), SdkContentProtection.NONE)
        assertEquals(SdkResultCode.INVALID_REQUEST, fileName.code)

        val destination = ops.start(
            validRequest.copy(destination = SdkDestination.SubFolder("..")),
            SdkContentProtection.NONE,
        )
        assertEquals(SdkResultCode.INVALID_DESTINATION, destination.code)

        val clientRequestId = ops.start(
            validRequest.copy(clientRequestId = "bad id"),
            SdkContentProtection.NONE,
        )
        assertEquals(SdkResultCode.INVALID_REQUEST, clientRequestId.code)

        assertEquals(0, gateway.startCalls.size)
    }

    @Test
    fun `YouTube URLs are rejected and never enqueued`() = runTest {
        val gateway = FakeSdkDownloadGateway()
        val ops = dispatcher(gateway)

        val watch = ops.start(
            validRequest.copy(url = "https://www.youtube.com/watch?v=abc"),
            SdkContentProtection.NONE,
        )
        val short = ops.start(
            validRequest.copy(url = "https://youtu.be/abc"),
            SdkContentProtection.NONE,
        )
        val scheme = ops.start(
            validRequest.copy(url = "vnd.youtube://abc"),
            SdkContentProtection.NONE,
        )

        assertEquals(SdkResultCode.YOUTUBE_NOT_SUPPORTED, watch.code)
        assertEquals(SdkResultCode.YOUTUBE_NOT_SUPPORTED, short.code)
        assertEquals(SdkResultCode.YOUTUBE_NOT_SUPPORTED, scheme.code)
        assertEquals(0, gateway.startCalls.size)
    }

    @Test
    fun `DRM and encrypted streams are rejected and never enqueued`() = runTest {
        val gateway = FakeSdkDownloadGateway()
        val ops = dispatcher(gateway)

        val widevine = ops.start(
            validRequest.copy(url = "https://cdn.example/widevine/manifest.mpd"),
            SdkContentProtection.NONE,
        )
        val drmPath = ops.start(
            validRequest.copy(url = "https://cdn.example/movie.ism"),
            SdkContentProtection.NONE,
        )
        val explicitDrm = ops.start(validRequest, SdkContentProtection.DRM_PROTECTED)
        val encrypted = ops.start(validRequest, SdkContentProtection.ENCRYPTED_STREAM)

        assertEquals(SdkResultCode.DRM_PROTECTED, widevine.code)
        assertEquals(SdkResultCode.DRM_PROTECTED, drmPath.code)
        assertEquals(SdkResultCode.DRM_PROTECTED, explicitDrm.code)
        assertEquals(SdkResultCode.ENCRYPTED_STREAM_NOT_SUPPORTED, encrypted.code)
        assertEquals(0, gateway.startCalls.size)
    }

    @Test
    fun `download id operations validate the id before the gateway`() = runTest {
        val gateway = FakeSdkDownloadGateway()
        val ops = dispatcher(gateway)

        assertEquals(SdkResultCode.INVALID_REQUEST, ops.pause("  ").code)
        assertEquals(SdkResultCode.INVALID_REQUEST, ops.resume("a/b").code)
        assertEquals(SdkResultCode.INVALID_REQUEST, ops.cancel("bad\u0000id", true).code)
        assertEquals(SdkResultCode.INVALID_REQUEST, ops.queryStatus("").code)
        assertEquals(SdkResultCode.INVALID_REQUEST, ops.openResult("x".repeat(200)).code)

        assertTrue(gateway.pauseCalls.isEmpty())
        assertTrue(gateway.resumeCalls.isEmpty())
        assertTrue(gateway.cancelCalls.isEmpty())
        assertTrue(gateway.queryCalls.isEmpty())
        assertTrue(gateway.openCalls.isEmpty())
    }

    @Test
    fun `gateway statuses keep only the redacted host label`() = runTest {
        val gateway = FakeSdkDownloadGateway()
        gateway.queryBehavior = {
            SdkResponse.Success(
                status("sdk-1", hostLabel = "https://cdn.example/video.mp4?token=secret"),
            )
        }
        val response = dispatcher(gateway).queryStatus("sdk-1")
        assertTrue(response is SdkResponse.Success<*>)
        val label = (response as SdkResponse.Success<SdkDownloadStatus>).value.hostLabel
        assertEquals("cdn.example/…", label)
        assertFalse(label.contains("secret"))
        assertFalse(label.contains("://"))
    }

    @Test
    fun `gateway exceptions map to INTERNAL_ERROR and cancellation is rethrown`() = runTest {
        val throwing = FakeSdkDownloadGateway()
        throwing.startBehavior = { _, _ -> throw IllegalStateException("queue exploded") }
        throwing.pauseBehavior = { throw RuntimeException("db locked") }
        assertEquals(SdkResultCode.INTERNAL_ERROR, dispatcher(throwing).start(validRequest, SdkContentProtection.NONE).code)
        assertEquals(SdkResultCode.INTERNAL_ERROR, dispatcher(throwing).pause("sdk-1").code)

        val cancelling = FakeSdkDownloadGateway()
        cancelling.resumeBehavior = { throw CancellationException("caller cancelled") }
        var thrown: Throwable? = null
        try {
            dispatcher(cancelling).resume("sdk-1")
        } catch (cancellation: CancellationException) {
            thrown = cancellation
        }
        assertTrue(thrown is CancellationException)
    }

    @Test
    fun `gateway failures pass through with their typed code`() = runTest {
        val gateway = FakeSdkDownloadGateway()
        gateway.pauseBehavior = { SdkResponse.Failure(SdkResultCode.INVALID_STATE) }
        gateway.listBehavior = { SdkResponse.Failure(SdkResultCode.BUSY) }
        gateway.queryBehavior = { id -> SdkResponse.Success(status(id, SdkDownloadState.COMPLETED)) }
        gateway.openBehavior = { SdkResponse.Failure(SdkResultCode.NOT_FOUND) }
        val ops = dispatcher(gateway)

        assertEquals(SdkResultCode.INVALID_STATE, ops.pause("sdk-1").code)
        assertEquals(SdkResultCode.BUSY, ops.listDownloads(true).code)
        assertEquals(SdkResultCode.NOT_FOUND, ops.openResult("sdk-1").code)
    }

    @Test
    fun `list and cancel delegate to the gateway with their flags`() = runTest {
        val gateway = FakeSdkDownloadGateway()
        val ops = dispatcher(gateway)

        val listed = ops.listDownloads(includeTerminal = false)
        assertTrue(listed is SdkResponse.Success<*>)
        assertEquals(listOf(false), gateway.listCalls)
        assertEquals(2, (listed as SdkResponse.Success<List<SdkDownloadStatus>>).value.size)

        val cancelled = ops.cancel("sdk-9", deletePartialFile = true)
        assertEquals(SdkResultCode.OK, cancelled.code)
        assertEquals(listOf("sdk-9" to true), gateway.cancelCalls)
    }

    @Test
    fun `progress flow comes from the gateway unchanged`() = runTest {
        val gateway = FakeSdkDownloadGateway()
        gateway.progressFlow = flowOf(
            SdkProgressUpdate("sdk-1", SdkDownloadState.RUNNING, 10L, 100L),
            SdkProgressUpdate("sdk-1", SdkDownloadState.COMPLETED, 100L, 100L),
        )
        val updates = dispatcher(gateway).observeProgress("sdk-1").toList()
        assertEquals(2, updates.size)
        assertEquals(listOf("sdk-1"), gateway.progressObservedIds)
        assertEquals(SdkDownloadState.COMPLETED, updates.last().state)
    }

    @Test
    fun `openResult requires a completed download and returns the FileProvider handle`() = runTest {
        val gateway = FakeSdkDownloadGateway()
        gateway.queryBehavior = { SdkResponse.Success(status("sdk-1", SdkDownloadState.RUNNING)) }
        val notReady = dispatcher(gateway).openResult("sdk-1")
        assertEquals(SdkResultCode.NOT_COMPLETED, notReady.code)
        assertTrue(gateway.openCalls.isEmpty())

        gateway.queryBehavior = { SdkResponse.Success(status("sdk-1", SdkDownloadState.COMPLETED)) }
        val opened = dispatcher(gateway).openResult("sdk-1")
        assertTrue(opened is SdkResponse.Success<*>)
        val handle = (opened as SdkResponse.Success<SdkResultHandle>).value
        assertEquals("sdk-1", handle.downloadId)
        assertTrue(handle.contentUri.startsWith("content://$authority/"))
        assertEquals(listOf("sdk-1"), gateway.openCalls)
    }

    @Test
    fun `openResult refuses foreign authorities, mismatched ids and unsafe metadata`() = runTest {
        val gateway = FakeSdkDownloadGateway()
        gateway.queryBehavior = { SdkResponse.Success(status("sdk-1", SdkDownloadState.COMPLETED)) }
        val ops = dispatcher(gateway)

        gateway.openBehavior = { SdkResponse.Success(baseHandle().copy(contentUri = "content://com.evil.app.fileprovider/x")) }
        assertEquals(SdkResultCode.INTERNAL_ERROR, ops.openResult("sdk-1").code)

        gateway.openBehavior = { SdkResponse.Success(baseHandle().copy(contentUri = "file:///sdcard/Download/sdk-1.mp4")) }
        assertEquals(SdkResultCode.INTERNAL_ERROR, ops.openResult("sdk-1").code)

        gateway.openBehavior = { SdkResponse.Success(baseHandle().copy(contentUri = "https://cdn.example/sdk-1.mp4")) }
        assertEquals(SdkResultCode.INTERNAL_ERROR, ops.openResult("sdk-1").code)

        gateway.openBehavior = { SdkResponse.Success(baseHandle().copy(downloadId = "sdk-2")) }
        assertEquals(SdkResultCode.INTERNAL_ERROR, ops.openResult("sdk-1").code)

        gateway.openBehavior = { SdkResponse.Success(baseHandle().copy(fileName = "../escape.mp4")) }
        assertEquals(SdkResultCode.INTERNAL_ERROR, ops.openResult("sdk-1").code)

        gateway.openBehavior = { SdkResponse.Success(baseHandle().copy(mimeType = "video/mp4\r\nX-Injected: 1")) }
        assertEquals(SdkResultCode.INTERNAL_ERROR, ops.openResult("sdk-1").code)

        gateway.openBehavior = { SdkResponse.Success(baseHandle().copy(sizeBytes = -1L)) }
        assertEquals(SdkResultCode.INTERNAL_ERROR, ops.openResult("sdk-1").code)
    }

    @Test
    fun `openResult maps a non-completed status failure without calling open`() = runTest {
        val gateway = FakeSdkDownloadGateway()
        gateway.queryBehavior = { SdkResponse.Failure(SdkResultCode.NOT_FOUND) }
        val response = dispatcher(gateway).openResult("sdk-1")
        assertEquals(SdkResultCode.NOT_FOUND, response.code)
        assertTrue(gateway.openCalls.isEmpty())
    }

    @Test
    fun `unavailable gateway reports INTERNAL_ERROR for every operation and no progress`() = runTest {
        val ops = dispatcher(UnavailableSdkDownloadGateway())

        assertEquals(SdkResultCode.INTERNAL_ERROR, ops.start(validRequest, SdkContentProtection.NONE).code)
        assertEquals(SdkResultCode.INTERNAL_ERROR, ops.pause("sdk-1").code)
        assertEquals(SdkResultCode.INTERNAL_ERROR, ops.resume("sdk-1").code)
        assertEquals(SdkResultCode.INTERNAL_ERROR, ops.cancel("sdk-1", false).code)
        assertEquals(SdkResultCode.INTERNAL_ERROR, ops.queryStatus("sdk-1").code)
        assertEquals(SdkResultCode.INTERNAL_ERROR, ops.listDownloads(true).code)
        assertEquals(SdkResultCode.INTERNAL_ERROR, ops.openResult("sdk-1").code)
        assertTrue(ops.observeProgress(null).toList().isEmpty())
    }

    private fun baseHandle() = SdkResultHandle(
        downloadId = "sdk-1",
        contentUri = "content://$authority/sdk/sdk-1",
        fileName = "sdk-1.mp4",
        mimeType = "video/mp4",
        sizeBytes = 100L,
    )
}
