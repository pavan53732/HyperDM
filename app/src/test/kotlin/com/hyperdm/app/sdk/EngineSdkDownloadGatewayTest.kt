package com.hyperdm.app.sdk

import com.hyperdm.core.sdk.SdkContentProtection
import com.hyperdm.core.sdk.SdkDestination
import com.hyperdm.core.sdk.SdkDownloadRequest
import com.hyperdm.core.sdk.SdkDownloadState
import com.hyperdm.core.sdk.SdkDownloadStatus
import com.hyperdm.core.sdk.SdkProgressUpdate
import com.hyperdm.core.sdk.SdkResponse
import com.hyperdm.core.sdk.SdkResultCode
import com.hyperdm.core.sdk.SdkTransferOptions
import com.hyperdm.downloads.DownloadOptions
import com.hyperdm.downloads.DownloadState
import com.hyperdm.downloads.DuplicateConflictAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for [EngineSdkDownloadGateway] over a fake repository and queue port:
 * start/conflict mapping, SDK-namespace isolation, pause/resume/cancel transitions, status and
 * progress mapping, FileProvider result guards, typed failure mapping and URL/token redaction.
 */
class EngineSdkDownloadGatewayTest {

    private val signedUrl = "https://cdn.example/video.mp4?token=secret-signature&sig=abc"
    private val request = SdkDownloadRequest(url = signedUrl, fileName = "clip.mp4")

    private fun <T> SdkResponse<T>.requireSuccess(): T {
        assertTrue("expected success but was $this", this is SdkResponse.Success)
        @Suppress("UNCHECKED_CAST")
        return (this as SdkResponse.Success<T>).value
    }

    private fun <T> SdkResponse<T>.requireFailure(expected: SdkResultCode) {
        assertTrue("expected Failure($expected) but was $this", this is SdkResponse.Failure)
        assertEquals(expected, code)
    }

    private class Harness(
        val repository: FakeSdkJobRepository = FakeSdkJobRepository(),
        val queue: FakeSdkQueuePort? = null,
        val now: Long = 1_000L,
        val id: String = "fixed",
    ) {
        val port: FakeSdkQueuePort = queue ?: FakeSdkQueuePort(repository)
        val gateway: EngineSdkDownloadGateway = engineSdkGateway(
            repository = repository,
            queue = port,
            now = now,
            id = id,
        )
    }

    // --- start ---

    @Test
    fun `start returns ACCEPTED with a queued status and enqueues on the engine`() = runTest {
        val h = Harness()
        val response = h.gateway.start(request, SdkContentProtection.NONE)

        assertEquals(SdkResultCode.ACCEPTED, response.code)
        val status = response.requireSuccess()
        assertEquals("sdk-fixed", status.downloadId)
        assertEquals(SdkDownloadState.QUEUED, status.state)
        assertEquals(0L, status.downloadedBytes)
        assertNull(status.totalBytes)
        assertEquals("clip.mp4", status.fileName)
        assertEquals("cdn.example/…", status.hostLabel)
        assertEquals(SdkResultCode.OK, status.resultCode)
        assertEquals(1_000L, status.createdAtMillis)
        assertEquals(1_001L, status.updatedAtMillis)

        val enqueued = h.port.enqueued.single()
        assertEquals("sdk-fixed", enqueued.id)
        assertEquals(signedUrl, enqueued.url)
        assertEquals("cdn.example/…", enqueued.hostLabel)
        assertEquals("clip.mp4", enqueued.fileName)
        assertNull(enqueued.destination)
        assertEquals(DownloadOptions(wifiOnly = false, conflictAction = DuplicateConflictAction.AUTO_RENAME), enqueued.options)
        assertEquals(1, h.repository.snapshot().size)
    }

    @Test
    fun `start maps wifiOnly and overwriteExisting onto engine job options`() = runTest {
        val h = Harness()
        h.port.parkWifiOnlyJobs = true
        val response = h.gateway.start(
            request.copy(options = SdkTransferOptions(wifiOnly = true, overwriteExisting = true)),
            SdkContentProtection.NONE,
        )

        assertEquals(SdkResultCode.ACCEPTED, response.code)
        val enqueued = h.port.enqueued.single()
        assertEquals(true, enqueued.options.wifiOnly)
        assertEquals(DuplicateConflictAction.OVERWRITE, enqueued.options.conflictAction)
        // Engine parked the wifiOnly job as HELD (Waiting for Wi-Fi): the SDK sees it as paused.
        assertEquals(SdkDownloadState.PAUSED, response.requireSuccess().state)
    }

