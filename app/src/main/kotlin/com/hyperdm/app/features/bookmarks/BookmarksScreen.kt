package com.hyperdm.app.features.bookmarks

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.R
import com.hyperdm.app.browser.PendingUrlBurst
import com.hyperdm.app.PendingDestination
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.app.ui.theme.data
import com.hyperdm.app.ui.theme.dataLabel
import com.hyperdm.browser.manage.Bookmark
import com.hyperdm.storage.bookmarks.BookmarkFolder
import com.hyperdm.storage.bookmarks.BookmarkRowItem
import com.hyperdm.storage.bookmarks.BookmarkSortMode
import com.hyperdm.storage.bookmarks.BookmarkTreeLogic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Fallback for opening many URLs when caller only supplied legacy `onOpenUrl`. */
private fun openUrlsInBackgroundDefault(urls: List<String>) {
    if (urls.isEmpty()) return
    PendingUrlBurst.set(urls)
    PendingDestination.set("browser")
}

private sealed interface BookmarkDialog {
    data class CreateFolder(val parentId: String) : BookmarkDialog
    data class RenameFolder(val folder: BookmarkFolder) : BookmarkDialog
    data object AddBookmark : BookmarkDialog
    data class EditBookmark(val bookmark: Bookmark) : BookmarkDialog
    data object MoveSelected : BookmarkDialog
    data class MoveFolder(val folder: BookmarkFolder) : BookmarkDialog
    data class DeleteFolder(val folder: BookmarkFolder) : BookmarkDialog
    data object DeleteSelected : BookmarkDialog
    data object SortDialog : BookmarkDialog
    data object SettingsDialog : BookmarkDialog
}

