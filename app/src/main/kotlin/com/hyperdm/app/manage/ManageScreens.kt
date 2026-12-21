package com.hyperdm.app.manage

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.R
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.browser.manage.BatchSelection
import com.hyperdm.browser.manage.Bookmark
import com.hyperdm.browser.manage.ConfirmedBatch
import com.hyperdm.browser.manage.HistoryEntry
import com.hyperdm.browser.manage.ImportedLink
import com.hyperdm.browser.manage.SiteControlState
import java.text.DateFormat
import java.util.Date

private enum class ManageSection(
    val labelRes: Int,
    val subtitleRes: Int,
    val icon: ImageVector,
) {
    Bookmarks(R.string.manage_section_bookmarks, R.string.manage_bookmarks_subtitle, Icons.Filled.Bookmark),
    History(R.string.manage_section_history, R.string.manage_history_subtitle, Icons.Filled.History),
    Private(R.string.manage_section_private, R.string.manage_private_subtitle, Icons.Filled.VisibilityOff),
    Import(R.string.manage_section_import_share, R.string.manage_import_subtitle, Icons.Filled.FileUpload),
    Batch(R.string.manage_section_batch, R.string.manage_batch_subtitle_short, Icons.Filled.Checklist),
    Sites(R.string.manage_section_sites, R.string.manage_sites_subtitle, Icons.Filled.Shield),
}

/**
 * Manage hub: a titled list of sections, each opening its own sub-page with a back arrow in
 * the purple toolbar (the 1DM hub/drawer pattern). All actions flow through [ManageViewModel];
 * nothing here downloads or probes automatically.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManageScreen(viewModel: ManageViewModel) {
    val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val bookmarkQuery by viewModel.bookmarkQuery.collectAsStateWithLifecycle()
    val historyQuery by viewModel.historyQuery.collectAsStateWithLifecycle()
    val privateActive by viewModel.privateActive.collectAsStateWithLifecycle()
    val consentGranted by viewModel.consentGranted.collectAsStateWithLifecycle()
    val importResult by viewModel.importResult.collectAsStateWithLifecycle()
    val selectedCount by viewModel.selectedCount.collectAsStateWithLifecycle()
    val selectedIds by viewModel.selectedIds.collectAsStateWithLifecycle()
    val batchConfirmed by viewModel.batchConfirmed.collectAsStateWithLifecycle()
    val siteControls by viewModel.siteControls.collectAsStateWithLifecycle()

    var openSectionName by rememberSaveable { mutableStateOf<String?>(null) }
    val openSection = ManageSection.entries.firstOrNull { it.name == openSectionName }

    val counts = mapOf(
        ManageSection.Bookmarks to bookmarks.size,
        ManageSection.History to history.size,
        ManageSection.Batch to selectedCount,
        ManageSection.Sites to siteControls.size,
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (openSection == null) {
                            stringResource(R.string.manage_title)
                        } else {
                            stringResource(openSection.labelRes)
                        },
                    )
                },
                navigationIcon = {
                    if (openSection != null) {
                        IconButton(onClick = { openSectionName = null }) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.manage_back),
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = HyperDMSemanticColors.toolbar,
                    titleContentColor = HyperDMSemanticColors.onToolbar,
                    navigationIconContentColor = HyperDMSemanticColors.onToolbar,
                    actionIconContentColor = HyperDMSemanticColors.onToolbar,
                ),
            )
        },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            val section = openSection
            if (section == null) {
                ManageHub(
                    counts = counts,
                    onOpen = { openSectionName = it.name },
                )
            } else {
                Column(
                    Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when (section) {
                        ManageSection.Bookmarks -> {
                            ManageSearchField(
                                query = bookmarkQuery,
                                onQueryChange = viewModel::onBookmarkQueryChange,
                                hint = stringResource(R.string.manage_search_bookmarks_hint),
                            )
                            BookmarksSection(viewModel, bookmarks, bookmarkQuery)
                        }
                        ManageSection.History -> {
                            ManageSearchField(
                                query = historyQuery,
                                onQueryChange = viewModel::onHistoryQueryChange,
                                hint = stringResource(R.string.manage_search_history_hint),
                            )
                            HistorySection(viewModel, history, historyQuery)
                        }
                        ManageSection.Private -> PrivateSection(viewModel, privateActive, consentGranted)
                        ManageSection.Import -> ImportSection(viewModel, importResult)
                        ManageSection.Batch -> BatchSection(
                            viewModel = viewModel,
                            bookmarks = bookmarks,
                            history = history,
                            selectedCount = selectedCount,
                            selectedIds = selectedIds,
                            confirmed = batchConfirmed,
                        )
                        ManageSection.Sites -> SitesSection(viewModel, siteControls)
                    }
                }
            }
        }
    }
}

/** Titled list hub: one card per section with icon, label, subtitle and optional count. */
@Composable
private fun ManageHub(
    counts: Map<ManageSection, Int>,
    onOpen: (ManageSection) -> Unit,
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        itemsIndexed(ManageSection.entries, key = { _, section -> section.name }) { _, section ->
            val title = stringResource(section.labelRes)
            val count = counts[section]
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 64.dp)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = stringResource(R.string.manage_section_open, title),
                            onClick = { onOpen(section) },
                        )
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        section.icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp),
                    )
                    Column(
                        Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            title,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            stringResource(section.subtitleRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (count != null) {
                        Text(
                            text = count.toString(),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        Icons.Filled.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Full-width search field with a 48 dp clear target. */
@Composable
private fun ManageSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    hint: String,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .semantics { contentDescription = hint },
        label = { Text(hint) },
        singleLine = true,
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }, modifier = Modifier.size(48.dp)) {
                    Icon(
                        Icons.Filled.Clear,
                        contentDescription = stringResource(R.string.manage_clear_search),
                    )
                }
            }
        },
    )
}

