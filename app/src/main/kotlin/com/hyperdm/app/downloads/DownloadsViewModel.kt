package com.hyperdm.app.downloads

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.downloads.DownloadQueue
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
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