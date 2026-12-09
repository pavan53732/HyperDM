package com.hyperdm.app.downloads

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.core.network.UrlRedaction
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.DownloadState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.net.URI
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
class DownloadsViewModel @Inject constructor(
    private val application: Application,
    repo: DownloadJobRepository,
    private val queue: DownloadQueue,
    private val destinationStore: DownloadDestinationStore,
) : AndroidViewModel(application) {

    val jobs = repo.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Persisted SAF tree URI, or null for the default MediaStore destination. */
    val destination = destinationStore.treeUri

    fun setDestination(treeUri: String?) = destinationStore.setTreeUri(treeUri)

    /** True when [url] is an http(s) link with a host, i.e. something the queue can fetch. */
    fun isSupportedLink(url: String): Boolean {
        val uri = Uri.parse(url.trim())
        val scheme = uri.scheme?.lowercase()
        return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
    }

    /**
     * Queues a manually entered link and starts the foreground service that keeps it running.
     *
     * Returns false when [url] is not an http(s) link or the queue rejects the job; the caller
     * keeps its dialog open in that case. The job snapshots the current destination so a later
     * destination change never moves it.
     */
    suspend fun addLink(url: String, fileName: String?): Boolean {
        val link = url.trim()
        if (!isSupportedLink(link)) return false
        val now = System.currentTimeMillis()
        val job = DownloadJob(
            id = UUID.randomUUID().toString(),
            url = link,
            hostLabel = UrlRedaction.hostLabel(link),
            fileName = fileName?.trim()?.takeIf { it.isNotEmpty() } ?: fileNameFromUrl(link, now),
            state = DownloadState.QUEUED,
            totalBytes = 0L,
            downloadedBytes = 0L,
            tempPath = null,
            publishedUri = null,
            destination = destinationStore.current(),
            errorReason = null,
            createdAt = now,
            updatedAt = now,
            tabId = null,
            documentId = null,
        )
        val enqueued = try {
            queue.enqueue(job)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (!enqueued) return false
        // The job is queued even if the foreground service cannot start (e.g. a background
        // restriction), so a failure here must not surface as "could not add".
        try {
            DownloadForegroundService.start(application)
        } catch (_: Exception) {
            // The in-process queue continues; the notification is best effort.
        }
        return true
    }

    /** Last path segment of [url], or a timestamped placeholder when it has none. */
    private fun fileNameFromUrl(url: String, now: Long): String =
        runCatching { URI(url).path }
            .getOrNull()
            ?.substringAfterLast('/')
            ?.takeIf { it.isNotBlank() }
            ?: "download-$now"

    init {
        viewModelScope.launch { queue.recover() }
    }

    fun pause(job: DownloadJob) {
        viewModelScope.launch { queue.pause(job.id) }
    }

    fun cancel(job: DownloadJob) {
        viewModelScope.launch { queue.cancel(job.id) }
    }

    fun retry(job: DownloadJob) {
        viewModelScope.launch {
            if (queue.retry(job.id)) DownloadForegroundService.start(application)
        }
    }

    /** Starts a job saved for later (HELD). */
    fun downloadNow(job: DownloadJob) {
        viewModelScope.launch {
            if (queue.promoteHeld(job.id)) DownloadForegroundService.start(application)
        }
    }

    fun open(job: DownloadJob) {
        val uri = job.publishedUri ?: return
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(uri), "video/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            application.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(application, "No player found for this file", Toast.LENGTH_SHORT).show()
        }
    }
}