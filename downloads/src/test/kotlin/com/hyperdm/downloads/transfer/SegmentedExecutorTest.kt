package com.hyperdm.downloads.transfer

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadState
import com.hyperdm.downloads.TransferResult
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FakeFetcher(
    private val handler: (SegmentRequest, File) -> SegmentFetchOutcome,
) : SegmentFetcher {
    val calls = mutableListOf<SegmentRequest>()

    override suspend fun fetch(request: SegmentRequest, target: File): SegmentFetchOutcome {
        calls += request
        return handler(request, target)
    }

    companion object {
        fun success(bytes: ByteArray): (SegmentRequest, File) -> SegmentFetchOutcome =
            { _, target -> target.writeBytes(bytes); SegmentFetchOutcome(true, bytesTransferred = bytes.size.toLong()) }

        fun fail(cls: FailureClass): (SegmentRequest, File) -> SegmentFetchOutcome =
            { _, _ -> SegmentFetchOutcome(false, cls) }
    }
}

fun segJob(id: String = "segjob") = DownloadJob(
    id = id,
    url = "https://cdn.example/manifest.m3u8",
    hostLabel = "cdn.example/…",
    fileName = "movie.mp4",
    state = DownloadState.QUEUED,
    totalBytes = 0L,
    downloadedBytes = 0L,
    tempPath = null,
    publishedUri = null,
    destination = null,
    errorReason = null,
    createdAt = 1L,
    updatedAt = 1L,
)

class SegmentedExecutorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun plan(init: Boolean = true, segments: Int = 3) = SegmentedTransferPlan(
        initSegment = if (init) InitSegmentRequest("https://cdn.example/init.mp4", byteRangeOffset = 0, byteRangeLength = 4) else null,
        requests = (0 until segments).map { i -> SegmentRequest("https://cdn.example/seg$i.ts") },
        estimatedBytes = 100L,
    )

    private fun byteRangePlan(segments: Int = 3, partSize: Long = 4) = SegmentedTransferPlan(
        initSegment = null,
        requests = (0 until segments).map { i ->
            SegmentRequest(
                "https://cdn.example/seg$i.ts",
                byteRangeOffset = i * partSize,
                byteRangeLength = partSize,
            )
        },
        estimatedBytes = segments * partSize,
    )

    @Test
    fun `byte range progress counts committed bytes instead of the sparse file length`() = runTest {
        val file = File(tmp.root, "out.part")
        // A byte-range partial is sparse: the highest part already landed, so the file is
        // already at its full length while the earlier parts are still missing.
        file.writeBytes(ByteArray(8) + "seg2".toByteArray())
        SegmentCheckpoint(file).markSegment(2, 12)
        val fetcher = FakeFetcher { request, target ->
            val bytes = request.uri.substringAfterLast('/').substringBefore('.').toByteArray()
            target.writeBytes(bytes)
            SegmentFetchOutcome(true, bytesTransferred = bytes.size.toLong())
        }
        val progress = mutableListOf<Pair<Long, Long>>()

        val result = SegmentedExecutor(fetcher, RetryPolicy(jitterFraction = 0.0))
            .execute(byteRangePlan(), segJob(), file) { d, t -> progress += d to t }

        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        // The first report must not claim the whole file just because its length is complete.
        assertThat(progress.first().first).isEqualTo(4L)
        assertThat(progress.map { it.first }).isInOrder()
        assertThat(progress.last().first).isEqualTo(12L)
        assertThat(file.readText()).isEqualTo("seg0seg1seg2")
    }

    @Test
    fun `init then segments append in order and checkpoint records completion`() = runTest {
        val file = File(tmp.root, "out.part")
        val fetcher = FakeFetcher { request, target ->
            val bytes = if (request.uri.contains("init")) "INIT".toByteArray()
            else request.uri.substringAfterLast('/').substringBefore('.').toByteArray()
            target.writeBytes(bytes)
            SegmentFetchOutcome(true, bytesTransferred = bytes.size.toLong())
        }
        val executor = SegmentedExecutor(fetcher, RetryPolicy(jitterFraction = 0.0))
        val progress = mutableListOf<Pair<Long, Long>>()

        val result = executor.execute(plan(), segJob(), file) { d, t -> progress += d to t }

        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        assertThat(fetcher.calls.map { it.uri }).containsExactly(
            "https://cdn.example/init.mp4",
            "https://cdn.example/seg0.ts",
            "https://cdn.example/seg1.ts",
            "https://cdn.example/seg2.ts",
        ).inOrder()
        assertThat(file.readText()).isEqualTo("INITseg0seg1seg2")
        val checkpoint = SegmentCheckpoint(file)
        assertThat(checkpoint.hasInit()).isTrue()
        assertThat(checkpoint.completedSegments()).containsExactly(0, 1, 2)
        assertThat(progress.last().first).isEqualTo(file.length())
    }

    @Test
    fun `resume skips completed segments`() = runTest {
        val file = File(tmp.root, "out.part")
        file.writeBytes("seg0".toByteArray())
        val checkpoint = SegmentCheckpoint(file)
        checkpoint.markInit(0)
        checkpoint.markSegment(0, 4)
        val fetcher = FakeFetcher { request, target ->
            val bytes = request.uri.substringAfterLast('/').substringBefore('.').toByteArray()
            target.writeBytes(bytes)
            SegmentFetchOutcome(true, bytesTransferred = bytes.size.toLong())
        }

        val result = SegmentedExecutor(fetcher, RetryPolicy(jitterFraction = 0.0)).execute(plan(), segJob(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        assertThat(fetcher.calls.map { it.uri }).containsExactly(
            "https://cdn.example/seg1.ts",
            "https://cdn.example/seg2.ts",
        ).inOrder()
        assertThat(file.readText()).isEqualTo("seg0seg1seg2")
    }

    @Test
    fun `an unrecorded tail is truncated before resuming`() = runTest {
        val file = File(tmp.root, "out.part")
        // A kill between appending segment 0 and recording it leaves "XX" beyond the checkpoint.
        file.writeBytes("seg0XX".toByteArray())
        SegmentCheckpoint(file).markSegment(0, 4)
        val fetcher = FakeFetcher { request, target ->
            val bytes = request.uri.substringAfterLast('/').substringBefore('.').toByteArray()
            target.writeBytes(bytes)
            SegmentFetchOutcome(true, bytesTransferred = bytes.size.toLong())
        }

        val result = SegmentedExecutor(fetcher, RetryPolicy(jitterFraction = 0.0))
            .execute(plan(init = false), segJob(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        assertThat(fetcher.calls.map { it.uri }).containsExactly(
            "https://cdn.example/seg1.ts",
            "https://cdn.example/seg2.ts",
        ).inOrder()
        assertThat(file.readText()).isEqualTo("seg0seg1seg2")
    }

    @Test
    fun `a checkpoint longer than the partial file restarts the transfer`() = runTest {
        val file = File(tmp.root, "out.part")
        file.writeBytes("se".toByteArray())
        SegmentCheckpoint(file).markSegment(0, 4)
        val fetcher = FakeFetcher { request, target ->
            val bytes = request.uri.substringAfterLast('/').substringBefore('.').toByteArray()
            target.writeBytes(bytes)
            SegmentFetchOutcome(true, bytesTransferred = bytes.size.toLong())
        }

        val result = SegmentedExecutor(fetcher, RetryPolicy(jitterFraction = 0.0))
            .execute(plan(init = false), segJob(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        assertThat(fetcher.calls).hasSize(3)
        assertThat(file.readText()).isEqualTo("seg0seg1seg2")
    }

    @Test
    fun `legacy checkpoint entries without offsets are still honored`() = runTest {
        val file = File(tmp.root, "out.part")
        file.writeBytes("INITseg0".toByteArray())
        File(file.path + ".segments").writeText("plan:100/3\ninit\n0\n")
        val fetcher = FakeFetcher { request, target ->
            val bytes = request.uri.substringAfterLast('/').substringBefore('.').toByteArray()
            target.writeBytes(bytes)
            SegmentFetchOutcome(true, bytesTransferred = bytes.size.toLong())
        }

        val result = SegmentedExecutor(fetcher, RetryPolicy(jitterFraction = 0.0))
            .execute(plan(), segJob(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        assertThat(fetcher.calls.map { it.uri }).containsExactly(
            "https://cdn.example/seg1.ts",
            "https://cdn.example/seg2.ts",
        ).inOrder()
        assertThat(file.readText()).isEqualTo("INITseg0seg1seg2")
    }

    @Test
    fun `a failed append leaves the partial unchanged`() = runTest {
        val file = File(tmp.root, "out.part")
        file.writeBytes("INIT".toByteArray())
        SegmentCheckpoint(file).markInit(4)
        // A directory where the staging file should be makes the append itself fail.
        val fetcher = FakeFetcher { _, target ->
            target.mkdirs()
            SegmentFetchOutcome(true, bytesTransferred = 1)
        }

        val outcome = runCatching {
            SegmentedExecutor(fetcher, RetryPolicy(jitterFraction = 0.0))
                .execute(plan(init = false, segments = 1), segJob(), file) { _, _ -> }
        }

        assertThat(outcome.isFailure).isTrue()
        assertThat(file.readText()).isEqualTo("INIT")
    }

    @Test
    fun `transient segment failures retry with bounded backoff`() = runTest {
        val file = File(tmp.root, "out.part")
        var seg0Attempts = 0
        val fetcher = FakeFetcher { request, target ->
            if (request.uri.endsWith("seg0.ts")) {
                seg0Attempts++
                if (seg0Attempts < 3) SegmentFetchOutcome(false, FailureClass.TRANSIENT)
                else { target.writeBytes("seg0".toByteArray()); SegmentFetchOutcome(true, bytesTransferred = 4) }
            } else {
                target.writeBytes(request.uri.substringAfterLast('/').substringBefore('.').toByteArray())
                SegmentFetchOutcome(true, bytesTransferred = 4)
            }
        }
        val executor = SegmentedExecutor(
            fetcher,
            RetryPolicy(maxAttempts = 3, baseDelayMs = 100, jitterFraction = 0.0),
        )

        val result = executor.execute(plan(init = false), segJob(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        assertThat(seg0Attempts).isEqualTo(3)
        assertThat(file.readText()).isEqualTo("seg0seg1seg2")
    }

    @Test
    fun `transient exhaustion for a segment fails the transfer`() = runTest {
        val file = File(tmp.root, "out.part")
        val fetcher = FakeFetcher(FakeFetcher.fail(FailureClass.TRANSIENT))
        val executor = SegmentedExecutor(
            fetcher,
            RetryPolicy(maxAttempts = 2, baseDelayMs = 10, jitterFraction = 0.0),
        )

        val result = executor.execute(plan(init = false), segJob(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.Failed::class.java)
        assertThat(fetcher.calls).hasSize(2)
        assertThat(file.length()).isEqualTo(0L)
    }

    @Test
    fun `action required on a segment aborts the transfer`() = runTest {
        val file = File(tmp.root, "out.part")
        val fetcher = FakeFetcher { request, target ->
            if (request.uri.endsWith("seg1.ts")) {
                SegmentFetchOutcome(false, FailureClass.ACTION_REQUIRED)
            } else {
                val bytes = if (request.uri.contains("init")) "INIT".toByteArray()
                else request.uri.substringAfterLast('/').substringBefore('.').toByteArray()
                target.writeBytes(bytes)
                SegmentFetchOutcome(true, bytesTransferred = bytes.size.toLong())
            }
        }

        val result = SegmentedExecutor(fetcher, RetryPolicy(jitterFraction = 0.0)).execute(plan(), segJob(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.ActionRequired::class.java)
        // Only completed segments are recorded; the partial file holds them.
        val checkpoint = SegmentCheckpoint(file)
        assertThat(checkpoint.hasInit()).isTrue()
        assertThat(checkpoint.completedSegments()).containsExactly(0)
        assertThat(file.readText()).isEqualTo("INITseg0")
    }

    @Test
    fun `permanent segment failure does not retry`() = runTest {
        val file = File(tmp.root, "out.part")
        val fetcher = FakeFetcher(FakeFetcher.fail(FailureClass.PERMANENT))

        val result = SegmentedExecutor(fetcher, RetryPolicy(maxAttempts = 5, jitterFraction = 0.0)).execute(plan(), segJob(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.Failed::class.java)
        assertThat(fetcher.calls).hasSize(1)
    }

    @Test
    fun `unsupported plan type is rejected`() = runTest {
        val file = File(tmp.root, "out.part")
        val fetcher = FakeFetcher(FakeFetcher.success(ByteArray(0)))
        val result = SegmentedExecutor(fetcher).execute(DirectFilePlan("https://x/f.mp4"), segJob(), file) { _, _ -> }
        assertThat(result).isInstanceOf(TransferResult.Failed::class.java)
        assertThat(fetcher.calls).isEmpty()
    }

    @Test
    fun `append mode with many segments writes them in exact index order`() = runTest {
        val file = File(tmp.root, "out.part")
        val fetcher = FakeFetcher { request, target ->
            val bytes = request.uri.substringAfterLast('/').substringBefore('.').toByteArray()
            target.writeBytes(bytes)
            SegmentFetchOutcome(true, bytesTransferred = bytes.size.toLong())
        }
        val progress = mutableListOf<Pair<Long, Long>>()

        val result = SegmentedExecutor(fetcher, RetryPolicy(jitterFraction = 0.0))
            .execute(plan(init = false, segments = 6), segJob(), file) { d, t -> progress += d to t }

        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        assertThat(fetcher.calls.map { it.uri }).containsExactly(
            "https://cdn.example/seg0.ts",
            "https://cdn.example/seg1.ts",
            "https://cdn.example/seg2.ts",
            "https://cdn.example/seg3.ts",
            "https://cdn.example/seg4.ts",
            "https://cdn.example/seg5.ts",
        ).inOrder()
        assertThat(file.readText()).isEqualTo("seg0seg1seg2seg3seg4seg5")
        assertThat(progress.map { it.first }).isInOrder()
        assertThat(progress.last().first).isEqualTo(file.length())
    }

    @Test
    fun `a byte range segment shorter than requested is not silently accepted`() = runTest {
        val file = File(tmp.root, "out.part")
        // The server answers with fewer bytes than the requested range.
        val fetcher = FakeFetcher { _, target ->
            target.writeBytes(ByteArray(2))
            SegmentFetchOutcome(true, bytesTransferred = 2)
        }
        val executor = SegmentedExecutor(
            fetcher,
            RetryPolicy(maxAttempts = 2, baseDelayMs = 10, jitterFraction = 0.0),
        )

        val result = executor.execute(byteRangePlan(segments = 1, partSize = 4), segJob(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.Failed::class.java)
        assertThat(fetcher.calls).hasSize(2)
    }

    @Test
    fun `a checkpoint from a different plan is discarded and the transfer restarts`() = runTest {
        val file = File(tmp.root, "out.part")
        file.writeBytes("INITseg0seg1seg2".toByteArray())
        // Signature of a different plan (different estimated size and segment count).
        File(file.path + ".segments").writeText("plan:999/9\ninit\n0\n1\n2\n")
        val fetcher = FakeFetcher { request, target ->
            val bytes = if (request.uri.contains("init")) "INIT".toByteArray()
            else request.uri.substringAfterLast('/').substringBefore('.').toByteArray()
            target.writeBytes(bytes)
            SegmentFetchOutcome(true, bytesTransferred = bytes.size.toLong())
        }

        val result = SegmentedExecutor(fetcher, RetryPolicy(jitterFraction = 0.0))
            .execute(plan(), segJob(), file) { _, _ -> }

        assertThat(result).isInstanceOf(TransferResult.Completed::class.java)
        assertThat(fetcher.calls.map { it.uri }).containsExactly(
            "https://cdn.example/init.mp4",
            "https://cdn.example/seg0.ts",
            "https://cdn.example/seg1.ts",
            "https://cdn.example/seg2.ts",
        ).inOrder()
        assertThat(file.readText()).isEqualTo("INITseg0seg1seg2")
    }

    @Test
    fun `concurrencyFor clamps user segments between 1 and hard cap`() {
        assertThat(SegmentedExecutor.concurrencyFor(0)).isEqualTo(1)
        assertThat(SegmentedExecutor.concurrencyFor(1)).isEqualTo(1)
        assertThat(SegmentedExecutor.concurrencyFor(6)).isEqualTo(6)
        assertThat(SegmentedExecutor.concurrencyFor(8)).isEqualTo(SegmentedExecutor.MAX_CONCURRENCY_CAP)
        assertThat(SegmentedExecutor.concurrencyFor(32)).isEqualTo(SegmentedExecutor.MAX_CONCURRENCY_CAP)
    }
}
