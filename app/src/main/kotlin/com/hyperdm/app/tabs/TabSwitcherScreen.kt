package com.hyperdm.app.tabs

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.browser.tabs.TabEntry
import com.hyperdm.browser.tabs.TabLoadState

/**
 * Virtualized tab list for large sessions.
 *
 * Only [TabEntry] metadata is rendered: rows never hold a document, bitmap, listener, or file
 * descriptor, and the LazyColumn composes just the visible window, so 1,000 tabs stay cheap.
 *
 * Actions: the FAB opens a new tab (ordinary or private), the overflow menu holds "Select tabs"
 * (multi-select mode, where rows toggle checkboxes and "Close selected" closes the batch) along
 * with the free-memory and confirmed close-all actions. Keeping secondary actions in the
 * overflow menu leaves room for the title at 360 dp.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TabSwitcherScreen(viewModel: TabsViewModel, onBack: () -> Unit) {
    val tabs by viewModel.tabs.collectAsStateWithLifecycle()
    val selectedTabId by viewModel.selectedTabId.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }

    var selectionMode by rememberSaveable { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(emptySet<String>()) }
    var showNewTabDialog by rememberSaveable { mutableStateOf(false) }
    var showCloseAllDialog by rememberSaveable { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }

    fun exitSelection() {
        selectionMode = false
        selectedIds = emptySet()
    }

    // One pass per tab-state change; the LazyColumn below is the virtualization boundary.
    val visibleTabs = remember(tabs, query) {
        filterAndSort(tabs, query, keepSelectedFirst = true)
    }
    // O(n) set lookup, recomputed only when the tab list or the selection changes. Stale ids
    // (a tab closed elsewhere) never count and are never closed twice.
    val selectedTabs = remember(tabs, selectedIds) {
        if (selectedIds.isEmpty()) emptyList() else tabs.filter { it.tabId in selectedIds }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(
                        onClick = { if (selectionMode) exitSelection() else onBack() },
                    ) {
                        Icon(
                            Icons.Filled.ArrowBack,
                            contentDescription = if (selectionMode) "Exit selection" else "Back",
                        )
                    }
                },
                title = {
                    Text(
                        text = if (selectionMode) {
                            "Select tabs (${selectedTabs.size})"
                        } else {
                            "Tabs (${tabs.size})"
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    if (selectionMode) {
                        TextButton(onClick = { exitSelection() }) { Text("Cancel") }
                    } else {
                        Box {
                            IconButton(onClick = { menuExpanded = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = "More actions")
                            }
                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Select tabs") },
                                    enabled = tabs.isNotEmpty(),
                                    onClick = {
                                        menuExpanded = false
                                        selectionMode = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Free memory") },
                                    onClick = {
                                        menuExpanded = false
                                        viewModel.releaseInactiveTabs()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Close all") },
                                    enabled = tabs.isNotEmpty(),
                                    onClick = {
                                        menuExpanded = false
                                        showCloseAllDialog = true
                                    },
                                )
                            }
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            if (!selectionMode) {
                FloatingActionButton(onClick = { showNewTabDialog = true }) {
                    Icon(Icons.Filled.Add, contentDescription = "New tab")
                }
            }
        },
        bottomBar = {
            if (selectionMode) {
                SelectionBar(
                    selectedCount = selectedTabs.size,
                    onCloseSelected = {
                        viewModel.closeTabs(selectedTabs.map { it.tabId })
                        exitSelection()
                    },
                )
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                singleLine = true,
                placeholder = { Text("Search tabs") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Filled.Clear, contentDescription = "Clear search")
                        }
                    }
                },
            )
            HorizontalDivider()

            if (visibleTabs.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (tabs.isEmpty()) "No tabs open" else "No tabs match \"$query\"",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    items(
                        items = visibleTabs,
                        key = { it.tabId },
                        contentType = { "tab" },
                    ) { tab ->
                        TabRow(
                            tab = tab,
                            isSelected = tab.tabId == selectedTabId,
                            selectionMode = selectionMode,
                            checked = tab.tabId in selectedIds,
                            onSelect = {
                                viewModel.selectTab(tab.tabId)
                                onBack()
                            },
                            onToggleChecked = {
                                selectedIds = if (tab.tabId in selectedIds) {
                                    selectedIds - tab.tabId
                                } else {
                                    selectedIds + tab.tabId
                                }
                            },
                            onClose = { viewModel.closeTab(tab.tabId) },
                            onRetry = { viewModel.retryTab(tab.tabId) },
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }

    if (showNewTabDialog) {
        NewTabDialog(
            onDismiss = { showNewTabDialog = false },
            onOpen = { url, privateTab ->
                viewModel.openTab(url, privateTab)
                showNewTabDialog = false
            },
        )
    }

    if (showCloseAllDialog) {
        AlertDialog(
            onDismissRequest = { showCloseAllDialog = false },
            title = { Text("Close all tabs?") },
            text = { Text("This closes all ${tabs.size} tabs and releases their renderers.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCloseAllDialog = false
                        viewModel.closeAllTabs()
                    },
                ) {
                    Text("Close all")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCloseAllDialog = false }) { Text("Cancel") }
            },
        )
    }
}

/**
 * Bottom selection bar. The count takes the remaining width with an ellipsis and the action
 * stays a short label, so both fit side by side at 360 dp.
 */
