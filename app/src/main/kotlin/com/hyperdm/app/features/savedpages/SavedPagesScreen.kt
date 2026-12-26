package com.hyperdm.app.features.savedpages

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Article
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.R
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.app.ui.theme.data
import com.hyperdm.app.ui.theme.dataLabel
import com.hyperdm.storage.savedpages.SavedPage
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Saved Pages screen (2.18.14, 2.25.1–2.25.5): list, search, multi-select, share, open, delete,
 * Reader mode (with reader search and font-size controls), PDF export, and saved-pages location
 * setting. Call with just `SavedPagesScreen(onBack = ...)` or pass [onOpenLocation] to open saved
 * files in the browser instead of an external viewer.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SavedPagesScreen(
    onBack: () -> Unit,
    onOpenLocation: ((locationUri: String, mimeType: String) -> Unit)? = null,
) {
    val viewModel: SavedPagesViewModel = hiltViewModel()
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        val request = PendingSavedPage.consume() ?: return@LaunchedEffect
        if (request.asPdf) {
            viewModel.savePdf(
                request.title,
                request.url,
                com.hyperdm.storage.savedpages.HtmlTextExtractor.plainText(request.html),
            )
        } else {
            viewModel.saveHtml(request.title, request.url, request.html, readerMode = false)
        }
    }
    val snackbarHost = remember { SnackbarHostState() }

    var query by rememberSaveable { mutableStateOf("") }
    var selectedIds by rememberSaveable { mutableStateOf(setOf<String>()) }
    var showDeleteDialog by remember { mutableStateOf(false) }

    val shareChooserTitle = stringResource(R.string.wave8_sp_share_title)
    val openChooserTitle = stringResource(R.string.wave8_sp_open_title)
    val openSaved: (String, String) -> Unit = { locationUri, mimeType ->
        val custom = onOpenLocation
        if (custom != null) {
            custom(locationUri, mimeType)
        } else {
            openSavedWithSystemIntent(context, locationUri, mimeType, openChooserTitle)
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> if (uri != null) viewModel.importFromUri(uri) }

    val locationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri -> if (uri != null) viewModel.setLocationTree(uri) }

    LaunchedEffect(ui.notice) {
        val notice = ui.notice ?: return@LaunchedEffect
        val msg = when (notice.kind) {
            SavedPageNotice.Kind.SAVED_HTML -> context.getString(R.string.wave8_sp_saved_html)
            SavedPageNotice.Kind.SAVED_PDF -> context.getString(R.string.wave8_sp_saved_pdf)
            SavedPageNotice.Kind.FAILED -> context.getString(R.string.wave8_sp_save_failed)
            SavedPageNotice.Kind.DELETED -> context.getString(R.string.wave8_sp_deleted, notice.count)
            SavedPageNotice.Kind.IMPORTED -> context.getString(R.string.wave8_sp_saved_html)
        }
        viewModel.consumeNotice()
        snackbarHost.showSnackbar(msg)
    }

    BackHandler(enabled = ui.reader != null || selectedIds.isNotEmpty()) {
        if (ui.reader != null) viewModel.closeReader() else selectedIds = emptySet()
    }

    val visible = remember(ui.pages, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) ui.pages else ui.pages.filter {
            it.title.lowercase().contains(q) || it.urlLabel.lowercase().contains(q) || it.fileName.lowercase().contains(q)
        }
    }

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
                        onClick = { if (selectedIds.isNotEmpty()) selectedIds = emptySet() else onBack() },
                        modifier = Modifier.semantics { contentDescription = backLabel },
                    ) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = null)
                    }
                },
                title = {
                    Text(
                        text = if (selectedIds.isNotEmpty()) {
                            stringResource(R.string.wave8_sp_selected_count, selectedIds.size)
                        } else {
                            stringResource(R.string.wave8_sp_title)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    TextButton(onClick = { importLauncher.launch(arrayOf("*/*")) }) {
                        Text(stringResource(R.string.wave8_sp_import_html), color = HyperDMSemanticColors.onToolbar)
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            // Location setting bar (2.18.14, 2.25.2).
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.wave8_sp_location_label) + ": " +
                                if (ui.locationTreeUri != null) {
                                    stringResource(R.string.wave8_sp_location_custom)
                                } else {
                                    stringResource(R.string.wave8_sp_location_internal)
                                },
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TextButton(onClick = { locationLauncher.launch(null) }) {
                            Text(stringResource(R.string.wave8_sp_change_location))
                        }
                        if (ui.locationTreeUri != null) {
                            TextButton(onClick = { viewModel.setLocationTree(null) }) {
                                Text(stringResource(R.string.wave8_sp_reset_location))
                            }
                        }
                    }
                }
            }
            HorizontalDivider()

            if (selectedIds.isNotEmpty()) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(R.string.wave8_sp_selected_count, selectedIds.size),
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { selectedIds = visible.map { it.id }.toSet() }) {
                                Text(stringResource(R.string.wave8_sp_select_all))
                            }
                            TextButton(onClick = { selectedIds = emptySet() }) {
                                Text(stringResource(R.string.wave8_sp_deselect_all))
                            }
                        }
                        Row {
                            TextButton(
                                onClick = {
                                    val selected = ui.pages.filter { it.id in selectedIds }
                                    shareSavedPages(context, selected, shareChooserTitle)
                                },
                            ) { Text(stringResource(R.string.wave8_sp_share)) }
                            TextButton(
                                onClick = { showDeleteDialog = true },
                                colors = ButtonDefaults.textButtonColors(contentColor = HyperDMSemanticColors.error),
                            ) { Text(stringResource(R.string.wave8_sp_delete)) }
                        }
                    }
                }
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
                placeholder = { Text(stringResource(R.string.wave8_sp_search)) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Filled.Clear, contentDescription = stringResource(R.string.browserdata_clear_search))
                        }
                    }
                },
            )
            HorizontalDivider()

            if (visible.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (ui.pages.isEmpty()) {
                            stringResource(R.string.wave8_sp_empty)
                        } else {
                            stringResource(R.string.wave8_sp_no_matches, query)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(24.dp),
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    items(items = visible, key = { it.id }, contentType = { "saved-page" }) { page ->
                        SavedPageRow(
                            page = page,
                            selected = page.id in selectedIds,
                            onToggleSelected = {
                                selectedIds = if (page.id in selectedIds) selectedIds - page.id else selectedIds + page.id
                            },
                            onOpen = { openSaved(page.locationUri, page.mimeType) },
                            onOpenReader = { viewModel.openReader(page) },
                            onShare = {
                                shareSavedPages(context, listOf(page), shareChooserTitle)
                            },
                            onExportPdf = { viewModel.exportSavedPageAsPdf(page) },
                            onDelete = { viewModel.deleteSelected(listOf(page.id)) },
                        )
                    }
                }
            }
        }
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text(stringResource(R.string.wave8_sp_delete_selected_title)) },
            text = {
                Text(stringResource(R.string.wave8_sp_delete_selected_message, selectedIds.size))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val ids = selectedIds.toList()
                        selectedIds = emptySet()
                        showDeleteDialog = false
                        viewModel.deleteSelected(ids)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = HyperDMSemanticColors.error),
                ) { Text(stringResource(R.string.wave8_sp_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text(stringResource(R.string.browserdata_cancel))
                }
            },
        )
    }

    ui.reader?.let { reader ->
        ReaderModeDialog(reader = reader, onClose = { viewModel.closeReader() })
    }
}

