package com.hyperdm.app.downloads

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.text.style.TextAlign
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
        val visible = remember(jobs, activeFilter) { jobs.filter { it.matches(activeFilter) } }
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
            if (visible.isNotEmpty()) {
                SummaryStrip(visible)
            }
            HorizontalDivider()
            if (visible.isEmpty()) {
                EmptyState(activeFilter, onAddLink = { showAddLink = true })
            } else {
                // The All view groups by state; a single keyed LazyColumn still lays it out,
                // with section headers as ordinary items.
                val rows = remember(visible, activeFilter) {
                    buildRows(visible, grouped = activeFilter == DownloadFilter.ALL)
                }
                LazyColumn(
                    Modifier.fillMaxSize().padding(horizontal = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    // Bottom inset keeps the FAB from covering the last row.
                    contentPadding = PaddingValues(top = 12.dp, bottom = 88.dp),
                ) {
                    items(rows, key = { it.key }) { row ->
                        when (row) {
                            is DownloadRow.Section -> SectionHeader(row.state, row.count)
                            is DownloadRow.Job -> JobCard(
                                job = row.job,
                                onPause = { viewModel.pause(row.job) },
                                onCancel = { viewModel.cancel(row.job) },
                                onRetry = { viewModel.retry(row.job) },
                                onDownloadNow = { viewModel.downloadNow(row.job) },
                                onOpen = { viewModel.open(row.job) },
                            )
                        }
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
        Modifier
            .fillMaxWidth()
            // Four counted chips can exceed a 360 dp width; scroll instead of clipping.
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 6.dp),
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

/** "N jobs · M active · X downloaded", derived from the currently visible jobs. */
@Composable
private fun SummaryStrip(jobs: List<DownloadJob>) {
    val active = jobs.count { it.state.isActive }
    val downloaded = jobs.sumOf { it.downloadedBytes }
    val jobsLabel = if (jobs.size == 1) "1 job" else "${jobs.size} jobs"
    Text(
        text = "$jobsLabel · $active active · ${bytes(downloaded)} downloaded",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

@Composable
private fun EmptyState(filter: DownloadFilter, onAddLink: () -> Unit) {
    val (icon, title, hint) = when (filter) {
        DownloadFilter.ALL -> Triple(
            Icons.Filled.Download,
            "No downloads yet",
            "Links you download from the browser appear here.",
        )
        DownloadFilter.ACTIVE -> Triple(
            Icons.Filled.Schedule,
            "Nothing in progress",
            "Queued and running downloads show up here.",
        )
        DownloadFilter.DONE -> Triple(
            Icons.Filled.Check,
            "Nothing completed",
            "Finished downloads land here, ready to open.",
        )
        DownloadFilter.FAILED -> Triple(
            Icons.Filled.ErrorOutline,
            "No failed downloads",
            "Jobs that need attention appear here.",
        )
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                hint,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            FilledTonalButton(onClick = onAddLink) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Add link")
            }
        }
    }
}

/** A header or a job in the single LazyColumn; [key] keeps both stable across updates. */
private sealed interface DownloadRow {
    val key: String

    data class Section(val state: DownloadState, val count: Int) : DownloadRow {
        override val key: String get() = "section:${state.name}"
    }

    data class Job(val job: DownloadJob) : DownloadRow {
        override val key: String get() = "job:${job.id}"
    }
}

/** Active transfers first, finished ones last, so a running job is never buried. */
private val sectionOrder: List<DownloadState> = listOf(
    DownloadState.RUNNING,
    DownloadState.FINALIZING,
    DownloadState.QUEUED,
    DownloadState.RETRY_PENDING,
    DownloadState.HELD,
    DownloadState.PAUSED,
    DownloadState.ACTION_REQUIRED,
    DownloadState.FAILED,
    DownloadState.COMPLETED,
    DownloadState.CANCELLED,
)

private fun buildRows(jobs: List<DownloadJob>, grouped: Boolean): List<DownloadRow> {
    if (!grouped) return jobs.map(DownloadRow::Job)
    val byState = jobs.groupBy { it.state }
    return sectionOrder.flatMap { state ->
        val group = byState[state].orEmpty()
        if (group.isEmpty()) {
            emptyList()
        } else {
            listOf(DownloadRow.Section(state, group.size)) + group.map(DownloadRow::Job)
        }
    }
}

@Composable
private fun SectionHeader(state: DownloadState, count: Int) {
    Text(
        text = "${state.label()} · $count",
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp),
    )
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
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        tonalElevation = 1.dp,
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 12.dp, top = 10.dp, end = 4.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StateBadge(job.state)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = job.fileName,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = metaLine(job),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    when (job.state) {
                        DownloadState.COMPLETED ->
                            JobAction(Icons.Filled.OpenInNew, "Open file", onOpen)
                        DownloadState.QUEUED, DownloadState.RUNNING, DownloadState.RETRY_PENDING ->
                            JobAction(Icons.Filled.Pause, "Pause download", onPause)
                        DownloadState.HELD ->
                            JobAction(Icons.Filled.PlayArrow, "Download now", onDownloadNow)
                        DownloadState.PAUSED ->
                            JobAction(Icons.Filled.PlayArrow, "Resume download", onRetry)
                        DownloadState.FAILED, DownloadState.ACTION_REQUIRED ->
                            JobAction(Icons.Filled.Refresh, "Retry download", onRetry)
                        DownloadState.FINALIZING, DownloadState.CANCELLED -> Unit
                    }
                    if (job.state != DownloadState.COMPLETED && job.state != DownloadState.FINALIZING) {
                        JobAction(Icons.Filled.Close, "Cancel download", onCancel)
                    }
                }
            }
            if (job.showsProgress()) {
                JobProgress(job)
            }
            job.errorReason?.takeIf { it.isNotBlank() }?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 4.dp, end = 8.dp),
                )
            }
        }
    }
}

