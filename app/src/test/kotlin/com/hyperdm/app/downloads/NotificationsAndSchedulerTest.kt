package com.hyperdm.app.downloads

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hyperdm.app.features.scheduler.ScheduleAction
import com.hyperdm.app.features.scheduler.ScheduledJob
import com.hyperdm.app.features.scheduler.SchedulerStore
import com.hyperdm.downloads.TransferPreferencesModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Notification channels, lock-screen visibility and scheduler option persistence (2.19, 2.20). */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class NotificationsAndSchedulerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `three separate channels exist and downloads stay low importance`() {
        NotificationChannels.createAll(context, showOnLockScreen = false)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val downloads = manager.getNotificationChannel(NotificationChannels.DOWNLOADS)
        val service = manager.getNotificationChannel(NotificationChannels.SERVICE)
        val events = manager.getNotificationChannel(NotificationChannels.EVENTS)
        assertNotNull(downloads)
        assertNotNull(service)
        assertNotNull(events)
        assertEquals(NotificationManager.IMPORTANCE_LOW, downloads.importance)
        assertEquals(NotificationManager.IMPORTANCE_MIN, service.importance)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, events.importance)
        assertEquals(Notification.VISIBILITY_SECRET, downloads.lockscreenVisibility)
        assertEquals(Notification.VISIBILITY_SECRET, events.lockscreenVisibility)
    }

    @Test
    fun `lock-screen option toggles channel visibility between secret and public`() {
        NotificationChannels.createAll(context, showOnLockScreen = false)
        DownloadForegroundService.syncLockScreenVisibility(context, showOnLockScreen = true)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertEquals(Notification.VISIBILITY_PUBLIC, manager.getNotificationChannel(NotificationChannels.DOWNLOADS).lockscreenVisibility)
        assertEquals(Notification.VISIBILITY_PUBLIC, manager.getNotificationChannel(NotificationChannels.EVENTS).lockscreenVisibility)
        DownloadForegroundService.syncLockScreenVisibility(context, showOnLockScreen = false)
        assertEquals(Notification.VISIBILITY_SECRET, manager.getNotificationChannel(NotificationChannels.DOWNLOADS).lockscreenVisibility)
    }

    @Test
    fun `scheduler rows keep the new action retry and limit options`() {
        val job = ScheduledJob(
            id = "id", url = "https://a.test/x", fileName = "x.bin", runAtEpochMs = 10,
            createdAt = 1, action = ScheduleAction.OPEN_URL, retryOnFailure = false, maxConcurrent = 2,
        )
        val decoded = SchedulerStore.decode(SchedulerStore.encode(job))
        assertEquals(job, decoded)
    }

    @Test
    fun `legacy five field scheduler rows still decode with defaults`() {
        val decoded = SchedulerStore.decode("id|https://a.test/x|name.bin|100|5")
        assertNotNull(decoded)
        val job = decoded!!
        assertEquals(ScheduleAction.DOWNLOAD, job.action)
        assertTrue(job.retryOnFailure)
        assertNull(job.maxConcurrent)
    }

    @Test
    fun `scheduler rejects a limit above the engine maximum`() = runBlocking {
        val store = SchedulerStore(context)
        assertFalse(store.add("https://a.test/x", null, 0, maxConcurrent = SchedulerStore.MAX_LIMIT + 1))
        assertFalse(store.add("https://a.test/x", null, 0, maxConcurrent = -1))
        assertTrue(store.add("https://a.test/x", null, 0, maxConcurrent = 0))
    }

    @Test
    fun `notification preferences default to hidden lock screen and per-job actions on`() {
        val defaults = TransferPreferencesModel()
        assertFalse(defaults.showOnLockScreen)
        assertTrue(defaults.perJobActions)
        assertFalse(defaults.skipEditorWebsite)
        assertFalse(defaults.skipEditorImage)
        assertFalse(defaults.skipEditorCaptured)
        assertFalse(defaults.skipEditorSilent)
    }
}
