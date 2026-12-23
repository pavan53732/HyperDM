package com.hyperdm.app.features.scheduler

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.hyperdm.app.MainActivity
import com.hyperdm.app.R
import com.hyperdm.app.downloads.DownloadDestinationStore
import com.hyperdm.app.downloads.NotificationChannels
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.DownloadState
import com.hyperdm.downloads.JobRunOptions
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/**
 * Runs scheduled jobs. Started as a short foreground service by [SchedulerAlarmReceiver],
 * [SchedulerBootReceiver] and the app when a job's time has passed.
 *
 * On every start it re-registers alarms for all stored jobs, then handles the due ones:
 * a DOWNLOAD job is enqueued into [DownloadQueue] with its own retry and concurrency options,
 * and an OPEN_URL job posts a notification whose tap opens the link (2.19.3, 2.19.4).
 * Handled jobs are removed from [SchedulerStore].
 */
@AndroidEntryPoint
class SchedulerRunService : Service() {

    @Inject lateinit var schedulerStore: SchedulerStore
    @Inject lateinit var downloadQueue: DownloadQueue
    @Inject lateinit var destinationStore: DownloadDestinationStore

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        enterForeground()
        scope.launch {
            runCatching { schedulerStore.rescheduleAll() }
            runCatching { runDue() }
            ServiceCompat.stopForeground(this@SchedulerRunService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun enterForeground() {
        NotificationChannels.createAll(this, showOnLockScreen = false)
        val notification = NotificationCompat.Builder(this, NotificationChannels.SERVICE)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle(getString(R.string.scheduler2_running_title))
            .setContentText(getString(R.string.scheduler2_running_text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setVisibility(NotificationChannels.visibility(false))
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, SERVICE_NOTIFICATION_ID, notification, type)
    }

    private suspend fun runDue() {
        val now = System.currentTimeMillis()
        val due = schedulerStore.jobs.first().filter { it.runAtEpochMs <= now }
        for (job in due) {
            when (job.action) {
                ScheduleAction.OPEN_URL -> postOpenEvent(job)
                ScheduleAction.DOWNLOAD -> enqueue(job)
            }
            schedulerStore.remove(job.id)
        }
    }

    private suspend fun enqueue(job: ScheduledJob) {
        val host = runCatching { java.net.URI(job.url).host }.getOrNull().orEmpty()
        val downloadJob = DownloadJob(
            id = UUID.randomUUID().toString(),
            url = job.url,
            hostLabel = host,
            fileName = job.fileName ?: job.url.substringAfterLast('/').ifBlank { "download" },
            state = DownloadState.QUEUED,
            totalBytes = 0L,
            downloadedBytes = 0L,
            tempPath = null,
            publishedUri = null,
            destination = destinationStore.current(),
            errorReason = null,
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
        )
        runCatching {
            downloadQueue.enqueue(
                downloadJob,
                JobRunOptions(
                    retryOnFailure = job.retryOnFailure,
                    maxConcurrent = job.maxConcurrent,
                ),
            )
        }
    }

    /** Posts an "open link" event; the tap sends a VIEW intent for the clean link. */
    private fun postOpenEvent(job: ScheduledJob) {
        val open = Intent(this, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setData(Uri.parse(job.url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(
            this,
            job.id.hashCode(),
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification: Notification = NotificationCompat.Builder(this, NotificationChannels.EVENTS)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(getString(R.string.scheduler2_open_ready_title))
            .setContentText(getString(R.string.scheduler2_open_ready_text))
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(EVENT_NOTIFICATION_BASE + (job.id.hashCode() and 0x7FF), notification)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_RUN_DUE = "com.hyperdm.app.scheduler.RUN_DUE"
        const val ACTION_RESCHEDULE = "com.hyperdm.app.scheduler.RESCHEDULE"
        private const val SERVICE_NOTIFICATION_ID = 4210
        private const val EVENT_NOTIFICATION_BASE = 6200
    }
}
