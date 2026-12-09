package com.hyperdm.app.downloads

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadState
import kotlinx.coroutines.launch

/** Local filter over the job list; counts are derived from the live jobs. */
private enum class DownloadFilter(val label: String) {
    ALL("All"),
    ACTIVE("Active"),
    DONE("Done"),
    FAILED("Failed"),
}

private val DownloadState.isActive: Boolean
    get() = this == DownloadState.QUEUED || this == DownloadState.RUNNING ||
        this == DownloadState.RETRY_PENDING || this == DownloadState.HELD ||
        this == DownloadState.PAUSED || this == DownloadState.FINALIZING

private val DownloadState.isFailed: Boolean
    get() = this == DownloadState.FAILED || this == DownloadState.ACTION_REQUIRED

private fun DownloadJob.matches(filter: DownloadFilter): Boolean = when (filter) {
    DownloadFilter.ALL -> true
    DownloadFilter.ACTIVE -> state.isActive
    DownloadFilter.DONE -> state == DownloadState.COMPLETED
    DownloadFilter.FAILED -> state.isFailed
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(viewModel: DownloadsViewModel) {
    val jobs by viewModel.jobs.collectAsStateWithLifecycle()
    val destination by viewModel.destination.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var filter by rememberSaveable { mutableStateOf(DownloadFilter.ALL.name) }
    var showAddLink by rememberSaveable { mutableStateOf(false) }
    val activeFilter = DownloadFilter.entries.firstOrNull { it.name == filter } ?: DownloadFilter.ALL

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            // The grant is what actually authorizes writes; only remember a folder we kept.
            val persisted = runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }.isSuccess
            if (persisted) {
                viewModel.setDestination(uri.toString())
            } else {
                Toast.makeText(context, "Could not keep access to that folder", Toast.LENGTH_SHORT).show()
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Downloads") },
                actions = {
                    if (destination != null) {
                        TextButton(onClick = { viewModel.setDestination(null) }) { Text("Default folder") }
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showAddLink = true }) {
                Icon(Icons.Filled.Add, contentDescription = "Add link")
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            DestinationBar(
                label = destination?.let(::folderLabel) ?: "Downloads/HyperDM",
                onChange = { pickFolder.launch(null) },
            )
            FilterRow(
                selected = activeFilter,
                counts = DownloadFilter.entries.associateWith { f -> jobs.count { it.matches(f) } },
                onSelect = { filter = it.name },
            )
            HorizontalDivider()
            val visible = remember(jobs, activeFilter) { jobs.filter { it.matches(activeFilter) } }
            if (visible.isEmpty()) {
                EmptyState(activeFilter)
            } else {
                LazyColumn(
                    Modifier.fillMaxSize().padding(horizontal = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    // Bottom inset keeps the FAB from covering the last row.
                    contentPadding = PaddingValues(top = 12.dp, bottom = 88.dp),
                ) {
                    items(visible, key = { it.id }) { job ->
                        JobCard(
                            job = job,
                            onPause = { viewModel.pause(job) },
                            onCancel = { viewModel.cancel(job) },
                            onRetry = { viewModel.retry(job) },
                            onDownloadNow = { viewModel.downloadNow(job) },
                            onOpen = { viewModel.open(job) },
                        )
                    }
                }
            }
        }
    }

    if (showAddLink) {
        AddLinkDialog(
            isSupported = viewModel::isSupportedLink,
            onDismiss = { showAddLink = false },
            onAdd = { url, fileName ->
                val added = viewModel.addLink(url, fileName)
                if (added) {
                    showAddLink = false
                } else {
                    Toast.makeText(context, "Could not add that download", Toast.LENGTH_SHORT).show()
                }
                added
            },
        )
    }
}

@Composable
private fun AddLinkDialog(
    isSupported: (String) -> Boolean,
    onDismiss: () -> Unit,
    onAdd: suspend (url: String, fileName: String?) -> Boolean,
) {
    var url by rememberSaveable { mutableStateOf("") }
    var fileName by rememberSaveable { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val valid = isSupported(url)
    val showUrlError = url.isNotBlank() && !valid

    AlertDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        title = { Text("Add download link") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("URL") },
                    placeholder = { Text("https://example.com/file.mp4") },
                    singleLine = true,
                    isError = showUrlError,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Next,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (showUrlError) {
                    Text(
                        "Enter an http(s) link",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                OutlinedTextField(
                    value = fileName,
                    onValueChange = { fileName = it },
                    label = { Text("File name (optional)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid && !submitting,
                onClick = {
                    submitting = true
                    scope.launch {
                        // A false result (queue rejected the job) keeps the dialog open for a retry.
                        if (!onAdd(url.trim(), fileName.trim().takeIf { it.isNotEmpty() })) {
                            submitting = false
                        }
                    }
                },
            ) { Text("Download") }
        },
        dismissButton = {
            TextButton(enabled = !submitting, onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun DestinationBar(label: String, onChange: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Save to: $label",
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onChange) { Text("Change") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilterRow(
    selected: DownloadFilter,
    counts: Map<DownloadFilter, Int>,
    onSelect: (DownloadFilter) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DownloadFilter.entries.forEach { filter ->
            FilterChip(
                selected = filter == selected,
                onClick = { onSelect(filter) },
                label = { Text("${filter.label} (${counts[filter] ?: 0})") },
            )
        }
    }
}

@Composable
private fun EmptyState(filter: DownloadFilter) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                Icons.Filled.Download,
                contentDescription = null,
                modifier = Modifier.size(40.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.padding(4.dp))
            Text(
                if (filter == DownloadFilter.ALL) "No downloads yet" else "Nothing ${filter.label.lowercase()}",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                "Media you download from the browser appears here.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun JobCard(
    job: DownloadJob,
    onPause: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onDownloadNow: () -> Unit,
    onOpen: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.medium,
        tonalElevation = 1.dp,
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = job.state.icon(),
                    contentDescription = null,
                    tint = job.state.tint(),
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = job.fileName,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = statusLine(job),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (job.state != DownloadState.COMPLETED && job.state != DownloadState.FINALIZING) {
                    IconButton(onClick = onCancel) {
                        Icon(Icons.Filled.Close, contentDescription = "Cancel download")
                    }
                }
            }
            if (job.state == DownloadState.RUNNING || job.state == DownloadState.FINALIZING) {
                if (job.totalBytes > 0) {
                    LinearProgressIndicator(
                        progress = { (job.downloadedBytes.toFloat() / job.totalBytes).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                }
            }
            job.errorReason?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                when (job.state) {
                    DownloadState.COMPLETED -> ActionButton("Open", Icons.Filled.Download, onOpen)
                    DownloadState.QUEUED, DownloadState.RUNNING, DownloadState.RETRY_PENDING ->
                        ActionButton("Pause", Icons.Filled.Pause, onPause)
                    DownloadState.HELD -> ActionButton("Download now", Icons.Filled.PlayArrow, onDownloadNow)
                    DownloadState.PAUSED -> ActionButton("Resume", Icons.Filled.PlayArrow, onRetry)
                    DownloadState.FAILED, DownloadState.ACTION_REQUIRED ->
                        ActionButton("Retry", Icons.Filled.Refresh, onRetry)
                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun ActionButton(label: String, icon: ImageVector, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(label)
    }
}

private fun statusLine(job: DownloadJob): String {
    val size = when {
        job.totalBytes > 0 -> "${bytes(job.downloadedBytes)} / ${bytes(job.totalBytes)}"
        job.downloadedBytes > 0 -> bytes(job.downloadedBytes)
        else -> ""
    }
    return listOf(job.state.name.lowercase().replace('_', ' '), job.hostLabel, size)
        .filter { it.isNotBlank() }
        .joinToString(" · ")
}

private fun bytes(value: Long): String = when {
    value >= 1_000_000_000 -> "%.1f GB".format(value / 1_000_000_000.0)
    value >= 1_000_000 -> "%.1f MB".format(value / 1_000_000.0)
    value >= 1_000 -> "%.0f KB".format(value / 1_000.0)
    else -> "$value B"
}

private fun DownloadState.icon(): ImageVector = when {
    this == DownloadState.COMPLETED -> Icons.Filled.Check
    this == DownloadState.FAILED || this == DownloadState.ACTION_REQUIRED -> Icons.Filled.Close
    this == DownloadState.RUNNING -> Icons.Filled.Download
    else -> Icons.Filled.PlayArrow
}

@Composable
private fun DownloadState.tint() = when {
    this == DownloadState.COMPLETED -> MaterialTheme.colorScheme.secondary
    this == DownloadState.FAILED || this == DownloadState.ACTION_REQUIRED -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.primary
}

/** Human-readable tail of a SAF tree URI (`content://…/tree/primary%3ADownload%2FHyperDM`). */
private fun folderLabel(treeUri: String): String {
    val segment = Uri.parse(treeUri).lastPathSegment ?: return treeUri
    return Uri.decode(segment).substringAfter(':').ifBlank { treeUri }
}