/** Circular state glyph; the container/content pair comes from the theme's color roles. */
@Composable
private fun StateBadge(state: DownloadState) {
    val container = when {
        state == DownloadState.COMPLETED -> MaterialTheme.colorScheme.secondaryContainer
        state == DownloadState.FAILED || state == DownloadState.ACTION_REQUIRED ->
            MaterialTheme.colorScheme.errorContainer
        state == DownloadState.RUNNING || state == DownloadState.FINALIZING ->
            MaterialTheme.colorScheme.primaryContainer
        state == DownloadState.PAUSED || state == DownloadState.HELD ->
            MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val content = when {
        state == DownloadState.COMPLETED -> MaterialTheme.colorScheme.onSecondaryContainer
        state == DownloadState.FAILED || state == DownloadState.ACTION_REQUIRED ->
            MaterialTheme.colorScheme.onErrorContainer
        state == DownloadState.RUNNING || state == DownloadState.FINALIZING ->
            MaterialTheme.colorScheme.onPrimaryContainer
        state == DownloadState.PAUSED || state == DownloadState.HELD ->
            MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(
        Modifier.size(40.dp).background(container, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = state.icon(),
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun JobProgress(job: DownloadJob) {
    val known = job.totalBytes > 0
    val fraction = if (known) {
        (job.downloadedBytes.toFloat() / job.totalBytes).coerceIn(0f, 1f)
    } else {
        0f
    }
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (known) {
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.weight(1f).height(4.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "${(fraction * 100).toInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LinearProgressIndicator(Modifier.weight(1f).height(4.dp))
        }
    }
}

@Composable
private fun JobAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(22.dp))
    }
}

private fun DownloadJob.showsProgress(): Boolean = when (state) {
    DownloadState.RUNNING, DownloadState.FINALIZING -> true
    DownloadState.COMPLETED, DownloadState.CANCELLED, DownloadState.QUEUED -> false
    else -> totalBytes > 0 && downloadedBytes > 0
}

private fun metaLine(job: DownloadJob): String =
    listOf(job.state.label(), job.hostLabel, sizeLabel(job))
        .filter { it.isNotBlank() }
        .joinToString(" · ")

private fun sizeLabel(job: DownloadJob): String = when {
    job.state == DownloadState.COMPLETED && job.totalBytes > 0 -> bytes(job.totalBytes)
    job.totalBytes > 0 -> "${bytes(job.downloadedBytes)} / ${bytes(job.totalBytes)}"
    job.downloadedBytes > 0 -> bytes(job.downloadedBytes)
    else -> ""
}

private fun bytes(value: Long): String = when {
    value >= 1_000_000_000 -> "%.1f GB".format(value / 1_000_000_000.0)
    value >= 1_000_000 -> "%.1f MB".format(value / 1_000_000.0)
    value >= 1_000 -> "%.0f KB".format(value / 1_000.0)
    else -> "$value B"
}

private fun DownloadState.label(): String = when (this) {
    DownloadState.QUEUED -> "Queued"
    DownloadState.HELD -> "Held"
    DownloadState.RUNNING -> "Running"
    DownloadState.PAUSED -> "Paused"
    DownloadState.RETRY_PENDING -> "Retrying"
    DownloadState.FINALIZING -> "Finishing"
    DownloadState.COMPLETED -> "Completed"
    DownloadState.FAILED -> "Failed"
    DownloadState.ACTION_REQUIRED -> "Needs action"
    DownloadState.CANCELLED -> "Cancelled"
}

private fun DownloadState.icon(): ImageVector = when (this) {
    DownloadState.COMPLETED -> Icons.Filled.Check
    DownloadState.FAILED, DownloadState.ACTION_REQUIRED -> Icons.Filled.ErrorOutline
    DownloadState.RUNNING, DownloadState.FINALIZING -> Icons.Filled.Download
    DownloadState.PAUSED -> Icons.Filled.Pause
    DownloadState.HELD, DownloadState.QUEUED, DownloadState.RETRY_PENDING -> Icons.Filled.Schedule
    DownloadState.CANCELLED -> Icons.Filled.Close
}

/** Human-readable tail of a SAF tree URI (`content://…/tree/primary%3ADownload%2FHyperDM`). */
private fun folderLabel(treeUri: String): String {
    val segment = Uri.parse(treeUri).lastPathSegment ?: return treeUri
    return Uri.decode(segment).substringAfter(':').ifBlank { treeUri }
}
