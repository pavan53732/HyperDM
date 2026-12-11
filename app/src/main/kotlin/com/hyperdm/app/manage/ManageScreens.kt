package com.hyperdm.app.manage

import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.browser.manage.BatchSelection
import com.hyperdm.browser.manage.Bookmark
import com.hyperdm.browser.manage.ConfirmedBatch
import com.hyperdm.browser.manage.HistoryEntry
import com.hyperdm.browser.manage.ImportedLink
import com.hyperdm.browser.manage.SiteControlState
import java.text.DateFormat
import java.util.Date

private enum class ManageSection(val label: String) {
    Bookmarks("Bookmarks"),
    History("History"),
    Private("Private"),
    Import("Import & Share"),
    Batch("Batch"),
    Sites("Sites"),
}

/**
 * Manage screen: bookmarks, history, private browsing, import/share, bounded batch selection,
 * and per-site controls. All actions flow through [ManageViewModel]; nothing here downloads or
 * probes automatically.
 *
 * Layout: a horizontally scrollable chip row (with per-section counts) selects one section at a
 * time; each section groups its content into Material cards with a heading, and list rows are
 * grouped into a single rounded surface so long lists stay lazy.
 */
@Composable
fun ManageScreen(viewModel: ManageViewModel) {
    val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val privateActive by viewModel.privateActive.collectAsStateWithLifecycle()
    val consentGranted by viewModel.consentGranted.collectAsStateWithLifecycle()
    val importResult by viewModel.importResult.collectAsStateWithLifecycle()
    val selectedCount by viewModel.selectedCount.collectAsStateWithLifecycle()
    val selectedIds by viewModel.selectedIds.collectAsStateWithLifecycle()
    val batchConfirmed by viewModel.batchConfirmed.collectAsStateWithLifecycle()
    val siteControls by viewModel.siteControls.collectAsStateWithLifecycle()

    var section by rememberSaveable { mutableStateOf(ManageSection.Bookmarks) }
    // The search text survives rotation and process death. It is handed to the view model, which
    // applies it in the bookmark and history stores, so the bookmark, history, and batch lists all
    // share one case-insensitive filter over title and host.
    var searchQuery by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(searchQuery) { viewModel.onQueryChange(searchQuery) }
    val searchable = section == ManageSection.Bookmarks ||
        section == ManageSection.History ||
        section == ManageSection.Batch

    val counts = mapOf(
        ManageSection.Bookmarks to bookmarks.size,
        ManageSection.History to history.size,
        ManageSection.Batch to selectedCount,
        ManageSection.Sites to siteControls.size,
    )

    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Manage",
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
        SectionSelector(selected = section, counts = counts, onSelect = { section = it })
        if (searchable) {
            ManageSearchField(query = searchQuery, onQueryChange = { searchQuery = it })
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            when (section) {
                ManageSection.Bookmarks -> BookmarksSection(viewModel, bookmarks, searchQuery)
                ManageSection.History -> HistorySection(viewModel, history, searchQuery)
                ManageSection.Private -> PrivateSection(viewModel, privateActive, consentGranted)
                ManageSection.Import -> ImportSection(viewModel, importResult)
                ManageSection.Batch ->
                    BatchSection(
                        viewModel,
                        bookmarks,
                        history,
                        searchQuery,
                        selectedCount,
                        selectedIds,
                        batchConfirmed,
                    )
                ManageSection.Sites -> SitesSection(viewModel, siteControls)
            }
        }
    }
}

