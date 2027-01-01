package com.hyperdm.app.features.vault

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
import com.hyperdm.core.vault.VaultEntry
import com.hyperdm.core.vault.VaultFolderFilter
import com.hyperdm.core.vault.VaultSortOrder

/**
 * Stateless building blocks of the Wave 13 password vault screen (catalog 2.13.1 / 2.13.2 /
 * 2.13.4, worker W13-06), extracted from `VaultScreen.kt`.
 *
 * These composables are `internal` to the vault feature package: they render the lock / loading
 * states, the grouped entry list with folder chips and sort menu, the selection-mode top bar and
 * the empty / error status panels. They hold no secrets of their own beyond the transient PIN
 * field state, which is cleared as soon as an unlock attempt is made.
 *
 * Accessibility: every icon button has a string content description, touch targets are at least
 * 48 dp, toggles use the switch role with a clickable row label, and all user-facing text comes
 * from `strings_wave13_vault.xml`.
 */

// ---------------------------------------------------------------------------------------------
// Lock / loading states
// ---------------------------------------------------------------------------------------------

@Composable
internal fun VaultLoadingScreen(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircularProgressIndicator()
            Text(stringResource(R.string.vault_loading), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun VaultLockPanel(
    lock: VaultLockUiState.Locked,
    feedback: VaultUnlockFeedback?,
    viewModel: VaultViewModel,
    modifier: Modifier = Modifier,
) {
    var pin by remember { mutableStateOf("") }
    val lockedOut = lock.isLockedOut
    Column(
        modifier = modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Filled.Lock,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.vault_lock_title), style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.vault_lock_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        if (lock.pinEnabled) {
            OutlinedTextField(
                value = pin,
                onValueChange = { input -> pin = input.filter { it in '0'..'9' }.take(12) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.vault_lock_pin_label)) },
                singleLine = true,
                enabled = !lockedOut,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = {
                    val candidate = pin
                    pin = ""
                    viewModel.unlockWithPin(candidate)
                },
                enabled = !lockedOut && pin.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.vault_lock_unlock))
            }
        }
        if (lock.biometricEnabled && lock.biometricAvailable) {
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = { viewModel.unlockWithBiometric() },
                enabled = !lockedOut,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Icon(Icons.Filled.Fingerprint, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.vault_lock_unlock_biometric))
            }
        }
        if (lockedOut) {
            Spacer(Modifier.height(12.dp))
            val seconds = ((lock.lockoutRemainingMillis + 999L) / 1000L).toInt()
            Text(
                text = if (seconds > 0) {
                    stringResource(R.string.vault_lock_feedback_locked_out, seconds)
                } else {
                    stringResource(R.string.vault_lock_feedback_locked_out_short)
                },
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
        }
        val feedbackText: String? = if (feedback != null) vaultUnlockFeedbackText(feedback) else null
        if (feedbackText != null) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = feedbackText,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
internal fun vaultUnlockFeedbackText(feedback: VaultUnlockFeedback): String = when (feedback) {
    VaultUnlockFeedback.PinRequired -> stringResource(R.string.vault_lock_feedback_pin_required)
    is VaultUnlockFeedback.IncorrectPin ->
        stringResource(R.string.vault_lock_feedback_incorrect, feedback.remainingAttempts)
    is VaultUnlockFeedback.LockedOut -> stringResource(R.string.vault_lock_feedback_locked_out_short)
    is VaultUnlockFeedback.PinPolicyViolation ->
        stringResource(R.string.vault_lock_feedback_policy, pinPolicyReasonText(feedback.reason))
    is VaultUnlockFeedback.BiometricIssue -> when (feedback.issue) {
        VaultBiometricIssue.NOT_ENABLED -> stringResource(R.string.vault_lock_feedback_biometric_not_enabled)
        VaultBiometricIssue.UNAVAILABLE -> stringResource(R.string.vault_lock_feedback_biometric_unavailable)
        VaultBiometricIssue.FAILED -> stringResource(R.string.vault_lock_feedback_biometric_failed)
        VaultBiometricIssue.CANCELED -> stringResource(R.string.vault_lock_feedback_biometric_canceled)
    }
    VaultUnlockFeedback.Failed -> stringResource(R.string.vault_lock_feedback_failed)
}

@Composable
internal fun pinPolicyReasonText(reason: VaultPinPolicyViolation): String = stringResource(
    when (reason) {
        VaultPinPolicyViolation.TOO_SHORT -> R.string.vault_lock_policy_too_short
        VaultPinPolicyViolation.TOO_LONG -> R.string.vault_lock_policy_too_long
        VaultPinPolicyViolation.NON_DIGIT -> R.string.vault_lock_policy_non_digit
        VaultPinPolicyViolation.TRIVIAL -> R.string.vault_lock_policy_trivial
    },
)

// ---------------------------------------------------------------------------------------------
// List screen
// ---------------------------------------------------------------------------------------------

@Composable
internal fun VaultListScreen(
    state: VaultUiState,
    viewModel: VaultViewModel,
    onBack: () -> Unit,
    onExportCsv: () -> Unit,
    onExportBackup: () -> Unit,
    onImportCsv: () -> Unit,
    onImportBackup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val message = state.message
    val messageText: String? = if (message != null) vaultMessageText(message) else null
    LaunchedEffect(state.messageId, messageText) {
        if (messageText != null) {
            snackbarHostState.showSnackbar(messageText)
            viewModel.dismissMessage()
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            VaultListTopBar(
                state = state,
                viewModel = viewModel,
                onBack = onBack,
                onExportCsv = onExportCsv,
                onExportBackup = onExportBackup,
                onImportCsv = onImportCsv,
                onImportBackup = onImportBackup,
            )
        },
        floatingActionButton = {
            if (!state.selectionMode) {
                FloatingActionButton(onClick = { viewModel.openAddEditor() }) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = stringResource(R.string.vault_empty_add),
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            if (state.transferBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            OutlinedTextField(
                value = state.searchText,
                onValueChange = { viewModel.onSearchTextChanged(it) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                label = { Text(stringResource(R.string.vault_search_label)) },
                placeholder = { Text(stringResource(R.string.vault_search_placeholder)) },
                singleLine = true,
                leadingIcon = {
                    Icon(Icons.Filled.Search, contentDescription = null)
                },
                trailingIcon = if (state.searchText.isNotEmpty()) {
                    {
                        IconButton(onClick = { viewModel.onSearchTextChanged("") }) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.vault_search_clear),
                            )
                        }
                    }
                } else {
                    null
                },
            )
            if (!state.isDeviceBound) {
                Text(
                    text = stringResource(R.string.vault_not_device_bound_banner),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            VaultFilterRow(state = state, viewModel = viewModel)
            when (state.contentPhase) {
                VaultContentPhase.LOADING -> VaultLoadingScreen()
                VaultContentPhase.ERROR -> VaultStatusPanel(
                    title = stringResource(R.string.vault_load_error_title),
                    body = stringResource(R.string.vault_load_error_body),
                    actionLabel = stringResource(R.string.vault_retry),
                    onAction = { viewModel.retryLoad() },
                )
                VaultContentPhase.EMPTY -> VaultStatusPanel(
                    title = stringResource(R.string.vault_empty_title),
                    body = stringResource(R.string.vault_empty_body),
                    actionLabel = stringResource(R.string.vault_empty_add),
                    onAction = { viewModel.openAddEditor() },
                )
                VaultContentPhase.CONTENT -> {
                    if (state.isFilteredEmpty) {
                        VaultStatusPanel(
                            title = stringResource(R.string.vault_filtered_empty_title),
                            body = stringResource(R.string.vault_filtered_empty_body),
                            actionLabel = stringResource(R.string.vault_clear_filters),
                            onAction = { viewModel.clearFilters() },
                        )
                    } else {
                        VaultEntryList(state = state, viewModel = viewModel)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VaultListTopBar(
    state: VaultUiState,
    viewModel: VaultViewModel,
    onBack: () -> Unit,
    onExportCsv: () -> Unit,
    onExportBackup: () -> Unit,
    onImportCsv: () -> Unit,
    onImportBackup: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    if (state.selectionMode) {
        TopAppBar(
            title = { Text(stringResource(R.string.vault_selection_count, state.selectedCount)) },
            navigationIcon = {
                IconButton(onClick = { viewModel.exitSelectionMode() }) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.vault_selection_exit),
                    )
                }
            },
            actions = {
                IconButton(onClick = { viewModel.selectAllVisible() }) {
                    Icon(
                        imageVector = Icons.Filled.SelectAll,
                        contentDescription = stringResource(R.string.vault_selection_select_all),
                    )
                }
                IconButton(
                    onClick = { viewModel.requestBulkDelete() },
                    enabled = state.selectedCount > 0,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = stringResource(R.string.vault_selection_delete),
                    )
                }
            },
        )
    } else {
        TopAppBar(
            title = { Text(stringResource(R.string.vault_title)) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.vault_back),
                    )
                }
            },
            actions = {
                if (state.lock is VaultLockUiState.Unlocked) {
                    IconButton(onClick = { viewModel.lockNow() }) {
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = stringResource(R.string.vault_lock_now),
                        )
                    }
                }
                IconButton(onClick = { viewModel.openAddEditor() }) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = stringResource(R.string.vault_empty_add),
                    )
                }
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = stringResource(R.string.vault_more_actions),
                        )
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.vault_menu_export_csv)) },
                            enabled = !state.transferBusy,
                            onClick = {
                                menuOpen = false
                                onExportCsv()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.vault_menu_export_backup)) },
                            enabled = !state.transferBusy,
                            onClick = {
                                menuOpen = false
                                onExportBackup()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.vault_menu_import_csv)) },
                            enabled = !state.transferBusy,
                            onClick = {
                                menuOpen = false
                                onImportCsv()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.vault_menu_import_backup)) },
                            enabled = !state.transferBusy,
                            onClick = {
                                menuOpen = false
                                onImportBackup()
                            },
                        )
                    }
                }
            },
        )
    }
}