/**
 * Full Wave 8 bookmark manager: folder tree, search, custom sort, multi-select/move/delete,
 * bookmark all tabs, open all (+/- subfolders), HTML + tab-delimited import/export, and
 * remembered scroll positions per folder.
 *
 * Call signature stays source-compatible with `BookmarksScreen(onBack, onOpenUrl)`; additional
 * parameters have defaults so existing navigation call sites compile unchanged.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun BookmarksScreen(
    onBack: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onOpenManyInBackground: (List<String>) -> Unit = ::openUrlsInBackgroundDefault,
) {
    val viewModel: BookmarksViewModel = hiltViewModel()
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHost = remember { SnackbarHostState() }

    var query by rememberSaveable { mutableStateOf("") }
    var overflowOpen by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<BookmarkDialog?>(null) }
    var exportFormat by remember { mutableStateOf(BookmarkExportFormat.HTML) }
    var pendingExportText by remember { mutableStateOf<String?>(null) }

    val htmlExportName = stringResource(R.string.wave8_bm_export_html_filename)
    val tsvExportName = stringResource(R.string.wave8_bm_export_tsv_filename)
    val exportDoneMsg = stringResource(R.string.wave8_bm_export_done)
    val exportFailMsg = stringResource(R.string.wave8_bm_export_failed)
    val importFailMsg = stringResource(R.string.wave8_bm_import_failed)
    val folderLabel = stringResource(R.string.wave8_bm_folder_name_label)
    val untitled = stringResource(R.string.browserdata_untitled)
    val bookmarksTitle = stringResource(R.string.browserdata_bookmarks_title)

    val htmlExporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/html"),
    ) { uri ->
        val text = pendingExportText
        pendingExportText = null
        if (uri != null && text != null) {
            scope.launch(Dispatchers.IO) {
                val ok = runCatching {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                        out.write(text.toByteArray(Charsets.UTF_8))
                    } ?: error("No output stream")
                }.isSuccess
                withContextMain { snackbarHost.showSnackbar(if (ok) exportDoneMsg else exportFailMsg) }
                viewModel.reportExportResult(ok)
            }
        }
    }
    val tsvExporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val text = pendingExportText
        pendingExportText = null
        if (uri != null && text != null) {
            scope.launch(Dispatchers.IO) {
                val ok = runCatching {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                        out.write(text.toByteArray(Charsets.UTF_8))
                    } ?: error("No output stream")
                }.isSuccess
                withContextMain { snackbarHost.showSnackbar(if (ok) exportDoneMsg else exportFailMsg) }
                viewModel.reportExportResult(ok)
            }
        }
    }
    val importer = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                val text = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val bytes = input.readBytes()
                        require(bytes.size <= MAX_IMPORT_BYTES) { "Import file too large" }
                        bytes.toString(Charsets.UTF_8)
                    }
                }.getOrNull()
                if (text != null) {
                    viewModel.importContent(text)
                } else {
                    viewModel.reportImportFailure()
                    withContextMain { snackbarHost.showSnackbar(importFailMsg) }
                }
            }
        }
    }

    // One-time notices mapped to localized snackbars.
    LaunchedEffect(ui.notice) {
        val notice = ui.notice ?: return@LaunchedEffect
        val msg = when (notice.kind) {
            BookmarkNotice.Kind.IMPORT_RESULT ->
                context.getString(R.string.wave8_bm_import_result, notice.count, notice.skipped)
            BookmarkNotice.Kind.BOOKMARK_ALL_DONE ->
                context.getString(R.string.wave8_bm_bookmarked_all, notice.count)
            BookmarkNotice.Kind.INVALID_URL -> context.getString(R.string.wave8_bm_invalid_url)
            BookmarkNotice.Kind.INVALID_FOLDER -> context.getString(R.string.wave8_bm_invalid_folder_name)
            BookmarkNotice.Kind.EXPORT_DONE -> context.getString(R.string.wave8_bm_export_done)
            BookmarkNotice.Kind.EXPORT_FAILED -> context.getString(R.string.wave8_bm_export_failed)
            BookmarkNotice.Kind.IMPORT_FAILED -> context.getString(R.string.wave8_bm_import_failed)
            BookmarkNotice.Kind.FOLDER_INVALID_MOVE ->
                context.getString(R.string.wave8_bm_cannot_move_folder)
        }
        viewModel.consumeNotice()
        snackbarHost.showSnackbar(msg)
    }

    // Leave folder on system back before leaving the screen.
    BackHandler(enabled = ui.currentFolderId != BookmarkTreeLogic.ROOT_FOLDER_ID) {
        if (!viewModel.navigateUp()) onBack()
    }

    val currentTitle = ui.folders.firstOrNull { it.id == ui.currentFolderId }?.name ?: bookmarksTitle

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHost) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = HyperDMSemanticColors.toolbar,
                    titleContentColor = HyperDMSemanticColors.onToolbar,
                    navigationIconContentColor = HyperDMSemanticColors.onToolbar,
                    actionIconContentColor = HyperDMSemanticColors.onToolbar,
                ),
                navigationIcon = {
                    val backLabel = stringResource(R.string.browserdata_back)
                    IconButton(
                        onClick = {
                            if (ui.selectedIds.isNotEmpty()) {
                                viewModel.deselectAll()
                            } else if (!viewModel.navigateUp()) {
                                onBack()
                            }
                        },
                        modifier = Modifier.semantics { contentDescription = backLabel },
                    ) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = null)
                    }
                },
                title = {
                    Text(
                        text = currentTitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    IconButton(onClick = { dialog = BookmarkDialog.AddBookmark }) {
                        Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.wave8_bm_add_bookmark))
                    }
                    IconButton(onClick = { dialog = BookmarkDialog.CreateFolder(ui.currentFolderId) }) {
                        Icon(
                            Icons.Filled.CreateNewFolder,
                            contentDescription = stringResource(R.string.wave8_bm_new_folder),
                        )
                    }
                    Box {
                        IconButton(onClick = { overflowOpen = true }) {
                            Icon(
                                Icons.Filled.MoreVert,
                                contentDescription = stringResource(R.string.wave8_bm_more_actions),
                            )
                        }
                        BookmarksOverflowMenu(
                            expanded = overflowOpen,
                            onDismiss = { overflowOpen = false },
                            onNewFolder = { dialog = BookmarkDialog.CreateFolder(ui.currentFolderId) },
                            onBookmarkAllTabs = {
                                val stamp = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                                    .format(Date(System.currentTimeMillis()))
                                viewModel.bookmarkAllTabs(
                                    context.getString(R.string.wave8_bm_all_tabs_folder_name, stamp).take(80),
                                )
                            },
                            onOpenAllHere = {
                                onOpenManyInBackground(viewModel.urlsInCurrentFolder(false))
                            },
                            onOpenAllWithSubfolders = {
                                onOpenManyInBackground(viewModel.urlsInCurrentFolder(true))
                            },
                            onSort = { dialog = BookmarkDialog.SortDialog },
                            onSettings = { dialog = BookmarkDialog.SettingsDialog },
                            onImport = { importer.launch(arrayOf("*/*")) },
                            onExportHtml = {
                                exportFormat = BookmarkExportFormat.HTML
                                scope.launch {
                                    pendingExportText = viewModel.buildExport(BookmarkExportFormat.HTML)
                                    htmlExporter.launch(htmlExportName)
                                }
                            },
                            onExportTsv = {
                                exportFormat = BookmarkExportFormat.TAB_DELIMITED
                                scope.launch {
                                    pendingExportText = viewModel.buildExport(BookmarkExportFormat.TAB_DELIMITED)
                                    tsvExporter.launch(tsvExportName)
                                }
                            },
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            // Breadcrumb navigation (hidden while searching globally).
            if (query.isBlank() && ui.currentFolderId != BookmarkTreeLogic.ROOT_FOLDER_ID) {
                val trail = remember(ui.currentFolderId, ui.folders) { viewModel.breadcrumb() }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { viewModel.openFolder(BookmarkTreeLogic.ROOT_FOLDER_ID) }) {
                        Text(stringResource(R.string.wave8_bm_root_folder), style = MaterialTheme.typography.labelLarge)
                    }
                    trail.forEachIndexed { index, folder ->
                        Text("/", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 2.dp))
                        TextButton(onClick = { viewModel.navigateToBreadcrumb(index) }) {
                            Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            // Selection bar with multi-move, delete, select-all and deselect-all (2.17.8).
            if (ui.selectedIds.isNotEmpty()) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = stringResource(R.string.wave8_bm_selected_count, ui.selectedIds.size),
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { viewModel.selectAllVisible(query) }) {
                                Text(stringResource(R.string.wave8_bm_select_all))
                            }
                            TextButton(onClick = { viewModel.deselectAll() }) {
                                Text(stringResource(R.string.wave8_bm_deselect_all))
                            }
                        }
                        Row {
                            TextButton(onClick = { dialog = BookmarkDialog.MoveSelected }) {
                                Text(stringResource(R.string.wave8_bm_move_to))
                            }
                            TextButton(
                                onClick = { dialog = BookmarkDialog.DeleteSelected },
                                colors = ButtonDefaults.textButtonColors(contentColor = HyperDMSemanticColors.error),
                            ) {
                                Text(stringResource(R.string.wave8_bm_delete))
                            }
                        }
                    }
                }
            }

            val rows = remember(ui, query) { viewModel.visibleRows(query) }
            val resultsLabel = stringResource(R.string.wave8_bm_folder_item_count, rows.size)
            val searchLabel = stringResource(R.string.browserdata_search_content_desc)
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 5.dp)
                    .semantics { contentDescription = searchLabel },
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
                placeholder = { Text(stringResource(R.string.browserdata_search_bookmarks)) },
                supportingText = { Text(resultsLabel, style = MaterialTheme.typography.labelSmall) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        val clearLabel = stringResource(R.string.browserdata_clear_search)
                        IconButton(
                            onClick = { query = "" },
                            modifier = Modifier.semantics { contentDescription = clearLabel },
                        ) {
                            Icon(Icons.Filled.Clear, contentDescription = null)
                        }
                    }
                },
            )
            HorizontalDivider()

            if (rows.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (ui.bookmarks.isEmpty() && ui.folders.isEmpty()) {
                            stringResource(R.string.browserdata_no_bookmarks)
                        } else if (query.isNotBlank()) {
                            stringResource(R.string.browserdata_no_bookmark_matches, query)
                        } else {
                            stringResource(R.string.wave8_bm_empty_folder)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(24.dp),
                    )
                }
            } else {
                val listState: LazyListState = rememberLazyListState()
                // Restore remembered pixel offset when switching into this folder.
                LaunchedEffect(ui.currentFolderId, ui.loading) {
                    if (!ui.loading) {
                        val saved = viewModel.scrollOffset(ui.currentFolderId)
                        if (saved > 0 && listState.firstVisibleItemIndex == 0) {
                            listState.scroll { scrollBy(saved.toFloat()) }
                        }
                    }
                }
                val folderForScroll = ui.currentFolderId
                DisposableEffect(folderForScroll) {
                    onDispose {
                        viewModel.saveScrollOffset(folderForScroll, absoluteScrollPx(listState))
                    }
                }

                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    items(items = rows, key = ::rowKey) { row ->
                        when (row) {
                            is BookmarkRowItem.Folder -> FolderRow(
                                folder = row.folder,
                                count = row.count,
                                onClick = {
                                    query = ""
                                    viewModel.openFolder(row.folder.id)
                                },
                                onRename = { dialog = BookmarkDialog.RenameFolder(row.folder) },
                                onMove = { dialog = BookmarkDialog.MoveFolder(row.folder) },
                                onDelete = { dialog = BookmarkDialog.DeleteFolder(row.folder) },
                                onSetDefault = { viewModel.setDefaultFolder(row.folder.id) },
                                onOpenAll = { includeSub ->
                                    val urls = BookmarkTreeLogic.bookmarksInTree(
                                        ui.folders,
                                        row.folder.id,
                                        ui.placements,
                                        ui.bookmarks,
                                        includeSub,
                                    ).map { it.sourceUrl }.distinct()
                                    onOpenManyInBackground(urls)
                                },
                            )
                            is BookmarkRowItem.Bookmark -> BookmarkRow(
                                bookmark = row.bookmark,
                                untitled = untitled,
                                selected = row.bookmark.id in ui.selectedIds,
                                onToggleSelected = { viewModel.toggleSelected(row.bookmark.id) },
                                onOpen = { onOpenUrl(row.bookmark.sourceUrl) },
                                onOpenBackground = { onOpenManyInBackground(listOf(row.bookmark.sourceUrl)) },
                                onEdit = { dialog = BookmarkDialog.EditBookmark(row.bookmark) },
                                onRemove = { viewModel.removeBookmark(row.bookmark.id) },
                            )
                        }
                    }
                }
            }
        }
    }

    BookmarkDialogHost(
        dialog = dialog,
        onDismiss = { dialog = null },
        viewModel = viewModel,
        folderLabel = folderLabel,
        untitled = untitled,
    )
}

