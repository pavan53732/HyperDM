package com.hyperdm.downloads.transfer

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.DownloadState
import com.hyperdm.downloads.OutputPublisher
import com.hyperdm.downloads.TransferPreferencesModel
import com.hyperdm.downloads.TransferResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Wiring decision between the single-stream [com.hyperdm.downloads.DirectTransfer] path and the
 * byte-range [SegmentedExecutor] path, driven by [TransferPreferencesModel.segments].
 */
class SegmentedQueueWiringTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val noRetry = RetryPolicy(maxAttempts = 1, baseDelayMs = 1, jitterFraction = 0.0)

    private fun queue(
        scope: TestScope,
        prefs: TransferPreferencesModel,
        transfer: ScriptedTransfer,
        fetcher: SegmentFetcher,
        repo: FakeRepository = FakeRepository(),
        publisher: OutputPublisher = FakePublisher(),
    ): DownloadQueue = DownloadQueue(
        repo, publisher, transfer, FakePrefs(prefs), tmp.newFolder("queue"), scope, noRetry,
        segmentFetcherFactory = { fetcher },
        segmentedExecutorFactory = { f -> SegmentedExecutor(f, noRetry) },
        minSegmentBytes = 1L,
    )

    /** A fetcher that streams the requested range as byte values equal to their file offset. */
    private fun rangeFetcher() = FakeFetcher { request, target ->
        val offset = request.byteRangeOffset ?: 0L
        val length = (request.byteRangeLength ?: 0L).toInt()
        target.writeBytes(ByteArray(length) { (offset + it).toByte() })
        SegmentFetchOutcome(true, bytesTransferred = length.toLong())
    }

    private fun partial(bytes: ByteArray): File {
        val file = File(tmp.root, "queue/job1.part")
        file.parentFile.mkdirs()
        file.writeBytes(bytes)
        return file
    }

    /** Records the bytes handed to publication before the queue removes the partial file. */
    private class CapturingPublisher : OutputPublisher {
        var published: ByteArray? = null

        override suspend fun publish(
            tempFile: File,
            job: DownloadJob,
            stage: suspend (String) -> Unit,
        ): String {
            published = tempFile.readBytes()
            val uri = "content://media/" + job.id
            stage(uri)
            return uri
        }

        override suspend fun recover(uri: String, expectedBytes: Long): Boolean = true
    }

    @Test
    fun `segments preference of one keeps the single-stream transfer`() = runTest {
        val fetcher = FakeFetcher { _, _ -> error("segmented path must not run") }
        val transfer = ScriptedTransfer(mutableListOf({ _, _ -> TransferResult.Completed(20) }))
        val repo = FakeRepository()
        val queue = queue(this, TransferPreferencesModel(maxConcurrent = 1, segments = 1), transfer, fetcher, repo)

        queue.enqueue(job(total = 20))
        advanceUntilIdle()

        assertThat(transfer.calls).isEqualTo(1)
        assertThat(fetcher.calls).isEmpty()
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.COMPLETED)
    }

    @Test
    fun `range-capable server uses segmented transfer`() = runTest {
        val fetcher = rangeFetcher()
        val transfer = ScriptedTransfer()
        val repo = FakeRepository()
        val publisher = CapturingPublisher()
        val queue = queue(this, TransferPreferencesModel(maxConcurrent = 1, segments = 2), transfer, fetcher, repo, publisher)

        queue.enqueue(job(total = 20))
        advanceUntilIdle()

        assertThat(fetcher.calls.map { it.byteRangeOffset }).containsExactly(0L, 10L).inOrder()
        assertThat(fetcher.calls.map { it.byteRangeLength }).containsExactly(10L, 10L).inOrder()
        assertThat(transfer.calls).isEqualTo(0)
        assertThat(publisher.published?.toList()).isEqualTo(ByteArray(20) { it.toByte() }.toList())
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.COMPLETED)
    }

    @Test
    fun `server without range support falls back to a single stream`() = runTest {
        val fetcher = FakeFetcher { _, _ ->
            SegmentFetchOutcome(false, FailureClass.PERMANENT, rangeUnsupported = true)
        }
        val transfer = ScriptedTransfer(mutableListOf({ _, _ -> TransferResult.Completed(20) }))
        val repo = FakeRepository()
        val queue = queue(this, TransferPreferencesModel(maxConcurrent = 1, segments = 2), transfer, fetcher, repo)

        queue.enqueue(job(total = 20))
        advanceUntilIdle()

        assertThat(fetcher.calls).hasSize(1)
        assertThat(transfer.calls).isEqualTo(1)
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.COMPLETED)
    }

    @Test
    fun `partial file without a segmented checkpoint resumes through the single stream`() = runTest {
        val seenLengths = mutableListOf<Long>()
        val transfer = ScriptedTransfer(mutableListOf({ _, file ->
            seenLengths += file.length()
            TransferResult.Completed(20)
        }))
        val fetcher = FakeFetcher { _, _ -> error("segmented path must not run on a foreign partial") }
        val repo = FakeRepository()
        val queue = queue(this, TransferPreferencesModel(maxConcurrent = 1, segments = 2), transfer, fetcher, repo)
        partial(ByteArray(10))

        queue.enqueue(job(total = 20))
        advanceUntilIdle()

        assertThat(fetcher.calls).isEmpty()
        assertThat(seenLengths).containsExactly(10L)
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.COMPLETED)
    }

    @Test
    fun `partial file with a segmented checkpoint resumes remaining segments`() = runTest {
        val fetcher = rangeFetcher()
        val transfer = ScriptedTransfer()
        val repo = FakeRepository()
        val publisher = CapturingPublisher()
        val queue = queue(this, TransferPreferencesModel(maxConcurrent = 1, segments = 2), transfer, fetcher, repo, publisher)
        val file = partial(ByteArray(10) { it.toByte() })
        SegmentCheckpoint(file).apply {
            markPlan("20/2")
            markSegment(0, 10)
        }

        queue.enqueue(job(total = 20))
        advanceUntilIdle()

        assertThat(fetcher.calls.map { it.byteRangeOffset }).containsExactly(10L)
        assertThat(publisher.published?.toList()).isEqualTo(ByteArray(20) { it.toByte() }.toList())
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.COMPLETED)
    }

    @Test
    fun `a segment failure after progress fails the job with a clear reason`() = runTest {
        val fetcher = FakeFetcher { request, target ->
            if (request.byteRangeOffset == 0L) {
                target.writeBytes(ByteArray(10))
                SegmentFetchOutcome(true, bytesTransferred = 10)
            } else {
                SegmentFetchOutcome(false, FailureClass.PERMANENT)
            }
        }
        val transfer = ScriptedTransfer()
        val repo = FakeRepository()
        val queue = queue(this, TransferPreferencesModel(maxConcurrent = 1, segments = 2), transfer, fetcher, repo)

        queue.enqueue(job(total = 20))
        advanceUntilIdle()

        val stored = repo.get("job1")!!
        assertThat(stored.state).isEqualTo(DownloadState.FAILED)
        assertThat(stored.errorReason).contains("segment 2 of 2")
        assertThat(transfer.calls).isEqualTo(0)
    }

    @Test
    fun `first segment failure falls back to a single stream`() = runTest {
        val fetcher = FakeFetcher { _, _ -> SegmentFetchOutcome(false, FailureClass.PERMANENT) }
        val transfer = ScriptedTransfer(mutableListOf({ _, _ -> TransferResult.Completed(20) }))
        val repo = FakeRepository()
        val queue = queue(this, TransferPreferencesModel(maxConcurrent = 1, segments = 2), transfer, fetcher, repo)

        queue.enqueue(job(total = 20))
        advanceUntilIdle()

        assertThat(fetcher.calls).hasSize(1)
        assertThat(transfer.calls).isEqualTo(1)
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.COMPLETED)
    }

    @Test
    fun `416 on resume falls back to a single stream`() = runTest {
        val fetcher = FakeFetcher { _, _ ->
            SegmentFetchOutcome(false, FailureClass.PERMANENT, rangeNotSatisfiable = true)
        }
        val transfer = ScriptedTransfer(mutableListOf({ _, _ -> TransferResult.Completed(20) }))
        val repo = FakeRepository()
        val queue = queue(this, TransferPreferencesModel(maxConcurrent = 1, segments = 2), transfer, fetcher, repo)
        val file = partial(ByteArray(10))
        SegmentCheckpoint(file).apply {
            markPlan("20/2")
            markSegment(0, 10)
        }

        queue.enqueue(job(total = 20))
        advanceUntilIdle()

        assertThat(transfer.calls).isEqualTo(1)
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.COMPLETED)
    }

    @Test
    fun `cancel stops the remaining segments`() = runTest {
        val fetcher = SuspendingFetcher { _, target ->
            delay(10_000)
            target.writeBytes(ByteArray(10))
            SegmentFetchOutcome(true, bytesTransferred = 10)
        }
        val transfer = ScriptedTransfer()
        val repo = FakeRepository()
        val queue = queue(this, TransferPreferencesModel(maxConcurrent = 1, segments = 2), transfer, fetcher, repo)

        queue.enqueue(job(total = 20))
        runCurrent()
        assertThat(fetcher.calls).hasSize(1)

        queue.cancel("job1")
        advanceUntilIdle()

        assertThat(repo.get("job1")).isNull()
        assertThat(fetcher.calls).hasSize(1)
    }

    private class SuspendingFetcher(
        private val handler: suspend (SegmentRequest, File) -> SegmentFetchOutcome,
    ) : SegmentFetcher {
        val calls = mutableListOf<SegmentRequest>()

        override suspend fun fetch(request: SegmentRequest, target: File): SegmentFetchOutcome {
            calls += request
            return handler(request, target)
        }
    }
}