private fun shareSavedPages(context: android.content.Context, pages: List<SavedPage>, chooserTitle: String): Boolean {
    if (pages.isEmpty()) return false
    val uris = ArrayList<Uri>()
    for (page in pages) {
        val uri = shareableUri(context, page) ?: continue
        uris.add(uri)
    }
    if (uris.isEmpty()) return false
    return runCatching {
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = pages.first().mimeType.ifBlank { "*/*" }
                putExtra(Intent.EXTRA_STREAM, uris[0])
                clipData = ClipData.newRawUri("saved-page", uris[0])
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                clipData = ClipData.newRawUri("saved-page", uris[0])
            }
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(intent, chooserTitle).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        true
    }.getOrDefault(false)
}

private fun shareableUri(context: android.content.Context, page: SavedPage): Uri? {
    if (page.locationUri.startsWith("content://")) return Uri.parse(page.locationUri)
    val path = if (page.locationUri.startsWith("file://")) {
        Uri.parse(page.locationUri).path.orEmpty()
    } else {
        page.locationUri
    }
    val file = File(path)
    if (!file.exists()) return null
    return runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrNull()
}

private fun openSavedWithSystemIntent(
    context: android.content.Context,
    locationUri: String,
    mimeType: String,
    chooserTitle: String,
) {
    val uri = shareableUri(
        context,
        SavedPage(
            id = "", title = "", fileName = "", locationUri = locationUri, urlLabel = "",
            mimeType = mimeType, savedAtEpochMs = 0L, sizeBytes = 0L, readerMode = false,
        ),
    ) ?: return
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType.ifBlank { "*/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri("saved-page", uri)
        }
        context.startActivity(Intent.createChooser(intent, chooserTitle))
    }
}