private const val MAX_IMPORT_BYTES = 16 * 1024 * 1024

private suspend fun withContextMain(block: suspend () -> Unit) =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { block() }

private fun rowKey(row: BookmarkRowItem): String = when (row) {
    is BookmarkRowItem.Folder -> "folder:${row.folder.id}"
    is BookmarkRowItem.Bookmark -> "bm:${row.bookmark.id}"
}

private fun absoluteScrollPx(state: LazyListState): Int {
    val visible = state.layoutInfo.visibleItemsInfo
    val avg = visible.takeIf { it.isNotEmpty() }?.map { it.size }?.average()?.toInt() ?: 72
    return (state.firstVisibleItemIndex * avg + state.firstVisibleItemScrollOffset).coerceAtLeast(0)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderRow(
    folder: BookmarkFolder,
    count: Int,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit,
    onSetDefault: () -> Unit,
    onOpenAll: (Boolean) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val openLabel = stringResource(R.string.wave8_bm_open_folder_desc, folder.name)
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = { menuOpen = true }),
    ) {
        Box {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 60.dp)
                    .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.Folder,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f).semantics { contentDescription = openLabel }) {
                    Text(folder.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        stringResource(R.string.wave8_bm_folder_item_count, count),
                        style = MaterialTheme.typography.dataLabel,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = folder.name)
                }
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.wave8_bm_open_all_here)) },
                    onClick = { menuOpen = false; onOpenAll(false) },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.wave8_bm_open_all_with_subfolders)) },
                    onClick = { menuOpen = false; onOpenAll(true) },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.wave8_bm_rename_folder)) },
                    onClick = { menuOpen = false; onRename() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.wave8_bm_move_to)) },
                    onClick = { menuOpen = false; onMove() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.wave8_bm_set_default_folder)) },
                    onClick = { menuOpen = false; onSetDefault() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.wave8_bm_delete_folder), color = HyperDMSemanticColors.error) },
                    onClick = { menuOpen = false; onDelete() },
                )
            }
        }
    }
}

