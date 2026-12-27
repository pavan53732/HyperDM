package com.hyperdm.app.features.torrent

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.R
import com.hyperdm.app.ui.resolve
import com.hyperdm.downloads.torrent.TorrentFileEntry
import com.hyperdm.downloads.torrent.TorrentJobState
import com.hyperdm.downloads.torrent.TorrentJobStatus
import com.hyperdm.downloads.torrent.TorrentPriority
import com.hyperdm.downloads.torrent.TorrentRemovalMode
import kotlin.math.roundToInt

private val TouchTarget = 48.dp

/**
 * Torrents screen (catalog 2.10.4, 2.10.5, 2.10.10 and the UI parts of 2.10.1–2.10.12).
 *
 * All state comes from [TorrentViewModel.ui]; every control calls a ViewModel action that reaches
 * `TorrentEngine`. Every visible string is resolved from `strings_wave11.xml`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TorrentScreen(
    onBack: () -> Unit,
    viewModel: TorrentViewModel = hiltViewModel(),
) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var showAddDialog by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is TorrentUiEvent.Notice -> {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(event.text.resolveFor(context))
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.w11_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.w11_back),
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = viewModel::toggleSelectionMode,
                        enabled = state.jobs.isNotEmpty(),
                    ) {
                        Icon(
                            Icons.Filled.Checklist,
                            contentDescription = stringResource(R.string.w11_select_mode),
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            if (!state.selectionMode && !state.engineUnavailable) {
                FloatingActionButton(onClick = { showAddDialog = true }) {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = stringResource(R.string.w11_add_torrent),
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            SearchAndFilterBar(
                state = state,
                onQueryChange = viewModel::setSearchQuery,
                onStatusFilter = viewModel::setStatusFilter,
                onSortOption = viewModel::setSortOption,
                onToggleDirection = viewModel::toggleSortDirection,
                onToggleLayout = viewModel::toggleLayout,
            )
            if (state.selectionMode) {
                SelectionBar(
                    state = state,
                    onSelectAll = viewModel::selectAllVisible,
                    onPause = viewModel::bulkPauseSelected,
                    onResume = viewModel::bulkResumeSelected,
                    onRemove = viewModel::bulkRemoveSelected,
                    onClear = viewModel::clearSelection,
                )
            }
            Box(modifier = Modifier.fillMaxSize()) {
                when (state.listState) {
                    TorrentListState.LOADING -> LoadingState()
                    TorrentListState.ERROR -> ErrorState(
                        message = state.loadError?.toUiText()?.resolve()
                            ?: stringResource(R.string.w11_error_engine),
                        canRetry = state.canRetryLoad,
                        onRetry = viewModel::retryLoad,
                    )
                    TorrentListState.EMPTY -> EmptyState(
                        canAdd = !state.engineUnavailable,
                        onAdd = { showAddDialog = true },
                    )
                    TorrentListState.NO_MATCHES -> NoMatchesState(onClearFilters = viewModel::clearFilters)
                    TorrentListState.CONTENT -> TorrentList(
                        state = state,
                        onToggleSelection = viewModel::toggleJobSelection,
                        onOpenDetails = viewModel::openJobDetails,
                        onPause = viewModel::pauseJob,
                        onResume = viewModel::resumeJob,
                        onRecheck = viewModel::forceRecheckJob,
                        onRemove = viewModel::requestRemoveJob,
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        AddTorrentDialog(
            state = state,
            viewModel = viewModel,
            onDismiss = { showAddDialog = false },
        )
    }

    state.detailJob?.let { job ->
        TorrentFilesDialog(
            job = job,
            isBusy = job.id in state.busyJobIds,
            engineUnavailable = state.engineUnavailable,
            viewModel = viewModel,
            onDismiss = viewModel::closeJobDetails,
        )
    }

    state.pendingRemoval?.let { pending ->
        RemoveTorrentDialog(
            pending = pending,
            jobs = state.jobs.filter { it.id in pending.jobIds },
            onKeepFiles = { viewModel.confirmRemove(TorrentRemovalMode.KEEP_FILES) },
            onDeleteFiles = { viewModel.confirmRemove(TorrentRemovalMode.DELETE_TORRENT_FILES) },
            onCancel = viewModel::cancelRemove,
        )
    }
}

@Composable
private fun SearchAndFilterBar(
    state: TorrentUiState,
    onQueryChange: (String) -> Unit,
    onStatusFilter: (TorrentStatusFilter) -> Unit,
    onSortOption: (TorrentSortOption) -> Unit,
    onToggleDirection: () -> Unit,
    onToggleLayout: () -> Unit,
) {
    var sortMenuOpen by remember { mutableStateOf(false) }
    val sortLabel = stringResource(state.sortOption.labelRes)
    val ascending = state.sortDirection == TorrentSortDirection.ASCENDING
    val ascendingDescription = stringResource(R.string.w11_sort_direction_ascending_cd)
    val descendingDescription = stringResource(R.string.w11_sort_direction_descending_cd)
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        OutlinedTextField(
            value = state.searchQuery,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.w11_search_hint)) },
            singleLine = true,
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (state.searchQuery.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(
                            Icons.Filled.Clear,
                            contentDescription = stringResource(R.string.w11_search_clear),
                        )
                    }
                }
            },
        )

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TorrentStatusFilter.entries.forEach { filter ->
                FilterChip(
                    selected = state.statusFilter == filter,
                    onClick = { onStatusFilter(filter) },
                    label = { Text(stringResource(filter.labelRes)) },
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                TextButton(
                    onClick = { sortMenuOpen = true },
                    modifier = Modifier.heightIn(min = TouchTarget),
                ) {
                    Text(stringResource(R.string.w11_sort_value, sortLabel))
                }
                DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                    TorrentSortOption.entries.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(stringResource(option.labelRes)) },
                            onClick = {
                                sortMenuOpen = false
                                onSortOption(option)
                            },
                            trailingIcon = {
                                if (option == state.sortOption) {
                                    Icon(Icons.Filled.Check, contentDescription = null)
                                }
                            },
                            modifier = Modifier.heightIn(min = TouchTarget),
                        )
                    }
                }
            }
            TextButton(
                onClick = onToggleDirection,
                modifier = Modifier
                    .heightIn(min = TouchTarget)
                    .semantics {
                        contentDescription = if (ascending) {
                            ascendingDescription
                        } else {
                            descendingDescription
                        }
                    },
            ) {
                Text(
                    stringResource(
                        if (ascending) R.string.w11_sort_ascending else R.string.w11_sort_descending,
                    ),
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            IconButton(onClick = onToggleLayout) {
                Icon(
                    imageVector = if (state.layout == TorrentListLayout.FOLDERS) {
                        Icons.Filled.List
                    } else {
                        Icons.Filled.Folder
                    },
                    contentDescription = stringResource(
                        if (state.layout == TorrentListLayout.FOLDERS) {
                            R.string.w11_layout_to_flat_cd
                        } else {
                            R.string.w11_layout_to_folder_cd
                        },
                    ),
                )
            }
        }
    }
}

@Composable
private fun SelectionBar(
    state: TorrentUiState,
    onSelectAll: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRemove: () -> Unit,
    onClear: () -> Unit,
) {
    val hasSelection = state.selectedJobs.isNotEmpty()
    val enabled = hasSelection && !state.engineUnavailable
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 2.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.w11_selected_count, state.selectedJobs.size),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f).padding(start = 8.dp),
            )
            IconButton(onClick = onSelectAll) {
                Icon(Icons.Filled.Check, contentDescription = stringResource(R.string.w11_select_all))
            }
            IconButton(onClick = onPause, enabled = enabled) {
                Icon(Icons.Filled.Pause, contentDescription = stringResource(R.string.w11_bulk_pause))
            }
            IconButton(onClick = onResume, enabled = enabled) {
                Icon(Icons.Filled.PlayArrow, contentDescription = stringResource(R.string.w11_bulk_resume))
            }
            IconButton(onClick = onRemove, enabled = enabled) {
                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.w11_bulk_remove))
            }
            IconButton(onClick = onClear) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.w11_clear_selection))
            }
        }
    }
}

@Composable
private fun LoadingState() {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator()
        Text(
            text = stringResource(R.string.w11_loading),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

@Composable
private fun ErrorState(message: String, canRetry: Boolean, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
        )
        // W11-10 F-08: only a retryable failure invites a retry; a non-retryable one says so
        // instead of offering a button that cannot help.
        if (canRetry) {
            Button(
                onClick = onRetry,
                modifier = Modifier.padding(top = 12.dp).heightIn(min = TouchTarget),
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.w11_retry), modifier = Modifier.padding(start = 6.dp))
            }
        } else {
            Text(
                text = stringResource(R.string.w11_error_not_retryable),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
}

@Composable
private fun EmptyState(canAdd: Boolean, onAdd: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(R.string.w11_empty_title),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = stringResource(R.string.w11_empty_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp, bottom = 12.dp),
        )
        Button(
            onClick = onAdd,
            enabled = canAdd,
            modifier = Modifier.heightIn(min = TouchTarget),
        ) {
            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(stringResource(R.string.w11_add_torrent), modifier = Modifier.padding(start = 6.dp))
        }
    }
}

@Composable
private fun NoMatchesState(onClearFilters: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(R.string.w11_no_matches),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(
            onClick = onClearFilters,
            modifier = Modifier.padding(top = 6.dp).heightIn(min = TouchTarget),
        ) {
            Text(stringResource(R.string.w11_clear_filters))
        }
    }
}

@Composable
private fun TorrentList(
    state: TorrentUiState,
    onToggleSelection: (String) -> Unit,
    onOpenDetails: (String) -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onRecheck: (String) -> Unit,
    onRemove: (String) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (state.layout == TorrentListLayout.FOLDERS) {
            val groups = state.folderGroups
            groups.forEach { group ->
                item(key = group.key) {
                    FolderHeader(folderUri = group.folderUri)
                }
                items(items = group.rows, key = { row -> "job:${row.job.id}" }) { row ->
                    TorrentJobCard(
                        row = row,
                        selectionMode = state.selectionMode,
                        engineUnavailable = state.engineUnavailable,
                        onToggleSelection = { onToggleSelection(row.job.id) },
                        onOpenDetails = { onOpenDetails(row.job.id) },
                        onPause = { onPause(row.job.id) },
                        onResume = { onResume(row.job.id) },
                        onRecheck = { onRecheck(row.job.id) },
                        onRemove = { onRemove(row.job.id) },
                    )
                }
            }
        } else {
            items(items = state.jobRows, key = { row -> "job:${row.job.id}" }) { row ->
                TorrentJobCard(
                    row = row,
                    selectionMode = state.selectionMode,
                    engineUnavailable = state.engineUnavailable,
                    onToggleSelection = { onToggleSelection(row.job.id) },
                    onOpenDetails = { onOpenDetails(row.job.id) },
                    onPause = { onPause(row.job.id) },
                    onResume = { onResume(row.job.id) },
                    onRecheck = { onRecheck(row.job.id) },
                    onRemove = { onRemove(row.job.id) },
                )
            }
        }
    }
}

@Composable
private fun FolderHeader(folderUri: String?) {
    // W11-10 F-03: a folder with no displayable path gets a generic label, never the raw URI.
    val label = if (folderUri == null) {
        stringResource(R.string.w11_folder_default)
    } else {
        torrentFolderDisplayName(folderUri) ?: stringResource(R.string.w11_folder_unknown)
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            Icons.Filled.Folder,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TorrentJobCard(
    row: TorrentJobRow,
    selectionMode: Boolean,
    engineUnavailable: Boolean,
    onToggleSelection: () -> Unit,
    onOpenDetails: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRecheck: () -> Unit,
    onRemove: () -> Unit,
) {
    val job = row.job
    val context = LocalContext.current
    val statusLabel = stringResource(job.status.labelRes)
    val statusDescription = stringResource(R.string.w11_status_description, statusLabel)
    val percentLabel = stringResource(
        R.string.w11_progress_percent,
        (job.progress * 100f).roundToInt(),
    )
    val selectDescription = stringResource(R.string.w11_action_select, job.displayName)
    val selectedState = stringResource(
        if (row.isSelected) R.string.w11_selection_selected else R.string.w11_selection_not_selected,
    )
    val actionsEnabled = !row.isBusy && !engineUnavailable
    // W11-10 F-09: the selection-mode card row is a checkbox control with announced state,
    // not a plain clickable row.
    val cardModifier = if (selectionMode) {
        Modifier
            .fillMaxWidth()
            .selectable(
                selected = row.isSelected,
                role = Role.Checkbox,
                onClick = onToggleSelection,
            )
            .semantics { stateDescription = selectedState }
    } else {
        Modifier.fillMaxWidth()
    }

    Card(modifier = cardModifier) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selectionMode) {
                    Checkbox(
                        checked = row.isSelected,
                        onCheckedChange = { onToggleSelection() },
                        modifier = Modifier.semantics { contentDescription = selectDescription },
                    )
                }
                Column(modifier = Modifier.weight(1f).padding(start = if (selectionMode) 4.dp else 0.dp)) {
                    Text(
                        text = job.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = when (job.status) {
                            TorrentJobStatus.FAILED -> MaterialTheme.colorScheme.error
                            TorrentJobStatus.COMPLETED -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                Text(
                    text = percentLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            LinearProgressIndicator(
                progress = { job.progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics {
                        contentDescription = statusDescription
                        stateDescription = percentLabel
                        progressBarRangeInfo = ProgressBarRangeInfo(job.progress, 0f..1f)
                    },
            )

            val hasSize = job.hasMetadata || job.totalBytes > 0L
            Text(
                text = if (hasSize) {
                    stringResource(
                        R.string.w11_size_progress,
                        formatByteCount(context, job.downloadedBytes),
                        formatByteCount(context, job.totalBytes),
                    )
                } else {
                    stringResource(R.string.w11_metadata_missing_total)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (job.status == TorrentJobStatus.DOWNLOADING) {
                Text(
                    text = stringResource(
                        R.string.w11_rate_summary,
                        formatByteCount(context, job.downloadRateBytesPerSec),
                        formatByteCount(context, job.uploadRateBytesPerSec),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (job.hasMetadata || job.peerCount > 0 || job.seedCount > 0) {
                Text(
                    text = stringResource(R.string.w11_peers_seeds, job.peerCount, job.seedCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            job.error?.let { error ->
                // W11-10 F-05: a job failing while the screen is open is announced (polite).
                Text(
                    text = error.toUiText().resolve(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (!error.retryable) {
                    Text(
                        text = stringResource(R.string.w11_error_not_retryable),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (!selectionMode) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val canPause = job.status != TorrentJobStatus.COMPLETED
                    // W11-10 F-08: a failed job offers retry only when its error is retryable.
                    val failureCanRetry = job.status != TorrentJobStatus.FAILED ||
                        job.error?.retryable == true
                    val canResume = job.status != TorrentJobStatus.COMPLETED && !job.isActive &&
                        failureCanRetry
                    if (canPause) {
                        IconButton(onClick = onPause, enabled = actionsEnabled) {
                            Icon(
                                Icons.Filled.Pause,
                                contentDescription = stringResource(
                                    R.string.w11_action_pause,
                                    job.displayName,
                                ),
                            )
                        }
                    }
                    if (canResume) {
                        IconButton(onClick = onResume, enabled = actionsEnabled) {
                            Icon(
                                Icons.Filled.PlayArrow,
                                contentDescription = stringResource(
                                    if (job.status == TorrentJobStatus.FAILED) {
                                        R.string.w11_action_retry
                                    } else {
                                        R.string.w11_action_resume
                                    },
                                    job.displayName,
                                ),
                            )
                        }
                    }
                    IconButton(onClick = onOpenDetails) {
                        Icon(
                            Icons.Filled.Folder,
                            contentDescription = stringResource(
                                R.string.w11_action_details,
                                job.displayName,
                            ),
                        )
                    }
                    IconButton(onClick = onRecheck, enabled = actionsEnabled) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = stringResource(
                                R.string.w11_action_recheck,
                                job.displayName,
                            ),
                        )
                    }
                    IconButton(onClick = onRemove, enabled = actionsEnabled) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = stringResource(
                                R.string.w11_action_remove,
                                job.displayName,
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AddTorrentDialog(
    state: TorrentUiState,
    viewModel: TorrentViewModel,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val errorText = state.addInputError?.toUiText()?.resolve()

    val torrentFilePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val bytes = runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream -> readTorrentBytes(stream) }
            }.getOrNull()
            if (bytes != null) {
                viewModel.addTorrentFileBytes(bytes)
                onDismiss()
            } else {
                viewModel.onTorrentFileReadFailed()
            }
        }
    }

    val saveFolderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            if (persistTreePermission(context, uri)) {
                viewModel.setSaveFolder(uri.toString())
            } else {
                viewModel.onFolderPermissionFailed()
            }
        }
    }

    val autoSaveFolderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            if (persistTreePermission(context, uri)) {
                viewModel.setAutoSaveFolder(uri.toString())
            } else {
                viewModel.onFolderPermissionFailed()
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!state.isAdding) onDismiss() },
        title = { Text(stringResource(R.string.w11_add_title)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = state.addInput,
                    onValueChange = viewModel::onAddInputChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.w11_add_input_label)) },
                    isError = errorText != null,
                    supportingText = if (errorText != null) {
                        {
                            // W11-10 F-05: the add-field error is announced when it appears.
                            Text(
                                errorText,
                                modifier = Modifier.semantics {
                                    liveRegion = LiveRegionMode.Polite
                                },
                            )
                        }
                    } else {
                        null
                    },
                    minLines = 2,
                    maxLines = 4,
                    enabled = !state.engineUnavailable,
                )

                OutlinedButton(
                    onClick = { torrentFilePicker.launch(arrayOf("*/*")) },
                    enabled = !state.isAdding && !state.engineUnavailable,
                    modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget),
                ) {
                    Icon(Icons.Filled.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.w11_add_file), modifier = Modifier.padding(start = 6.dp))
                }

                SwitchRow(
                    label = stringResource(R.string.w11_add_start_paused),
                    checked = state.addStartPaused,
                    onCheckedChange = viewModel::setAddStartPaused,
                    enabled = !state.engineUnavailable,
                )

                Text(
                    text = stringResource(R.string.w11_add_boundary_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = stringResource(R.string.w11_add_boundary_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SwitchRow(
                    label = stringResource(R.string.w11_add_boundary_first),
                    checked = state.prioritizeFirstPiece,
                    onCheckedChange = viewModel::setPrioritizeFirstPiece,
                    enabled = !state.engineUnavailable,
                )
                SwitchRow(
                    label = stringResource(R.string.w11_add_boundary_last),
                    checked = state.prioritizeLastPiece,
                    onCheckedChange = viewModel::setPrioritizeLastPiece,
                    enabled = !state.engineUnavailable,
                )

                Text(
                    text = stringResource(R.string.w11_add_save_folder_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                val saveFolderName = state.saveFolderUri?.let { torrentFolderDisplayName(it) }
                Text(
                    text = if (saveFolderName != null) {
                        stringResource(R.string.w11_add_save_folder_chosen, saveFolderName)
                    } else {
                        stringResource(R.string.w11_add_save_folder_default)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = { saveFolderPicker.launch(state.saveFolderUri?.let(Uri::parse)) },
                        enabled = !state.engineUnavailable,
                        modifier = Modifier.heightIn(min = TouchTarget),
                    ) {
                        Text(stringResource(R.string.w11_add_save_folder_choose))
                    }
                    if (state.saveFolderUri != null) {
                        TextButton(
                            onClick = { viewModel.setSaveFolder(null) },
                            enabled = !state.engineUnavailable,
                            modifier = Modifier.heightIn(min = TouchTarget),
                        ) {
                            Text(stringResource(R.string.w11_add_save_folder_clear))
                        }
                    }
                }

                Text(
                    text = stringResource(R.string.w11_add_auto_save_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = stringResource(R.string.w11_add_auto_save_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val autoSaveFolderName = state.autoSaveFolderUri?.let { torrentFolderDisplayName(it) }
                Text(
                    text = if (autoSaveFolderName != null) {
                        stringResource(R.string.w11_add_auto_save_folder_chosen, autoSaveFolderName)
                    } else {
                        stringResource(R.string.w11_add_auto_save_folder_none)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = {
                            autoSaveFolderPicker.launch(state.autoSaveFolderUri?.let(Uri::parse))
                        },
                        enabled = !state.engineUnavailable,
                        modifier = Modifier.heightIn(min = TouchTarget),
                    ) {
                        Text(stringResource(R.string.w11_add_auto_save_folder_choose))
                    }
                    if (state.autoSaveFolderUri != null) {
                        TextButton(
                            onClick = { viewModel.setAutoSaveFolder(null) },
                            enabled = !state.engineUnavailable,
                            modifier = Modifier.heightIn(min = TouchTarget),
                        ) {
                            Text(stringResource(R.string.w11_add_auto_save_folder_clear))
                        }
                    }
                }
                SwitchRow(
                    label = stringResource(R.string.w11_add_auto_save_title),
                    checked = state.autoSaveEnabled,
                    onCheckedChange = viewModel::setAutoSaveEnabled,
                    enabled = !state.engineUnavailable,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { if (viewModel.submitAddText()) onDismiss() },
                enabled = state.canSubmitAdd,
                modifier = Modifier.heightIn(min = TouchTarget),
            ) {
                Text(
                    stringResource(
                        if (state.isAdding) R.string.w11_add_in_progress else R.string.w11_add_submit,
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !state.isAdding,
                modifier = Modifier.heightIn(min = TouchTarget),
            ) {
                Text(stringResource(R.string.w11_cancel))
            }
        },
    )
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val stateText = stringResource(
        if (checked) R.string.w11_switch_on else R.string.w11_switch_off,
    )
    // W11-10 F-06: the whole row is one switch control with its label merged in and a spoken
    // on/off state; the trailing Switch is decorative so TalkBack does not see two controls.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = TouchTarget)
            .toggleable(
                value = checked,
                role = Role.Switch,
                enabled = enabled,
                onValueChange = onCheckedChange,
            )
            .semantics(mergeDescendants = true) { stateDescription = stateText },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

@Composable
private fun TorrentFilesDialog(
    job: TorrentJobState,
    isBusy: Boolean,
    engineUnavailable: Boolean,
    viewModel: TorrentViewModel,
    onDismiss: () -> Unit,
) {
    var priorityMenuIndex by remember(job.id) { mutableStateOf<Int?>(null) }
    val filesEnabled = !isBusy && !engineUnavailable
    val folders = remember(job.files) { TorrentListProjection.fileFolders(job.files) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.w11_detail_title),
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    text = job.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.w11_status_description, stringResource(job.status.labelRes)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val saveFolder = job.saveDirectory?.let { torrentFolderDisplayName(it) }
                    ?: stringResource(R.string.w11_folder_default)
                Text(
                    text = stringResource(R.string.w11_detail_save_folder, saveFolder),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (job.files.isEmpty()) {
                    Text(
                        text = stringResource(R.string.w11_detail_no_files),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                } else {
                    Text(
                        text = stringResource(R.string.w11_detail_files_count, job.files.size),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = { viewModel.setAllFilePriorities(job.id, TorrentPriority.NORMAL) },
                            enabled = filesEnabled,
                            modifier = Modifier.heightIn(min = TouchTarget),
                        ) {
                            Text(stringResource(R.string.w11_detail_select_all_files))
                        }
                        TextButton(
                            onClick = { viewModel.setAllFilePriorities(job.id, TorrentPriority.SKIP) },
                            enabled = filesEnabled,
                            modifier = Modifier.heightIn(min = TouchTarget),
                        ) {
                            Text(stringResource(R.string.w11_detail_skip_all_files))
                        }
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        folders.forEach { folder ->
                            item(key = "folder:${folder.folderPath}") {
                                Text(
                                    text = folder.folderPath.ifEmpty {
                                        stringResource(R.string.w11_folder_root)
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                            items(
                                items = folder.files,
                                key = { file -> "file:${file.index}" },
                            ) { file ->
                                FileEntryRow(
                                    jobId = job.id,
                                    file = file,
                                    enabled = filesEnabled,
                                    menuOpen = priorityMenuIndex == file.index,
                                    onMenuOpenChange = { open ->
                                        priorityMenuIndex = if (open) file.index else null
                                    },
                                    onToggleSelected = { viewModel.toggleFileSelected(job.id, file) },
                                    onPriority = { priority ->
                                        priorityMenuIndex = null
                                        viewModel.setFilePriority(job.id, file.index, priority)
                                    },
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.heightIn(min = TouchTarget),
                    ) {
                        Text(stringResource(R.string.w11_close))
                    }
                }
            }
        }
    }
}

@Composable
private fun FileEntryRow(
    jobId: String,
    file: TorrentFileEntry,
    enabled: Boolean,
    menuOpen: Boolean,
    onMenuOpenChange: (Boolean) -> Unit,
    onToggleSelected: () -> Unit,
    onPriority: (TorrentPriority) -> Unit,
) {
    val context = LocalContext.current
    val name = TorrentListProjection.fileName(file)
    val priorityLabel = stringResource(file.priority.labelRes)
    val selectDescription = stringResource(R.string.w11_detail_file_select_cd, name)
    val priorityDescription = stringResource(R.string.w11_priority_menu_cd, name, priorityLabel)
    val percent = (file.progress * 100f).roundToInt()
    val progressDescription = stringResource(R.string.w11_detail_file_progress_cd, name, percent)

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = file.isSelected,
                onCheckedChange = { onToggleSelected() },
                enabled = enabled,
                modifier = Modifier.semantics { contentDescription = selectDescription },
            )
            Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = if (file.isSelected) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(
                            R.string.w11_detail_file_size,
                            formatByteCount(context, file.sizeBytes),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (file.isComplete) {
                        Icon(
                            Icons.Filled.Check,
                            contentDescription = stringResource(R.string.w11_detail_file_complete),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                    } else if (percent > 0) {
                        Text(
                            text = stringResource(R.string.w11_detail_file_progress, percent),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Box {
                TextButton(
                    onClick = { onMenuOpenChange(true) },
                    enabled = enabled,
                    modifier = Modifier
                        .heightIn(min = TouchTarget)
                        .semantics { contentDescription = priorityDescription },
                ) {
                    Text(priorityLabel)
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { onMenuOpenChange(false) },
                ) {
                    TorrentPriority.entries.forEach { priority ->
                        DropdownMenuItem(
                            text = { Text(stringResource(priority.labelRes)) },
                            onClick = { onPriority(priority) },
                            trailingIcon = {
                                if (priority == file.priority) {
                                    Icon(Icons.Filled.Check, contentDescription = null)
                                }
                            },
                            modifier = Modifier.heightIn(min = TouchTarget),
                        )
                    }
                }
            }
        }
        if (file.progress > 0f) {
            // W11-10 F-07: the per-file progress bar has a named progress semantics and is thick
            // enough to read (8 dp instead of the previous 3 dp hairline).
            LinearProgressIndicator(
                progress = { file.progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .semantics {
                        contentDescription = progressDescription
                        progressBarRangeInfo = ProgressBarRangeInfo(file.progress, 0f..1f)
                    },
            )
        }
    }
}

@Composable
private fun RemoveTorrentDialog(
    pending: TorrentRemovalRequest,
    jobs: List<TorrentJobState>,
    onKeepFiles: () -> Unit,
    onDeleteFiles: () -> Unit,
    onCancel: () -> Unit,
) {
    val single = jobs.singleOrNull()?.takeIf { pending.jobIds.size == 1 }
    val title = if (single != null) {
        stringResource(R.string.w11_remove_title)
    } else {
        stringResource(R.string.w11_remove_title_bulk, pending.jobIds.size)
    }
    val body = if (single != null) {
        stringResource(R.string.w11_remove_body_single, single.displayName)
    } else {
        stringResource(R.string.w11_remove_body_bulk)
    }

    Dialog(onDismissRequest = onCancel) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(text = title, style = MaterialTheme.typography.headlineSmall)
                Text(text = body, style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = stringResource(R.string.w11_remove_delete_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = onKeepFiles,
                    modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget),
                ) {
                    Text(stringResource(R.string.w11_remove_keep_files))
                }
                Button(
                    onClick = onDeleteFiles,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget),
                ) {
                    Text(stringResource(R.string.w11_remove_delete_files))
                }
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget),
                ) {
                    Text(stringResource(R.string.w11_cancel))
                }
            }
        }
    }
}

/** Persists the read/write grant for a SAF tree so the engine can use the folder later. */
private fun persistTreePermission(context: Context, uri: Uri): Boolean = runCatching {
    context.contentResolver.takePersistableUriPermission(
        uri,
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
    )
}.isSuccess

/** System-localized short size, e.g. "1.4 MB". */
private fun formatByteCount(context: Context, bytes: Long): String =
    Formatter.formatShortFileSize(context, bytes.coerceAtLeast(0L))
