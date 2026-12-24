package com.hyperdm.app.features.notifications

import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadNotificationPlannerTest {
    @Test
    fun `paused job offers resume without exposing sensitive content by default`() {
        val planner = DownloadNotificationPlanner(showOnLockScreen = false)

        val model = planner.plan(
            listOf(job("one", DownloadState.PAUSED), job("two", DownloadState.RUNNING)),
        )

        assertFalse(model.summary.visibleOnLockScreen)
        assertTrue(model.showIdleMessage.not())
        assertTrue(model.jobs.single { it.id == "one" }.actions.contains(NotificationControl.RESUME))
        assertTrue(model.summary.controls.containsAll(listOf(NotificationControl.START_ALL, NotificationControl.STOP_ALL)))
        assertEquals(NotificationChannelKind.DOWNLOADS, model.summary.channel)
    }

    @Test
    fun `idle clears individual notifications and has no transfer controls`() {
        val model = DownloadNotificationPlanner(showOnLockScreen = true).plan(
            listOf(job("finished", DownloadState.COMPLETED)),
        )

        assertTrue(model.showIdleMessage)
        assertEquals(emptyList<Any>(), model.jobs)
        assertEquals(setOf("finished"), model.cancelNotificationIds)
        assertEquals(emptyList<Any>(), model.summary.controls)
        assertTrue(model.summary.visibleOnLockScreen)
    }

    @Test
    fun `inactive job notifications are removed by id and totals ignore unknown sizes`() {
        val planner = DownloadNotificationPlanner()
        val first = planner.plan(
            listOf(
                job("a", DownloadState.RUNNING, downloaded = 25, total = 100),
                job("b", DownloadState.QUEUED),
            ),
        )
        val next = planner.plan(listOf(job("b", DownloadState.PAUSED)))

        assertEquals(25, first.summary.progressPercent)
        assertEquals(setOf("a"), next.cancelNotificationIds)
    }
}

private fun job(
    id: String,
    state: DownloadState,
    downloaded: Long = 0,
    total: Long = 0,
) = DownloadJob(
    id = id, url = "https://example.com/$id", hostLabel = "example.com", fileName = "$id.mp4",
    state = state, totalBytes = total, downloadedBytes = downloaded, tempPath = null,
    publishedUri = null, destination = null, errorReason = null, createdAt = 0, updatedAt = 0,
)