@Composable
private fun SelectionBar(
    selectedCount: Int,
    onCloseSelected: () -> Unit,
) {
    Surface(tonalElevation = 3.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "$selectedCount selected",
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onCloseSelected,
                enabled = selectedCount > 0,
            ) {
                Text("Close selected", maxLines = 1)
            }
        }
    }
}

@Composable
private fun NewTabDialog(
    onDismiss: () -> Unit,
    onOpen: (url: String, privateTab: Boolean) -> Unit,
) {
    var url by rememberSaveable { mutableStateOf("") }
    var privateTab by rememberSaveable { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New tab") },
        text = {
            Column {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("URL") },
                    placeholder = { Text("https://example.com") },
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = privateTab,
                            role = Role.Switch,
                            onValueChange = { privateTab = it },
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Filled.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.tertiary,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Private tab",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(checked = privateTab, onCheckedChange = null)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onOpen(url, privateTab) },
                enabled = url.isNotBlank(),
            ) {
                Text("Open")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun TabRow(
    tab: TabEntry,
    isSelected: Boolean,
    selectionMode: Boolean,
    checked: Boolean,
    onSelect: () -> Unit,
    onToggleChecked: () -> Unit,
    onClose: () -> Unit,
    onRetry: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    // Short, human label for the row's action buttons: the title when known, else the host.
    val label = remember(tab.title, tab.url) { tabDisplayLabel(tab) }
    val rowModifier = if (selectionMode) {
        Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                role = Role.Checkbox,
                onValueChange = { onToggleChecked() },
            )
            .semantics { contentDescription = "Select $label" }
    } else {
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onSelect)
    }
    Surface(
        color = when {
            checked -> colors.tertiaryContainer
            isSelected -> colors.secondaryContainer
            else -> Color.Transparent
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = rowModifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            if (selectionMode) {
                Checkbox(
                    checked = checked,
                    onCheckedChange = null,
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (tab.isPrivate) {
                        Icon(
                            Icons.Filled.Lock,
                            contentDescription = "Private tab",
                            modifier = Modifier.size(14.dp),
                            tint = colors.tertiary,
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        text = tab.title.ifBlank { tab.url.ifBlank { "Untitled tab" } },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = tab.url,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StateBadge(state = tab.state, progress = tab.progress)
                    if (tab.state == TabLoadState.LOADING) {
                        Spacer(Modifier.width(8.dp))
                        if (tab.progress in 1..99) {
                            LinearProgressIndicator(
                                progress = { tab.progress / 100f },
                                modifier = Modifier.weight(1f).height(4.dp),
                            )
                        } else {
                            LinearProgressIndicator(Modifier.weight(1f).height(4.dp))
                        }
                    }
                }
                if (tab.state == TabLoadState.FAILED) {
                    Text(
                        text = tab.lastError ?: "Load failed",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!selectionMode) {
                if (tab.state == TabLoadState.FAILED) {
                    TextButton(
                        onClick = onRetry,
                        modifier = Modifier.semantics { contentDescription = "Retry $label" },
                    ) {
                        Text("Retry")
                    }
                }
                IconButton(onClick = onClose) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = "Close $label",
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

/** Human-readable status text, so state is never conveyed by color alone. */
@Composable
private fun StateBadge(state: TabLoadState, progress: Int) {
    val label = when (state) {
        TabLoadState.QUEUED -> "Queued"
        TabLoadState.LOADING -> if (progress in 1..99) "Loading $progress%" else "Loading"
        TabLoadState.LOADED -> "Loaded"
        TabLoadState.SUSPENDED -> "Suspended"
        TabLoadState.FAILED -> "Failed"
    }
    val container = when (state) {
        TabLoadState.QUEUED -> MaterialTheme.colorScheme.surfaceVariant
        TabLoadState.LOADING -> MaterialTheme.colorScheme.primaryContainer
        TabLoadState.LOADED -> MaterialTheme.colorScheme.secondaryContainer
        TabLoadState.SUSPENDED -> MaterialTheme.colorScheme.tertiaryContainer
        TabLoadState.FAILED -> MaterialTheme.colorScheme.errorContainer
    }
    Surface(color = container, shape = MaterialTheme.shapes.extraSmall) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/**
 * Accessible name for a row's close/retry actions: the page title when known, otherwise the
 * URL host (the signed query string is never read aloud), otherwise a generic fallback.
 */
private fun tabDisplayLabel(tab: TabEntry): String {
    if (tab.title.isNotBlank()) return tab.title
    val host = runCatching { java.net.URI(tab.url).host }.getOrNull()
    return when {
        !host.isNullOrBlank() -> host
        tab.url.isNotBlank() -> tab.url
        else -> "Untitled tab"
    }
}
