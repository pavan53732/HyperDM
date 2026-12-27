package com.hyperdm.app.features.cloud

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hyperdm.app.R
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.app.ui.theme.data
import com.hyperdm.downloads.cloud.CloudLink
import com.hyperdm.downloads.cloud.CloudResourceKind

/**
 * Route entry for the shared Cloud Picker (catalog 2.11.6, 2.11.7).
 *
 * The NavHost passes the classified [CloudLink], the DI-supplied [CloudPickerDependencies] and the
 * two callbacks (back and confirmed selection). The screen never resolves links itself and never
 * talks to a provider directly: every state comes from [CloudPickerViewModel] over the W12-01
 * resolver contract, which keeps Drive, Dropbox and MEGA identical here.
 */
@Composable
fun CloudPickerRoute(
    link: CloudLink,
    dependencies: CloudPickerDependencies,
    onBack: () -> Unit,
    onSelectionConfirmed: (CloudPickerSelection) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel: CloudPickerViewModel = viewModel(
        key = "cloud-picker-${link.provider.name}-${link.resourceId}",
        factory = remember(dependencies) { CloudPickerViewModel.factory(dependencies) },
    )
    CloudPickerScreen(
        viewModel = viewModel,
        link = link,
        onBack = onBack,
        onSelectionConfirmed = onSelectionConfirmed,
        modifier = modifier,
    )
}

/**
 * Stateless picker screen over an existing [CloudPickerViewModel]. Every state branch and every
 * action of the ViewModel is rendered here, so the ViewModel has a real in-app consumer.
 *
 * Accessibility: interactive rows and buttons are at least 48 dp tall, every icon button has a
 * localized content description, rows merge their semantics into one spoken sentence, and all
 * user-visible text comes from string resources (never hardcoded).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudPickerScreen(
    viewModel: CloudPickerViewModel,
    link: CloudLink,
    onBack: () -> Unit,
    onSelectionConfirmed: (CloudPickerSelection) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(link) { viewModel.open(link) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(cloudPickerProviderLabelRes(state.provider ?: link.provider)),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cloud_picker_back),
                            tint = HyperDMSemanticColors.onToolbar,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = HyperDMSemanticColors.toolbar,
                    titleContentColor = HyperDMSemanticColors.onToolbar,
                    navigationIconContentColor = HyperDMSemanticColors.onToolbar,
                ),
            )
        },
        bottomBar = {
            if (state.phase == CloudPickerPhase.CONTENT || state.phase == CloudPickerPhase.EMPTY) {
                CloudPickerSelectionBar(
                    state = state,
                    onSelectAll = viewModel::selectAllVisible,
                    onClear = viewModel::clearSelection,
                    onConfirm = {
                        viewModel.confirmSelection()?.let(onSelectionConfirmed)
                    },
                )
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            when (state.phase) {
                CloudPickerPhase.LOADING -> CloudPickerLoading()
                CloudPickerPhase.DISABLED -> CloudPickerDisabled(
                    reason = state.disabledReason ?: CloudPickerDisabledReason.SIGNED_OUT,
                    onRetry = viewModel::retry,
                )
                CloudPickerPhase.ERROR -> CloudPickerError(
                    state = state,
                    onRetry = viewModel::retry,
                )
                CloudPickerPhase.CONTENT, CloudPickerPhase.EMPTY -> CloudPickerBrowse(
                    state = state,
                    actions = CloudPickerActions(
                        onSort = viewModel::setSort,
                        onNavigateTo = viewModel::navigateTo,
                        onNavigateUp = viewModel::navigateUp,
                        onOpenFolder = viewModel::navigateInto,
                        onToggleSelection = viewModel::toggleSelection,
                        onDismissFolderError = viewModel::dismissFolderError,
                        onRetry = viewModel::retry,
                    ),
                )
            }
        }
    }
}

/** Bundled user actions of the picker, so the row composables stay free of the ViewModel. */
internal data class CloudPickerActions(
    val onSort: (CloudPickerSort) -> Unit,
    val onNavigateTo: (String) -> Unit,
    val onNavigateUp: () -> Unit,
    val onOpenFolder: (String) -> Unit,
    val onToggleSelection: (String) -> Unit,
    val onDismissFolderError: () -> Unit,
    val onRetry: () -> Unit,
)

