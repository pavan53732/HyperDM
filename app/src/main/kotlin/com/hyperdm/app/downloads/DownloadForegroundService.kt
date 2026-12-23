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
import com.hyperdm.app.R
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.DownloadState
import com.hyperdm.downloads.TransferPreferencesModel
import com.hyperdm.downloads.TransferPreferencesProvider
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

/**
 * Keeps the process foreground while transfers run.
 *
 * The summary notification (id [NOTIFICATION_ID]) shows one aggregate line with the
 * transferred/total progress, and each active job also gets its own progress notification
 * with per-job Pause and Cancel intents. Tapping any notification sends a deep link to the
 * Downloads destination. The service stops itself once the queue has no running job.
 */
@AndroidEntryPoint
class DownloadForegroundService : Service() {

    @Inject
    lateinit var queue: DownloadQueue

    @Inject
    lateinit var repo: DownloadJobRepository

    @Inject
    lateinit var preferences: TransferPreferencesProvider

    /** Saved preferences, or defaults when the field was not injected (plain unit tests). */
    private fun prefs(): TransferPreferencesModel =
        runCatching { preferences.current() }.getOrNull() ?: TransferPreferencesModel()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // Notification id -> job id currently posted as a per-job notifications.
    private val postedJobNotifications = ConcurrentHashMap<Int, String>()