    @Test
    fun `start rejects invalid youtube drm encrypted and unsupported destination requests before enqueue`() = runTest {
        val h = Harness()

        h.gateway.start(request.copy(url = "   "), SdkContentProtection.NONE)
            .requireFailure(SdkResultCode.INVALID_URL)
        h.gateway.start(request.copy(url = "ftp://cdn.example/video.mp4"), SdkContentProtection.NONE)
            .requireFailure(SdkResultCode.UNSUPPORTED_SCHEME)
        h.gateway.start(request.copy(url = "https://www.youtube.com/watch?v=abc123"), SdkContentProtection.NONE)
            .requireFailure(SdkResultCode.YOUTUBE_NOT_SUPPORTED)
        h.gateway.start(
            request.copy(url = "https://cdn.example/drm/manifest.mp4"),
            SdkContentProtection.NONE,
        ).requireFailure(SdkResultCode.DRM_PROTECTED)
        h.gateway.start(request, SdkContentProtection.DRM_PROTECTED)
            .requireFailure(SdkResultCode.DRM_PROTECTED)
        h.gateway.start(request, SdkContentProtection.ENCRYPTED_STREAM)
            .requireFailure(SdkResultCode.ENCRYPTED_STREAM_NOT_SUPPORTED)
        h.gateway.start(request.copy(fileName = "../escape.mp4"), SdkContentProtection.NONE)
            .requireFailure(SdkResultCode.INVALID_REQUEST)
        h.gateway.start(request.copy(destination = SdkDestination.SubFolder("clips")), SdkContentProtection.NONE)
            .requireFailure(SdkResultCode.INVALID_DESTINATION)
        h.gateway.start(request.copy(destination = SdkDestination.SubFolder("..")), SdkContentProtection.NONE)
            .requireFailure(SdkResultCode.INVALID_DESTINATION)

        assertTrue(h.port.enqueued.isEmpty())
        assertTrue(h.repository.snapshot().isEmpty())
    }

    @Test
    fun `start with clientRequestId is deterministic and maps duplicate and already-started conflicts`() = runTest {
        val h = Harness()
        val withId = request.copy(clientRequestId = "req-42")

        val first = h.gateway.start(withId, SdkContentProtection.NONE)
        assertEquals(SdkResultCode.ACCEPTED, first.code)
        val firstId = first.requireSuccess().downloadId
        assertTrue(firstId.startsWith("sdk-req-"))
        assertEquals(1, h.port.enqueued.size)

        // Same correlation id, same request, still live.
        h.gateway.start(withId, SdkContentProtection.NONE).requireFailure(SdkResultCode.ALREADY_STARTED)
        // Same correlation id reused for a different request.
        h.gateway.start(withId.copy(url = "https://cdn.example/other.mp4"), SdkContentProtection.NONE)
            .requireFailure(SdkResultCode.DUPLICATE_REQUEST)
        // Same URL without a correlation id is still the same live transfer.
        h.gateway.start(request, SdkContentProtection.NONE).requireFailure(SdkResultCode.ALREADY_STARTED)
        // A different URL starts a fresh transfer.
        val other = h.gateway.start(request.copy(url = "https://cdn.example/other.mp4"), SdkContentProtection.NONE)
        assertEquals(SdkResultCode.ACCEPTED, other.code)
        assertEquals("sdk-fixed", other.requireSuccess().downloadId)
        assertEquals(2, h.port.enqueued.size)
    }

    @Test
    fun `start rejects reuse of a correlation id after the transfer ended`() = runTest {
        val h = Harness()
        val withId = request.copy(clientRequestId = "req-done")
        val first = h.gateway.start(withId, SdkContentProtection.NONE).requireSuccess()
        h.repository.advance(first.downloadId, DownloadState.COMPLETED, downloadedBytes = 10L, totalBytes = 10L)

        h.gateway.start(withId, SdkContentProtection.NONE).requireFailure(SdkResultCode.DUPLICATE_REQUEST)

        // Without a correlation id the same URL may start again once the old transfer is terminal.
        val again = h.gateway.start(request, SdkContentProtection.NONE)
        assertEquals(SdkResultCode.ACCEPTED, again.code)
        assertEquals("sdk-fixed", again.requireSuccess().downloadId)
    }

    @Test
    fun `start maps engine failures and a missing stored row to INTERNAL_ERROR`() = runTest {
        val throwing = Harness()
        throwing.port.enqueueFailure = IllegalStateException("disk full")
        throwing.gateway.start(request, SdkContentProtection.NONE)
            .requireFailure(SdkResultCode.INTERNAL_ERROR)

        val dropped = Harness()
        dropped.port.dropEnqueue = true
        dropped.gateway.start(request, SdkContentProtection.NONE)
            .requireFailure(SdkResultCode.INTERNAL_ERROR)

        val brokenRepo = Harness()
        brokenRepo.repository.failure = IllegalStateException("db closed")
        brokenRepo.gateway.start(request, SdkContentProtection.NONE)
            .requireFailure(SdkResultCode.INTERNAL_ERROR)
    }

    @Test
    fun `cancellation from the engine propagates instead of becoming INTERNAL_ERROR`() = runTest {
        val h = Harness()
        h.port.enqueueFailure = CancellationException("service stopped")
        var thrown: Throwable? = null
        try {
            h.gateway.start(request, SdkContentProtection.NONE)
        } catch (failure: Throwable) {
            thrown = failure
        }
        assertTrue("expected CancellationException, got $thrown", thrown is CancellationException)
    }