@Composable
internal fun VaultFilterRow(state: VaultUiState, viewModel: VaultViewModel) {
    var sortOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = state.folderFilter == VaultFolderFilter.All,
                onClick = { viewModel.onFolderFilterSelected(VaultFolderFilter.All) },
                label = { Text(stringResource(R.string.vault_filter_all)) },
            )
            FilterChip(
                selected = state.folderFilter == VaultFolderFilter.Unfiled,
                onClick = { viewModel.onFolderFilterSelected(VaultFolderFilter.Unfiled) },
                label = { Text(stringResource(R.string.vault_filter_unfiled)) },
            )
            state.folders.forEach { folder ->
                val selected = state.folderFilter == VaultFolderFilter.InFolder(folder.id)
                FilterChip(
                    selected = selected,
                    onClick = { viewModel.onFolderFilterSelected(VaultFolderFilter.InFolder(folder.id)) },
                    label = { Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
        }
        Box {
            IconButton(onClick = { sortOpen = true }) {
                Icon(
                    imageVector = Icons.Filled.Sort,
                    contentDescription = stringResource(R.string.vault_sort),
                )
            }
            DropdownMenu(expanded = sortOpen, onDismissRequest = { sortOpen = false }) {
                VaultSortOrder.entries.forEach { order ->
                    DropdownMenuItem(
                        text = { Text(vaultSortLabel(order)) },
                        leadingIcon = {
                            if (state.sortOrder == order) {
                                Icon(Icons.Filled.Check, contentDescription = null)
                            } else {
                                Spacer(Modifier.size(24.dp))
                            }
                        },
                        onClick = {
                            sortOpen = false
                            viewModel.onSortOrderSelected(order)
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun vaultSortLabel(order: VaultSortOrder): String = stringResource(
    when (order) {
        VaultSortOrder.TITLE_ASC -> R.string.vault_sort_title_asc
        VaultSortOrder.TITLE_DESC -> R.string.vault_sort_title_desc
        VaultSortOrder.SITE_ASC -> R.string.vault_sort_site_asc
        VaultSortOrder.RECENTLY_UPDATED -> R.string.vault_sort_recently_updated
        VaultSortOrder.RECENTLY_USED -> R.string.vault_sort_recently_used
    },
)

@Composable
internal fun VaultEntryList(state: VaultUiState, viewModel: VaultViewModel) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 96.dp),
    ) {
        item(key = "count") {
            Text(
                text = stringResource(R.string.vault_list_count, state.totalEntryCount),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        state.siteGroups.forEach { group ->
            item(key = "site-${group.siteKey}") {
                VaultSiteGroupHeader(
                    group = group,
                    onAddAccount = if (state.selectionMode) {
                        null
                    } else {
                        { viewModel.openAddEditor(group.siteKey) }
                    },
                )
            }
            items(items = group.entries, key = { entry -> entry.id }) { entry ->
                VaultEntryRow(
                    entry = entry,
                    selectionMode = state.selectionMode,
                    selected = entry.id in state.selectedIds,
                    onOpen = { viewModel.openEditEditor(entry.id) },
                    onToggle = { viewModel.toggleSelection(entry.id) },
                    onLongPress = { viewModel.enterSelectionMode(entry.id) },
                    onDelete = { viewModel.requestDeleteEntry(entry.id) },
                )
            }
        }
    }
}

@Composable
internal fun VaultSiteGroupHeader(group: VaultSiteGroup, onAddAccount: (() -> Unit)?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(start = 16.dp, end = 8.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = group.siteKey,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (group.isMultiAccount) {
                Text(
                    text = stringResource(R.string.vault_entry_accounts_count, group.entries.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (onAddAccount != null) {
            IconButton(onClick = onAddAccount) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = stringResource(R.string.vault_entry_add_account, group.siteKey),
                )
            }
        }
    }
    HorizontalDivider()
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun VaultEntryRow(
    entry: VaultEntry,
    selectionMode: Boolean,
    selected: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onLongPress: () -> Unit,
    onDelete: () -> Unit,
) {
    val label = entry.title.ifBlank { entry.site }
    val clickLabel = stringResource(
        if (selectionMode) R.string.vault_entry_select else R.string.vault_entry_open,
        label,
    )
    val longClickLabel = stringResource(R.string.vault_entry_select, label)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .combinedClickable(
                onClickLabel = clickLabel,
                onLongClickLabel = longClickLabel,
                onClick = { if (selectionMode) onToggle() else onOpen() },
                onLongClick = { if (selectionMode) onToggle() else onLongPress() },
            )
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectionMode) {
            Checkbox(
                checked = selected,
                onCheckedChange = { onToggle() },
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp, vertical = 8.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = vaultEntrySecondaryLine(entry),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (entry.hasNotes) {
                Text(
                    text = stringResource(R.string.vault_entry_notes_badge),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        if (!selectionMode) {
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = stringResource(R.string.vault_entry_delete, label),
                )
            }
        }
    }
}

internal fun vaultEntrySecondaryLine(entry: VaultEntry): String =
    if (entry.username.isBlank()) entry.site else "${entry.username} · ${entry.site}"

@Composable
internal fun VaultStatusPanel(
    title: String,
    body: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onAction, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(actionLabel)
        }
    }
}
