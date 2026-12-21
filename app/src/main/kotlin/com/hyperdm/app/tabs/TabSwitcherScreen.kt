package com.hyperdm.app.tabs

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.R
import com.hyperdm.app.ui.ListItemFadeInSpec
import com.hyperdm.app.ui.ListItemFadeOutSpec
import com.hyperdm.app.ui.ListItemPlacementSpec
import com.hyperdm.app.ui.SummaryResizeSpec
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.app.ui.theme.data
import com.hyperdm.app.ui.theme.dataLabel
import com.hyperdm.browser.tabs.TabEntry
import com.hyperdm.browser.tabs.TabLoadState

/**
 * Virtualized tab list for large sessions.
 *
 * Only [TabEntry] metadata is rendered: rows never hold a document, bitmap, listener, or file
 * descriptor, and the LazyColumn composes just the visible window, so 1,000 tabs stay cheap.
 *
 * Each entry is a card with a leading state avatar, title/host, a right-aligned state badge and
 * close action, and an accent border on the selected tab. A compact summary strip under the app
 * bar derives its counts from the same list.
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
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = HyperDMSemanticColors.toolbar,
                    titleContentColor = HyperDMSemanticColors.onToolbar,
                    navigationIconContentColor = HyperDMSemanticColors.onToolbar,
                    actionIconContentColor = HyperDMSemanticColors.onToolbar,
                ),
                navigationIcon = {
                    IconButton(
                        onClick = { if (selectionMode) exitSelection() else onBack() },
                    ) {
                        Icon(
                            Icons.Filled.ArrowBack,
                            contentDescription = stringResource(
                                if (selectionMode) R.string.tabs_exit_selection else R.string.tabs_back,
                            ),
                        )
                    }
                },
                title = {
                    Text(
                        text = if (selectionMode) {
                            stringResource(R.string.tabs_select_tabs_title, selectedTabs.size)
                        } else {
                            stringResource(R.string.tabs_title, tabs.size)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    if (selectionMode) {
                        TextButton(onClick = { exitSelection() }) {
                            Text(stringResource(R.string.tabs_cancel))
                        }
                    } else {
                        Box {
                            IconButton(onClick = { menuExpanded = true }) {
                                Icon(
                                    Icons.Filled.MoreVert,
                                    contentDescription = stringResource(R.string.tabs_more_actions),
                                )
                            }
                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.tabs_select_tabs)) },
                                    enabled = tabs.isNotEmpty(),
                                    onClick = {
                                        menuExpanded = false
                                        selectionMode = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.tabs_free_memory)) },
                                    onClick = {
                                        menuExpanded = false
                                        viewModel.releaseInactiveTabs()
                                    },
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(R.string.tabs_close_all),
                                            color = HyperDMSemanticColors.error,
                                        )
                                    },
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
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = stringResource(R.string.tabs_new_tab),
                    )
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
            if (tabs.isNotEmpty()) {
                TabsSummary(tabs)
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
                placeholder = { Text(stringResource(R.string.tabs_search_placeholder)) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(
                                Icons.Filled.Clear,
                                contentDescription = stringResource(R.string.tabs_clear_search),
                            )
                        }
                    }
                },
            )
            HorizontalDivider()

            if (visibleTabs.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (tabs.isEmpty()) {
                            stringResource(R.string.tabs_no_tabs)
                        } else {
                            stringResource(R.string.tabs_no_matches, query)
                        },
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
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(
                        items = visibleTabs,
                        key = { it.tabId },
                        contentType = { "tab" },
                    ) { tab ->
                        TabRow(
                            // Keyed rows animate appearance/removal/moves inside the LazyColumn's
                            // own item animator; only composed (visible) rows hold animation state.
                            modifier = Modifier.animateItem(
                                fadeInSpec = ListItemFadeInSpec,
                                placementSpec = ListItemPlacementSpec,
                                fadeOutSpec = ListItemFadeOutSpec,
                            ),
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
            title = { Text(stringResource(R.string.tabs_close_all_title)) },
            text = { Text(stringResource(R.string.tabs_close_all_message, tabs.size)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCloseAllDialog = false
                        viewModel.closeAllTabs()
                    },
                ) {
                    Text(stringResource(R.string.tabs_close_all))
                }
            },
            dismissButton = {
                TextButton(onClick = { showCloseAllDialog = false }) {
                    Text(stringResource(R.string.tabs_cancel))
                }
            },
        )
    }
}

/**
 * Compact count strip under the app bar: total tabs, tabs with a resident renderer ("active"),
 * and failed tabs. All three are derived from the same list the LazyColumn renders.
 */