    // --- SDK namespace isolation ---

    @Test
    fun `browser jobs are NOT_FOUND and never reach the engine`() = runTest {
        val h = Harness()
        h.repository.seed(
            engineJob("job-123", state = DownloadState.RUNNING),
            engineJob("download-7", state = DownloadState.PAUSED),
            engineJob("sdk", state = DownloadState.QUEUED),
            engineJob("SDK-1", state = DownloadState.QUEUED),
            engineJob("sdk-", state = DownloadState.COMPLETED),
            engineJob("x-sdk-1", state = DownloadState.COMPLETED),
        )

        for (foreignId in listOf("job-123", "download-7", "sdk", "SDK-1", "sdk-", "x-sdk-1", "")) {
            h.gateway.queryStatus(foreignId).requireFailure(SdkResultCode.NOT_FOUND)
            h.gateway.pause(foreignId).requireFailure(SdkResultCode.NOT_FOUND)
            h.gateway.resume(foreignId).requireFailure(SdkResultCode.NOT_FOUND)
            h.gateway.cancel(foreignId, deletePartialFile = true).requireFailure(SdkResultCode.NOT_FOUND)
            h.gateway.openCompletedResult(foreignId).requireFailure(SdkResultCode.NOT_FOUND)
        }
        assertTrue(h.port.pauseCalls.isEmpty())
        assertTrue(h.port.resumePausedCalls.isEmpty())
        assertTrue(h.port.startHeldCalls.isEmpty())
        assertTrue(h.port.cancelCalls.isEmpty())
        assertEquals(
            listOf(DownloadState.RUNNING, DownloadState.PAUSED, DownloadState.QUEUED, DownloadState.QUEUED, DownloadState.COMPLETED, DownloadState.COMPLETED),
            h.repository.snapshot().map { it.state },
        )
    }

    @Test
    fun `listDownloads returns only SDK jobs newest first`() = runTest {
        val h = Harness()
        h.repository.seed(
            engineJob("browser-newest", state = DownloadState.COMPLETED, createdAt = 9_000L),
            engineJob("sdk-a", state = DownloadState.RUNNING, createdAt = 100L),
            engineJob("sdk-b", state = DownloadState.COMPLETED, createdAt = 300L),
            engineJob("sdk-c", state = DownloadState.CANCELLED, createdAt = 200L),
            engineJob("sdk-d", state = DownloadState.PAUSED, createdAt = 400L),
            engineJob("sdk-", state = DownloadState.COMPLETED, createdAt = 9_500L),
        )

        val response = h.gateway.listDownloads(includeTerminal = true)
        assertEquals(SdkResultCode.OK, response.code)
        val statuses = response.requireSuccess()
        assertEquals(listOf("sdk-d", "sdk-b", "sdk-c", "sdk-a"), statuses.map { it.downloadId })
        assertEquals(
            listOf(SdkDownloadState.PAUSED, SdkDownloadState.COMPLETED, SdkDownloadState.CANCELLED, SdkDownloadState.RUNNING),
            statuses.map { it.state },
        )
        assertEquals(SdkResultCode.CANCELLED, statuses[2].resultCode)
        assertEquals(SdkResultCode.OK, statuses[1].resultCode)

        val activeOnly = h.gateway.listDownloads(includeTerminal = false).requireSuccess()
        assertEquals(listOf("sdk-d", "sdk-a"), activeOnly.map { it.downloadId })
    }

    // --- pause / resume / cancel / query ---

    @Test
    fun `pause transitions queued and running SDK jobs and refuses wrong states`() = runTest {
        val h = Harness()
        h.repository.seed(
            engineJob("sdk-q", state = DownloadState.QUEUED),
            engineJob("sdk-r", state = DownloadState.RUNNING, downloadedBytes = 250L, totalBytes = 1_000L),
            engineJob("sdk-p", state = DownloadState.PAUSED),
            engineJob("sdk-h", state = DownloadState.HELD),
            engineJob("sdk-fin", state = DownloadState.FINALIZING),
            engineJob("sdk-c", state = DownloadState.COMPLETED),
            engineJob("sdk-f", state = DownloadState.FAILED),
            engineJob("sdk-x", state = DownloadState.CANCELLED),
        )

        val queued = h.gateway.pause("sdk-q")
        assertEquals(SdkResultCode.OK, queued.code)
        assertEquals(SdkDownloadState.PAUSED, queued.requireSuccess().state)

        val running = h.gateway.pause("sdk-r")
        assertEquals(SdkResultCode.OK, running.code)
        val paused = running.requireSuccess()
        assertEquals(SdkDownloadState.PAUSED, paused.state)
        assertEquals(250L, paused.downloadedBytes)
        assertEquals(1_000L, paused.totalBytes)

        h.gateway.pause("sdk-p").requireFailure(SdkResultCode.INVALID_STATE)
        h.gateway.pause("sdk-h").requireFailure(SdkResultCode.INVALID_STATE)
        h.gateway.pause("sdk-fin").requireFailure(SdkResultCode.INVALID_STATE)
        h.gateway.pause("sdk-c").requireFailure(SdkResultCode.INVALID_STATE)
        h.gateway.pause("sdk-f").requireFailure(SdkResultCode.INVALID_STATE)
        h.gateway.pause("sdk-x").requireFailure(SdkResultCode.INVALID_STATE)
        h.gateway.pause("sdk-missing").requireFailure(SdkResultCode.NOT_FOUND)

        assertEquals(listOf("sdk-q", "sdk-r"), h.port.pauseCalls)
        assertEquals(DownloadState.PAUSED, h.repository.current("sdk-r")?.state)
    }