/** Horizontally scrollable section chips. Counts are shown where the section has a tally. */
@Composable
private fun SectionSelector(
    selected: ManageSection,
    counts: Map<ManageSection, Int>,
    onSelect: (ManageSection) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ManageSection.entries.forEach { entry ->
            val count = counts[entry]
            FilterChip(
                selected = selected == entry,
                onClick = { onSelect(entry) },
                label = {
                    Text(
                        if (count != null) "${entry.label} ($count)" else entry.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
}

/**
 * Search field shared by the bookmark, history, and batch lists.
 *
 * The content description is the field's accessible name. The trailing clear button only exists
 * while there is text and is a full 48 dp touch target. Everything is full-width, so it fits a
 * 360 dp screen.
 */
@Composable
private fun ManageSearchField(query: String, onQueryChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = "Search bookmarks and history" },
        singleLine = true,
        placeholder = { Text("Search bookmarks and history") },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.Clear, contentDescription = "Clear search")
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
            verticalArrangement = Arrangement.spacedBy(12.dp),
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
 * Bookmark/history row: leading icon, title, redacted host label, and a 48 dp overflow menu with
 * remove (and, for history, clear-all).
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
                        text = { Text(removeLabel) },
                        onClick = {
                            menuOpen = false
                            onRemove()
                        },
                        leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null) },
                    )
                    if (onClearAll != null && clearAllLabel != null) {
                        DropdownMenuItem(
                            text = { Text(clearAllLabel) },
                            onClick = {
                                menuOpen = false
                                onClearAll()
                            },
                            leadingIcon = { Icon(Icons.Filled.ClearAll, contentDescription = null) },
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
}

@Composable
private fun BookmarksSection(viewModel: ManageViewModel, bookmarks: List<Bookmark>, query: String) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp),
    ) {
        item {
            SectionCard(
                title = "Bookmarks",
                subtitle = "Pages you saved from the browser.",
                modifier = Modifier.padding(bottom = 12.dp),
            )
        }
        if (bookmarks.isEmpty()) {
            item {
                EmptyState(
                    icon = Icons.Filled.Bookmark,
                    title = if (query.isBlank()) "No bookmarks yet" else "No matches",
                    body = if (query.isBlank()) {
                        "Save a page from the browser and it will appear here."
                    } else {
                        "Nothing matches \"$query\"."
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
                        menuDescription = "More options for $title",
                        removeLabel = "Remove bookmark",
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
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp),
    ) {
        item {
            SectionCard(
                title = "History",
                subtitle = "Recent pages from ordinary tabs. Private tabs are never recorded.",
                modifier = Modifier.padding(bottom = 12.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Recent history (${history.size})",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { confirmClear = true },
                        enabled = history.isNotEmpty(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Clear all")
                    }
                }
            }
        }
        if (history.isEmpty()) {
            item {
                EmptyState(
                    icon = Icons.Filled.History,
                    title = if (query.isBlank()) "No history yet" else "No matches",
                    body = if (query.isBlank()) {
                        "Pages you visit in ordinary tabs are listed here."
                    } else {
                        "Nothing matches \"$query\"."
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
                        menuDescription = "More options for $title",
                        removeLabel = "Remove history entry",
                        onRemove = { viewModel.deleteHistory(entry.id) },
                        showDivider = index < history.lastIndex,
                        clearAllLabel = "Clear all history",
                        onClearAll = { confirmClear = true },
                    )
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear history?") },
            text = { Text("This removes every recent page from this device. It cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.clearHistory()
                    confirmClear = false
                }) { Text("Clear") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun PrivateSection(viewModel: ManageViewModel, active: Boolean, consentGranted: Boolean) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionCard(
            title = "Private browsing",
            subtitle = "Private tabs keep history and cookies in memory only. Nothing is saved when you close them.",
            modifier = Modifier.padding(bottom = 12.dp),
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
                    if (active) "A private session is active." else "No private session is active.",
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            Button(
                onClick = {
                    if (active) viewModel.closePrivateSession() else viewModel.openNewPrivateTab()
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(if (active) "Close private session" else "Open a private tab")
            }
        }
        SectionCard(
            title = "Downloads from a private tab",
            subtitle = "A download started in a private tab needs your permission first.",
        ) {
            Button(
                onClick = { viewModel.requestDownloadConsent() },
                enabled = active,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text("Allow one private download")
            }
            if (!active) {
                Text(
                    "Open a private tab to allow a download.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (consentGranted) {
                Text(
                    "Allowed for the next download. The permission is used once.",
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
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionCard(
            title = "Import a link",
            subtitle = "Paste a web link or use one shared from another app.",
            modifier = Modifier.padding(bottom = 12.dp),
        ) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("Web link") },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = { viewModel.handleImport(text) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text("Import link")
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
                        Text("Use shared link")
                    }
                }
            }
        }

        result?.let { link ->
            SectionCard(
                title = "Imported link",
                subtitle = "Checked and cleaned; credentials and fragments are removed.",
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
                        "This link looks like a direct media file.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = UnavailableAction,
                        enabled = false,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Filled.OpenInBrowser, contentDescription = null)
                        Text("Open in browser", modifier = Modifier.padding(start = 8.dp))
                    }
                    OutlinedButton(
                        onClick = UnavailableAction,
                        enabled = false,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Filled.Download, contentDescription = null)
                        Text("Download file", modifier = Modifier.padding(start = 8.dp))
                    }
                }
                Text(
                    "Opening and downloading from this screen isn't available yet. Open the link in the Browser tab to continue.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        SectionCard(
            title = "Bookmarks",
            subtitle = "Exports contain labels and titles, never full URLs.",
        ) {
            Button(
                onClick = { viewModel.exportBookmarks() },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Icon(Icons.Filled.FileUpload, contentDescription = null)
                Text("Export bookmarks", modifier = Modifier.padding(start = 8.dp))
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
                    Text("Import bookmarks", modifier = Modifier.padding(start = 8.dp))
                }
            }
            lastExport?.let { exported ->
                Text(
                    "Exported ${exported.lines().count { it.isNotBlank() }} bookmarks. Exports contain labels and titles, never full URLs.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (importedBookmarks.isNotEmpty()) {
                Text(
                    "Imported ${importedBookmarks.size} bookmark records.",
                    style = MaterialTheme.typography.bodySmall,
                )
                importedBookmarks.take(5).forEach { imported ->
                    Text(
                        "- ${imported.title.ifBlank { imported.urlLabel }}",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    "Exports don't include URLs, so imported records are for reference only.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (importBookmarksOpen) {
        AlertDialog(
            onDismissRequest = { importBookmarksOpen = false },
            title = { Text("Import bookmarks") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Paste an exported bookmark list.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = bookmarkText,
                        onValueChange = { bookmarkText = it },
                        label = { Text("Export text") },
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
                }) { Text("Import") }
            },
            dismissButton = {
                TextButton(onClick = { importBookmarksOpen = false }) { Text("Cancel") }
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
    query: String,
    selectedCount: Int,
    selectedIds: Set<String>,
    confirmed: ConfirmedBatch?,
) {
    val candidates = remember(bookmarks, history) {
        (
            bookmarks.map { bookmark -> bookmark.id to bookmark.title.ifBlank { bookmark.urlLabel } } +
                history.map { entry -> entry.id to entry.title.ifBlank { entry.urlLabel } }
            ).distinctBy { it.first }
    }
    val cap = BatchSelection.DEFAULT_BATCH_CAP

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp),
    ) {
        item {
            SectionCard(
                title = "Batch",
                subtitle = "Choose up to $cap links to review together. This doesn't start any downloads.",
                modifier = Modifier.padding(bottom = 12.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "$selectedCount of $cap selected",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        "${candidates.size} available",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LinearProgressIndicator(
                    progress = { selectedCount.toFloat() / cap },
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = { viewModel.confirmBatch() },
                    enabled = selectedCount > 0,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text("Confirm selection")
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
                        Text("Clear")
                    }
                }
                confirmed?.let {
                    Text(
                        "Confirmed ${it.ids.size} links on ${formatTime(it.confirmedAtEpochMs)}.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        if (candidates.isEmpty()) {
            item {
                EmptyState(
                    icon = Icons.Filled.Checklist,
                    title = if (query.isBlank()) "No links to select yet" else "No matches",
                    body = if (query.isBlank()) {
                        "Bookmark or visit a page first."
                    } else {
                        "Nothing matches \"$query\"."
                    },
                )
            }
        } else {
            itemsIndexed(candidates, key = { _, candidate -> candidate.first }) { index, candidate ->
                val id = candidate.first
                val label = candidate.second
                GroupedSurface(index = index, count = candidates.size) {
                    Column {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .toggleable(
                                    value = id in selectedIds,
                                    role = Role.Checkbox,
                                    onValueChange = { viewModel.toggleSelect(id) },
                                )
                                .padding(start = 16.dp, end = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Checkbox(checked = id in selectedIds, onCheckedChange = null)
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

@Composable
private fun SitesSection(viewModel: ManageViewModel, controls: List<SiteControlState>) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp),
    ) {
        item {
            SectionCard(
                title = "Sites",
                subtitle = "Protection settings for sites you have opened.",
                modifier = Modifier.padding(bottom = 12.dp),
            )
        }
        if (controls.isEmpty()) {
            item {
                EmptyState(
                    icon = Icons.Filled.Shield,
                    title = "No sites yet",
                    body = "Open a site in the browser and its settings will appear here.",
                )
            }
        } else {
            itemsIndexed(controls, key = { _, control -> control.site.value }) { index, control ->
                GroupedSurface(index = index, count = controls.size) {
                    Column {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .toggleable(
                                    value = control.relaxed,
                                    role = Role.Switch,
                                    onValueChange = { viewModel.toggleSiteProtection(control.site) },
                                )
                                .semantics {
                                    stateDescription =
                                        if (control.relaxed) "Protection relaxed" else "Standard protection"
                                }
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
                                    if (control.relaxed) "Protection relaxed" else "Standard protection",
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

/** Target for controls that stay disabled until their flow is connected to this screen. */
private val UnavailableAction: () -> Unit = {}