/** Card group with a heading and optional supporting text. */
@Composable
private fun SectionCard(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionHeader(title, subtitle)
            content()
        }
    }
}

@Composable
private fun SectionHeader(title: String, subtitle: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        if (subtitle != null) {
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Section-specific empty state, kept inside the same card language as the rest of the screen. */
@Composable
private fun EmptyState(icon: ImageVector, title: String, body: String? = null) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(32.dp),
            )
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                textAlign = TextAlign.Center,
            )
            if (body != null) {
                Text(
                    body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/**
 * One row of a grouped list. The first and last rows get the outer corners of the group; middle
 * rows stay square, so a lazy list still reads as a single card.
 */
@Composable
private fun GroupedSurface(index: Int, count: Int, content: @Composable () -> Unit) {
    val base = MaterialTheme.shapes.medium
    val shape = when {
        count <= 1 -> base
        index == 0 -> base.copy(bottomStart = ZeroCornerSize, bottomEnd = ZeroCornerSize)
        index == count - 1 -> base.copy(topStart = ZeroCornerSize, topEnd = ZeroCornerSize)
        else -> RectangleShape
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        content = content,
    )
}

/**
 * Bookmark/history row: leading icon, title, host label, and a 48 dp overflow menu with remove.
 * Removing asks for confirmation first; history also offers clear-all (which confirms too).
 */
@Composable
private fun LinkRow(
    icon: ImageVector,
    title: String,
    host: String,
    menuDescription: String,
    removeLabel: String,
    onRemove: () -> Unit,
    showDivider: Boolean,
    clearAllLabel: String? = null,
    onClearAll: (() -> Unit)? = null,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
            Column(
                Modifier.weight(1f).padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    host,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.MoreVert, contentDescription = menuDescription)
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(removeLabel, color = HyperDMSemanticColors.error) },
                        onClick = {
                            menuOpen = false
                            confirmRemove = true
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                        leadingIcon = {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = null,
                                tint = HyperDMSemanticColors.error,
                            )
                        },
                    )
                    if (onClearAll != null && clearAllLabel != null) {
                        DropdownMenuItem(
                            text = { Text(clearAllLabel, color = HyperDMSemanticColors.error) },
                            onClick = {
                                menuOpen = false
                                onClearAll()
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                            leadingIcon = {
                                Icon(
                                    Icons.Filled.ClearAll,
                                    contentDescription = null,
                                    tint = HyperDMSemanticColors.error,
                                )
                            },
                        )
                    }
                }
            }
        }
        if (showDivider) {
            HorizontalDivider(
                Modifier.padding(start = 56.dp),
                color = MaterialTheme.colorScheme.outlineVariant,
            )
        }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(stringResource(R.string.manage_remove_confirm_title)) },
            text = { Text(stringResource(R.string.manage_remove_confirm_body, title)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRemove = false
                        onRemove()
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = HyperDMSemanticColors.error,
                    ),
                ) { Text(stringResource(R.string.manage_remove)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) {
                    Text(stringResource(R.string.manage_cancel))
                }
            },
        )
    }
}