    @Test
    fun `resume restarts paused and held jobs and refuses active or terminal states`() = runTest {
        val h = Harness()
        h.repository.seed(
            engineJob("sdk-p", state = DownloadState.PAUSED),
            engineJob("sdk-h", state = DownloadState.HELD),
            engineJob("sdk-q", state = DownloadState.QUEUED),
            engineJob("sdk-r", state = DownloadState.RUNNING),
            engineJob("sdk-c", state = DownloadState.COMPLETED),
            engineJob("sdk-f", state = DownloadState.FAILED),
            engineJob("sdk-x", state = DownloadState.CANCELLED),
        )

        val paused = h.gateway.resume("sdk-p")
        assertEquals(SdkResultCode.OK, paused.code)
        assertEquals(SdkDownloadState.QUEUED, paused.requireSuccess().state)

        val held = h.gateway.resume("sdk-h")
        assertEquals(SdkResultCode.OK, held.code)
        assertEquals(SdkDownloadState.QUEUED, held.requireSuccess().state)

        h.gateway.resume("sdk-q").requireFailure(SdkResultCode.INVALID_STATE)
        h.gateway.resume("sdk-r").requireFailure(SdkResultCode.INVALID_STATE)
        h.gateway.resume("sdk-c").requireFailure(SdkResultCode.INVALID_STATE)
        h.gateway.resume("sdk-f").requireFailure(SdkResultCode.INVALID_STATE)
        h.gateway.resume("sdk-x").requireFailure(SdkResultCode.INVALID_STATE)
        h.gateway.resume("sdk-missing").requireFailure(SdkResultCode.NOT_FOUND)

        assertEquals(listOf("sdk-p"), h.port.resumePausedCalls)
        assertEquals(listOf("sdk-h"), h.port.startHeldCalls)
    }

    @Test
    fun `resume reports INVALID_STATE when the engine refuses the restart`() = runTest {
        val h = Harness()
        h.repository.seed(
            engineJob("sdk-p", state = DownloadState.PAUSED),
            engineJob("sdk-h", state = DownloadState.HELD),
        )
        h.port.acceptRestart = false

        h.gateway.resume("sdk-p").requireFailure(SdkResultCode.INVALID_STATE)
        h.gateway.resume("sdk-h").requireFailure(SdkResultCode.INVALID_STATE)
    }

    @Test
    fun `cancel with deletePartialFile cancels on the engine and records a CANCELLED tombstone`() = runTest {
        val h = Harness()
        h.repository.seed(
            engineJob(
                "sdk-1",
                state = DownloadState.RUNNING,
                downloadedBytes = 512L,
                totalBytes = 4_096L,
                tempPath = "/files/downloads_tmp/sdk-1.part",
                publishedUri = "content://com.hyperdm.app.fileprovider/files/old.mp4",
            ),
        )

        val response = h.gateway.cancel("sdk-1", deletePartialFile = true)
        assertEquals(SdkResultCode.OK, response.code)
        val status = response.requireSuccess()
        assertEquals("sdk-1", status.downloadId)
        assertEquals(SdkDownloadState.CANCELLED, status.state)
        assertEquals(SdkResultCode.CANCELLED, status.resultCode)
        assertEquals(0L, status.downloadedBytes)
        assertEquals("cdn.example/…", status.hostLabel)

        assertEquals(listOf("sdk-1"), h.port.cancelCalls)
        assertTrue(h.port.pauseCalls.isEmpty())
        val stored = h.repository.current("sdk-1")
        assertNotNull(stored)
        assertEquals(DownloadState.CANCELLED, stored?.state)
        assertEquals(0L, stored?.downloadedBytes)
        assertNull(stored?.tempPath)
        assertNull(stored?.publishedUri)

        // A cancelled download stays addressable as terminal and refuses further transitions.
        val queried = h.gateway.queryStatus("sdk-1").requireSuccess()
        assertEquals(SdkDownloadState.CANCELLED, queried.state)
        h.gateway.cancel("sdk-1", deletePartialFile = true).requireFailure(SdkResultCode.INVALID_STATE)
        h.gateway.pause("sdk-1").requireFailure(SdkResultCode.INVALID_STATE)
        h.gateway.resume("sdk-1").requireFailure(SdkResultCode.INVALID_STATE)
    }

