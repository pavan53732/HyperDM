package com.hyperdm.app.manage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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
 */
@Composable
fun ManageScreen(viewModel: ManageViewModel) {
    val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val privateActive by viewModel.privateActive.collectAsStateWithLifecycle()
    val consentGranted by viewModel.consentGranted.collectAsStateWithLifecycle()
    val importResult by viewModel.importResult.collectAsStateWithLifecycle()
    val selectedCount by viewModel.selectedCount.collectAsStateWithLifecycle()
    val selectedIds by viewModel.selectedIds.collectAsStateWithLifecycle()
    val batchConfirmed by viewModel.batchConfirmed.collectAsStateWithLifecycle()
    val siteControls by viewModel.siteControls.collectAsStateWithLifecycle()

    var section by rememberSaveable { mutableStateOf(ManageSection.Bookmarks) }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Manage",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
        )
        SectionSelector(selected = section, onSelect = { section = it })
        Box(Modifier.fillMaxWidth().weight(1f)) {
            when (section) {
                ManageSection.Bookmarks -> BookmarksSection(viewModel, bookmarks, query)
                ManageSection.History -> HistorySection(viewModel, history, query)
                ManageSection.Private -> PrivateSection(viewModel, privateActive, consentGranted)
                ManageSection.Import -> ImportSection(viewModel, importResult)
                ManageSection.Batch ->
                    BatchSection(viewModel, bookmarks, history, selectedCount, selectedIds, batchConfirmed)
                ManageSection.Sites -> SitesSection(viewModel, siteControls)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SectionSelector(selected: ManageSection, onSelect: (ManageSection) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ManageSection.entries.forEach { entry ->
            FilterChip(
                selected = selected == entry,
                onClick = { onSelect(entry) },
                label = { Text(entry.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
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

@Composable
private fun EmptyState(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** One bookmark/history row: single-line ellipsized text plus a 48 dp remove target. */
@Composable
private fun LinkRow(
    title: String,
    label: String,
    removeDescription: String,
    onRemove: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onRemove, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Filled.Delete, contentDescription = removeDescription)
        }
    }
}

@Composable
private fun BookmarksSection(viewModel: ManageViewModel, bookmarks: List<Bookmark>, query: String) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader("Bookmarks", "Pages you saved from the browser.")
        OutlinedTextField(
            value = query,
            onValueChange = viewModel::onQueryChange,
            label = { Text("Filter bookmarks") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (bookmarks.isEmpty()) {
            EmptyState(
                if (query.isBlank()) {
                    "No bookmarks yet. Save a page from the browser and it will appear here."
                } else {
                    "No bookmarks match \"$query\"."
                },
            )
        } else {
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                items(bookmarks, key = { it.id }) { bookmark ->
                    val title = bookmark.title.ifBlank { bookmark.urlLabel }
                    LinkRow(
                        title = title,
                        label = bookmark.urlLabel,
                        removeDescription = "Remove bookmark $title",
                        onRemove = { viewModel.deleteBookmark(bookmark.id) },
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun HistorySection(viewModel: ManageViewModel, history: List<HistoryEntry>, query: String) {
    var confirmClear by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader("History", "Recent pages from ordinary tabs. Private tabs are never recorded.")
        OutlinedTextField(
            value = query,
            onValueChange = viewModel::onQueryChange,
            label = { Text("Filter history") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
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
        if (history.isEmpty()) {
            EmptyState(
                if (query.isBlank()) "No history yet." else "No history entries match \"$query\".",
            )
        } else {
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                items(history, key = { it.id }) { entry ->
                    val title = entry.title.ifBlank { entry.urlLabel }
                    LinkRow(
                        title = title,
                        label = entry.urlLabel,
                        removeDescription = "Remove history entry $title",
                        onRemove = { viewModel.deleteHistory(entry.id) },
                    )
                    HorizontalDivider()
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
        SectionHeader(
            "Private browsing",
            "Private tabs keep history and cookies in memory only. Nothing is saved when you close them.",
        )
        Text(
            if (active) "A private session is active." else "No private session is active.",
            style = MaterialTheme.typography.bodyLarge,
        )
        Button(
            onClick = {
                if (active) viewModel.closePrivateSession() else viewModel.openNewPrivateTab()
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Text(if (active) "Close private session" else "Open a private tab")
        }
        HorizontalDivider()
        Text("Downloads from a private tab", style = MaterialTheme.typography.titleSmall)
        Text(
            "A download started in a private tab needs your permission first.",
            style = MaterialTheme.typography.bodySmall,
        )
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
        SectionHeader("Import & Share", "Bring in a link or move your bookmark list.")

        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("Web link") },
            minLines = 2,
            maxLines = 4,
            modifier = Modifier.fillMaxWidth(),
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = { viewModel.handleImport(text) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Import link")
            }
            if (pendingShare != null) {
                OutlinedButton(
                    onClick = { PendingShare.consume()?.let { text = it } },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Use shared link")
                }
            }
        }

        result?.let { link ->
            HorizontalDivider()
            Text("Imported link", style = MaterialTheme.typography.titleSmall)
            Text(
                link.urlLabel,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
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
                    Text("Open in browser")
                }
                OutlinedButton(
                    onClick = UnavailableAction,
                    enabled = false,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Download file")
                }
            }
            Text(
                "Opening and downloading from this screen isn't available yet. Open the link in the Browser tab to continue.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        HorizontalDivider()
        Text("Bookmarks", style = MaterialTheme.typography.titleSmall)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = { viewModel.exportBookmarks() },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Export bookmarks")
            }
            OutlinedButton(
                onClick = { importBookmarksOpen = true },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Import bookmarks")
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

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(
            "Batch",
            "Choose up to ${BatchSelection.DEFAULT_BATCH_CAP} links to review together. This doesn't start any downloads.",
        )
        Text(
            "$selectedCount of ${BatchSelection.DEFAULT_BATCH_CAP} selected",
            style = MaterialTheme.typography.bodyMedium,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = { viewModel.confirmBatch() },
                enabled = selectedCount > 0,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Confirm selection")
            }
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
        HorizontalDivider()
        if (candidates.isEmpty()) {
            EmptyState("No links to select yet. Bookmark or visit a page first.")
        } else {
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                items(candidates, key = { it.first }) { candidate ->
                    val id = candidate.first
                    val label = candidate.second
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(
                                value = id in selectedIds,
                                role = Role.Checkbox,
                                onValueChange = { viewModel.toggleSelect(id) },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun SitesSection(viewModel: ManageViewModel, controls: List<SiteControlState>) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader("Sites", "Protection settings for sites you have opened.")
        if (controls.isEmpty()) {
            EmptyState("No sites yet. Open a site in the browser and its settings will appear here.")
        } else {
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                items(controls, key = { it.site.value }) { control ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(
                                value = control.relaxed,
                                role = Role.Switch,
                                onValueChange = { viewModel.toggleSiteProtection(control.site) },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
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
                    HorizontalDivider()
                }
            }
        }
    }
}

private fun formatTime(epochMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(epochMs))

/** Target for controls that stay disabled until their flow is connected to this screen. */
private val UnavailableAction: () -> Unit = {}
