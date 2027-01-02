package com.hyperdm.app.downloads

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.hyperdm.app.MainActivity
import com.hyperdm.app.R
import com.hyperdm.app.features.notifications.DownloadNotificationCommandRouter
import com.hyperdm.app.features.notifications.DownloadNotificationCommands
import com.hyperdm.app.features.notifications.DownloadNotificationPlanner
import com.hyperdm.app.features.notifications.JobDownloadNotificationCommand
import com.hyperdm.app.features.notifications.NotificationControl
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
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject

/**
 * Keeps the process foreground while transfers run.
 *
 * The summary notification (id [NOTIFICATION_ID]) shows aggregate progress plus persistent
 * Start all / Stop all controls, and each active or paused job also gets its own progress
 * notification with per-job Pause/Resume and Cancel intents (subject to [TransferPreferencesModel.perJobActions]).
 * Tapping any notification deep-links to Downloads. The service stops once the queue is idle.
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

    // Notification id -> job id currently posted as a per-job notification.
    private val postedJobNotifications = ConcurrentHashMap<Int, String>()

    // Job id -> allocated notification id. Ids are handed out monotonically so two jobs can never
    // collide on the same notification id (a hash-based id could), and the entry is released as
    // soon as the job's notification is cancelled.
    private val jobNotificationIds = ConcurrentHashMap<String, Int>()
    private val nextJobNotificationId = AtomicInteger(JOB_NOTIFICATION_BASE)

    /** True once startForeground() succeeded; guards the startForegroundService() contract. */
    @Volatile
    private var inForeground = false

    private val commandRouter: DownloadNotificationCommandRouter by lazy {
        DownloadNotificationCommandRouter(
            object : DownloadNotificationCommands {
                override suspend fun resume(id: String) = resumeJob(id)
                override suspend fun startAll() = queue.startAll()
                override suspend fun stopAll() = queue.stopAll()
            },
        )
    }

    override fun onCreate() {
        super.onCreate()
        syncLockScreenVisibility(this, prefs().showOnLockScreen)
        startInForeground(notification(getString(R.string.notification_starting), indeterminate = true))
        if (::preferences.isInitialized) {
            scope.launch {
                preferences.changes.collectLatest { model ->
                    syncLockScreenVisibility(this@DownloadForegroundService, model.showOnLockScreen)
                }
            }
        }
        scope.launch {
            repo.observeAll().collectLatest { jobs ->
                val active = jobs.filter { it.state in ACTIVE_STATES }
                // Paused jobs keep a per-job notification with Resume while the service runs.
                val notifiable = jobs.filter { it.state in NOTIFIABLE_STATES }
                val notifiableIds = notifiable.map { it.id }.toSet()
                // Drop per-job notifications for jobs that finished or were removed.
                postedJobNotifications.entries
                    .filter { it.value !in notifiableIds }
                    .forEach { (notificationId, jobId) ->
                        notifyManager().cancel(notificationId)
                        postedJobNotifications.remove(notificationId)
                        releaseJobNotificationId(jobId)
                    }
                notifiable.forEach { job -> postJobNotification(job) }
                if (active.isEmpty()) return@collectLatest
                acquireWakeLock()

                val summary = DownloadNotificationPlanner(
                    showOnLockScreen = prefs().showOnLockScreen,
                ).plan(active)
                val percent = summary.summary.progressPercent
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
            }
        }
        scope.launch {
            queue.activeCount.collect { count ->
                if (count > 0) {
                    acquireWakeLock()
                } else {
                    releaseWakeLock()
                    // Android 15+: leave no stale progress behind when nothing is active (2.20.5).
                    postedJobNotifications.keys.forEach { notifyManager().cancel(it) }
                    postedJobNotifications.clear()
                    jobNotificationIds.clear()
                    ServiceCompat.stopForeground(
                        this@DownloadForegroundService,
                        ServiceCompat.STOP_FOREGROUND_REMOVE,
                    )
                    inForeground = false
                    notifyManager().cancel(NOTIFICATION_ID)
                    stopSelf()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A service started via startForegroundService() must call startForeground() before
        // returning from onStartCommand(); onCreate normally does this, but re-assert it so a
        // failed or skipped onCreate path can never crash the process.
        if (!inForeground) {
            startInForeground(notification(getString(R.string.notification_starting), indeterminate = true))
        }
        when (intent?.action) {
            ACTION_START -> scope.launch { queue.startAll() }
            ACTION_PAUSE -> scope.launch { queue.pauseAll() }
            ACTION_CANCEL -> scope.launch { queue.stopAll() }
            ACTION_START_ALL -> scope.launch {
                commandRouter.dispatch(
                    JobDownloadNotificationCommand(null, NotificationControl.START_ALL),
                )
            }
            ACTION_STOP_ALL -> scope.launch {
                commandRouter.dispatch(
                    JobDownloadNotificationCommand(null, NotificationControl.STOP_ALL),
                )
            }
            ACTION_PAUSE_JOB -> {
                val id = intent.getStringExtra(EXTRA_JOB_ID) ?: return START_NOT_STICKY
                scope.launch {
                    val job = repo.get(id)
                    if (job != null && job.state in PAUSEABLE_STATES) queue.pause(id)
                }
            }
            ACTION_RESUME_JOB -> {
                val id = intent.getStringExtra(EXTRA_JOB_ID) ?: return START_NOT_STICKY
                scope.launch {
                    commandRouter.dispatch(
                        JobDownloadNotificationCommand(id, NotificationControl.RESUME),
                    )
                }
            }
            ACTION_CANCEL_JOB -> {
                val id = intent.getStringExtra(EXTRA_JOB_ID) ?: return START_NOT_STICKY
                scope.launch { queue.cancel(id) }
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
     * Stops immediately - the platform kills the service if it lingers - and asks the queue
     * to pause its runners on the queue's own scope, which outlives this service.
     */
    private fun handleSystemTimeout() {
        releaseWakeLock()
        queue.pauseActiveAsync()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        inForeground = false
        stopSelf()
    }

    override fun onDestroy() {
        releaseWakeLock()
        postedJobNotifications.keys.forEach { notifyManager().cancel(it) }
        postedJobNotifications.clear()
        jobNotificationIds.clear()
        scope.cancel()
        super.onDestroy()
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var lastWakeLockAcquireMs: Long = 0L

    private fun acquireWakeLock() {
        val lock = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as? PowerManager)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hyperdm:downloads")
            ?.apply { setReferenceCounted(false) }
            ?.also { wakeLock = it }
            ?: return
        val now = SystemClock.elapsedRealtime()
        if (!lock.isHeld || now - lastWakeLockAcquireMs >= WAKE_LOCK_RENEW_INTERVAL_MS) {
            runCatching {
                lock.acquire(WAKE_LOCK_TIMEOUT_MS)
                lastWakeLockAcquireMs = now
            }
        }
    }

    private fun releaseWakeLock() {
        val lock = wakeLock ?: return
        lastWakeLockAcquireMs = 0L
        if (lock.isHeld) {
            runCatching { lock.release() }
        }
    }

    private suspend fun resumeJob(id: String) {
        val job = repo.get(id) ?: return
        if (job.state == DownloadState.HELD) {
            queue.promoteHeld(id)
        } else {
            queue.retry(id)
        }
    }

    /** Stable per-job notification id, allocated once per job and released on cancel. */
    private fun jobNotificationId(jobId: String): Int =
        jobNotificationIds.computeIfAbsent(jobId) { nextJobNotificationId.getAndIncrement() }

    private fun releaseJobNotificationId(jobId: String) {
        jobNotificationIds.remove(jobId)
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
            .setOngoing(!paused)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setGroup(GROUP_DOWNLOADS)
            .setVisibility(NotificationChannels.visibility(prefs.showOnLockScreen))
            .setContentIntent(openAppIntent())
        // Action buttons on per-job notifications can be turned off (2.20.3).
        if (prefs.perJobActions) {
            if (paused || job.state in RESUMABLE_STATES) {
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
            paused -> builder.setProgress(100, percent ?: 0, false)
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
        inForeground = true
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
                android.R.drawable.ic_media_play,
                getString(R.string.notification_start_all),
                serviceIntent(ACTION_START, 0),
            )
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
        private const val TAG = "DownloadService"
        private const val CHANNEL_ID = NotificationChannels.DOWNLOADS
        private const val NOTIFICATION_ID = 4201
        private const val GROUP_DOWNLOADS = NotificationChannels.DOWNLOAD_GROUP
        private const val JOB_NOTIFICATION_BASE = 5200
        private const val WAKE_LOCK_TIMEOUT_MS = 30 * 60 * 1000L
        private const val WAKE_LOCK_RENEW_INTERVAL_MS = 10 * 60 * 1000L
        private const val ACTION_START = "com.hyperdm.app.downloads.START"
        private const val ACTION_PAUSE = "com.hyperdm.app.downloads.PAUSE"
        private const val ACTION_CANCEL = "com.hyperdm.app.downloads.CANCEL"
        private const val ACTION_PAUSE_JOB = "com.hyperdm.app.downloads.PAUSE_JOB"
        private const val ACTION_RESUME_JOB = "com.hyperdm.app.downloads.RESUME_JOB"
        private const val ACTION_CANCEL_JOB = "com.hyperdm.app.downloads.CANCEL_JOB"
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
        )
        private val NOTIFIABLE_STATES = ACTIVE_STATES + DownloadState.PAUSED

        fun start(context: Context) {
            val intent = Intent(context, DownloadForegroundService::class.java)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: IllegalStateException) {
                // API 31+ ForegroundServiceStartNotAllowedException: the app is backgrounded and
                // may not start a foreground service. Log without URL/PII and do not crash;
                // queued transfers resume when the app is next visible.
                Log.w(TAG, "foreground service start not allowed; transfers will resume when the app is visible", e)
            } catch (e: SecurityException) {
                Log.w(TAG, "foreground service start denied by the platform", e)
            }
        }

        /**
         * Creates any missing channels and updates lock-screen visibility on existing ones.
         * Recreating a channel alone does not change [android.app.NotificationChannel.lockscreenVisibility]
         * once that channel exists, so the existing channel must be updated explicitly.
         */
        fun syncLockScreenVisibility(context: Context, showOnLockScreen: Boolean) {
            NotificationChannels.createAll(context, showOnLockScreen)
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val visibility = NotificationChannels.visibility(showOnLockScreen)
            listOf(NotificationChannels.DOWNLOADS, NotificationChannels.SERVICE, NotificationChannels.EVENTS)
                .forEach { id ->
                    val channel = manager.getNotificationChannel(id) ?: return@forEach
                    if (channel.lockscreenVisibility != visibility) {
                        channel.lockscreenVisibility = visibility
                        manager.createNotificationChannel(channel)
                    }
                }
        }
    }
}
