package com.hyperdm.downloads

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.transfer.FakePrefs
import com.hyperdm.downloads.transfer.FakePublisher
import com.hyperdm.downloads.transfer.FakeRepository
import com.hyperdm.downloads.transfer.ScriptedTransfer
import com.hyperdm.downloads.transfer.job
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Bulk start/stop/pause contract (2.8.18, 2.20.4) and process-kill recovery. */
class DownloadQueueBulkTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun queue(
        scope: TestScope,
        repo: FakeRepository = FakeRepository(),
        publisher: FakePublisher = FakePublisher(),
        transfer: ScriptedTransfer = ScriptedTransfer(),
    ) = DownloadQueue(
        repo,
        publisher,
        transfer,
        FakePrefs(TransferPreferencesModel(maxConcurrent = 8)),
        tmp.newFolder("queue"),
        scope,
    )

    private fun partial(id: String) = File(tmp.root, "queue/$id.part")

    @Test
    fun `startAll starts PAUSED HELD and FAILED once and leaves COMPLETED intact`() = runTest {
        val repo = FakeRepository()
        val transfer = ScriptedTransfer(MutableList(3) { { _, _ -> TransferResult.Completed(100) } })
        val queue = queue(this, repo, transfer = transfer)
        repo.upsert(job("paused", state = DownloadState.PAUSED))
        repo.upsert(job("held", state = DownloadState.HELD))
        repo.upsert(job("failed", state = DownloadState.FAILED))
        repo.upsert(job("done", state = DownloadState.COMPLETED).copy(publishedUri = "content://media/done"))

        queue.startAll()
        testScheduler.advanceUntilIdle()

        assertThat(listOf("paused", "held", "failed").map { repo.get(it)!!.state })
            .containsExactly(DownloadState.COMPLETED, DownloadState.COMPLETED, DownloadState.COMPLETED)
        assertThat(repo.get("done")!!.state).isEqualTo(DownloadState.COMPLETED)
        // Exactly one QUEUED transition per started job: no job was double-started.
        assertThat(repo.history.count { it == DownloadState.QUEUED }).isEqualTo(3)
        assertThat(transfer.calls).isEqualTo(3)
    }

    @Test
    fun `startAll does not double-start a running job`() = runTest {
        val transfer = ScriptedTransfer(
            mutableListOf(
                { _, file ->
                    file.writeBytes(ByteArray(5))
                    delay(10_000)
                    TransferResult.Completed(100)
                },
                { _, _ -> TransferResult.Completed(100) },
            ),
        )
        val queue = queue(this, transfer = transfer)
        queue.enqueue(job("running"))
        testScheduler.runCurrent()
        assertThat(transfer.calls).isEqualTo(1)

        queue.startAll()
        testScheduler.runCurrent()

        assertThat(transfer.calls).isEqualTo(1)
        queue.stopAll()
    }

    @Test
    fun `stopAll cancels running jobs removes partials and leaves COMPLETED intact`() = runTest {
        val repo = FakeRepository()
        val transfer = ScriptedTransfer(mutableListOf({ _, file ->
            file.writeBytes(ByteArray(5))
            delay(10_000)
            TransferResult.Completed(100)
        }))
        val queue = queue(this, repo, transfer = transfer)
        repo.upsert(job("paused", state = DownloadState.PAUSED))
        repo.upsert(job("done", state = DownloadState.COMPLETED).copy(publishedUri = "content://media/done"))
        partial("paused").writeBytes(ByteArray(3))
        queue.enqueue(job("running"))
        testScheduler.runCurrent()
        partial("running").writeBytes(ByteArray(5))

        queue.stopAll()
        testScheduler.advanceUntilIdle()

        assertThat(repo.get("running")).isNull()
        assertThat(repo.get("paused")).isNull()
        assertThat(partial("running").exists()).isFalse()
        assertThat(partial("paused").exists()).isFalse()
        assertThat(repo.get("done")!!.state).isEqualTo(DownloadState.COMPLETED)
        assertThat(queue.activeCount.value).isEqualTo(0)
    }

    @Test
    fun `pauseAll checkpoints running jobs without deleting partials`() = runTest {
        val repo = FakeRepository()
        val transfer = ScriptedTransfer(mutableListOf({ _, file ->
            file.writeBytes(ByteArray(5))
            delay(10_000)
            TransferResult.Completed(100)
        }))
        val queue = queue(this, repo, transfer = transfer)
        queue.enqueue(job("running"))
        testScheduler.runCurrent()

        queue.pauseAll()

        assertThat(repo.get("running")!!.state).isEqualTo(DownloadState.PAUSED)
        assertThat(repo.get("running")!!.downloadedBytes).isEqualTo(5L)
        assertThat(partial("running").length()).isEqualTo(5L)
        assertThat(queue.activeCount.value).isEqualTo(0)
    }

    @Test
    fun `recover moves interrupted jobs to PAUSED and preserves downloadedBytes`() = runTest {
        val repo = FakeRepository()
        val queue = queue(this, repo)
        repo.upsert(job("running", state = DownloadState.RUNNING))
        partial("running").writeBytes(ByteArray(7))

        queue.recover()

        assertThat(repo.get("running")!!.state).isEqualTo(DownloadState.PAUSED)
        assertThat(repo.get("running")!!.downloadedBytes).isEqualTo(7L)
        assertThat(partial("running").length()).isEqualTo(7L)
        assertThat(queue.activeCount.value).isEqualTo(0)
    }
}
