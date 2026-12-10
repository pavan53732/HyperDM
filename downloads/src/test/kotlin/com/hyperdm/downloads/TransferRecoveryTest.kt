package com.hyperdm.downloads

import com.google.common.truth.Truth.assertThat
import com.hyperdm.core.network.HttpClient
import com.hyperdm.downloads.transfer.FakePrefs
import com.hyperdm.downloads.transfer.FakePublisher
import com.hyperdm.downloads.transfer.FakeRepository
import com.hyperdm.downloads.transfer.RetryPolicy
import com.hyperdm.downloads.transfer.ScriptedTransfer
import com.hyperdm.downloads.transfer.job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/**
 * Interrupted transfers, process-death recovery and cancellation.
 *
 * These tests assert what [DownloadQueue] actually does. One behavior is narrower than the state
 * vocabulary suggests: [DownloadState.CANCELLED] is never persisted by [DownloadQueue.cancel],
 * which removes the job row after joining the runner instead.
 */
class TransferRecoveryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun queue(
        scope: TestScope,
        repo: FakeRepository = FakeRepository(),
        publisher: FakePublisher = FakePublisher(),
        transfer: DirectTransfer = ScriptedTransfer(),
        policy: RetryPolicy = RetryPolicy(maxAttempts = 4, baseDelayMs = 1_000, jitterFraction = 0.0),
    ) = DownloadQueue(repo, publisher, transfer, FakePrefs(), tmp.newFolder("queue"), scope, policy)

    private fun partial(id: String) = File(tmp.root, "queue/$id.part")

    // ---------- 1. transfer interrupted mid-write ----------

    @Test
    fun `interrupted transfer fails, keeps the job and retry resumes the partial file`() = runTest {
        val repo = FakeRepository()
        val retrySaw = mutableListOf<Pair<Long, Long>>()
        val transfer = ScriptedTransfer(
            mutableListOf(
                { _, file ->
                    file.writeBytes(ByteArray(40))
                    throw IOException("connection reset")
                },
                { current, file ->
                    retrySaw += file.length() to current.downloadedBytes
                    TransferResult.Completed(100)
                },
            ),
        )
        val queue = queue(this, repo, transfer = transfer)

        queue.enqueue(job(total = 100))
        testScheduler.advanceUntilIdle()

        val failed = repo.get("job1")!!
        assertThat(failed.state).isEqualTo(DownloadState.FAILED)
        assertThat(failed.errorReason).contains("Transfer failed")
        // The row is kept, and the partial bytes are kept with it.
        assertThat(repo.get("job1")).isNotNull()
        assertThat(partial("job1").length()).isEqualTo(40L)
        assertThat(transfer.calls).isEqualTo(1)

        // FAILED is restartable: retry restarts the same job and resumes from the partial file.
        assertThat(queue.retry("job1")).isTrue()
        testScheduler.advanceUntilIdle()

        assertThat(retrySaw).containsExactly(40L to 40L)
        assertThat(transfer.calls).isEqualTo(2)
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.COMPLETED)
    }

    // ---------- 2. process-death recovery of RUNNING/QUEUED jobs ----------

    @Test
    fun `recover pauses interrupted jobs without duplicating transfers`() = runTest {
        val repo = FakeRepository()
        val transfer = ScriptedTransfer(mutableListOf({ _, _ -> TransferResult.Completed(7) }))
        val queue = queue(this, repo, transfer = transfer)
        repo.upsert(job("running", state = DownloadState.RUNNING))
        repo.upsert(job("queued", state = DownloadState.QUEUED))
        partial("running").writeBytes(ByteArray(7))

        queue.recover()

        // Both interrupted states become the resumable PAUSED state, synced to the partial file.
        assertThat(repo.get("running")!!.state).isEqualTo(DownloadState.PAUSED)
        assertThat(repo.get("running")!!.downloadedBytes).isEqualTo(7L)
        assertThat(repo.get("running")!!.publishedUri).isNull()
        assertThat(repo.get("queued")!!.state).isEqualTo(DownloadState.PAUSED)
        assertThat(transfer.calls).isEqualTo(0)
        assertThat(queue.activeCount.value).isEqualTo(0)

        // recover() is one-shot: a second call must not re-transition or start anything.
        val pausedUpserts = repo.history.count { it == DownloadState.PAUSED }
        queue.recover()
        assertThat(repo.history.count { it == DownloadState.PAUSED }).isEqualTo(pausedUpserts)
        assertThat(transfer.calls).isEqualTo(0)

        // The paused job resumes with a single transfer.
        assertThat(queue.retry("running")).isTrue()
        testScheduler.advanceUntilIdle()
        assertThat(transfer.calls).isEqualTo(1)
        assertThat(repo.get("running")!!.state).isEqualTo(DownloadState.COMPLETED)
        assertThat(repo.get("queued")!!.state).isEqualTo(DownloadState.PAUSED)
    }

    // ---------- 3. FINALIZING reconciliation through the publisher ----------

    @Test
    fun `recover completes a finalizing job whose staged uri is visible`() = runTest {
        val repo = FakeRepository()
        val publisher = FakePublisher()
        val queue = queue(this, repo, publisher)
        repo.upsert(
            job(state = DownloadState.FINALIZING, total = 50).copy(
                downloadedBytes = 50,
                publishedUri = "content://media/job1",
            ),
        )
        partial("job1").writeBytes(ByteArray(50))

        queue.recover()

        assertThat(publisher.recoverCount).isEqualTo(1)
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.COMPLETED)
        assertThat(partial("job1").exists()).isFalse()
        // Reconciliation never starts a second transfer.
        assertThat(queue.activeCount.value).isEqualTo(0)
    }

    @Test
    fun `recover fails a finalizing job whose staged uri is gone and retry republishes`() = runTest {
        val repo = FakeRepository()
        val publisher = FakePublisher(recoverResult = { false })
        val transfer = ScriptedTransfer(mutableListOf({ _, _ -> TransferResult.Completed(50) }))
        val queue = queue(this, repo, publisher, transfer)
        repo.upsert(
            job(state = DownloadState.FINALIZING, total = 50).copy(
                downloadedBytes = 50,
                publishedUri = "content://media/job1",
            ),
        )

        queue.recover()

        val stored = repo.get("job1")!!
        assertThat(stored.state).isEqualTo(DownloadState.FAILED)
        assertThat(stored.publishedUri).isNull()
        assertThat(stored.errorReason).contains("Publication")
        assertThat(publisher.recoverCount).isEqualTo(1)

        // FAILED is restartable, so the job stays retryable instead of being lost.
        assertThat(queue.retry("job1")).isTrue()
        testScheduler.advanceUntilIdle()
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.COMPLETED)
        assertThat(publisher.publishCount).isEqualTo(1)
    }

    // ---------- 4. cancellation during an active transfer ----------

    @Test
    fun `cancel during an active transfer removes the job and a late callback cannot resurrect it`() = runTest {
        val repo = FakeRepository()
        val transfer = StubbornTransfer()
        val queue = queue(this, repo, transfer = transfer)

        queue.enqueue(job(total = 100))
        testScheduler.runCurrent()
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.RUNNING)

        queue.cancel("job1")

        // Actual behavior: the row is removed, not persisted as CANCELLED.
        assertThat(repo.get("job1")).isNull()
        // The transfer still delivered a progress callback after cancellation; it was written but
        // the job could not come back, and no terminal success was recorded.
        assertThat(repo.history.last()).isEqualTo(DownloadState.RUNNING)
        assertThat(repo.history).doesNotContain(DownloadState.COMPLETED)
        assertThat(transfer.calls).isEqualTo(1)
        assertThat(queue.activeCount.value).isEqualTo(0)

        testScheduler.advanceUntilIdle()
        assertThat(repo.get("job1")).isNull()
    }

    // ---------- 5. pause/resume and concurrency ----------

    @Test
    fun `pause then resume keeps the same job id and continues from the partial file`() = runTest {
        val repo = FakeRepository()
        val resumedFrom = mutableListOf<Long>()
        val transfer = ScriptedTransfer(
            mutableListOf(
                { _, file ->
                    file.writeBytes(ByteArray(5))
                    delay(10_000)
                    TransferResult.Completed(100)
                },
                { _, file ->
                    resumedFrom += file.length()
                    TransferResult.Completed(100)
                },
            ),
        )
        val queue = queue(this, repo, transfer = transfer)

        queue.enqueue(job(total = 100))
        testScheduler.runCurrent()
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.RUNNING)

        queue.pause("job1")

        val paused = repo.get("job1")!!
        assertThat(paused.id).isEqualTo("job1")
        assertThat(paused.state).isEqualTo(DownloadState.PAUSED)
        assertThat(paused.downloadedBytes).isEqualTo(5L)
        assertThat(queue.activeCount.value).isEqualTo(0)

        assertThat(queue.retry("job1")).isTrue()
        testScheduler.advanceUntilIdle()

        assertThat(resumedFrom).containsExactly(5L)
        assertThat(repo.get("job1")!!.id).isEqualTo("job1")
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.COMPLETED)
    }

    @Test
    fun `transfers never exceed the configured concurrency`() = runTest {
        val repo = FakeRepository()
        var active = 0
        var peak = 0
        val script = mutableListOf<suspend (DownloadJob, File) -> TransferResult>()
        repeat(3) {
            script.add { _, _ ->
                active++
                peak = maxOf(peak, active)
                try {
                    delay(1_000)
                } finally {
                    active--
                }
                TransferResult.Completed(100)
            }
        }
        val queue = queue(this, repo, transfer = ScriptedTransfer(script))

        queue.enqueue(job("a"))
        queue.enqueue(job("b"))
        queue.enqueue(job("c"))
        testScheduler.advanceUntilIdle()

        // FakePrefs.maxConcurrent == 2: three jobs are scheduled, only two ever transfer at once.
        assertThat(peak).isEqualTo(2)
        assertThat(listOf("a", "b", "c").map { repo.get(it)!!.state })
            .containsExactly(DownloadState.COMPLETED, DownloadState.COMPLETED, DownloadState.COMPLETED)
    }

    // ---------- 6. completion is independent of tab state ----------

    @Test
    fun `completion does not depend on tab state`() = runTest {
        val repo = FakeRepository()
        val transfer = ScriptedTransfer(
            mutableListOf(
                { _, _ -> TransferResult.Completed(10) },
                { _, _ -> TransferResult.Completed(10) },
            ),
        )
        val queue = queue(this, repo, transfer = transfer)

        queue.enqueue(job("no-tab", total = 10).copy(tabId = null, documentId = null))
        queue.enqueue(job("with-tab", total = 10).copy(tabId = "tab-42", documentId = "doc-7"))
        testScheduler.advanceUntilIdle()

        assertThat(repo.get("no-tab")!!.state).isEqualTo(DownloadState.COMPLETED)
        assertThat(repo.get("no-tab")!!.tabId).isNull()
        assertThat(repo.get("with-tab")!!.state).isEqualTo(DownloadState.COMPLETED)
        assertThat(repo.get("with-tab")!!.tabId).isEqualTo("tab-42")
    }

    /**
     * A misbehaving transfer that swallows cancellation, emits one last progress callback from a
     * non-cancellable context, and then returns success as if nothing happened.
     */
    private class StubbornTransfer : DirectTransfer(HttpClient()) {
        var calls = 0

        override suspend fun run(
            job: DownloadJob,
            file: File,
            onProgress: suspend (downloaded: Long, total: Long) -> Unit,
        ): TransferResult {
            calls++
            try {
                delay(10_000)
            } catch (_: CancellationException) {
                withContext(NonCancellable) { onProgress(90, 100) }
            }
            return TransferResult.Completed(100)
        }
    }
}
