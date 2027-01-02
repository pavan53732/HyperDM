package com.hyperdm.app.downloads

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.R
import com.hyperdm.app.features.downloadeditor.DownloadEditorOrigin
import com.hyperdm.app.features.downloadeditor.MultiLinkImportSheet
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.downloads.DownloadFilename
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadState
import com.hyperdm.downloads.DuplicateConflictAction
import kotlinx.coroutines.launch

/** Local filter over the job list; counts are derived from the live jobs. */
internal enum class DownloadFilter(val labelRes: Int) {
    ALL(R.string.downloads_tab_all),
    ACTIVE(R.string.downloads_tab_downloading),
    DONE(R.string.downloads_tab_finished),
    FAILED(R.string.downloads_tab_error),
}

private val DownloadState.isActive: Boolean
    get() = this == DownloadState.QUEUED || this == DownloadState.RUNNING ||
        this == DownloadState.RETRY_PENDING || this == DownloadState.HELD ||
        this == DownloadState.PAUSED || this == DownloadState.FINALIZING

internal val DownloadState.isFailed: Boolean
    get() = this == DownloadState.FAILED || this == DownloadState.ACTION_REQUIRED

private fun DownloadJob.matches(filter: DownloadFilter): Boolean = when (filter) {
    DownloadFilter.ALL -> true
    DownloadFilter.ACTIVE -> state.isActive
    DownloadFilter.DONE -> state == DownloadState.COMPLETED
    DownloadFilter.FAILED -> state.isFailed
}

/** Sort order offered by the toolbar's filter action. */
private enum class DownloadsSort(val labelRes: Int) {
    NEWEST(R.string.downloads_sort_newest),
    OLDEST(R.string.downloads_sort_oldest),
    NAME(R.string.downloads_sort_name),
    SIZE(R.string.downloads_sort_size),
    STATE(R.string.downloads_sort_state);

    val comparator: Comparator<DownloadJob>
        get() = when (this) {
            NEWEST -> compareByDescending { it.updatedAt }
            OLDEST -> compareBy { it.updatedAt }
            NAME -> Comparator { a, b -> DownloadFilename.naturalComparator().compare(a.fileName, b.fileName) }
            SIZE -> compareByDescending { it.totalBytes }
            STATE -> compareBy { sectionOrder.indexOf(it.state) }
        }
}

/** Original horseshoe glyph for the magnet action; no asset is copied from 1DM. */
private val MagnetGlyph: ImageVector = ImageVector.Builder(
    name = "HyperDM magnet",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(3f, 3f)
        lineTo(9f, 3f)
        lineTo(9f, 13f)
        curveTo(9f, 16.9f, 11.1f, 19f, 12f, 19f)
        curveTo(12.9f, 19f, 15f, 16.9f, 15f, 13f)
        lineTo(15f, 3f)
        lineTo(21f, 3f)
        lineTo(21f, 13f)
        curveTo(21f, 20.2f, 15.6f, 23f, 12f, 23f)
        curveTo(8.4f, 23f, 3f, 20.2f, 3f, 13f)
        close()
    }
}.build()

