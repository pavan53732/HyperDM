package com.hyperdm.app.features.scheduler

import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadState
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class CompletionAutomationTest {
    @Test
    fun `renames then moves and only updates job after both succeed`() = runTest {
        val operations = RecordingOperations()
        val saved = mutableListOf<DownloadJob>()
        val automation = CompletionAutomation(
            operations,
            save = { saved += it },
            remove = { error("Link removal was not enabled") },
        )

        automation.apply(
            completedJob(),
            CompletionAutomationOptions(renameTo = "renamed.mp4", moveToTreeUri = "content://tree"),
        )

        assertEquals(listOf("rename:renamed.mp4", "move:content://tree"), operations.events)
        assertEquals("renamed.mp4", saved.single().fileName)
        assertEquals(operations.movedUri, saved.single().publishedUri)
    }

    @Test
    fun `failed move keeps published file and never removes source link`() = runTest {
        val operations = RecordingOperations().apply { failMove = true }
        var removed = false
        val saved = mutableListOf<DownloadJob>()

        CompletionAutomation(operations, save = { saved += it }, remove = { removed = true }).apply(
            completedJob(),
            CompletionAutomationOptions(renameTo = "renamed.mp4", moveToTreeUri = "content://tree", removeLink = true),
        )

        assertEquals(0, saved.size)
        assertEquals(false, removed)
    }

    @Test
    fun `removes only the completed repository link after file operations`() = runTest {
        var removed: String? = null

        CompletionAutomation(RecordingOperations(), save = { }, remove = { removed = it }).apply(
            completedJob(),
            CompletionAutomationOptions(removeLink = true),
        )

        assertEquals("job", removed)
    }
}

private class RecordingOperations : CompletionFileOperations {
    val events = mutableListOf<String>()
    val movedUri = "content://tree/renamed.mp4"
    var failMove = false

    override suspend fun rename(job: DownloadJob, newName: String): DownloadJob {
        events += "rename:$newName"
        if (failMove) throw IOException("no write access")
        return job.copy(fileName = newName)
    }

    override suspend fun move(job: DownloadJob, treeUri: String): DownloadJob {
        events += "move:$treeUri"
        if (failMove) throw IOException("no write access")
        return job.copy(publishedUri = movedUri, destination = treeUri)
    }
}

private fun completedJob() = DownloadJob(
    id = "job", url = "https://example.com/video", hostLabel = "example.com", fileName = "old.mp4",
    state = DownloadState.COMPLETED, totalBytes = 100, downloadedBytes = 100, tempPath = null,
    publishedUri = "content://downloads/old.mp4", destination = null, errorReason = null,
    createdAt = 0, updatedAt = 0,
)
