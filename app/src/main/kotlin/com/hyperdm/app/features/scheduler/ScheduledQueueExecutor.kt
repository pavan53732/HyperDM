package com.hyperdm.app.features.scheduler

import android.content.Context
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.downloads.DownloadQueue
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.net.URI
import java.util.UUID

@EntryPoint
@InstallIn(SingletonComponent::class)
interface SchedulerDependencies {
    fun store(): SchedulerStore
    fun queue(): DownloadQueue
    fun repository(): DownloadJobRepository
}

internal fun Context.schedulerDependencies(): SchedulerDependencies =
    EntryPointAccessors.fromApplication(applicationContext, SchedulerDependencies::class.java)

class ScheduledQueueExecutor(
    private val queue: DownloadQueue,
    private val repository: DownloadJobRepository,
) {
    suspend fun enqueue(scheduled: ScheduledJob): String {
        val id = UUID.nameUUIDFromBytes(scheduled.id.toByteArray()).toString()
        val job = DownloadJob(
            id = id,
            url = scheduled.url,
            hostLabel = URI(scheduled.url).host ?: "Download",
            fileName = scheduled.fileName ?: "download",
            destination = null,
            state = com.hyperdm.downloads.DownloadState.QUEUED,
            totalBytes = 0,
            downloadedBytes = 0,
            tempPath = null,
            publishedUri = null,
            errorReason = null,
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
        )
        queue.enqueue(job)
        return id
    }

    suspend fun pauseAll() {
        repository.getAll().forEach { queue.pause(it.id) }
    }
}