    @Test
    fun `cancel without deletePartialFile pauses the engine and keeps the partial bytes`() = runTest {
        val h = Harness()
        h.repository.seed(
            engineJob(
                "sdk-2",
                state = DownloadState.RUNNING,
                downloadedBytes = 700L,
                totalBytes = 4_096L,
                tempPath = "/files/downloads_tmp/sdk-2.part",
            ),
        )

        val response = h.gateway.cancel("sdk-2", deletePartialFile = false)
        assertEquals(SdkResultCode.OK, response.code)
        val status = response.requireSuccess()
        assertEquals(SdkDownloadState.CANCELLED, status.state)
        assertEquals(700L, status.downloadedBytes)
        assertEquals(4_096L, status.totalBytes)

        assertEquals(listOf("sdk-2"), h.port.pauseCalls)
        assertTrue(h.port.cancelCalls.isEmpty())
        val stored = h.repository.current("sdk-2")
        assertEquals(DownloadState.CANCELLED, stored?.state)
        assertEquals(700L, stored?.downloadedBytes)
        assertEquals("/files/downloads_tmp/sdk-2.part", stored?.tempPath)
    }

    @Test
    fun `cancel of an already paused job keeps its checkpoint without pausing again`() = runTest {
        val h = Harness()
        h.repository.seed(
            engineJob("sdk-p", state = DownloadState.PAUSED, downloadedBytes = 300L, tempPath = "/tmp/sdk-p.part"),
        )

        val status = h.gateway.cancel("sdk-p", deletePartialFile = false).requireSuccess()
        assertEquals(SdkDownloadState.CANCELLED, status.state)
        assertEquals(300L, status.downloadedBytes)
        // The engine pause is a no-op for PAUSED, so the queue call is harmless and made once.
        assertEquals(listOf("sdk-p"), h.port.pauseCalls)
        assertTrue(h.port.cancelCalls.isEmpty())
    }

    @Test
    fun `cancel refuses terminal and finalizing jobs and a concurrent completion`() = runTest {
        val h = Harness()
        h.repository.seed(
            engineJob("sdk-c", state = DownloadState.COMPLETED),
            engineJob("sdk-f", state = DownloadState.FAILED),
            engineJob("sdk-fin", state = DownloadState.FINALIZING),
            engineJob("sdk-race", state = DownloadState.RUNNING),
        )
        h.port.completeOnCancel = true

        h.gateway.cancel("sdk-c", deletePartialFile = true).requireFailure(SdkResultCode.INVALID_STATE)
        h.gateway.cancel("sdk-f", deletePartialFile = true).requireFailure(SdkResultCode.INVALID_STATE)
        h.gateway.cancel("sdk-fin", deletePartialFile = true).requireFailure(SdkResultCode.INVALID_STATE)
        h.gateway.cancel("sdk-missing", deletePartialFile = true).requireFailure(SdkResultCode.NOT_FOUND)

        // The engine found the job COMPLETED during cancel: no tombstone may overwrite it.
        h.gateway.cancel("sdk-race", deletePartialFile = true).requireFailure(SdkResultCode.INVALID_STATE)
        assertTrue(h.port.cancelCalls.none { it == "sdk-c" || it == "sdk-f" || it == "sdk-fin" })
        assertEquals(listOf("sdk-race"), h.port.cancelCalls)
        assertEquals(DownloadState.COMPLETED, h.repository.current("sdk-race")?.state)
    }

    @Test
    fun `queryStatus maps every engine state to the SDK state and result code`() = runTest {
        val h = Harness()
        h.repository.seed(
            engineJob("sdk-queued", state = DownloadState.QUEUED),
            engineJob("sdk-running", state = DownloadState.RUNNING),
            engineJob("sdk-paused", state = DownloadState.PAUSED),
            engineJob("sdk-held", state = DownloadState.HELD),
            engineJob("sdk-retry", state = DownloadState.RETRY_PENDING),
            engineJob("sdk-fin", state = DownloadState.FINALIZING),
            engineJob("sdk-done", state = DownloadState.COMPLETED),
            engineJob("sdk-failed", state = DownloadState.FAILED),
            engineJob("sdk-action", state = DownloadState.ACTION_REQUIRED),
            engineJob("sdk-cancelled", state = DownloadState.CANCELLED),
        )

        val expected = mapOf(
            "sdk-queued" to (SdkDownloadState.QUEUED to SdkResultCode.OK),
            "sdk-running" to (SdkDownloadState.RUNNING to SdkResultCode.OK),
            "sdk-paused" to (SdkDownloadState.PAUSED to SdkResultCode.OK),
            "sdk-held" to (SdkDownloadState.PAUSED to SdkResultCode.OK),
            "sdk-retry" to (SdkDownloadState.QUEUED to SdkResultCode.OK),
            "sdk-fin" to (SdkDownloadState.RUNNING to SdkResultCode.OK),
            "sdk-done" to (SdkDownloadState.COMPLETED to SdkResultCode.OK),
            "sdk-failed" to (SdkDownloadState.FAILED to SdkResultCode.INTERNAL_ERROR),
            "sdk-action" to (SdkDownloadState.FAILED to SdkResultCode.INTERNAL_ERROR),
            "sdk-cancelled" to (SdkDownloadState.CANCELLED to SdkResultCode.CANCELLED),
        )
        for ((id, pair) in expected) {
            val response = h.gateway.queryStatus(id)
            assertEquals("code for $id", SdkResultCode.OK, response.code)
            val status = response.requireSuccess()
            assertEquals("state for $id", pair.first, status.state)
            assertEquals("resultCode for $id", pair.second, status.resultCode)
            assertEquals("id for $id", id, status.downloadId)
        }
        h.gateway.queryStatus("sdk-unknown").requireFailure(SdkResultCode.NOT_FOUND)
    }