/** Gutter from docs/UI_BRAND_1DM.md §3. */
internal val Gutter = 10.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    viewModel: DownloadsViewModel,
    onOpenBrowser: () -> Unit = {},
    onOpenDrawer: (() -> Unit)? = null,
    onOpenTorrents: () -> Unit = {},
) {
    val jobs by viewModel.jobs.collectAsStateWithLifecycle()
    val destination by viewModel.destination.collectAsStateWithLifecycle()
    val destinationIssue by viewModel.destinationIssue.collectAsStateWithLifecycle()
    val rates by viewModel.transferRates.collectAsStateWithLifecycle()
    val options by viewModel.transferPreferences.collectAsStateWithLifecycle()
    val duplicatePrompt by viewModel.duplicatePrompt.collectAsStateWithLifecycle()
    val addError by viewModel.addError.collectAsStateWithLifecycle()
    val fileHashes by viewModel.fileHashes.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val order by viewModel.order.collectAsStateWithLifecycle()
    val pendingRemovalIds by viewModel.pendingRemovalIds.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val snackbarHostState = remember { SnackbarHostState() }
    var filter by rememberSaveable { mutableStateOf(DownloadFilter.ALL.name) }
    var showAddLink by rememberSaveable { mutableStateOf(false) }
    var showMultiLinkImport by rememberSaveable { mutableStateOf(false) }
    var prefilledUrl by remember { mutableStateOf("") }
    var editorOrigin by remember { mutableStateOf(DownloadEditorOrigin.MANUAL) }
    var editorTabId by remember { mutableStateOf<String?>(null) }
    var editorDocumentId by remember { mutableStateOf<String?>(null) }
    var moveAfterDownload by remember { mutableStateOf(false) }
    val pendingEditor by PendingEditorRequest.request.collectAsStateWithLifecycle()
    LaunchedEffect(pendingEditor) {
        pendingEditor?.let { request ->
            PendingEditorRequest.consume()
            editorOrigin = request.origin
            editorTabId = request.tabId
            editorDocumentId = request.documentId
            prefilledUrl = request.url
            moveAfterDownload = false
            showAddLink = true
        }
    }
    var editingJob by remember { mutableStateOf<DownloadJob?>(null) }
    var propertiesJob by remember { mutableStateOf<DownloadJob?>(null) }
    var removeJob by remember { mutableStateOf<DownloadJob?>(null) }
    var speedDialOpen by remember { mutableStateOf(false) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(DownloadsSort.NEWEST.name) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showOverflow by remember { mutableStateOf(false) }

    var selectedIds by rememberSaveable { mutableStateOf(setOf<String>()) }
    val activeFilter = DownloadFilter.entries.firstOrNull { it.name == filter } ?: DownloadFilter.ALL
    val activeSort = DownloadsSort.entries.firstOrNull { it.name == sort } ?: DownloadsSort.NEWEST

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
                scope.launch {
                    snackbarHostState.showSnackbar(
                        context.getString(R.string.downloads_folder_access_failed),
                    )
                }
            }
        }
    }

    val visible = remember(jobs, pendingRemovalIds, activeFilter, activeSort, searchQuery, order) {
        val q = searchQuery.trim()
        val orderIndex = order.withIndex().associate { (index, id) -> id to index }
        jobs.filter { job ->
            job.id !in pendingRemovalIds && job.matches(activeFilter) && (
                q.isBlank() ||
                    job.fileName.contains(q, ignoreCase = true) ||
                    job.hostLabel.contains(q, ignoreCase = true)
                )
        }.sortedWith { a, b ->
            val ia = orderIndex[a.id]
            val ib = orderIndex[b.id]
            when {
                ia != null && ib != null ->
                    if (ia != ib) ia.compareTo(ib) else activeSort.comparator.compare(a, b)
                ia != null -> -1
                ib != null -> 1
                else -> activeSort.comparator.compare(a, b)
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    if (selectedIds.isEmpty()) {
                        Text(stringResource(R.string.downloads_title))
                    } else {
                        val selectedSize = jobs.asSequence()
                            .filter { it.id in selectedIds }
                            .sumOf { if (it.totalBytes > 0) it.totalBytes else it.downloadedBytes }
                        if (selectedSize > 0) {
                            Text(
                                stringResource(
                                    R.string.downloads_selection_count_size,
                                    selectedIds.size,
                                    bytes(selectedSize),
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            Text(stringResource(R.string.downloads_selection_count, selectedIds.size))
                        }
                    }
                },
                navigationIcon = {
                    if (selectedIds.isNotEmpty()) {
                        IconButton(onClick = { selectedIds = emptySet() }) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(R.string.downloads_selection_cancel),
                                tint = HyperDMSemanticColors.onToolbar,
                            )
                        }
                    } else if (onOpenDrawer != null) {
                        IconButton(onClick = onOpenDrawer) {
                            Icon(
                                Icons.Filled.Menu,
                                contentDescription = stringResource(R.string.navigation_drawer_open),
                                tint = HyperDMSemanticColors.onToolbar,
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = HyperDMSemanticColors.toolbar,
                    titleContentColor = HyperDMSemanticColors.onToolbar,
                    actionIconContentColor = HyperDMSemanticColors.onToolbar,
                    navigationIconContentColor = HyperDMSemanticColors.onToolbar,
                ),
                actions = {
                    if (selectedIds.isNotEmpty()) {
                        HomeToolbarIcon(
                            icon = Icons.Filled.Check,
                            label = stringResource(R.string.downloads_selection_select_all),
                        ) { selectedIds = visible.map { it.id }.toSet() }
                        HomeToolbarIcon(
                            icon = Icons.Filled.Pause,
                            label = stringResource(R.string.downloads_selection_pause),
                        ) {
                            jobs.filter { it.id in selectedIds }.forEach(viewModel::pause)
                            selectedIds = emptySet()
                        }
                        HomeToolbarIcon(
                            icon = Icons.Filled.PlayArrow,
                            label = stringResource(R.string.downloads_selection_resume),
                        ) {
                            jobs.filter { it.id in selectedIds }.forEach(viewModel::retry)
                            selectedIds = emptySet()
                        }
                        HomeToolbarIcon(
                            icon = Icons.Filled.ContentPaste,
                            label = stringResource(R.string.downloads_selection_copy_link),
                        ) {
                            val links = jobs.filter { it.id in selectedIds }.map { it.url }
                            if (links.isNotEmpty()) {
                                val clipboard = context.getSystemService(
                                    android.content.ClipboardManager::class.java,
                                )
                                clipboard?.setPrimaryClip(
                                    android.content.ClipData.newPlainText(
                                        "download links",
                                        links.joinToString("\n"),
                                    ),
                                )
                                scope.launch {
                                    snackbarHostState.showSnackbar(
                                        context.getString(R.string.downloads_selection_copied),
                                    )
                                }
                            }
                            selectedIds = emptySet()
                        }
                        HomeToolbarIcon(
                            icon = Icons.Filled.Delete,
                            label = stringResource(R.string.downloads_selection_cancel_jobs),
                        ) {
                            jobs.filter { it.id in selectedIds }.forEach(viewModel::cancel)
                            selectedIds = emptySet()
                        }
                    } else {
                    HomeToolbarIcon(
                        icon = Icons.Filled.Search,
                        label = stringResource(R.string.downloads_action_search),
                    ) { searchOpen = !searchOpen }
                    Box {
                        HomeToolbarIcon(
                            icon = Icons.Filled.FilterList,
                            label = stringResource(R.string.downloads_action_sort),
                        ) { showSortMenu = true }
                        DropdownMenu(
                            expanded = showSortMenu,
                            onDismissRequest = { showSortMenu = false },
                        ) {
                            Text(
                                stringResource(R.string.downloads_sort_title),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                            DownloadsSort.entries.forEach { option ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(option.labelRes),
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                    },
                                    trailingIcon = {
                                        if (option == activeSort) {
                                            Icon(
                                                Icons.Filled.Check,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    },
                                    onClick = {
                                        sort = option.name
                                        showSortMenu = false
                                    },
                                )
                            }
                        }
                    }
                    HomeToolbarIcon(
                        icon = Icons.Filled.Public,
                        label = stringResource(R.string.downloads_action_open_browser),
                        onClick = onOpenBrowser,
                    )
                    HomeToolbarIcon(
                        icon = MagnetGlyph,
                        label = stringResource(R.string.downloads_action_add_torrent),
                    ) { onOpenTorrents() }
                    Box {
                        HomeToolbarIcon(
                            icon = Icons.Filled.MoreVert,
                            label = stringResource(R.string.downloads_action_more),
                        ) { showOverflow = true }
                        DropdownMenu(
                            expanded = showOverflow,
                            onDismissRequest = { showOverflow = false },
                        ) {
                            OverflowItem(stringResource(R.string.downloads_overflow_add_link)) {
                                showOverflow = false
                                showAddLink = true
                            }
                            OverflowItem(stringResource(R.string.downloads_action_open_browser)) {
                                showOverflow = false
                                onOpenBrowser()
                            }
                            OverflowItem(stringResource(R.string.downloads_import_title)) {
                                showOverflow = false
                                showMultiLinkImport = true
                            }
                            OverflowItem(stringResource(R.string.downloads_start_all)) {
                                showOverflow = false
                                viewModel.startAll()
                            }
                            OverflowItem(stringResource(R.string.downloads_pause_all)) {
                                showOverflow = false
                                viewModel.pauseAll()
                            }
                            OverflowItem(stringResource(R.string.downloads_stop_all)) {
                                showOverflow = false
                                viewModel.stopAll()
                            }
                            OverflowItem(stringResource(R.string.downloads_overflow_check_location)) {
                                showOverflow = false
                                viewModel.refreshDestinationIssue()
                            }
                            if (destination != null) {
                                OverflowItem(stringResource(R.string.downloads_overflow_default_folder)) {
                                    showOverflow = false
                                    viewModel.setDestination(null)
                                }
                            }
                        }
                    }
                    }
                },
            )
        },
        floatingActionButton = {
            if (selectedIds.isEmpty()) {
                SpeedDial(
                    expanded = speedDialOpen,
                    onToggle = { speedDialOpen = !speedDialOpen },
                    onAddLink = {
                        speedDialOpen = false
                        prefilledUrl = ""
                        showAddLink = true
                    },
                    onAddFromClipboard = {
                        speedDialOpen = false
                        val clipboard = context.getSystemService(
                            android.content.ClipboardManager::class.java,
                        )
                        val text = clipboard?.primaryClip
                            ?.takeIf { it.itemCount > 0 }
                            ?.getItemAt(0)
                            ?.coerceToText(context)
                            ?.toString()
                            ?.trim()
                            .orEmpty()
                        if (text.isEmpty()) {
                            scope.launch {
                                snackbarHostState.showSnackbar(
                                    context.getString(R.string.downloads_clipboard_empty),
                                )
                            }
                        } else {
                            prefilledUrl = text
                            showAddLink = true
                        }
                    },
                )
            }
        },
    ) { padding ->
        val counts = remember(jobs) { DownloadFilter.entries.associateWith { f -> jobs.count { it.matches(f) } } }
        val speedHistory by viewModel.speedHistory.collectAsStateWithLifecycle()
        val aggregateSpeed = remember(rates) { rates.values.sumOf { it.bytesPerSecond } }
        val combinedEta = remember(rates) { rates.values.mapNotNull { it.etaSeconds }.maxOrNull() }
        val activeCount = remember(jobs) {
            jobs.count {
                it.state == DownloadState.RUNNING || it.state == DownloadState.FINALIZING
            }
        }
        val queuedCount = remember(jobs) {
            jobs.count {
                it.state == DownloadState.QUEUED ||
                    it.state == DownloadState.HELD ||
                    it.state == DownloadState.RETRY_PENDING
            }
        }
        val completedCount = remember(jobs) { jobs.count { it.state == DownloadState.COMPLETED } }
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (selectedIds.isEmpty()) {
                DownloadSpeedHeroCard(
                    speedBytesPerSecond = aggregateSpeed,
                    etaSeconds = combinedEta,
                    samples = speedHistory,
                    activeCount = activeCount,
                    queuedCount = queuedCount,
                    completedCount = completedCount,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (selectedIds.isNotEmpty()) {
                Text(
                    stringResource(R.string.downloads_selection_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp),
                )
            }
            if (searchOpen) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text(stringResource(R.string.downloads_search_placeholder)) },
                    leadingIcon = {
                        Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(20.dp))
                    },
                    trailingIcon = {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(R.string.downloads_search_clear),
                            )
                        }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 5.dp),
                )
            }
            DestinationBar(
                label = destination?.let(::folderLabel)
                    ?: stringResource(R.string.downloads_default_destination_path),
                onChange = { pickFolder.launch(null) },
            )
            StatusTabRow(
                selectedFilter = activeFilter,
                counts = counts,
                onSelect = { filter = it.name },
            )
            when (destinationIssue) {
                DestinationIssue.ACCESS_REVOKED -> DestinationWarningBar(
                    text = stringResource(R.string.downloads_destination_revoked),
                    onFix = { pickFolder.launch(null) },
                    onDismiss = viewModel::dismissDestinationIssue,
                )
                DestinationIssue.NOT_WRITABLE -> DestinationWarningBar(
                    text = stringResource(R.string.downloads_destination_not_writable),
                    onFix = { pickFolder.launch(null) },
                    onDismiss = viewModel::dismissDestinationIssue,
                )
                null -> Unit
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            if (visible.isEmpty()) {
                if (searchQuery.isNotBlank()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            stringResource(R.string.downloads_search_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 32.dp),
                        )
                    }
                } else {
                    EmptyState(
                        filter = activeFilter,
                        onAddLink = { showAddLink = true },
                        onPasteFromClipboard = {
                            val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                            val clipText = clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                            if (clipText.startsWith("http://", ignoreCase = true) ||
                                clipText.startsWith("https://", ignoreCase = true) ||
                                clipText.startsWith("magnet:", ignoreCase = true)
                            ) {
                                prefilledUrl = clipText
                                showAddLink = true
                            } else {
                                showAddLink = true
                            }
                        },
                    )
                }
            } else {
                // The All view groups by state; a single keyed LazyColumn still lays it out,
                // with section headers as ordinary items.
                val rows = remember(visible, activeFilter) {
                    buildRows(visible, grouped = activeFilter == DownloadFilter.ALL)
                }
                LazyColumn(
                    Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                    // Bottom inset keeps the FAB from covering the last row.
                    contentPadding = PaddingValues(
                        start = Gutter,
                        end = Gutter,
                        top = 5.dp,
                        bottom = 96.dp,
                    ),
                ) {
                    items(rows, key = { it.key }) { row ->
                        when (row) {
                            is DownloadRow.Section -> SectionHeader(row.state, row.count)
                            is DownloadRow.Job -> JobRow(
                                job = row.job,
                                rate = rates[row.job.id],
                                selected = row.job.id in selectedIds,
                                selectionMode = selectedIds.isNotEmpty(),
                                onSelect = {
                                    selectedIds = if (row.job.id in selectedIds) {
                                        selectedIds - row.job.id
                                    } else {
                                        selectedIds + row.job.id
                                    }
                                },
                                onLongPress = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    selectedIds = if (row.job.id in selectedIds) {
                                        selectedIds - row.job.id
                                    } else {
                                        selectedIds + row.job.id
                                    }
                                },
                                onPause = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.pause(row.job)
                                },
                                onCancel = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    viewModel.stageRemoval(row.job.id)
                                    scope.launch {
                                        val result = snackbarHostState.showSnackbar(
                                            message = context.getString(R.string.downloads_removed),
                                            actionLabel = context.getString(R.string.downloads_undo),
                                            duration = SnackbarDuration.Short,
                                        )
                                        if (result == SnackbarResult.ActionPerformed) {
                                            viewModel.undoRemoval(row.job.id)
                                        } else {
                                            viewModel.commitRemoval(row.job)
                                        }
                                    }
                                },
                                onRetry = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.retry(row.job)
                                },
                                onDownloadNow = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.downloadNow(row.job)
                                },
                                onOpen = { viewModel.open(row.job) },
                                onShare = { viewModel.share(row.job) },
                                onAction = { action ->
                                    when (action) {
                                        JobMenuAction.MOVE_UP -> viewModel.moveJob(row.job, -1)
                                        JobMenuAction.MOVE_DOWN -> viewModel.moveJob(row.job, 1)
                                        JobMenuAction.RESUME ->
                                            if (row.job.state == DownloadState.HELD) {
                                                viewModel.downloadNow(row.job)
                                            } else {
                                                viewModel.retry(row.job)
                                            }
                                        JobMenuAction.REFRESH -> viewModel.retry(row.job)
                                        JobMenuAction.FORCE_MERGE -> viewModel.forceMerge(row.job)
                                        JobMenuAction.SETTINGS -> editingJob = row.job
                                        JobMenuAction.REDOWNLOAD -> viewModel.redownload(row.job)
                                        JobMenuAction.REMOVE -> removeJob = row.job
                                        JobMenuAction.COPY_LINK -> viewModel.copyLink(row.job)
                                        JobMenuAction.PROPERTIES -> propertiesJob = row.job
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddLink || editingJob != null) {
        val target = editingJob
        AddLinkSheet(
            destinationLabel = destination?.let(::folderLabel)
                ?: stringResource(R.string.downloads_default_destination_path),
            storage = rememberStorageSpace(destination),
            options = options,
            isSupported = viewModel::isSupportedLink,
            probe = viewModel::probeLink,
            onOptionsChange = viewModel::saveTransferOptions,
            initialUrl = target?.url ?: prefilledUrl,
            initialFileName = target?.fileName ?: "",
            initialReferrer = target?.referrer ?: "",
            editing = target != null,
            moveAfterDownload = moveAfterDownload,
            origin = editorOrigin,
            onMoveAfterDownloadChange = { moveAfterDownload = it },
            onDismiss = {
                showAddLink = false
                editingJob = null
                prefilledUrl = ""
                editorOrigin = DownloadEditorOrigin.MANUAL
                editorTabId = null
                editorDocumentId = null
                moveAfterDownload = false
            },
            onAdd = { urls, fileName, referrer, moveAfter, selectedOptions, addOrigin ->
                if (target != null) {
                    viewModel.saveTransferOptions(selectedOptions)
                    viewModel.redownload(target, fileName)
                    editingJob = null
                    true
                } else {
                    val added = if (urls.size > 1) {
                        viewModel.addLinks(
                            urls,
                            fileName,
                            referrer,
                            moveAfter,
                            selectedOptions,
                            origin = addOrigin,
                            tabId = editorTabId,
                            documentId = editorDocumentId,
                        )
                    } else if (
                        urls.isNotEmpty() &&
                        viewModel.addLink(
                            url = urls.first(),
                            fileName = fileName,
                            referrer = referrer,
                            optionsSnapshot = selectedOptions,
                            moveAfterCompletion = moveAfter,
                            origin = addOrigin,
                            tabId = editorTabId,
                            documentId = editorDocumentId,
                        )
                    ) {
                        1
                    } else {
                        0
                    }
                    if (added > 0) {
                        if (urls.size > 1) {
                            scope.launch {
                                snackbarHostState.showSnackbar(
                                    context.getString(R.string.downloads_batch_added, added),
                                )
                            }
                        }
                        showAddLink = false
                        prefilledUrl = ""
                        editorOrigin = DownloadEditorOrigin.MANUAL
                        editorTabId = null
                        editorDocumentId = null
                        moveAfterDownload = false
                    } else if (duplicatePrompt == null) {
                        scope.launch {
                            snackbarHostState.showSnackbar(
                                addError ?: context.getString(R.string.downloads_add_failed),
                            )
                        }
                    }
                    added > 0
                }
            },
        )
    }

    if (showMultiLinkImport) {
        MultiLinkImportSheet(
            initialText = "",
            onDismiss = { showMultiLinkImport = false },
            onImport = { links ->
                val added = viewModel.addLinks(links, null, null, false, options)
                if (added > 0) {
                    scope.launch {
                        snackbarHostState.showSnackbar(
                            context.getString(R.string.downloads_batch_added, added),
                        )
                    }
                }
                added > 0
            },
        )
    }

    duplicatePrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = viewModel::dismissDuplicatePrompt,
            title = { Text(stringResource(R.string.downloads_duplicate_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.downloads_duplicate_body,
                        prompt.conflict.fileName,
                        prompt.conflict.sizeBytes,
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                            if (viewModel.addLink(
                                    url = prompt.url,
                                    fileName = prompt.fileName,
                                    referrer = prompt.referrer,
                                    conflictAction = DuplicateConflictAction.AUTO_RENAME,
                                )
                            ) {
                            viewModel.dismissDuplicatePrompt()
                            showAddLink = false
                        }
                    }
                }) { Text(stringResource(R.string.downloads_duplicate_auto_rename)) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        scope.launch {
                            if (viewModel.addLink(
                                    url = prompt.url,
                                    fileName = prompt.fileName,
                                    referrer = prompt.referrer,
                                    conflictAction = DuplicateConflictAction.OVERWRITE,
                                )
                            ) {
                                viewModel.dismissDuplicatePrompt()
                                showAddLink = false
                            }
                        }
                    }) { Text(stringResource(R.string.downloads_duplicate_overwrite)) }
                    TextButton(onClick = viewModel::dismissDuplicatePrompt) {
                        Text(stringResource(R.string.downloads_cancel))
                    }
                }
            },
        )
    }

    propertiesJob?.let { job ->
        DownloadPropertiesSheet(
            job = job,
            destinationLabel = destination?.let(::folderLabel)
                ?: stringResource(R.string.downloads_default_destination_path),
            wifiOnly = options.wifiOnly,
            hashState = fileHashes[job.id],
            onLoadHash = { viewModel.loadSha256(job) },
            onDismiss = { propertiesJob = null },
        )
    }

    removeJob?.let { job ->
        AlertDialog(
            onDismissRequest = { removeJob = null },
            title = { Text(stringResource(R.string.downloads_remove_confirm_title)) },
            text = { Text(stringResource(R.string.downloads_remove_confirm_body, job.fileName)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.cancel(job)
                        removeJob = null
                    },
                ) { Text(stringResource(R.string.downloads_remove)) }
            },
            dismissButton = {
                TextButton(onClick = { removeJob = null }) {
                    Text(stringResource(R.string.downloads_cancel))
                }
            },
        )
    }
}

/** Row overflow actions mirroring 1DM's multi-row download menu. */
internal enum class JobMenuAction {
    MOVE_UP,
    MOVE_DOWN,
    RESUME,
    REFRESH,
    FORCE_MERGE,
    SETTINGS,
    REDOWNLOAD,
    REMOVE,
    COPY_LINK,
    PROPERTIES,
}

