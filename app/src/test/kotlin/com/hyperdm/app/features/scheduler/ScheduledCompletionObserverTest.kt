package com.hyperdm.app.features.scheduler

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class ScheduledCompletionObserverTest {
    @Test
    fun completedMovesBeforeDeletingListLink() = runTest {
        val initial = job(DownloadState.COMPLETED)
        val flow = MutableStateFlow(listOf(initial))
        var saved: DownloadJob? = null
        var removed: String? = null
        val operations = object : CompletionFileOperations {
            override suspend fun rename(job: DownloadJob, newName: String) = job.copy(fileName = newName)
            override suspend fun move(job: DownloadJob, treeUri: String) =
                job.copy(destination = treeUri).also { flow.value = listOf(it) }
        }
        val automation = CompletionAutomation(operations, { saved = it }, { removed = it })
        val result = ScheduledCompletionObserver(flow, automation).observe(
            "id", CompletionAutomationOptions(moveToTreeUri = "tree", removeLink = true),
        )
        assertThat(result).isEqualTo(CompletionResult.Completed)
        assertThat(saved?.destination).isEqualTo("tree")
        assertThat(removed).isEqualTo("id")
    }

    @Test
    fun unsuccessfulTransferDoesNotRunAutomation() = runTest {
        val operations = object : CompletionFileOperations {
            override suspend fun rename(job: DownloadJob, newName: String) = error("not called")
            override suspend fun move(job: DownloadJob, treeUri: String) = error("not called")
        }
        val observer = ScheduledCompletionObserver(
            MutableStateFlow(listOf(job(DownloadState.FAILED))),
            CompletionAutomation(operations, {}, {}),
        )
        val result = observer.observe("id", CompletionAutomationOptions(renameTo = "new.mp4"))
        assertThat(result).isEqualTo(CompletionResult.RetainedForRetry)
    }

    @Test
    fun failedMoveRetainsListLink() = runTest {
        val operations = object : CompletionFileOperations {
            override suspend fun rename(job: DownloadJob, newName: String) = job.copy(fileName = newName)
            override suspend fun move(job: DownloadJob, treeUri: String): DownloadJob =
                throw IOException("destination unavailable")
        }
        val observer = ScheduledCompletionObserver(
            MutableStateFlow(listOf(job(DownloadState.COMPLETED))),
            CompletionAutomation(operations, {}, { fail("must not delete after failure") }),
        )
        val result = observer.observe(
            "id", CompletionAutomationOptions(moveToTreeUri = "tree", removeLink = true),
        )
        assertThat(result).isEqualTo(CompletionResult.RetainedForRetry)
    }
}

private fun job(state: DownloadState) = DownloadJob(
    "id", "https://example.com/file", "example.com", "file", state,
    1, 1, null, "content:file", null, null, 0, 0,
)
