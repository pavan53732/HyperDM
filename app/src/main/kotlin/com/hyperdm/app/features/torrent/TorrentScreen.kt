package com.hyperdm.app.features.torrent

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.material3.Button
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.R
import com.hyperdm.app.ui.resolve
import com.hyperdm.downloads.torrent.TorrentJobStatus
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