@Composable
private fun BookmarkRow(
    bookmark: Bookmark,
    untitled: String,
    selected: Boolean,
    onToggleSelected: () -> Unit,
    onOpen: () -> Unit,
    onOpenBackground: () -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
) {
    val title = bookmark.title.ifBlank { untitled }
    val savedAt = stringResource(
        R.string.browserdata_saved_at,
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.getDefault())
            .format(Date(bookmark.savedAtEpochMs)),
    )
    val openLabel = stringResource(R.string.browserdata_open_label, title)
    val removeLabel = stringResource(R.string.browserdata_remove_label, title)
    val colors = MaterialTheme.colorScheme

    Surface(shape = MaterialTheme.shapes.small, color = colors.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(start = 2.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = selected, onCheckedChange = { onToggleSelected() })
            Spacer(Modifier.width(2.dp))
            Icon(Icons.Filled.Bookmark, contentDescription = null, tint = colors.primary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(bookmark.urlLabel, style = MaterialTheme.typography.data, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(savedAt, style = MaterialTheme.typography.dataLabel, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onOpenBackground, modifier = Modifier.size(44.dp)) {
                Icon(
                    Icons.Filled.Bookmark,
                    contentDescription = stringResource(R.string.wave8_bm_open_in_background),
                    tint = colors.secondary,
                    modifier = Modifier.size(20.dp),
                )
            }
            IconButton(onClick = onOpen, modifier = Modifier.size(44.dp).semantics { contentDescription = openLabel }) {
                Icon(Icons.Filled.OpenInBrowser, contentDescription = null, tint = colors.primary, modifier = Modifier.size(22.dp))
            }
            IconButton(onClick = onEdit, modifier = Modifier.size(44.dp)) {
                Icon(
                    Icons.Filled.Edit,
                    contentDescription = stringResource(R.string.wave8_bm_edit_bookmark),
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
            IconButton(onClick = onRemove, modifier = Modifier.size(44.dp).semantics { contentDescription = removeLabel }) {
                Icon(Icons.Filled.Delete, contentDescription = null, tint = HyperDMSemanticColors.error, modifier = Modifier.size(22.dp))
            }
        }
    }
}

@Composable
private fun BookmarksOverflowMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onNewFolder: () -> Unit,
    onBookmarkAllTabs: () -> Unit,
    onOpenAllHere: () -> Unit,
    onOpenAllWithSubfolders: () -> Unit,
    onSort: () -> Unit,
    onSettings: () -> Unit,
    onImport: () -> Unit,
    onExportHtml: () -> Unit,
    onExportTsv: () -> Unit,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.wave8_bm_new_folder)) },
            onClick = { onDismiss(); onNewFolder() },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.wave8_bm_bookmark_all_tabs)) },
            onClick = { onDismiss(); onBookmarkAllTabs() },
        )
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text(stringResource(R.string.wave8_bm_open_all_here)) },
            onClick = { onDismiss(); onOpenAllHere() },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.wave8_bm_open_all_with_subfolders)) },
            onClick = { onDismiss(); onOpenAllWithSubfolders() },
        )
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text(stringResource(R.string.wave8_bm_sort)) },
            onClick = { onDismiss(); onSort() },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.wave8_bm_settings)) },
            onClick = { onDismiss(); onSettings() },
        )
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text(stringResource(R.string.wave8_bm_import)) },
            onClick = { onDismiss(); onImport() },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.wave8_bm_export_html)) },
            onClick = { onDismiss(); onExportHtml() },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.wave8_bm_export_tsv)) },
            onClick = { onDismiss(); onExportTsv() },
        )
    }
}