@Composable
private fun CloudPickerLoading() {
    val label = stringResource(R.string.cloud_picker_loading)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircularProgressIndicator(modifier = Modifier.size(36.dp))
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun CloudPickerDisabled(
    reason: CloudPickerDisabledReason,
    onRetry: () -> Unit,
) {
    CloudPickerMessagePane(
        icon = Icons.Filled.Block,
        message = stringResource(cloudPickerDisabledMessageRes(reason)),
        hint = when {
            reason.promptsSignIn -> stringResource(R.string.cloud_picker_action_sign_in)
            else -> stringResource(cloudPickerActionHintRes(reason.userAction) ?: R.string.cloud_picker_disabled_account_blocked)
        },
        actionLabel = stringResource(R.string.cloud_picker_retry),
        onAction = onRetry,
    )
}

@Composable
private fun CloudPickerError(
    state: CloudPickerUiState,
    onRetry: () -> Unit,
) {
    val error = state.error
    val message = if (error != null) {
        stringResource(cloudPickerMessageRes(error))
    } else {
        stringResource(R.string.cloud_picker_notice_unknown)
    }
    val hint = error?.let { cloudPickerActionHintRes(it.userAction) }?.let { stringResource(it) }
    CloudPickerMessagePane(
        icon = Icons.Filled.Block,
        message = message,
        hint = hint,
        actionLabel = if (state.canRetry) stringResource(R.string.cloud_picker_retry) else null,
        onAction = if (state.canRetry) onRetry else null,
    )
}

@Composable
private fun CloudPickerMessagePane(
    icon: ImageVector,
    message: String,
    hint: String?,
    actionLabel: String?,
    onAction: (() -> Unit)?,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(40.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            if (hint != null) {
                Text(
                    hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            if (actionLabel != null && onAction != null) {
                Button(
                    onClick = onAction,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}

@Composable
private fun CloudPickerBrowse(
    state: CloudPickerUiState,
    actions: CloudPickerActions,
) {
    if (!state.isSingleFileLink) {
        CloudPickerBreadcrumbs(state, actions)
        CloudPickerSortBar(state, actions)
    }
    if (state.isSingleFileLink) {
        Text(
            stringResource(R.string.cloud_picker_single_file_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
    if (state.supportsZipArchive) {
        Text(
            stringResource(R.string.cloud_picker_zip_supported),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
    if (state.incompleteFolder) {
        Text(
            stringResource(R.string.cloud_picker_incomplete_folder),
            style = MaterialTheme.typography.bodySmall,
            color = HyperDMSemanticColors.error,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
    val folderError = state.folderError
    if (folderError != null) {
        Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(cloudPickerMessageRes(folderError)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = actions.onDismissFolderError,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.cloud_picker_dismiss))
                }
            }
        }
    }
    if (state.isLoadingFolder) {
        val label = stringResource(R.string.cloud_picker_loading_folder)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .semantics { contentDescription = label },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp))
            Text(
                label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    when {
        state.items.isEmpty() && state.isLoadingFolder -> Unit
        state.items.isEmpty() -> CloudPickerEmpty()
        else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 12.dp),
        ) {
            items(state.items, key = { it.id }) { item ->
                CloudPickerItemRow(
                    item = item,
                    selected = item.id in state.selectedIds,
                    actions = actions,
                )
            }
        }
    }
}

@Composable
private fun CloudPickerEmpty() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                Icons.Filled.FolderOpen,
                contentDescription = null,
                modifier = Modifier.size(40.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                stringResource(R.string.cloud_picker_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                stringResource(R.string.cloud_picker_empty_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun CloudPickerBreadcrumbs(
    state: CloudPickerUiState,
    actions: CloudPickerActions,
) {
    val canGoUp = state.breadcrumbs.size >= 2
    val pathLabel = stringResource(R.string.cloud_picker_breadcrumbs)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(horizontal = 4.dp)
            .semantics { contentDescription = pathLabel },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = actions.onNavigateUp,
            enabled = canGoUp,
        ) {
            Icon(
                Icons.Filled.KeyboardArrowUp,
                contentDescription = stringResource(R.string.cloud_picker_up),
            )
        }
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            state.breadcrumbs.forEachIndexed { index, crumb ->
                val isLast = index == state.breadcrumbs.lastIndex
                TextButton(
                    onClick = { actions.onNavigateTo(crumb.id) },
                    enabled = !isLast,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        crumb.name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = if (isLast) {
                            MaterialTheme.typography.labelLarge
                        } else {
                            MaterialTheme.typography.labelMedium
                        },
                    )
                }
                if (!isLast) {
                    Text(
                        "/",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun CloudPickerSortBar(
    state: CloudPickerUiState,
    actions: CloudPickerActions,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            stringResource(R.string.cloud_picker_sort_label),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            CloudPickerSort.entries.forEach { sort ->
                FilterChip(
                    selected = state.sort == sort,
                    onClick = { actions.onSort(sort) },
                    modifier = Modifier.heightIn(min = 48.dp),
                    label = { Text(stringResource(cloudPickerSortLabelRes(sort))) },
                )
            }
        }
    }
}

@Composable
private fun CloudPickerItemRow(
    item: CloudPickerItem,
    selected: Boolean,
    actions: CloudPickerActions,
) {
    val restrictionNotice = item.restriction?.let { stringResource(cloudPickerMessageRes(it)) }
    val spoken = when {
        restrictionNotice != null -> stringResource(
            R.string.cloud_picker_item_restricted_desc,
            item.name,
            restrictionNotice,
        )
        item.isFolder -> stringResource(R.string.cloud_picker_open_folder_desc, item.name)
        selected -> stringResource(R.string.cloud_picker_item_selected_desc, item.name)
        else -> stringResource(R.string.cloud_picker_item_not_selected_desc, item.name)
    }
    val sizeLabel = item.sizeBytes?.let { cloudPickerSizeLabel(it) }
    val rowClickable = !item.isRestricted
    Surface(
        color = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .clickable(enabled = rowClickable) {
                    when {
                        item.isFolder -> actions.onOpenFolder(item.id)
                        else -> actions.onToggleSelection(item.id)
                    }
                }
                .semantics(mergeDescendants = true) { contentDescription = spoken }
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    iconFor(item, selected),
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = when {
                        item.isRestricted -> HyperDMSemanticColors.error
                        selected -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    item.name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val kindLabel = stringResource(
                    if (item.kind == CloudResourceKind.FOLDER) {
                        R.string.cloud_picker_folder_label
                    } else {
                        R.string.cloud_picker_file_label
                    },
                )
                val figures = listOfNotNull(
                    kindLabel,
                    sizeLabel,
                    if (item.kind == CloudResourceKind.FOLDER && item.childCount > 0) {
                        stringResource(R.string.cloud_picker_item_child_count, item.childCount)
                    } else {
                        null
                    },
                )
                Text(
                    figures.joinToString(" · "),
                    style = MaterialTheme.typography.data,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (restrictionNotice != null) {
                    Text(
                        restrictionNotice,
                        style = MaterialTheme.typography.bodySmall,
                        color = HyperDMSemanticColors.error,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (item.isFolder && !item.isRestricted) {
                IconButton(
                    onClick = { actions.onToggleSelection(item.id) },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        if (selected) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                        contentDescription = stringResource(R.string.cloud_picker_select_item_desc, item.name),
                        modifier = Modifier.size(24.dp),
                        tint = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            } else if (item.isRestricted) {
                Box(
                    modifier = Modifier.size(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.Block,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = HyperDMSemanticColors.error,
                    )
                }
            } else {
                Box(
                    modifier = Modifier.size(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (selected) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                        tint = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }
    }
}

private fun iconFor(item: CloudPickerItem, selected: Boolean): ImageVector = when {
    item.isRestricted -> Icons.Filled.Block
    item.isFolder -> Icons.Filled.Folder
    selected -> Icons.Filled.CheckCircle
    else -> Icons.AutoMirrored.Filled.InsertDriveFile
}

@Composable
private fun CloudPickerSelectionBar(
    state: CloudPickerUiState,
    onSelectAll: () -> Unit,
    onClear: () -> Unit,
    onConfirm: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 2.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val summary = if (state.selectedCount == 0) {
                stringResource(R.string.cloud_picker_nothing_selected)
            } else {
                val sizeText = state.selectedSizeBytes?.let { cloudPickerSizeLabel(it) }
                    ?: stringResource(R.string.cloud_picker_selection_size_unknown)
                stringResource(
                    R.string.cloud_picker_selection_summary,
                    state.selectedCount,
                    sizeText,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onSelectAll,
                    enabled = state.canSelectAll,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.cloud_picker_select_all))
                }
                TextButton(
                    onClick = onClear,
                    enabled = state.selectedCount > 0,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.cloud_picker_clear_selection))
                }
            }
            Button(
                onClick = onConfirm,
                enabled = state.canConfirm,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(
                    if (state.selectedCount > 0) {
                        stringResource(R.string.cloud_picker_confirm_with_count, state.selectedCount)
                    } else {
                        stringResource(R.string.cloud_picker_confirm)
                    },
                )
            }
        }
    }
}

/** Human size label from string resources; unknown sizes stay unknown rather than showing 0. */
@Composable
internal fun cloudPickerSizeLabel(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> stringResource(R.string.cloud_picker_size_gb, bytes / 1_000_000_000.0)
    bytes >= 1_000_000L -> stringResource(R.string.cloud_picker_size_mb, bytes / 1_000_000.0)
    bytes >= 1_000L -> stringResource(R.string.cloud_picker_size_kb, bytes / 1_000.0)
    else -> stringResource(R.string.cloud_picker_size_bytes, bytes)
}