@Composable
private fun TabsSummary(tabs: List<TabEntry>) {
    val (active, failed) = remember(tabs) {
        tabs.count { it.live } to tabs.count { it.state == TabLoadState.FAILED }
    }
    val countLabel = pluralStringResource(R.plurals.tabs_count, tabs.size, tabs.size)
    val summary = stringResource(R.string.tabs_summary, countLabel, active, failed)
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.small,
        // Hugging the text lets count changes (9 -> 10 tabs) animate the pill's width; the
        // spring is critically damped so the text never jumps past its bounds.
        modifier = Modifier
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .animateContentSize(animationSpec = SummaryResizeSpec),
    ) {
        Text(
            text = summary,
            style = MaterialTheme.typography.dataLabel,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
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
                text = stringResource(R.string.tabs_selected_count, selectedCount),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onCloseSelected,
                enabled = selectedCount > 0,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = HyperDMSemanticColors.error,
                ),
            ) {
                Text(stringResource(R.string.tabs_close_selected), maxLines = 1)
            }
        }
    }
}

@Composable
private fun NewTabDialog(
    onDismiss: () -> Unit,
    onOpen: (url: String, privateTab: Boolean) -> Unit,
) {
    // Plain remember, not rememberSaveable: a typed URL can carry credentials or a signed token
    // and must not be written to saved instance state. Mirrors the browser address bar.
    var url by remember { mutableStateOf("") }
    var privateTab by rememberSaveable { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.tabs_new_tab)) },
        text = {
            Column {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.tabs_url)) },
                    placeholder = { Text(stringResource(R.string.tabs_url_placeholder)) },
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
                        stringResource(R.string.tabs_private_tab),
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
                Text(stringResource(R.string.tabs_open))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.tabs_cancel)) }
        },
    )
}

