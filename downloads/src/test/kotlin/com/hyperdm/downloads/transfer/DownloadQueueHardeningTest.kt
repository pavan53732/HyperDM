package com.hyperdm.downloads.transfer

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.DownloadConflict
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.DownloadState
import com.hyperdm.downloads.DuplicateConflictAction
import com.hyperdm.downloads.DuplicateFileException
import com.hyperdm.downloads.ManifestTransferOutcome
import com.hyperdm.downloads.OutputPublisher
import com.hyperdm.downloads.TransferResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadQueueHardeningTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `duplicate ask never starts the transfer`() = runTest {
        val repo = FakeRepository()
        val transfer = ScriptedTransfer()
        val queue = queue(
            this,
            repo,
            ConflictPublisher(setOf("main.mp4")),
            transfer,
        )
        val failure = runCatching {
            queue.enqueue(
                job().copy(
                    options = com.hyperdm.downloads.DownloadOptions(
                        conflictAction = DuplicateConflictAction.ASK,
                    ),
                ),
            )
        }.exceptionOrNull()
        assertThat(failure).isInstanceOf(DuplicateFileException::class.java)
        advanceUntilIdle()
        assertThat(transfer.calls).isEqualTo(0)
        assertThat(repo.get("job1")).isNull()
    }

    @Test
    fun `automatic duplicate resolution checks generated suffixes too`() = runTest {
        val publisher = ConflictPublisher(setOf("main.mp4", "main (2).mp4"))
        val repo = FakeRepository()
        val transfer = ScriptedTransfer(mutableListOf({ _, file ->
            file.writeBytes(ByteArray(100))
            TransferResult.Completed(100)
        }))
        val queue = queue(this, repo, publisher, transfer)
        queue.enqueue(job())
        advanceUntilIdle()
        assertThat(publisher.names).containsExactly("main (3).mp4")
    }

    @Test
    fun `start all resumes saved jobs and stop all cleans every part`() = runTest {
        val repo = FakeRepository()
        val transfer = ScriptedTransfer(mutableListOf({ _, file ->
            file.writeBytes(ByteArray(100))
            TransferResult.Completed(100)
        }))
        val queue = queue(this, repo, FakePublisher(), transfer)
        queue.saveForLater(job())
        File(tmp.root, "queue/job1.ts").writeText("stale mux output")
        File(tmp.root, "queue/job1.parts").mkdirs()
        File(tmp.root, "queue/job1.parts/orphan.download").writeText("stale")

        queue.startAll()
        advanceUntilIdle()
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.COMPLETED)
        assertThat(File(tmp.root, "queue/job1.parts").exists()).isFalse()
        assertThat(File(tmp.root, "queue/job1.ts").exists()).isFalse()

        val second = ScriptedTransfer()
        val restarting = queue(this, repo, FakePublisher(), second, folder = "queue2")
        restarting.stopAll()
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.COMPLETED)
    }

    @Test
    fun `retryable manifest failure retries and then completes`() = runTest {
        val repo = FakeRepository()
        val transfer = ScriptedTransfer()
        var calls = 0
        val output = tmp.newFile("manifest.mp4").apply { writeBytes(ByteArray(10)) }
        val queue = DownloadQueue(
            repo,
            FakePublisher(),
            transfer,
            FakePrefs(),
            tmp.newFolder("queue"),
            this,
            RetryPolicy(maxAttempts = 3, baseDelayMs = 1, jitterFraction = 0.0),
            manifestTransferHook = { _, _, progress ->
                calls++
                if (calls == 1) {
                    ManifestTransferOutcome.Failed("temporary", retryable = true)
                } else {
                    progress(10, 10)
                    ManifestTransferOutcome.Completed(output.absolutePath)
                }
            },
        )
        queue.enqueue(job())
        advanceUntilIdle()
        assertThat(calls).isEqualTo(2)
        assertThat(repo.get("job1")!!.state).isEqualTo(DownloadState.COMPLETED)
    }

    @Test
    fun `bulk controls cover persisted queued jobs without deleting history`() = runTest {
        val repo = FakeRepository().apply {
            listOf(
                job("queued").copy(state = DownloadState.QUEUED),
                job("retry").copy(state = DownloadState.RETRY_PENDING),
                job("finalizing").copy(state = DownloadState.FINALIZING, publishedUri = "content://media/finalizing"),
                job("complete").copy(state = DownloadState.COMPLETED, publishedUri = "content://media/complete"),
                job("failed").copy(state = DownloadState.FAILED),
                job("paused").copy(state = DownloadState.PAUSED),
            ).forEach { upsert(it) }
        }
        val queue = queue(this, repo, FakePublisher(), ScriptedTransfer())

        queue.pauseAll()
        assertThat(repo.get("queued")?.state).isEqualTo(DownloadState.PAUSED)
        assertThat(repo.get("retry")?.state).isEqualTo(DownloadState.PAUSED)
        assertThat(repo.get("finalizing")?.state).isEqualTo(DownloadState.FINALIZING)
        assertThat(repo.get("complete")?.state).isEqualTo(DownloadState.COMPLETED)

        queue.stopAll()
        assertThat(repo.get("queued")).isNull()
        assertThat(repo.get("retry")).isNull()
        assertThat(repo.get("finalizing")?.state).isEqualTo(DownloadState.FINALIZING)
        assertThat(repo.get("complete")?.state).isEqualTo(DownloadState.COMPLETED)
        assertThat(repo.get("failed")?.state).isEqualTo(DownloadState.FAILED)
        assertThat(repo.get("paused")).isNull()
    }

    private fun queue(
        scope: TestScope,
        repo: FakeRepository,
        publisher: OutputPublisher,
        transfer: ScriptedTransfer,
        folder: String = "queue",
    ) = DownloadQueue(
        repo,
        publisher,
        transfer,
        FakePrefs(),
        tmp.newFolder(folder),
        scope,
        RetryPolicy(maxAttempts = 1),
    )

    private class ConflictPublisher(private val existing: Set<String>) : OutputPublisher {
        val names = mutableListOf<String>()

        override suspend fun publish(
            tempFile: File,
            job: DownloadJob,
            stage: suspend (String) -> Unit,
        ): String {
            names += job.fileName
            stage("content://media/" + job.id)
            return "content://media/" + job.id
        }

        override suspend fun recover(uri: String, expectedBytes: Long): Boolean = true

        override suspend fun findConflicts(job: DownloadJob): List<DownloadConflict> =
            if (job.fileName in existing) listOf(DownloadConflict(job.fileName, 1, "content://media/existing"))
            else emptyList()
    }
}