@Composable
private fun BookmarkDialogHost(
    dialog: BookmarkDialog?,
    onDismiss: () -> Unit,
    viewModel: BookmarksViewModel,
    folderLabel: String,
    untitled: String,
) {
    when (val d = dialog) {
        null -> Unit
        is BookmarkDialog.CreateFolder -> {
            var name by remember(d) { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.wave8_bm_new_folder)) },
                text = {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        label = { Text(folderLabel) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
                confirmButton = {
                    TextButton(
                        enabled = name.isNotBlank(),
                        onClick = { viewModel.createFolder(d.parentId, name); onDismiss() },
                    ) { Text(stringResource(R.string.wave8_bm_create)) }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.browserdata_cancel)) }
                },
            )
        }
        is BookmarkDialog.RenameFolder -> {
            var name by remember(d) { mutableStateOf(d.folder.name) }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.wave8_bm_rename_folder)) },
                text = {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        label = { Text(folderLabel) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
                confirmButton = {
                    TextButton(
                        enabled = name.isNotBlank(),
                        onClick = { viewModel.renameFolder(d.folder.id, name); onDismiss() },
                    ) { Text(stringResource(R.string.wave8_bm_save)) }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.browserdata_cancel)) }
                },
            )
        }
        BookmarkDialog.AddBookmark, is BookmarkDialog.EditBookmark -> {
            val existing = (d as? BookmarkDialog.EditBookmark)?.bookmark
            var title by remember(d) { mutableStateOf(existing?.title.orEmpty()) }
            var url by remember(d) { mutableStateOf(existing?.sourceUrl.orEmpty()) }
            val currentFolder = viewModel.ui.value.currentFolderId
            var selectedFolderId by remember(d) {
                mutableStateOf(
                    existing?.let { _ ->
                        viewModel.ui.value.placements[existing.id] ?: currentFolder
                    } ?: currentFolder,
                )
            }
            var folderDropdown by remember { mutableStateOf(false) }
            val options = remember(viewModel.ui.value.folders) { viewModel.folderOptions() }
            val selectedFolderLabel = if (selectedFolderId == BookmarkTreeLogic.ROOT_FOLDER_ID) {
                stringResource(R.string.wave8_bm_root_folder)
            } else {
                viewModel.ui.value.folders.firstOrNull { it.id == selectedFolderId }?.name
                    ?: stringResource(R.string.wave8_bm_root_folder)
            }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = {
                    Text(
                        stringResource(
                            if (existing == null) R.string.wave8_bm_add_bookmark else R.string.wave8_bm_edit_bookmark,
                        ),
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = title,
                            onValueChange = { title = it },
                            singleLine = true,
                            label = { Text(untitled) },
                            placeholder = { Text(stringResource(R.string.wave8_bm_title_optional)) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = url,
                            onValueChange = { url = it },
                            singleLine = true,
                            label = { Text(stringResource(R.string.wave8_bm_url_label)) },
                            placeholder = { Text("https://example.com") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Box {
                            TextButton(onClick = { folderDropdown = true }, modifier = Modifier.fillMaxWidth()) {
                                Text("${stringResource(R.string.wave8_bm_folder_label)}: $selectedFolderLabel")
                            }
                            DropdownMenu(expanded = folderDropdown, onDismissRequest = { folderDropdown = false }) {
                                options.forEach { (id, depth, name) ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (id == BookmarkTreeLogic.ROOT_FOLDER_ID) {
                                                    stringResource(R.string.wave8_bm_root_folder)
                                                } else {
                                                    "${"— ".repeat(depth - 1)}$name"
                                                },
                                            )
                                        },
                                        onClick = { selectedFolderId = id; folderDropdown = false },
                                    )
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = url.isNotBlank(),
                        onClick = {
                            viewModel.saveBookmark(existing?.id, url, title, selectedFolderId)
                            onDismiss()
                        },
                    ) { Text(stringResource(R.string.wave8_bm_save)) }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.browserdata_cancel)) }
                },
            )
        }
        BookmarkDialog.MoveSelected -> {
            FolderPickerDialog(
                title = stringResource(R.string.wave8_bm_move_to),
                viewModel = viewModel,
                excludedFolderId = null,
                onPick = { target -> viewModel.moveSelectedTo(target); onDismiss() },
                onDismiss = onDismiss,
            )
        }
        is BookmarkDialog.MoveFolder -> {
            FolderPickerDialog(
                title = stringResource(R.string.wave8_bm_move_folder_to),
                viewModel = viewModel,
                excludedFolderId = d.folder.id,
                onPick = { target -> viewModel.moveFolder(d.folder.id, target); onDismiss() },
                onDismiss = onDismiss,
            )
        }
        is BookmarkDialog.DeleteFolder -> {
            var deleteContents by remember { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.wave8_bm_delete_folder_title, d.folder.name)) },
                text = {
                    Column {
                        Text(stringResource(R.string.wave8_bm_delete_folder_message))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = deleteContents, onCheckedChange = { deleteContents = it })
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.wave8_bm_delete_folder_also_items))
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = { viewModel.deleteFolder(d.folder, deleteContents); onDismiss() },
                        colors = ButtonDefaults.textButtonColors(contentColor = HyperDMSemanticColors.error),
                    ) { Text(stringResource(R.string.wave8_bm_delete)) }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.browserdata_cancel)) }
                },
            )
        }
        BookmarkDialog.DeleteSelected -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.wave8_bm_delete_selected_title)) },
                text = {
                    Text(
                        stringResource(
                            R.string.wave8_bm_delete_selected_message,
                            viewModel.ui.value.selectedIds.size,
                        ),
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = { viewModel.deleteSelected(); onDismiss() },
                        colors = ButtonDefaults.textButtonColors(contentColor = HyperDMSemanticColors.error),
                    ) { Text(stringResource(R.string.wave8_bm_delete)) }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.browserdata_cancel)) }
                },
            )
        }
        BookmarkDialog.SortDialog -> {
            val current = viewModel.ui.value.prefs.sort
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.wave8_bm_sort)) },
                text = {
                    Column {
                        BookmarkSortMode.entries.forEach { mode ->
                            val label = when (mode) {
                                BookmarkSortMode.MANUAL -> R.string.wave8_bm_sort_manual
                                BookmarkSortMode.TITLE_ASC -> R.string.wave8_bm_sort_title_asc
                                BookmarkSortMode.TITLE_DESC -> R.string.wave8_bm_sort_title_desc
                                BookmarkSortMode.NEWEST_FIRST -> R.string.wave8_bm_sort_newest
                                BookmarkSortMode.OLDEST_FIRST -> R.string.wave8_bm_sort_oldest
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            ) {
                                RadioButton(selected = current == mode, onClick = { viewModel.setSort(mode); onDismiss() })
                                Text(stringResource(label), modifier = Modifier.padding(start = 8.dp))
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.browserdata_cancel)) }
                },
            )
        }
        BookmarkDialog.SettingsDialog -> {
            val prefs = viewModel.ui.value.prefs
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.wave8_bm_settings)) },
                text = {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.wave8_bm_folders_first), modifier = Modifier.weight(1f))
                            Switch(checked = prefs.foldersFirst, onCheckedChange = { viewModel.setFoldersFirst(it) })
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.wave8_bm_desktop_drawer), modifier = Modifier.weight(1f))
                            Switch(checked = prefs.desktopModeInDrawer, onCheckedChange = { viewModel.setDesktopModeInDrawer(it) })
                        }
                        Text(stringResource(R.string.wave8_bm_item_width), style = MaterialTheme.typography.labelLarge)
                        Row {
                            listOf(40, 48, 64, 80).forEach { w ->
                                FilterOptionButton(
                                    label = "${w}dp",
                                    selected = prefs.itemWidthDp == w,
                                    onClick = { viewModel.setItemWidthDp(w) },
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.wave8_bm_save)) }
                },
            )
        }
    }
}

@Composable
private fun FilterOptionButton(label: String, selected: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.padding(end = 4.dp)) {
        Text(
            text = if (selected) "✓ $label" else label,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun FolderPickerDialog(
    title: String,
    viewModel: BookmarksViewModel,
    excludedFolderId: String?,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val options = remember(viewModel.ui.value.folders) { viewModel.folderOptions() }
    val excludedSet = remember(excludedFolderId, viewModel.ui.value.folders) {
        if (excludedFolderId == null) emptySet()
        else BookmarkTreeLogic.descendantFolderIds(viewModel.ui.value.folders, excludedFolderId)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                items(options.filter { it.first !in excludedSet }, key = { it.first }) { (id, depth, name) ->
                    TextButton(onClick = { onPick(id) }, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = if (id == BookmarkTreeLogic.ROOT_FOLDER_ID) {
                                stringResource(R.string.wave8_bm_root_folder)
                            } else {
                                "${"— ".repeat((depth - 1).coerceAtLeast(0))}$name"
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.browserdata_cancel)) }
        },
    )
}
