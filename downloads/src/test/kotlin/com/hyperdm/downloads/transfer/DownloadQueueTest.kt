package com.hyperdm.downloads.transfer

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.DirectTransfer
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.DownloadState
import com.hyperdm.downloads.OutputPublisher
import com.hyperdm.downloads.TransferPreferencesModel
import com.hyperdm.downloads.TransferPreferencesProvider
import com.hyperdm.downloads.TransferResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class FakeRepository : DownloadJobRepository {
    val jobs = mutableMapOf<String, DownloadJob>()
    val history = mutableListOf<DownloadState>()
    private val flow = MutableStateFlow<List<DownloadJob>>(emptyList())

    override suspend fun upsert(job: DownloadJob) {
        jobs[job.id] = job
        history += job.state
        flow.value = jobs.values.toList()
    }

    override suspend fun get(id: String): DownloadJob? = jobs[id]
    override suspend fun getAll(): List<DownloadJob> = jobs.values.toList()
    override fun observeAll(): StateFlow<List<DownloadJob>> = flow.asStateFlow()
    override suspend fun remove(id: String) {
        jobs.remove(id)
        flow.value = jobs.values.toList()
    }
}

class FakePublisher(
    var recoverResult: (String) -> Boolean = { true },
    var failPublishTimes: Int = 0,
) : OutputPublisher {
    var publishCount = 0
    var recoverCount = 0
    val staged = mutableListOf<String>()

    override suspend fun publish(tempFile: File, job: DownloadJob, stage: suspend (String) -> Unit): String {
        publishCount++
        if (failPublishTimes > 0) {
            failPublishTimes--
            throw IOException("disk full")
        }
        val uri = "content://media/" + job.id
        stage(uri)
        staged += uri
        return uri
    }

    override suspend fun recover(uri: String): Boolean {
        recoverCount++
        return recoverResult(uri)
    }
}

class FakePrefs(
    private val model: TransferPreferencesModel = TransferPreferencesModel(maxConcurrent = 2),
) : TransferPreferencesProvider {
    override fun current(): TransferPreferencesModel = model
}

/** A scripted [DirectTransfer]: each call consumes the next scripted result. */
class ScriptedTransfer(
    private val script: MutableList<suspend (DownloadJob, File) -> TransferResult> = mutableListOf(),
) : DirectTransfer(com.hyperdm.core.network.HttpClient()) {
    var calls = 0

    override suspend fun run(
        job: DownloadJob,
        file: File,
        onProgress: suspend (downloaded: Long, total: Long) -> Unit,
    ): TransferResult {
        calls++
        return script.removeAt(0)(job, file)
    }
}

fun job(id: String = "job1", state: DownloadState = DownloadState.QUEUED, total: Long = 100L) = DownloadJob(
    id = id,
    url = "https://cdn.example/videos/main.mp4",
    hostLabel = "cdn.example/…",
    fileName = "main.mp4",
    state = state,
    totalBytes = total,
    downloadedBytes = 0L,
    tempPath = null,
    publishedUri = null,
    destination = null,
    errorReason = null,
    createdAt = 1L,
    updatedAt = 1L,
)

class DownloadQueueTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun queue(
        scope: TestScope,
        repo: FakeRepository = FakeRepository(),
        publisher: FakePublisher = FakePublisher(),
        transfer: ScriptedTransfer = ScriptedTransfer(),
        policy: RetryPolicy = RetryPolicy(maxAttempts = 4, baseDelayMs = 1_000, jitterFraction = 0.0),
    ) = DownloadQueue(repo, publisher, transfer, FakePrefs(), tmp.newFolder("queue"), scope, policy)

    // ---------- basic lifecycle ----------

    @Test
    fun `enqueue runs to completion and publishes`() = runTest {
        val repo = FakeRepository()
        val publisher = FakePublisher()
        val transfer = ScriptedTransfer(mutableListOf({ _, _ -> TransferResult.Completed(100) }))
        val queue = queue(this, repo, publisher, transfer)

        queue.enqueue(job())
        testScheduler.advanceUntilIdle()

        assertThat(transfer.calls).isEqualTo(1)
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.COMPLETED)
        assertThat(repo.get("job1")!!.publishedUri).isEqualTo("content://media/job1")
        assertThat(publisher.publishCount).isEqualTo(1)
        assertThat(repo.history).containsAtLeast(DownloadState.RUNNING, DownloadState.FINALIZING, DownloadState.COMPLETED)
    }

    // ---------- held jobs (Save for later) ----------

    @Test
    fun `saveForLater persists an held job and starts nothing`() = runTest {
        val repo = FakeRepository()
        val transfer = ScriptedTransfer() // would fail if invoked
        val queue = queue(this, repo, transfer = transfer)

        val id = queue.saveForLater(job())

        assertThat(id).isEqualTo("job1")
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.HELD)
        assertThat(transfer.calls).isEqualTo(0)
        assertThat(queue.activeCount.value).isEqualTo(0)
    }

    @Test
    fun `promoteHeld starts the job`() = runTest {
        val repo = FakeRepository()
        val transfer = ScriptedTransfer(mutableListOf({ _, _ -> TransferResult.Completed(10) }))
        val queue = queue(this, repo, transfer = transfer)

        queue.saveForLater(job())
        assertThat(queue.promoteHeld("job1")).isTrue()
        testScheduler.advanceUntilIdle()

        assertThat(transfer.calls).isEqualTo(1)
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.COMPLETED)
    }

    @Test
    fun `promoteHeld with an expired source goes to action required without a transfer`() = runTest {
        val repo = FakeRepository()
        val transfer = ScriptedTransfer()
        val queue = queue(this, repo, transfer = transfer)

        queue.saveForLater(job())
        assertThat(queue.promoteHeld("job1", sourceUsable = false)).isTrue()
        testScheduler.advanceUntilIdle()

        val stored = repo.get("job1")!!
        assertThat(stored.state).isEqualTo(DownloadState.ACTION_REQUIRED)
        assertThat(stored.errorReason).contains("Reopen")
        assertThat(transfer.calls).isEqualTo(0)
    }

    @Test
    fun `promoteHeld on a non-held job is rejected`() = runTest {
        val repo = FakeRepository()
        val queue = queue(this, repo)
        queue.enqueue(job())
        testScheduler.advanceUntilIdle()
        assertThat(queue.promoteHeld("job1")).isFalse()
    }

    // ---------- retries ----------

    @Test
    fun `transient failure retries with backoff then succeeds`() = runTest {
        val repo = FakeRepository()
        val transfer = ScriptedTransfer(
            mutableListOf(
                { _, _ -> TransferResult.Failed("busy", retryable = true) },
                { _, _ -> TransferResult.Failed("busy", retryable = true) },
                { _, _ -> TransferResult.Completed(5) },
            ),
        )
        val queue = queue(this, repo, transfer = transfer)

        queue.enqueue(job(total = 5))
        testScheduler.advanceUntilIdle()

        assertThat(transfer.calls).isEqualTo(3)
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.COMPLETED)
        assertThat(repo.history).contains(DownloadState.RETRY_PENDING)
        // Each retry passes back through the queue.
        assertThat(repo.history.count { it == DownloadState.RETRY_PENDING }).isEqualTo(2)
    }

    @Test
    fun `permanent failure never retries`() = runTest {
        val repo = FakeRepository()
        val transfer = ScriptedTransfer(mutableListOf({ _, _ -> TransferResult.Failed("bad request") }))
        val queue = queue(this, repo, transfer = transfer)

        queue.enqueue(job())
        testScheduler.advanceUntilIdle()

        assertThat(transfer.calls).isEqualTo(1)
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.FAILED)
        assertThat(repo.history).doesNotContain(DownloadState.RETRY_PENDING)
    }

    @Test
    fun `action required stops retries`() = runTest {
        val repo = FakeRepository()
        val transfer = ScriptedTransfer(mutableListOf({ _, _ -> TransferResult.ActionRequired("auth") }))
        val queue = queue(this, repo, transfer = transfer)

        queue.enqueue(job())
        testScheduler.advanceUntilIdle()

        assertThat(transfer.calls).isEqualTo(1)
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.ACTION_REQUIRED)
        assertThat(repo.history).doesNotContain(DownloadState.RETRY_PENDING)
    }

    @Test
    fun `transient exhaustion ends failed`() = runTest {
        val repo = FakeRepository()
        val transfer = ScriptedTransfer(
            mutableListOf(
                { _, _ -> TransferResult.Failed("x", retryable = true) },
                { _, _ -> TransferResult.Failed("x", retryable = true) },
                { _, _ -> TransferResult.Failed("x", retryable = true) },
            ),
        )
        val queue = queue(this, repo, transfer = transfer, policy = RetryPolicy(maxAttempts = 3, baseDelayMs = 1_000, jitterFraction = 0.0))

        queue.enqueue(job())
        testScheduler.advanceUntilIdle()

        assertThat(transfer.calls).isEqualTo(3)
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.FAILED)
    }

    @Test
    fun `retry after failure restarts the job`() = runTest {
        val repo = FakeRepository()
        val transfer = ScriptedTransfer(
            mutableListOf(
                { _, _ -> TransferResult.Failed("boom") },
                { _, _ -> TransferResult.Completed(7) },
            ),
        )
        val queue = queue(this, repo, transfer = transfer)

        queue.enqueue(job())
        testScheduler.advanceUntilIdle()
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.FAILED)

        assertThat(queue.retry("job1")).isTrue()
        testScheduler.advanceUntilIdle()
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.COMPLETED)
        assertThat(transfer.calls).isEqualTo(2)
    }

    // ---------- interrupted publication ----------

    @Test
    fun `interrupted publication marks failed clearly and keeps the job`() = runTest {
        val repo = FakeRepository()
        val publisher = FakePublisher(failPublishTimes = 1)
        val transfer = ScriptedTransfer(mutableListOf({ _, _ -> TransferResult.Completed(50) }))
        val queue = queue(this, repo, publisher, transfer)

        queue.enqueue(job(total = 50))
        testScheduler.advanceUntilIdle()

        val stored = repo.get("job1")!!
        assertThat(stored.state).isEqualTo(DownloadState.FAILED)
        assertThat(stored.errorReason).contains("Could not save")
        assertThat(stored.publishedUri).isNull()
        assertThat(repo.get("job1")).isNotNull()
    }

    @Test
    fun `recover completes a finalizing job whose staged uri is visible`() = runTest {
        val repo = FakeRepository()
        val publisher = FakePublisher()
        val queue = queue(this, repo, publisher)
        repo.upsert(job(state = DownloadState.FINALIZING, total = 50).copy(downloadedBytes = 50, publishedUri = "content://media/job1"))
        File(tmp.root, "queue/job1.part").let { it.parentFile.mkdirs(); it.writeBytes(ByteArray(50)) }

        queue.recover()

        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.COMPLETED)
        assertThat(publisher.recoverCount).isEqualTo(1)
    }

    @Test
    fun `recover marks failed when a staged uri is not recoverable`() = runTest {
        val repo = FakeRepository()
        val publisher = FakePublisher(recoverResult = { false })
        val queue = queue(this, repo, publisher)
        repo.upsert(job(state = DownloadState.FINALIZING, total = 50).copy(downloadedBytes = 50, publishedUri = "content://media/job1"))

        queue.recover()

        val stored = repo.get("job1")!!
        assertThat(stored.state).isEqualTo(DownloadState.FAILED)
        assertThat(stored.errorReason).contains("Publication")
        assertThat(stored.publishedUri).isNull()
    }

    @Test
    fun `recover republishes a complete file with no staged uri`() = runTest {
        val repo = FakeRepository()
        val publisher = FakePublisher()
        val queue = queue(this, repo, publisher)
        repo.upsert(job(state = DownloadState.FINALIZING, total = 50).copy(downloadedBytes = 50))
        File(tmp.root, "queue/job1.part").let { it.parentFile.mkdirs(); it.writeBytes(ByteArray(50)) }

        queue.recover()

        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.COMPLETED)
        assertThat(publisher.publishCount).isEqualTo(1)
        assertThat(publisher.recoverCount).isEqualTo(0)
    }

    @Test
    fun `recover pauses an interrupted running job and syncs bytes`() = runTest {
        val repo = FakeRepository()
        val queue = queue(this, repo)
        repo.upsert(job(state = DownloadState.RUNNING))
        File(tmp.root, "queue/job1.part").let { it.parentFile.mkdirs(); it.writeBytes(ByteArray(3)) }

        queue.recover()

        val stored = repo.get("job1")!!
        assertThat(stored.state).isEqualTo(DownloadState.PAUSED)
        assertThat(stored.downloadedBytes).isEqualTo(3L)
        assertThat(stored.publishedUri).isNull()
    }

    // ---------- pause / cancel around retries ----------

    @Test
    fun `pause while retry pending moves to paused`() = runTest {
        val repo = FakeRepository()
        val transfer = ScriptedTransfer(mutableListOf({ _, _ -> TransferResult.Failed("busy", retryable = true) }))
        val queue = queue(this, repo, transfer = transfer, policy = RetryPolicy(maxAttempts = 5, baseDelayMs = 1_000, jitterFraction = 0.0))

        queue.enqueue(job())
        testScheduler.runCurrent() // first attempt fails; job is RETRY_PENDING in backoff
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.RETRY_PENDING)

        queue.pause("job1")

        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.PAUSED)
        assertThat(transfer.calls).isEqualTo(1)
        testScheduler.advanceUntilIdle()
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.PAUSED) // no late retry
    }

    @Test
    fun `cancel while retry pending removes the job`() = runTest {
        val repo = FakeRepository()
        val transfer = ScriptedTransfer(mutableListOf({ _, _ -> TransferResult.Failed("busy", retryable = true) }))
        val queue = queue(this, repo, transfer = transfer, policy = RetryPolicy(maxAttempts = 5, baseDelayMs = 1_000, jitterFraction = 0.0))

        queue.enqueue(job())
        testScheduler.runCurrent()
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.RETRY_PENDING)

        queue.cancel("job1")

        assertThat(repo.get("job1")).isNull()
        testScheduler.advanceUntilIdle()
    }

    @Test
    fun `cancel while running stops the transfer and removes the job`() = runTest {
        val repo = FakeRepository()
        val transfer = ScriptedTransfer(mutableListOf({ _, _ ->
            kotlinx.coroutines.delay(10_000)
            TransferResult.Completed(1)
        }))
        val queue = queue(this, repo, transfer = transfer)

        queue.enqueue(job())
        testScheduler.runCurrent()
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.RUNNING)

        queue.cancel("job1")

        assertThat(repo.get("job1")).isNull()
        testScheduler.advanceUntilIdle()
    }
}