@Composable
private fun TabRow(
    modifier: Modifier = Modifier,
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
    val rawLabel = remember(tab.title, tab.url) { tabDisplayLabel(tab) }
    val label = rawLabel ?: stringResource(R.string.tabs_untitled)
    val selectLabel = stringResource(R.string.tabs_select_label, label)
    val retryLabel = stringResource(R.string.tabs_retry_label, label)
    val closeLabel = stringResource(R.string.tabs_close_label, label)
    val rowModifier = if (selectionMode) {
        Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                role = Role.Checkbox,
                onValueChange = { onToggleChecked() },
            )
            .semantics { contentDescription = selectLabel }
    } else {
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onSelect)
    }
    val containerColor = when {
        checked -> colors.tertiaryContainer
        isSelected -> colors.primaryContainer
        else -> colors.surfaceContainerLow
    }
    val contentColor = when {
        checked -> colors.onTertiaryContainer
        isSelected -> colors.onPrimaryContainer
        else -> colors.onSurface
    }
    val supportingColor = when {
        checked -> colors.onTertiaryContainer.copy(alpha = 0.72f)
        isSelected -> colors.onPrimaryContainer.copy(alpha = 0.72f)
        else -> colors.onSurfaceVariant
    }
    val border = when {
        checked -> BorderStroke(1.dp, colors.tertiary)
        isSelected -> BorderStroke(2.dp, colors.primary)
        else -> null
    }

    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = MaterialTheme.shapes.medium,
        tonalElevation = if (checked || isSelected) 0.dp else 1.dp,
        border = border,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = rowModifier.padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            if (selectionMode) {
                Checkbox(
                    checked = checked,
                    onCheckedChange = null,
                    modifier = Modifier.padding(end = 4.dp),
                )
            } else {
                TabLeadingIcon(tab)
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // The avatar carries this cue outside selection mode; keep it here when the
                    // checkbox replaces the avatar.
                    if (selectionMode && tab.isPrivate) {
                        Icon(
                            Icons.Filled.Lock,
                            contentDescription = stringResource(R.string.tabs_private_tab),
                            modifier = Modifier.size(14.dp),
                            tint = colors.tertiary,
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    val untitled = stringResource(R.string.tabs_untitled)
                    Text(
                        // Never fall back to the URL: it can carry a signed query string.
                        text = tab.title.ifBlank { untitled },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    text = tabHost(tab) ?: stringResource(R.string.tabs_new_tab_host),
                    style = MaterialTheme.typography.data,
                    color = supportingColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (tab.state == TabLoadState.LOADING) {
                    Spacer(Modifier.height(4.dp))
                    if (tab.progress in 1..99) {
                        LinearProgressIndicator(
                            progress = { tab.progress / 100f },
                            modifier = Modifier.fillMaxWidth().height(3.dp),
                        )
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp))
                    }
                }
                if (tab.state == TabLoadState.FAILED) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = tab.lastError ?: stringResource(R.string.tabs_load_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                StateBadge(state = tab.state, progress = tab.progress)
                if (!selectionMode) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (tab.state == TabLoadState.FAILED) {
                            IconButton(
                                onClick = onRetry,
                                modifier = Modifier.semantics {
                                    contentDescription = retryLabel
                                },
                            ) {
                                Icon(
                                    Icons.Filled.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        IconButton(onClick = onClose) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = closeLabel,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Leading avatar: a state-tinted circle standing in for a favicon. Only the private marker
 * carries a description; the state icons are decorative because [StateBadge] states the same
 * status in text.
 */
@Composable
private fun TabLeadingIcon(tab: TabEntry) {
    val colors = MaterialTheme.colorScheme
    val visual = when {
        tab.isPrivate -> TabVisual(
            icon = Icons.Filled.Lock,
            tint = colors.tertiary,
            container = colors.tertiaryContainer,
            contentDescription = stringResource(R.string.tabs_private_tab),
        )
        tab.state == TabLoadState.FAILED -> TabVisual(
            icon = Icons.Filled.Warning,
            tint = colors.error,
            container = colors.errorContainer,
        )
        tab.state == TabLoadState.LOADING -> TabVisual(
            icon = Icons.Filled.Refresh,
            tint = colors.primary,
            container = colors.primaryContainer,
        )
        tab.state == TabLoadState.QUEUED -> TabVisual(
            icon = Icons.Filled.Schedule,
            tint = colors.onSurfaceVariant,
            container = colors.surfaceVariant,
        )
        tab.state == TabLoadState.SUSPENDED -> TabVisual(
            icon = Icons.Filled.Pause,
            tint = colors.tertiary,
            container = colors.tertiaryContainer,
        )
        else -> TabVisual(
            icon = Icons.Filled.Check,
            tint = colors.secondary,
            container = colors.secondaryContainer,
        )
    }
    Surface(
        shape = CircleShape,
        color = visual.container,
        modifier = Modifier.size(40.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = visual.icon,
                contentDescription = visual.contentDescription,
                tint = visual.tint,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

private data class TabVisual(
    val icon: ImageVector,
    val tint: Color,
    val container: Color,
    val contentDescription: String? = null,
)

/** Human-readable status text, so state is never conveyed by color alone. */
@Composable
private fun StateBadge(state: TabLoadState, progress: Int) {
    val label = when (state) {
        TabLoadState.QUEUED -> stringResource(R.string.tabs_state_queued)
        TabLoadState.LOADING -> if (progress in 1..99) {
            stringResource(R.string.tabs_state_loading_percent, progress)
        } else {
            stringResource(R.string.tabs_state_loading)
        }
        TabLoadState.LOADED -> stringResource(R.string.tabs_state_loaded)
        TabLoadState.SUSPENDED -> stringResource(R.string.tabs_state_suspended)
        TabLoadState.FAILED -> stringResource(R.string.tabs_state_failed)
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
            style = MaterialTheme.typography.dataLabel,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/**
 * Accessible name for a row's close/retry actions: the page title when known, otherwise the
 * URL host (the signed query string is never read aloud), otherwise a generic fallback.
 */
private fun tabDisplayLabel(tab: TabEntry): String? {
    if (tab.title.isNotBlank()) return tab.title
    return tabHost(tab)
}

/**
 * Host of a tab's URL, or null when the URL is blank or has no parseable host.
 *
 * Only the host is ever returned: a tab URL's path and query string can carry a signed token
 * and must never be rendered or read aloud. Callers supply their own resource fallback.
 */
private fun tabHost(tab: TabEntry): String? {
    if (tab.url.isBlank()) return null
    return runCatching { java.net.URI(tab.url).host }.getOrNull()?.takeIf { it.isNotBlank() }
}
