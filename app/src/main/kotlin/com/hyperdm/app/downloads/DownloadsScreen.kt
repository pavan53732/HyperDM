package com.hyperdm.app.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadState

@Composable
fun DownloadsScreen(viewModel: DownloadsViewModel) {
    val jobs by viewModel.jobs.collectAsStateWithLifecycle()

    Surface(Modifier.fillMaxSize()) {
        if (jobs.isEmpty()) {
            Text(
                "No downloads yet.",
                modifier = Modifier.padding(24.dp),
                style = MaterialTheme.typography.bodyLarge,
            )
        } else {
            LazyColumn(
                Modifier.fillMaxSize().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(jobs, key = { it.id }) { job ->
                    JobRow(
                        job = job,
                        onPause = { viewModel.pause(job) },
                        onCancel = { viewModel.cancel(job) },
                        onRetry = { viewModel.retry(job) },
                        onOpen = { viewModel.open(job) },
                    )
                }
            }
        }
    }
}

@Composable
private fun JobRow(
    job: DownloadJob,
    onPause: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onOpen: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text(
                text = job.fileName,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${job.state.name} · ${job.hostLabel}",
                style = MaterialTheme.typography.bodySmall,
            )
            if (job.state == DownloadState.RUNNING && job.totalBytes > 0) {
                LinearProgressIndicator(
                    progress = (job.downloadedBytes.toFloat() / job.totalBytes).coerceIn(0f, 1f),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                )
            }
            job.errorReason?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                when (job.state) {
                    DownloadState.COMPLETED -> Button(onClick = onOpen) { Text("Open") }
                    DownloadState.QUEUED, DownloadState.RUNNING -> Button(onClick = onPause) { Text("Pause") }
                    DownloadState.PAUSED -> Button(onClick = onRetry) { Text("Resume") }
                    DownloadState.FAILED -> Button(onClick = onRetry) { Text("Retry") }
                    else -> {}
                }
                if (job.state != DownloadState.COMPLETED && job.state != DownloadState.FINALIZING) {
                    TextButton(onClick = onCancel) { Text("Cancel") }
                }
            }
        }
    }
}