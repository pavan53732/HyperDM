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
import com.hyperdm.app.browser.PendingOpenUrl
import com.hyperdm.app.downloads.DownloadDestinationStore
import com.hyperdm.app.downloads.DownloadForegroundService
import com.hyperdm.app.downloads.NotificationChannels
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.DownloadState
import com.hyperdm.downloads.JobRunOptions
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/**
 * Runs due scheduled jobs. Started by [SchedulerAlarmReceiver] and the app.
 * [SchedulerRecoveryReceiver] re-registers alarms after boot but never starts the service.
 * Re-registers alarms on start, dispatches due jobs through [ScheduledDownloadDispatcher],
 * and applies per-job completion automation.
 */
@AndroidEntryPoint
class SchedulerRunService : Service() {
    @Inject lateinit var store: SchedulerStore
    @Inject lateinit var downloadQueue: DownloadQueue
    @Inject lateinit var repository: DownloadJobRepository
    @Inject lateinit var destinationStore: DownloadDestinationStore

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running) return START_STICKY
        running = true
        enterForeground(0)
        scope.launch {
            try {
                runCatching { store.rescheduleAll() }
                runDispatcher()
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                // Failed enqueues are retried by the bounded schedule or stay persisted.
            } finally {
                ServiceCompat.stopForeground(this@SchedulerRunService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                running = false
                stopSelf(startId)
            }
        }
        return START_STICKY
    }

    private suspend fun runDispatcher() {
        val executor = ScheduledQueueExecutor(downloadQueue, repository)
        val automation = CompletionAutomation(
            AndroidCompletionFileOperations(this), repository::upsert, repository::remove,
        )
        val observer = ScheduledCompletionObserver(repository.observeAll(), automation)
        val started = mutableListOf<Pair<String, CompletionAutomationOptions>>()
        val dispatcher = ScheduledDownloadDispatcher(
            enqueue = { scheduled ->
                val id = enqueueJob(scheduled)
                started += id to scheduled.completion
            },
            remove = store::remove,
            openUrl = { url -> openUrl(url) },
            pauseAll = executor::pauseAll,
        )
        var passes = 0
        while (passes < MAX_DISPATCH_PASSES) {
            passes++
            val before = started.size
            val result = dispatcher.dispatch(store.snapshot(), System.currentTimeMillis(), MAX_STARTS_PER_PASS)
            result.retryAt.forEach { (id, runAt) -> store.updateRunAt(id, runAt) }
            if (started.size == before) break
        }
        val observed = started.filter { (_, options) ->
            options.renameTo != null || options.moveToTreeUri != null || options.removeLink
        }
        if (observed.isNotEmpty()) {
            enterForeground(observed.size)
            coroutineScope {
                observed.map { (id, options) -> async { observer.observe(id, options) } }.awaitAll()
            }
        }
    }

    /** Enqueues with per-schedule [JobRunOptions] and the user's destination; returns the job id. */
    private suspend fun enqueueJob(scheduled: ScheduledJob): String {
        val id = UUID.nameUUIDFromBytes(scheduled.id.toByteArray()).toString()
        val host = runCatching { java.net.URI(scheduled.url).host }.getOrNull().orEmpty()
        val now = System.currentTimeMillis()
        val job = DownloadJob(
            id = id,
            url = scheduled.url,
            hostLabel = host,
            fileName = scheduled.fileName ?: scheduled.url.substringAfterLast('/').ifBlank { "download" },
            state = DownloadState.QUEUED,
            totalBytes = 0L,
            downloadedBytes = 0L,
            tempPath = null,
            publishedUri = null,
            destination = destinationStore.current(),
            errorReason = null,
            createdAt = now,
            updatedAt = now,
        )
        downloadQueue.enqueue(
            job,
            JobRunOptions(
                retryOnFailure = scheduled.retryOnFailure,
                maxConcurrent = scheduled.maxConcurrent,
            ),
        )
        return id
    }

    private fun openUrl(url: String) {
        // Post an open-link notification (reliable when background activity starts are blocked).
        val open = Intent(this, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setData(Uri.parse(url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(
            this, url.hashCode(), open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        NotificationChannels.createAll(this, showOnLockScreen = false)
        val notification: Notification = NotificationCompat.Builder(this, NotificationChannels.EVENTS)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(getString(R.string.scheduler2_open_ready_title))
            .setContentText(getString(R.string.scheduler2_open_ready_text))
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.notify(OPEN_EVENT_NOTIFICATION_BASE + (url.hashCode() and 0x7FF), notification)

        runCatching {
            PendingOpenUrl.set(url)
            startActivity(
                Intent(this, MainActivity::class.java)
                    .setAction(Intent.ACTION_VIEW)
                    .setData(Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    private fun enterForeground(active: Int) {
        NotificationChannels.createAll(this, showOnLockScreen = false)
        val content = PendingIntent.getActivity(
            this, 71,
            Intent(this, MainActivity::class.java).setAction(DownloadForegroundService.ACTION_OPEN_DOWNLOADS)
                .putExtra(DownloadForegroundService.EXTRA_OPEN_DESTINATION, DownloadForegroundService.DESTINATION_DOWNLOADS),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, NotificationChannels.SERVICE)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle(getString(R.string.scheduler2_running_title))
            .setContentText(
                if (active > 0) getString(R.string.wave6_scheduler_waiting, active)
                else getString(R.string.scheduler2_running_text),
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setVisibility(NotificationChannels.visibility(false))
            .setContentIntent(content)
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, SERVICE_NOTIFICATION_ID, notification, type)
    }

    /**
     * Android 15+ (API 35) time-limits `dataSync` foreground services. When the system times the
     * service out we tear down our own work and stop, instead of being killed mid-run.
     */
    override fun onTimeout(startId: Int) {
        handleForegroundTimeout(startId)
    }

    /** Android 16+ (API 36) variant that also reports the foreground service type. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        handleForegroundTimeout(startId)
    }

    private fun handleForegroundTimeout(startId: Int) {
        running = false
        scope.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_RUN_DUE = "com.hyperdm.app.scheduler.RUN_DUE"
        const val ACTION_RESCHEDULE = "com.hyperdm.app.scheduler.RESCHEDULE"
        private const val SERVICE_NOTIFICATION_ID = 4210
        private const val OPEN_EVENT_NOTIFICATION_BASE = 6200
        private const val MAX_STARTS_PER_PASS = 8
        private const val MAX_DISPATCH_PASSES = 64
    }
}