@Composable
private fun BookmarksSection(viewModel: ManageViewModel, bookmarks: List<Bookmark>, query: String) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp),
    ) {
        item {
            SectionCard(
                title = stringResource(R.string.manage_bookmarks_title),
                subtitle = stringResource(R.string.manage_bookmarks_subtitle),
                modifier = Modifier.padding(bottom = 10.dp),
            )
        }
        if (bookmarks.isEmpty()) {
            item {
                EmptyState(
                    icon = Icons.Filled.Bookmark,
                    title = if (query.isBlank()) {
                        stringResource(R.string.manage_bookmarks_empty_title)
                    } else {
                        stringResource(R.string.manage_no_matches_title)
                    },
                    body = if (query.isBlank()) {
                        stringResource(R.string.manage_bookmarks_empty_body)
                    } else {
                        stringResource(R.string.manage_no_matches_body, query)
                    },
                )
            }
        } else {
            itemsIndexed(bookmarks, key = { _, bookmark -> bookmark.id }) { index, bookmark ->
                val title = bookmark.title.ifBlank { bookmark.urlLabel }
                GroupedSurface(index = index, count = bookmarks.size) {
                    LinkRow(
                        icon = Icons.Filled.Bookmark,
                        title = title,
                        host = bookmark.urlLabel,
                        menuDescription = stringResource(R.string.manage_more_options, title),
                        removeLabel = stringResource(R.string.manage_remove_bookmark),
                        onRemove = { viewModel.deleteBookmark(bookmark.id) },
                        showDivider = index < bookmarks.lastIndex,
                    )
                }
            }
        }
    }
}

@Composable
private fun HistorySection(viewModel: ManageViewModel, history: List<HistoryEntry>, query: String) {
    var confirmClear by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            item {
                SectionCard(
                    title = stringResource(R.string.manage_history_title),
                    subtitle = stringResource(R.string.manage_history_subtitle),
                    modifier = Modifier.padding(bottom = 10.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.manage_history_recent, history.size),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { confirmClear = true },
                            enabled = history.isNotEmpty(),
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = HyperDMSemanticColors.error,
                            ),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.manage_history_clear_all))
                        }
                    }
                }
            }
            if (history.isEmpty()) {
                item {
                    EmptyState(
                        icon = Icons.Filled.History,
                        title = if (query.isBlank()) {
                            stringResource(R.string.manage_history_empty_title)
                        } else {
                            stringResource(R.string.manage_no_matches_title)
                        },
                        body = if (query.isBlank()) {
                            stringResource(R.string.manage_history_empty_body)
                        } else {
                            stringResource(R.string.manage_no_matches_body, query)
                        },
                    )
                }
            } else {
                itemsIndexed(history, key = { _, entry -> entry.id }) { index, entry ->
                    val title = entry.title.ifBlank { entry.urlLabel }
                    GroupedSurface(index = index, count = history.size) {
                        LinkRow(
                            icon = Icons.Filled.History,
                            title = title,
                            host = entry.urlLabel,
                            menuDescription = stringResource(R.string.manage_more_options, title),
                            removeLabel = stringResource(R.string.manage_remove_history_entry),
                            onRemove = { viewModel.deleteHistory(entry.id) },
                            showDivider = index < history.lastIndex,
                            clearAllLabel = stringResource(R.string.manage_clear_all_history),
                            onClearAll = { confirmClear = true },
                        )
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.manage_clear_history_title)) },
            text = { Text(stringResource(R.string.manage_clear_history_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clearHistory()
                        confirmClear = false
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = HyperDMSemanticColors.error,
                    ),
                ) { Text(stringResource(R.string.manage_clear)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text(stringResource(R.string.manage_cancel))
                }
            },
        )
    }
}