    @Test
    fun `queryStatus redacts the host label and reports byte counters`() = runTest {
        val h = Harness()
        h.repository.seed(
            engineJob(
                "sdk-live",
                state = DownloadState.RUNNING,
                url = "https://cdn.example/media/clip.mp4?token=secret-signature&sig=abc",
                fileName = "clip.mp4",
                downloadedBytes = 1_024L,
                totalBytes = 4_096L,
                createdAt = 55L,
                updatedAt = 66L,
            ),
            engineJob("sdk-unknown-total", state = DownloadState.RUNNING, totalBytes = 0L),
        )

        val status = h.gateway.queryStatus("sdk-live").requireSuccess()
        assertEquals("cdn.example/…", status.hostLabel)
        assertEquals(1_024L, status.downloadedBytes)
        assertEquals(4_096L, status.totalBytes)
        assertEquals("clip.mp4", status.fileName)
        assertEquals(55L, status.createdAtMillis)
        assertEquals(66L, status.updatedAtMillis)
        assertEquals(0.25f, status.fraction)

        val noTotal = h.gateway.queryStatus("sdk-unknown-total").requireSuccess()
        assertNull(noTotal.totalBytes)
        assertNull(noTotal.fraction)
    }

    // --- observeProgress ---

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `observeProgress for one download emits byte ticks and stops at the terminal state`() = runTest {
        val h = Harness()
        h.repository.seed(
            engineJob("sdk-live", state = DownloadState.QUEUED, url = "https://cdn.example/clip.mp4?token=secret-signature"),
            engineJob("browser-1", state = DownloadState.RUNNING),
        )
        val ticks = async(start = CoroutineStart.UNDISPATCHED) {
            h.gateway.observeProgress("sdk-live").toList()
        }
        runCurrent()
        h.repository.advance("sdk-live", DownloadState.RUNNING, downloadedBytes = 100L, totalBytes = 1_000L)
        runCurrent()
        h.repository.advance("sdk-live", DownloadState.COMPLETED, downloadedBytes = 1_000L, totalBytes = 1_000L)
        runCurrent()

        val updates = ticks.await()
        assertEquals(
            listOf(
                Triple(SdkDownloadState.QUEUED, 0L, 0L),
                Triple(SdkDownloadState.RUNNING, 100L, 1_000L),
                Triple(SdkDownloadState.COMPLETED, 1_000L, 1_000L),
            ),
            updates.map { Triple(it.state, it.downloadedBytes, it.totalBytes ?: 0L) },
        )
        assertTrue(updates.all { it.downloadId == "sdk-live" })
        assertTrue(updates.all { it.resultCode == SdkResultCode.OK })
        assertTrue(updates.all { !it.toString().contains("secret") && !it.toString().contains("cdn.example") })
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `observeProgress for all downloads excludes browser jobs and rejects foreign ids`() = runTest {
        val h = Harness()
        h.repository.seed(
            engineJob("sdk-a", state = DownloadState.RUNNING, downloadedBytes = 10L, totalBytes = 100L, updatedAt = 1L),
            engineJob("sdk-b", state = DownloadState.COMPLETED, downloadedBytes = 100L, totalBytes = 100L, updatedAt = 2L),
            engineJob("browser-1", state = DownloadState.RUNNING, downloadedBytes = 5L, totalBytes = 10L, updatedAt = 3L),
        )

        val ticks = async(start = CoroutineStart.UNDISPATCHED) {
            h.gateway.observeProgress(null).take(2).toList()
        }
        val updates = ticks.await()
        assertEquals(setOf("sdk-a", "sdk-b"), updates.map { it.downloadId }.toSet())
        assertTrue(updates.none { it.toString().contains("token") })

        val foreign = h.gateway.observeProgress("browser-1").toList()
        assertTrue(foreign.isEmpty())
        val unknown = h.gateway.observeProgress("not-sdk-either").toList()
        assertTrue(unknown.isEmpty())
    }

    // --- openCompletedResult ---

    @Test
    fun `openCompletedResult returns a FileProvider handle for a completed SDK download`() = runTest {
        val h = Harness()
        h.repository.seed(
            engineJob(
                "sdk-done",
                state = DownloadState.COMPLETED,
                fileName = "clip.mp4",
                downloadedBytes = 4_096L,
                totalBytes = 4_096L,
                publishedUri = "content://com.hyperdm.app.fileprovider/files/clip.mp4",
            ),
            engineJob(
                "sdk-size-fallback",
                state = DownloadState.COMPLETED,
                fileName = "clip.mp4",
                downloadedBytes = 2_048L,
                totalBytes = 0L,
                publishedUri = "content://com.hyperdm.app.fileprovider/files/clip%20(2).mp4",
            ),
        )

        val response = h.gateway.openCompletedResult("sdk-done")
        assertEquals(SdkResultCode.OK, response.code)
        val handle = response.requireSuccess()
        assertEquals("sdk-done", handle.downloadId)
        assertEquals("content://com.hyperdm.app.fileprovider/files/clip.mp4", handle.contentUri)
        assertEquals("clip.mp4", handle.fileName)
        assertEquals("video/mp4", handle.mimeType)
        assertEquals(4_096L, handle.sizeBytes)

        val fallback = h.gateway.openCompletedResult("sdk-size-fallback").requireSuccess()
        assertEquals(2_048L, fallback.sizeBytes)
        assertEquals("clip.mp4", fallback.fileName)
    }

    @Test
    fun `openCompletedResult returns NOT_COMPLETED for any non-completed state`() = runTest {
        val h = Harness()
        val uri = "content://com.hyperdm.app.fileprovider/files/clip.mp4"
        for (state in DownloadState.entries - DownloadState.COMPLETED) {
            val id = "sdk-state-$state"
            h.repository.seed(engineJob(id, state = state, publishedUri = uri))
            h.gateway.openCompletedResult(id).requireFailure(SdkResultCode.NOT_COMPLETED)
        }
        h.gateway.openCompletedResult("sdk-missing").requireFailure(SdkResultCode.NOT_FOUND)
        h.repository.seed(engineJob("browser-done", state = DownloadState.COMPLETED, publishedUri = uri))
        h.gateway.openCompletedResult("browser-done").requireFailure(SdkResultCode.NOT_FOUND)
    }

    @Test
    fun `openCompletedResult rejects missing foreign and traversal URIs`() = runTest {
        val h = Harness()
        val rejected = listOf(
            null,
            "",
            "content://com.hyperdm.app.fileprovider/files/",
            "content://com.hyperdm.app.fileprovider/files/.",
            "content://com.hyperdm.app.fileprovider/files/..",
            "content://com.hyperdm.app.fileprovider/files/../downloads_tmp/sdk-1.part",
            "content://com.hyperdm.app.fileprovider/files/%2e%2e%2fsecret",
            "content://com.hyperdm.app.fileprovider/files/..%2Fsecret",
            "content://com.hyperdm.app.fileprovider/files/sub/clip.mp4",
            "content://com.hyperdm.app.fileprovider/files/clip.mp4?x=1",
            "content://com.hyperdm.app.fileprovider/files/clip.mp4#frag",
            "content://com.hyperdm.app.fileprovider/files/clip.mp4 ",
            "content://com.hyperdm.app.fileprovider/files/clip.mp4\n",
            "content://com.hyperdm.app.fileprovider/other/clip.mp4",
            "content://com.hyperdm.app.fileprovider/files/clip\\..\\secret",
            "content://com.hyperdm.app.fileproviderx/files/clip.mp4",
            "content://com.other.app.fileprovider/files/clip.mp4",
            "content://media/external/downloads/42",
            "content://media/external/downloads/files/clip.mp4",
            "file:///data/user/0/com.hyperdm.app/files/completed_downloads/clip.mp4",
            "https://cdn.example/clip.mp4?token=secret-signature",
        )
        for ((index, uri) in rejected.withIndex()) {
            val id = "sdk-uri-$index"
            h.repository.seed(engineJob(id, state = DownloadState.COMPLETED, publishedUri = uri))
            h.gateway.openCompletedResult(id).requireFailure(SdkResultCode.INTERNAL_ERROR)
        }

        // A gateway with a different or blank FileProvider authority refuses everything.
        val foreignAuthority = engineSdkGateway(h.repository, h.port, authority = "com.other.fileprovider")
        val blankAuthority = engineSdkGateway(h.repository, h.port, authority = "")
        h.repository.seed(
            engineJob(
                "sdk-good",
                state = DownloadState.COMPLETED,
                publishedUri = "content://com.hyperdm.app.fileprovider/files/clip.mp4",
            ),
        )
        foreignAuthority.openCompletedResult("sdk-good").requireFailure(SdkResultCode.INTERNAL_ERROR)
        blankAuthority.openCompletedResult("sdk-good").requireFailure(SdkResultCode.INTERNAL_ERROR)
        assertEquals(SdkResultCode.OK, h.gateway.openCompletedResult("sdk-good").code)
    }

    @Test
    fun `openCompletedResult never reports a URL-like or path-like stored file name`() = runTest {
        val h = Harness()
        h.repository.seed(
            engineJob(
                "sdk-url-name",
                state = DownloadState.COMPLETED,
                fileName = "https://cdn.example/clip.mp4?token=secret-signature",
                downloadedBytes = 10L,
                totalBytes = 10L,
                publishedUri = "content://com.hyperdm.app.fileprovider/files/clip.mp4",
            ),
            engineJob(
                "sdk-path-name",
                state = DownloadState.COMPLETED,
                fileName = "../escape.mp4",
                totalBytes = 10L,
                publishedUri = "content://com.hyperdm.app.fileprovider/files/escape.mp4",
            ),
        )

        val urlName = h.gateway.openCompletedResult("sdk-url-name").requireSuccess()
        assertNull(urlName.fileName)
        assertNull(urlName.mimeType)
        assertFalse(urlName.toString().contains("token"))

        val pathName = h.gateway.openCompletedResult("sdk-path-name").requireSuccess()
        assertNull(pathName.fileName)
        assertNull(pathName.mimeType)
    }

    // --- failure mapping and redaction ---

    @Test
    fun `unexpected repository failures map to INTERNAL_ERROR and never throw`() = runTest {
        val h = Harness()
        h.repository.seed(engineJob("sdk-1", state = DownloadState.RUNNING))
        h.repository.failure = IllegalStateException("db closed")

        h.gateway.start(request, SdkContentProtection.NONE).requireFailure(SdkResultCode.INTERNAL_ERROR)
        h.gateway.pause("sdk-1").requireFailure(SdkResultCode.INTERNAL_ERROR)
        h.gateway.resume("sdk-1").requireFailure(SdkResultCode.INTERNAL_ERROR)
        h.gateway.cancel("sdk-1", deletePartialFile = true).requireFailure(SdkResultCode.INTERNAL_ERROR)
        h.gateway.queryStatus("sdk-1").requireFailure(SdkResultCode.INTERNAL_ERROR)
        h.gateway.listDownloads(includeTerminal = true).requireFailure(SdkResultCode.INTERNAL_ERROR)
        h.gateway.openCompletedResult("sdk-1").requireFailure(SdkResultCode.INTERNAL_ERROR)
    }

    @Test
    fun `statuses and enqueued jobs never expose the raw URL or signed token`() = runTest {
        val h = Harness()
        val response = h.gateway.start(
            SdkDownloadRequest(url = signedUrl),
            SdkContentProtection.NONE,
        )
        assertEquals(SdkResultCode.ACCEPTED, response.code)
        val status = response.requireSuccess()
        assertEquals("video.mp4", status.fileName)
        assertEquals("cdn.example/…", status.hostLabel)
        val rendered = status.toString()
        assertFalse(rendered.contains("token"))
        assertFalse(rendered.contains("secret"))
        assertFalse(rendered.contains("sig="))
        assertFalse(rendered.contains("http"))

        val enqueued = h.port.enqueued.single()
        assertEquals("video.mp4", enqueued.fileName)
        assertEquals("cdn.example/…", enqueued.hostLabel)
        // The engine keeps the URL for the transfer itself; nothing derived from it leaks it.
        assertFalse(enqueued.fileName.contains("token"))
        assertFalse(enqueued.hostLabel.contains("http"))
        assertFalse(response.toString().contains("http"))
    }

    @Test
    fun `file name derived from the URL path drops query strings and falls back when absent`() = runTest {
        val encoded = Harness()
        val fromPath = encoded.gateway.start(
            SdkDownloadRequest(url = "https://cdn.example/media/my%20clip.mp4?token=abc123"),
            SdkContentProtection.NONE,
        ).requireSuccess()
        assertEquals("my clip.mp4", fromPath.fileName)
        assertFalse(fromPath.toString().contains("abc123"))
        assertEquals("my clip.mp4", encoded.port.enqueued.single().fileName)

        val noPath = Harness(now = 1_234L)
        val fallback = noPath.gateway.start(
            SdkDownloadRequest(url = "https://cdn.example/?token=abc123&sig=zzz"),
            SdkContentProtection.NONE,
        ).requireSuccess()
        assertEquals("download-1234", fallback.fileName)
        assertFalse(fallback.toString().contains("abc123"))
    }

    @Test
    fun `caller supplied file name is sanitized but preserved`() = runTest {
        val h = Harness()
        val status = h.gateway.start(
            SdkDownloadRequest(url = signedUrl, fileName = "My Clip.mp4"),
            SdkContentProtection.NONE,
        ).requireSuccess()
        assertEquals("My Clip.mp4", status.fileName)
        assertEquals("My Clip.mp4", h.port.enqueued.single().fileName)
    }

    @Test
    fun `gateway and progress update types expose no raw engine objects`() = runTest {
        val h = Harness()
        val gatewayText = h.gateway.toString()
        assertFalse(gatewayText.contains("token"))
        val progress = SdkProgressUpdate(
            downloadId = "sdk-1",
            state = SdkDownloadState.RUNNING,
            downloadedBytes = 5L,
            totalBytes = 10L,
            updatedAtMillis = 7L,
        )
        assertFalse(progress.toString().contains("cdn.example"))
        val status = SdkDownloadStatus("sdk-x", SdkDownloadState.QUEUED, 0L, hostLabel = "cdn.example/…")
        assertFalse(status.toString().contains("http"))
    }
}
