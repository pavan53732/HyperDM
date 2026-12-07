package com.hyperdm.app.manage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Divider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.browser.manage.BatchSelection
import com.hyperdm.browser.manage.Bookmark
import com.hyperdm.browser.manage.ConfirmedBatch
import com.hyperdm.browser.manage.HistoryEntry
import com.hyperdm.browser.manage.ImportedLink
import com.hyperdm.browser.manage.SiteControlState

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
    val batchConfirmed by viewModel.batchConfirmed.collectAsStateWithLifecycle()
    val siteControls by viewModel.siteControls.collectAsStateWithLifecycle()

    var section by remember { mutableStateOf("Bookmarks") }

    Column(
        Modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Bookmarks", "History", "Private", "Import/Share", "Batch", "Sites").forEach { name ->
                OutlinedButton(onClick = { section = name }) {
                    Text(name, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        when (section) {
            "Bookmarks" -> BookmarksSection(viewModel, bookmarks, query)
            "History" -> HistorySection(viewModel, history, query)
            "Private" -> PrivateSection(viewModel, privateActive, consentGranted)
            "Import/Share" -> ImportSection(viewModel, importResult)
            "Batch" -> BatchSection(viewModel, selectedCount, batchConfirmed)
            "Sites" -> SitesSection(viewModel, siteControls)
        }
    }
}

@Composable
private fun BookmarksSection(viewModel: ManageViewModel, bookmarks: List<Bookmark>, query: String) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = viewModel::onQueryChange,
            label = { Text("Filter bookmarks") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (bookmarks.isEmpty()) {
            Text("No bookmarks yet.", style = MaterialTheme.typography.bodyMedium)
        } else {
            LazyColumn {
                items(bookmarks, key = { it.id }) { b ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(b.title.ifBlank { b.urlLabel }, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                b.urlLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(onClick = { viewModel.deleteBookmark(b.id) }) { Text("Remove") }
                    }
                    Divider()
                }
            }
        }
    }
}

@Composable
private fun HistorySection(viewModel: ManageViewModel, history: List<HistoryEntry>, query: String) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
            )
            OutlinedButton(onClick = { viewModel.clearHistory() }) { Text("Clear") }
        }
        if (history.isEmpty()) {
            Text("No history yet.", style = MaterialTheme.typography.bodyMedium)
        } else {
            LazyColumn {
                items(history, key = { it.id }) { e ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(e.title.ifBlank { e.urlLabel }, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                e.urlLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(onClick = { viewModel.deleteHistory(e.id) }) { Text("Remove") }
                    }
                    Divider()
                }
            }
        }
    }
}

@Composable
private fun PrivateSection(viewModel: ManageViewModel, active: Boolean, consentGranted: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (active) "Private session active" else "Private session inactive",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            Button(onClick = {
                if (active) viewModel.closePrivateSession() else viewModel.openNewPrivateTab()
            }) {
                Text(if (active) "Close session" else "New private tab")
            }
        }
        Text(
            "Private tabs keep metadata in memory only and record no history.",
            style = MaterialTheme.typography.bodySmall,
        )
        Divider()
        Text(
            "A durable download from a private tab requires an explicit user action.",
            style = MaterialTheme.typography.bodySmall,
        )
        Button(onClick = { viewModel.requestDownloadConsent() }, enabled = active) {
            Text("Confirm durable download (explicit)")
        }
        if (consentGranted) {
            Text(
                "Consent granted for one private-tab download. It is consumed by the next private-tab download.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun ImportSection(viewModel: ManageViewModel, result: ImportedLink?) {
    var text by remember { mutableStateOf("") }
    val pendingShare by PendingShare.text.collectAsStateWithLifecycle()
    LaunchedEffect(pendingShare) {
        pendingShare?.let {
            text = it
            viewModel.handleImport(it)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("Shared or pasted link") },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { viewModel.handleImport(text) }) { Text("Import") }
            OutlinedButton(onClick = { text = PendingShare.consume() ?: text }) {
                Text("Use share")
            }
        }
        result?.let { link ->
            Divider()
            Text("Imported: ${link.urlLabel}", style = MaterialTheme.typography.bodyLarge)
            Text(
                "Credentials and fragments were stripped; only the first HTTP(S) link is accepted.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {}) { Text("Open in browser to detect media") }
                OutlinedButton(onClick = {}, enabled = link.likelyDirectFile) {
                    Text("Download a direct file")
                }
            }
            Text(
                "Routing these actions into the browser tab or the native download sheet is the next integration step.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Divider()
        Button(onClick = { viewModel.exportBookmarks() }) { Text("Export bookmarks") }
        val lastExport by viewModel.lastExport.collectAsStateWithLifecycle()
        lastExport?.let {
            Text(
                "Exported ${it.lines().count { line -> line.isNotBlank() }} records (bounded, URL-free format).",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun BatchSection(viewModel: ManageViewModel, selectedCount: Int, confirmed: ConfirmedBatch?) {
    var rowId by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Batch selection: $selectedCount / ${BatchSelection.DEFAULT_BATCH_CAP} selected",
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            "Selecting rows sends no request. Confirm explicitly, review, then enqueue — never more than what you selected.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(
            value = rowId,
            onValueChange = { rowId = it },
            label = { Text("Link row id") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { viewModel.toggleSelect(rowId.trim()) }) { Text("Toggle select") }
            Button(onClick = { viewModel.confirmBatch() }) { Text("Confirm selected") }
            OutlinedButton(onClick = { viewModel.clearSelection() }) { Text("Clear") }
        }
        confirmed?.let {
            Text(
                "Confirmed ${it.ids.size} rows at ${it.confirmedAtEpochMs}. Review before enqueueing.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun SitesSection(viewModel: ManageViewModel, controls: List<SiteControlState>) {
    if (controls.isEmpty()) {
        Text(
            "No per-site controls yet. Visit a site, then adjust its protection here.",
            style = MaterialTheme.typography.bodyMedium,
        )
        return
    }
    LazyColumn {
        items(controls, key = { it.site.value }) { c ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(c.site.value, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        if (c.relaxed) "Protection relaxed" else "Protection standard",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = c.relaxed,
                    onCheckedChange = { viewModel.toggleSiteProtection(c.site) },
                )
            }
            Divider()
        }
    }
}