@Composable
private fun SavedPageRow(
    page: SavedPage,
    selected: Boolean,
    onToggleSelected: () -> Unit,
    onOpen: () -> Unit,
    onOpenReader: () -> Unit,
    onShare: () -> Unit,
    onExportPdf: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    var menuOpen by remember { mutableStateOf(false) }
    val isHtml = page.mimeType.startsWith("text/html", ignoreCase = true)
    val savedAt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.getDefault())
        .format(Date(page.savedAtEpochMs))

    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(start = 2.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = selected, onCheckedChange = { onToggleSelected() })
                Icon(
                    Icons.Filled.Article,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(page.title.ifBlank { page.fileName }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(page.fileName, style = MaterialTheme.typography.data, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(savedAt, style = MaterialTheme.typography.dataLabel, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = onOpen) {
                    Icon(
                        Icons.Filled.OpenInBrowser,
                        contentDescription = stringResource(R.string.wave8_sp_open),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                IconButton(onClick = onShare) {
                    Icon(
                        Icons.Filled.Share,
                        contentDescription = stringResource(R.string.wave8_sp_share),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = page.title)
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        if (isHtml) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wave8_sp_reader_mode)) },
                                onClick = { menuOpen = false; onOpenReader() },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wave8_sp_export_pdf)) },
                                onClick = { menuOpen = false; onExportPdf() },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.wave8_sp_open)) },
                            onClick = { menuOpen = false; onOpen() },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.wave8_sp_delete)) },
                            onClick = { menuOpen = false; onDelete() },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderModeDialog(reader: ReaderContent, onClose: () -> Unit) {
    var readerQuery by rememberSaveable { mutableStateOf("") }
    var fontSize by rememberSaveable { mutableStateOf(18f) }
    var dark by rememberSaveable { mutableStateOf(false) }

    val shownText = remember(reader.text, readerQuery) {
        val q = readerQuery.trim()
        if (q.isEmpty()) {
            reader.text
        } else {
            reader.text.lineSequence()
                .filter { line -> line.contains(q, ignoreCase = true) }
                .joinToString("\n\n")
        }
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = if (dark) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.background,
        ) {
            Column(Modifier.fillMaxSize()) {
                TopAppBar(
                    title = {
                        Text(
                            reader.title,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium,
                        )
                    },
                    navigationIcon = {
                        TextButton(onClick = onClose) {
                            Text(stringResource(R.string.wave8_sp_reader_close))
                        }
                    },
                    actions = {
                        TextButton(onClick = { fontSize = (fontSize - 2f).coerceAtLeast(12f) }) {
                            Text(stringResource(R.string.wave8_sp_font_smaller))
                        }
                        TextButton(onClick = { fontSize = (fontSize + 2f).coerceAtMost(32f) }) {
                            Text(stringResource(R.string.wave8_sp_font_larger))
                        }
                        TextButton(onClick = { dark = !dark }) {
                            Text(
                                stringResource(
                                    if (dark) R.string.wave8_sp_light_theme else R.string.wave8_sp_dark_theme,
                                ),
                            )
                        }
                    },
                )
                HorizontalDivider()
                OutlinedTextField(
                    value = readerQuery,
                    onValueChange = { readerQuery = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    singleLine = true,
                    label = { Text(stringResource(R.string.wave8_sp_reader_search)) },
                )
                if (shownText.isBlank()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.wave8_sp_reader_no_results))
                    }
                } else {
                    SelectionContainer {
                        Text(
                            text = shownText,
                            fontSize = fontSize.sp,
                            lineHeight = (fontSize * 1.55f).sp,
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                        )
                    }
                }
            }
        }
    }
}
