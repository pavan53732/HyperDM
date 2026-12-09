package com.hyperdm.app.downloads

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.hyperdm.app.MainActivity
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.DownloadState
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Keeps the process foreground while transfers run.
 *
 * The notification shows aggregate progress for the active jobs and offers Pause and Cancel
 * actions (a tap opens the app). The service stops itself once the queue has no running job.
 */
@AndroidEntryPoint
class DownloadForegroundService : Service() {

    @Inject
    lateinit var queue: DownloadQueue

    @Inject
    lateinit var repo: DownloadJobRepository

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startInForeground(notification("Starting download…", indeterminate = true))
        scope.launch {
            repo.observeAll().collectLatest { jobs ->
                val active = jobs.filter { it.state in ACTIVE_STATES }
                if (active.isEmpty()) return@collectLatest
                val (downloaded, total) = progressOf(active)
                val percent = if (total > 0) ((downloaded * 100) / total).toInt().coerceIn(0, 100) else null
                val text = buildString {
                    append(active.size).append(if (active.size == 1) " download" else " downloads")
                    if (percent != null) append(" · ").append(percent).append('%')
                }
                notifyManager().notify(
                    NOTIFICATION_ID,
                    notification(text, progress = percent, indeterminate = percent == null),
                )
            }
        }
        scope.launch {
            queue.activeCount.collect { count ->
                if (count == 0) {
                    ServiceCompat.stopForeground(this@DownloadForegroundService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> scope.launch {
                activeJobs().filter { it.state in PAUSEABLE_STATES }.forEach { queue.pause(it.id) }
            }
            ACTION_CANCEL -> scope.launch {
                activeJobs().forEach { queue.cancel(it.id) }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun activeJobs(): List<DownloadJob> =
        repo.getAll().filter { it.state in ACTIVE_STATES }

    private fun progressOf(jobs: List<DownloadJob>): Pair<Long, Long> {
        var downloaded = 0L
        var total = 0L
        for (job in jobs) {
            downloaded += job.downloadedBytes
            if (job.totalBytes > 0) total += job.totalBytes
        }
        return downloaded to total
    }

    private fun startInForeground(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun notification(
        text: String,
        progress: Int? = null,
        indeterminate: Boolean = false,
    ): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("HyperDM download")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppIntent())
            .addAction(android.R.drawable.ic_media_pause, "Pause", serviceIntent(ACTION_PAUSE, 1))
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Cancel",
                serviceIntent(ACTION_CANCEL, 2),
            )
        when {
            indeterminate -> builder.setProgress(0, 0, true)
            progress != null -> builder.setProgress(100, progress, false)
        }
        return builder.build()
    }

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun serviceIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, DownloadForegroundService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun notifyManager(): NotificationManager =
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Downloads",
                NotificationManager.IMPORTANCE_LOW,
            )
            notifyManager().createNotificationChannel(channel)
        }
    }

    companion object {
        private const val CHANNEL_ID = "hyperdm_downloads"
        private const val NOTIFICATION_ID = 4201
        private const val ACTION_PAUSE = "com.hyperdm.app.downloads.PAUSE"
        private const val ACTION_CANCEL = "com.hyperdm.app.downloads.CANCEL"

        private val ACTIVE_STATES = setOf(
            DownloadState.QUEUED,
            DownloadState.RUNNING,
            DownloadState.RETRY_PENDING,
            DownloadState.FINALIZING,
        )
        private val PAUSEABLE_STATES = setOf(
            DownloadState.QUEUED,
            DownloadState.RUNNING,
            DownloadState.RETRY_PENDING,
        )

        fun start(context: Context) {
            val intent = Intent(context, DownloadForegroundService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