@Composable
private fun PrivateSection(viewModel: ManageViewModel, active: Boolean, consentGranted: Boolean) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionCard(
            title = stringResource(R.string.manage_private_title),
            subtitle = stringResource(R.string.manage_private_subtitle),
            modifier = Modifier.padding(bottom = 10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Filled.VisibilityOff,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(
                        if (active) R.string.manage_private_active
                        else R.string.manage_private_inactive,
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            Button(
                onClick = {
                    if (active) viewModel.closePrivateSession() else viewModel.openNewPrivateTab()
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(
                        if (active) R.string.manage_private_close else R.string.manage_private_open,
                    ),
                )
            }
        }
        SectionCard(
            title = stringResource(R.string.manage_private_downloads_title),
            subtitle = stringResource(R.string.manage_private_downloads_subtitle),
        ) {
            Button(
                onClick = { viewModel.requestDownloadConsent() },
                enabled = active,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.manage_private_allow))
            }
            if (!active) {
                Text(
                    stringResource(R.string.manage_private_open_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (consentGranted) {
                Text(
                    stringResource(R.string.manage_private_allowed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImportSection(viewModel: ManageViewModel, result: ImportedLink?) {
    var text by remember { mutableStateOf("") }
    var importBookmarksOpen by remember { mutableStateOf(false) }
    var bookmarkText by remember { mutableStateOf("") }
    val pendingShare by PendingShare.text.collectAsStateWithLifecycle()
    val lastExport by viewModel.lastExport.collectAsStateWithLifecycle()
    val importedBookmarks by viewModel.importedBookmarks.collectAsStateWithLifecycle()

    // A link shared into the app is offered here; importing stays an explicit user action.
    LaunchedEffect(pendingShare) {
        pendingShare?.let { text = it }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionCard(
            title = stringResource(R.string.manage_import_title),
            subtitle = stringResource(R.string.manage_import_subtitle),
            modifier = Modifier.padding(bottom = 10.dp),
        ) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.manage_import_field)) },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = { viewModel.handleImport(text) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.manage_import_action))
            }
            if (pendingShare != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { PendingShare.consume()?.let { text = it } },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.manage_import_shared))
                    }
                }
            }
        }

        result?.let { link ->
            SectionCard(
                title = stringResource(R.string.manage_imported_title),
                subtitle = stringResource(R.string.manage_imported_subtitle),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.Filled.Link,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        link.urlLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (link.likelyDirectFile) {
                    Text(
                        stringResource(R.string.manage_imported_direct_file),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    stringResource(R.string.manage_import_where_to_continue),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        SectionCard(
            title = stringResource(R.string.manage_bookmarks_export_title),
            subtitle = stringResource(R.string.manage_bookmarks_export_subtitle),
        ) {
            Button(
                onClick = { viewModel.exportBookmarks() },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Icon(Icons.Filled.FileUpload, contentDescription = null)
                Text(
                    stringResource(R.string.manage_export_bookmarks),
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { importBookmarksOpen = true },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Filled.FileDownload, contentDescription = null)
                    Text(
                        stringResource(R.string.manage_import_bookmarks),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            lastExport?.let { exported ->
                Text(
                    stringResource(
                        R.string.manage_exported_count,
                        exported.lines().count { it.isNotBlank() },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (importedBookmarks.isNotEmpty()) {
                Text(
                    stringResource(R.string.manage_imported_count, importedBookmarks.size),
                    style = MaterialTheme.typography.bodySmall,
                )
                importedBookmarks.take(5).forEach { imported ->
                    Text(
                        stringResource(
                            R.string.manage_imported_bullet,
                            imported.title.ifBlank { imported.urlLabel },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    stringResource(R.string.manage_import_reference_only),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (importBookmarksOpen) {
        AlertDialog(
            onDismissRequest = { importBookmarksOpen = false },
            title = { Text(stringResource(R.string.manage_import_bookmarks)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.manage_import_dialog_hint),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = bookmarkText,
                        onValueChange = { bookmarkText = it },
                        label = { Text(stringResource(R.string.manage_import_export_text)) },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.importBookmarks(bookmarkText)
                    importBookmarksOpen = false
                }) { Text(stringResource(R.string.manage_import_dialog_action)) }
            },
            dismissButton = {
                TextButton(onClick = { importBookmarksOpen = false }) {
                    Text(stringResource(R.string.manage_cancel))
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BatchSection(
    viewModel: ManageViewModel,
    bookmarks: List<Bookmark>,
    history: List<HistoryEntry>,
    selectedCount: Int,
    selectedIds: Set<String>,
    confirmed: ConfirmedBatch?,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val allCandidates = remember(bookmarks, history) {
        (
            bookmarks.map { bookmark -> bookmark.id to bookmark.title.ifBlank { bookmark.urlLabel } } +
                history.map { entry -> entry.id to entry.title.ifBlank { entry.urlLabel } }
            ).distinctBy { it.first }
    }
    val needle = query.trim()
    val candidates = if (needle.isEmpty()) {
        allCandidates
    } else {
        allCandidates.filter { (_, label) -> label.contains(needle, ignoreCase = true) }
    }
    val cap = BatchSelection.DEFAULT_BATCH_CAP

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ManageSearchField(
            query = query,
            onQueryChange = { query = it },
            hint = stringResource(R.string.manage_search_batch_hint),
        )
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            item {
                SectionCard(
                    title = stringResource(R.string.manage_batch_title),
                    subtitle = stringResource(R.string.manage_batch_subtitle, cap),
                    modifier = Modifier.padding(bottom = 10.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.manage_batch_selected, selectedCount, cap),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            stringResource(R.string.manage_batch_available, candidates.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { selectedCount.toFloat() / cap },
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics {
                                stateDescription = "$selectedCount / $cap"
                            },
                    )
                    Button(
                        onClick = { viewModel.confirmBatch() },
                        enabled = selectedCount > 0,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.manage_batch_confirm))
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { viewModel.clearSelection() },
                            enabled = selectedCount > 0,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.manage_batch_clear))
                        }
                    }
                    confirmed?.let {
                        Text(
                            stringResource(
                                R.string.manage_batch_confirmed,
                                it.ids.size,
                                formatTime(it.confirmedAtEpochMs),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            if (candidates.isEmpty()) {
                item {
                    EmptyState(
                        icon = Icons.Filled.Checklist,
                        title = if (needle.isBlank()) {
                            stringResource(R.string.manage_batch_empty_title)
                        } else {
                            stringResource(R.string.manage_no_matches_title)
                        },
                        body = if (needle.isBlank()) {
                            stringResource(R.string.manage_batch_empty_body)
                        } else {
                            stringResource(R.string.manage_no_matches_body, needle)
                        },
                    )
                }
            } else {
                itemsIndexed(candidates, key = { _, candidate -> candidate.first }) { index, candidate ->
                    val id = candidate.first
                    val label = candidate.second
                    val isSelected = id in selectedIds
                    GroupedSurface(index = index, count = candidates.size) {
                        Column {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .toggleable(
                                        value = isSelected,
                                        role = Role.Checkbox,
                                        onValueChange = { viewModel.toggleSelect(id) },
                                    )
                                    .semantics { selected = isSelected }
                                    .padding(start = 16.dp, end = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Checkbox(checked = isSelected, onCheckedChange = null)
                                Text(
                                    label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (index < candidates.lastIndex) {
                                HorizontalDivider(
                                    Modifier.padding(start = 56.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SitesSection(viewModel: ManageViewModel, controls: List<SiteControlState>) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp),
    ) {
        item {
            SectionCard(
                title = stringResource(R.string.manage_sites_title),
                subtitle = stringResource(R.string.manage_sites_subtitle),
                modifier = Modifier.padding(bottom = 10.dp),
            )
        }
        if (controls.isEmpty()) {
            item {
                EmptyState(
                    icon = Icons.Filled.Shield,
                    title = stringResource(R.string.manage_sites_empty_title),
                    body = stringResource(R.string.manage_sites_empty_body),
                )
            }
        } else {
            itemsIndexed(controls, key = { _, control -> control.site.value }) { index, control ->
                GroupedSurface(index = index, count = controls.size) {
                    Column {
                        val levelLabel = stringResource(
                            if (control.relaxed) R.string.protection_level_relaxed
                            else R.string.protection_level_standard,
                        )
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .toggleable(
                                    value = control.relaxed,
                                    role = Role.Switch,
                                    onValueChange = { viewModel.toggleSiteProtection(control.site) },
                                )
                                .semantics { stateDescription = levelLabel }
                                .padding(start = 16.dp, end = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                Icons.Filled.Shield,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(24.dp),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    control.site.value,
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    levelLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(checked = control.relaxed, onCheckedChange = null)
                        }
                        if (index < controls.lastIndex) {
                            HorizontalDivider(
                                Modifier.padding(start = 56.dp),
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatTime(epochMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(epochMs))
