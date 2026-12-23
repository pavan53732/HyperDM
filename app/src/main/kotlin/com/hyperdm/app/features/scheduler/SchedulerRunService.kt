package com.hyperdm.app.features.scheduler

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.hyperdm.app.downloads.DownloadDestinationStore
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.DownloadState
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
 * Background runner for scheduled jobs. Started by [SchedulerAlarmReceiver] (and directly by
 * the app when a job's time has already passed). Enqueues each due scheduled job into the
 * [DownloadQueue] and removes it from [SchedulerStore].
 */
@AndroidEntryPoint
class SchedulerRunService : Service() {

    @Inject lateinit var schedulerStore: SchedulerStore
    @Inject lateinit var downloadQueue: DownloadQueue
    @Inject lateinit var destinationStore: DownloadDestinationStore

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        scope.launch {
            runDue()
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private suspend fun runDue() {
        val now = System.currentTimeMillis()
        val due = schedulerStore.jobs.first().filter { it.runAtEpochMs <= now }
        for (job in due) {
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
            runCatching { downloadQueue.enqueue(downloadJob) }
            schedulerStore.remove(job.id)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
