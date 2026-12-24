package com.hyperdm.app.features.scheduler

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ScheduledDownloadDispatcherTest {
    @Test
    fun `failed enqueue stays scheduled for retry and successful items are removed`() = runTest {
        val attempts = mutableListOf<String>()
        val dispatcher = ScheduledDownloadDispatcher(
            enqueue = { job ->
                attempts += job.id
                if (job.id == "first") throw IOException("offline")
            },
            remove = { },
            openUrl = { error("Download action must not open the browser") },
        )

        val result = dispatcher.dispatch(
            jobs = listOf(
                scheduledJob("first", ScheduledAction.DOWNLOAD),
                scheduledJob("second", ScheduledAction.DOWNLOAD),
            ),
            now = 2_000,
            maxStarts = 2,
        )

        assertEquals(listOf("first", "second"), attempts)
        assertEquals(setOf("second"), result.completedIds)
        assertEquals(setOf("first"), result.retryAt.keys)
        assertTrue(result.retryAt.getValue("first") > 2_000)
    }

    @Test
    fun `open action does not download and scheduler limit leaves excess jobs pending`() = runTest {
        val opened = mutableListOf<String>()
        val dispatcher = ScheduledDownloadDispatcher(
            enqueue = { error("Limit must be applied before this item") },
            remove = { },
            openUrl = { opened += it },
        )

        val result = dispatcher.dispatch(
            jobs = listOf(
                scheduledJob("page", ScheduledAction.OPEN_URL, runAt = 1_000),
                scheduledJob("download", ScheduledAction.DOWNLOAD, runAt = 1_500),
            ),
            now = 2_000,
            maxStarts = 1,
        )

        assertEquals(listOf("https://example.com/page"), opened)
        assertEquals(setOf("download"), result.deferredIds)
    }

    @Test
    fun `non retryable failure closes retry loop without reporting success`() = runTest {
        val removed = mutableListOf<String>()
        val result = ScheduledDownloadDispatcher(
            enqueue = { throw IOException("forbidden") }, remove = { removed += it }, openUrl = {},
        ).dispatch(listOf(scheduledJob("first", ScheduledAction.DOWNLOAD).copy(retryOnFailure = false)), 2_000, 1)
        assertTrue(result.retryAt.isEmpty())
        assertTrue(result.completedIds.isEmpty())
        assertEquals(listOf("first"), removed)
    }
}

private fun scheduledJob(
    id: String,
    action: ScheduledAction,
    runAt: Long = 1_000,
) = ScheduledJob(
    id = id,
    url = "https://example.com/$id",
    fileName = "$id.mp4",
    runAtEpochMs = runAt,
    createdAt = 0,
    action = action,
    retryOnFailure = true,
)