    override fun onCreate() {
        super.onCreate()
        NotificationChannels.createAll(this, prefs().showOnLockScreen)
        startInForeground(notification(getString(R.string.notification_starting), indeterminate = true))
        scope.launch {
            repo.observeAll().collectLatest { jobs ->
                val active = jobs.filter { it.state in ACTIVE_STATES }
                // Paused jobs keep a per-job notification with Resume while the service runs.
                val notifiable = jobs.filter { it.state in ACTIVE_STATES || it.state == DownloadState.PAUSED }
                val notifiableIds = notifiable.map { it.id }.toSet()
                // Drop per-job notifications for jobs that finished or were removed.
                postedJobNotifications.entries
                    .filter { it.value !in notifiableIds }
                    .forEach { (notificationId, _) ->
                        notifyManager().cancel(notificationId)
                        postedJobNotifications.remove(notificationId)
                    }
                if (active.isEmpty()) return@collectLatest

                val (downloaded, total) = progressOf(active)
                val percent = if (total > 0) ((downloaded * 100) / total).toInt().coerceIn(0, 100) else null
                val countText = resources.getQuantityString(
                    R.plurals.notification_active_downloads,
                    active.size,
                    active.size,
                )
                val text = if (percent != null) {
                    getString(R.string.notification_with_percent, countText, percent)
                } else {
                    countText
                }
                val lines = active.map { job ->
                    val jobPercent = jobPercent(job)
                    if (jobPercent != null) {
                        getString(R.string.notification_per_job, job.fileName, jobPercent)
                    } else {
                        job.fileName
                    }
                }
                notifyManager().notify(
                    NOTIFICATION_ID,
                    notification(
                        text = text,
                        progress = percent,
                        indeterminate = percent == null,
                        lines = lines,
                        allControls = true,
                    ),
                )
                notifiable.forEach { job -> postJobNotification(job) }
            }
        }
        scope.launch {
            queue.activeCount.collect { count ->
                if (count == 0) {
                    // Android 15+: leave no stale progress behind when nothing is active (2.20.5).
                    postedJobNotifications.keys.forEach { notifyManager().cancel(it) }
                    postedJobNotifications.clear()
                    ServiceCompat.stopForeground(this@DownloadForegroundService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    notifyManager().cancel(NOTIFICATION_ID)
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
            ACTION_PAUSE_JOB -> {
                val id = intent.getStringExtra(EXTRA_JOB_ID) ?: return START_NOT_STICKY
                scope.launch {
                    val job = repo.get(id)
                    if (job != null && job.state in PAUSEABLE_STATES) queue.pause(id)
                }
            }
            ACTION_CANCEL_JOB -> {
                val id = intent.getStringExtra(EXTRA_JOB_ID) ?: return START_NOT_STICKY
                scope.launch { queue.cancel(id) }
            }
            ACTION_RESUME_JOB -> {
                val id = intent.getStringExtra(EXTRA_JOB_ID) ?: return START_NOT_STICKY
                scope.launch { queue.retry(id) }
            }
            ACTION_STOP_ALL -> scope.launch {
                activeJobs().filter { it.state in PAUSEABLE_STATES }.forEach { queue.pause(it.id) }
            }
            ACTION_START_ALL -> scope.launch {
                repo.getAll()
                    .filter { it.state in RESUMABLE_STATES }
                    .forEach { queue.retry(it.id) }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** API 35 short-service timeout. This service is dataSync, so [onTimeout] handles it. */
    override fun onTimeout(startId: Int) {
        handleSystemTimeout()
    }

    /** API 35+: the dataSync budget is exhausted; the system stops the service within seconds. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        handleSystemTimeout()
    }

    /**
     * Stops immediately - the platform kills the process if the service lingers - and asks the
     * queue to pause its runners on the queue's own scope, which outlives this service, so the
     * transfers still checkpoint and appear as paused downloads.
     */
    private fun handleSystemTimeout() {
        queue.pauseActiveAsync()
        ServiceCompat.stopForeground(this@DownloadForegroundService, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        postedJobNotifications.keys.forEach { notifyManager().cancel(it) }
        postedJobNotifications.clear()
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

    private fun jobPercent(job: DownloadJob): Int? =
        if (job.totalBytes > 0) {
            ((job.downloadedBytes * 100) / job.totalBytes).toInt().coerceIn(0, 100)
        } else {
            null
        }

    private fun postJobNotification(job: DownloadJob) {
        val notificationId = jobNotificationId(job.id)
        val percent = jobPercent(job)
        val prefs = prefs()
        val paused = job.state == DownloadState.PAUSED
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(job.fileName)
            .setContentText(
                when {
                    paused -> getString(R.string.notification_job_paused)
                    percent != null -> getString(R.string.notification_job_progress, percent)
                    else -> getString(R.string.notification_starting)
                },
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setGroup(GROUP_DOWNLOADS)
            .setVisibility(NotificationChannels.visibility(prefs.showOnLockScreen))
            .setContentIntent(openAppIntent())
        // Action buttons on per-job notifications can be turned off (2.20.3).
        if (prefs.perJobActions) {
            if (paused) {
                builder.addAction(
                    android.R.drawable.ic_media_play,
                    getString(R.string.notification_job_resume, job.fileName),
                    serviceIntent(ACTION_RESUME_JOB, notificationId * 2, job.id),
                )
            } else if (job.state in PAUSEABLE_STATES) {
                builder.addAction(
                    android.R.drawable.ic_media_pause,
                    getString(R.string.notification_job_pause, job.fileName),
                    serviceIntent(ACTION_PAUSE_JOB, notificationId * 2, job.id),
                )
            }
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.notification_job_cancel, job.fileName),
                serviceIntent(ACTION_CANCEL_JOB, notificationId * 2 + 1, job.id),
            )
        }
        when {
            paused -> builder.setProgress(100, percent ?: 0, false).setOngoing(false)
            percent != null -> builder.setProgress(100, percent, false)
            else -> builder.setProgress(0, 0, true)
        }
        postedJobNotifications[notificationId] = job.id
        notifyManager().notify(notificationId, builder.build())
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
        lines: List<String> = emptyList(),
        allControls: Boolean = false,
    ): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setGroup(GROUP_DOWNLOADS)
            .setVisibility(NotificationChannels.visibility(prefs().showOnLockScreen))
            .setContentIntent(openAppIntent())
        if (allControls) {
            // Persistent all-download controls (2.20.4): Start all and Stop all.
            builder.addAction(
                android.R.drawable.ic_media_play,
                getString(R.string.notification_start_all),
                serviceIntent(ACTION_START_ALL, 3),
            )
            builder.addAction(
                android.R.drawable.ic_media_pause,
                getString(R.string.notification_stop_all),
                serviceIntent(ACTION_STOP_ALL, 4),
            )
        } else {
            builder.addAction(
                android.R.drawable.ic_media_pause,
                getString(R.string.notification_pause),
                serviceIntent(ACTION_PAUSE, 1),
            )
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.notification_cancel),
                serviceIntent(ACTION_CANCEL, 2),
            )
        }
        if (lines.isNotEmpty()) {
            val inbox = NotificationCompat.InboxStyle().setBigContentTitle(getString(R.string.notification_title))
            lines.forEach { inbox.addLine(it) }
            builder.setStyle(inbox)
        }
        when {
            indeterminate -> builder.setProgress(0, 0, true)
            progress != null -> builder.setProgress(100, progress, false)
        }
        return builder.build()
    }

    /**
     * Deep link to the Downloads destination. MainActivity owns navigation; it receives the
     * [ACTION_OPEN_DOWNLOADS] action with [EXTRA_OPEN_DESTINATION] = [DESTINATION_DOWNLOADS].
     */
    private fun openAppIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java)
            .setAction(ACTION_OPEN_DOWNLOADS)
            .putExtra(EXTRA_OPEN_DESTINATION, DESTINATION_DOWNLOADS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun serviceIntent(action: String, requestCode: Int, jobId: String? = null): PendingIntent {
        val intent = Intent(this, DownloadForegroundService::class.java).setAction(action)
        if (jobId != null) intent.putExtra(EXTRA_JOB_ID, jobId)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun notifyManager(): NotificationManager =
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    companion object {
        private const val CHANNEL_ID = NotificationChannels.DOWNLOADS
        private const val NOTIFICATION_ID = 4201
        private const val GROUP_DOWNLOADS = NotificationChannels.DOWNLOAD_GROUP
        private const val JOB_NOTIFICATION_BASE = 5200
        private const val ACTION_PAUSE = "com.hyperdm.app.downloads.PAUSE"
        private const val ACTION_CANCEL = "com.hyperdm.app.downloads.CANCEL"
        private const val ACTION_PAUSE_JOB = "com.hyperdm.app.downloads.PAUSE_JOB"
        private const val ACTION_CANCEL_JOB = "com.hyperdm.app.downloads.CANCEL_JOB"
        private const val ACTION_RESUME_JOB = "com.hyperdm.app.downloads.RESUME_JOB"
        private const val ACTION_START_ALL = "com.hyperdm.app.downloads.START_ALL"
        private const val ACTION_STOP_ALL = "com.hyperdm.app.downloads.STOP_ALL"
        private const val EXTRA_JOB_ID = "hyperdm.job.id"

        /** Deep link action for the Downloads destination, consumed by MainActivity. */
        const val ACTION_OPEN_DOWNLOADS = "com.hyperdm.app.downloads.OPEN_DOWNLOADS"
        const val EXTRA_OPEN_DESTINATION = "hyperdm.open.destination"
        const val DESTINATION_DOWNLOADS = "downloads"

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
        private val RESUMABLE_STATES = setOf(
            DownloadState.PAUSED,
            DownloadState.HELD,
            DownloadState.FAILED,
            DownloadState.ACTION_REQUIRED,
            DownloadState.RETRY_PENDING,
        )

        private fun jobNotificationId(jobId: String): Int =
            JOB_NOTIFICATION_BASE + (jobId.hashCode() and 0x7FFF)

        fun start(context: Context) {
            val intent = Intent(context, DownloadForegroundService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
