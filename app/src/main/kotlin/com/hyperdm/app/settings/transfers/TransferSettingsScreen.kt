package com.hyperdm.app.settings.transfers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Merge
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.R
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.downloads.TransferPreferencesModel

/** Minimum touch target for interactive controls. */
private val TouchTarget = 48.dp

/**
 * Browser settings → Transfers.
 *
 * Two preferences that the download queue reads while scheduling: whether transfers wait for an
 * unmetered network, and how many may run at once. Every control is at least 48 dp and carries a
 * text label, so the state is never conveyed by position or color alone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransferSettingsScreen(
    onBack: (() -> Unit)? = null,
    viewModel: TransferSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    val diagnosticsEnabled by viewModel.diagnosticsEnabled.collectAsStateWithLifecycle()
    val context = LocalContext.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.transfers_title)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = HyperDMSemanticColors.toolbar,
                    titleContentColor = HyperDMSemanticColors.onToolbar,
                    navigationIconContentColor = HyperDMSemanticColors.onToolbar,
                    actionIconContentColor = HyperDMSemanticColors.onToolbar,
                ),
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack, modifier = Modifier.size(TouchTarget)) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.transfers_back),
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            NetworkCard(
                wifiOnly = state.wifiOnly,
                onWifiOnlyChange = viewModel::setWifiOnly,
            )
            ConcurrencyCard(
                state = state,
                onDecrease = viewModel::decreaseConcurrency,
                onIncrease = viewModel::increaseConcurrency,
            )
            SegmentsCard(
                state = state,
                onDecrease = viewModel::decreaseSegments,
                onIncrease = viewModel::increaseSegments,
            )
            SkipEditorCard(state = state, viewModel = viewModel)
            NotificationsCard(state = state, viewModel = viewModel)
            ToggleCard(
                title = stringResource(R.string.transfers_partial_merge_title),
                description = stringResource(R.string.transfers_partial_merge_description),
                checked = state.allowPartialMerge,
                icon = Icons.Filled.Merge,
                onCheckedChange = viewModel::setAllowPartialMerge,
            )
            DiagnosticsCard(
                enabled = diagnosticsEnabled,
                onEnabledChange = viewModel::setDiagnosticsEnabled,
                onShare = {
                    if (!viewModel.shareDiagnostics()) {
                        android.widget.Toast.makeText(
                            context,
                            R.string.transfers_diagnostics_empty,
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
            )
        }
    }
}

@Composable
private fun NetworkCard(wifiOnly: Boolean, onWifiOnlyChange: (Boolean) -> Unit) {
    val wifiOnlyLabel = stringResource(R.string.transfers_wifi_only)
    SettingsCard(
        title = stringResource(R.string.transfers_network_title),
        icon = Icons.Filled.Wifi,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    wifiOnlyLabel,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    stringResource(R.string.transfers_wifi_only_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = wifiOnly,
                onCheckedChange = onWifiOnlyChange,
                modifier = Modifier
                    .heightIn(min = TouchTarget)
                    // The switch is the only focusable node in this row, so it carries the name.
                    .semantics { contentDescription = wifiOnlyLabel },
            )
        }
        if (wifiOnly) {
            Text(
                stringResource(R.string.transfers_waiting_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ConcurrencyCard(
    state: TransferPreferencesModel,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
) {
    SettingsCard(
        title = stringResource(R.string.transfers_concurrency_title),
        icon = Icons.Filled.Speed,
    ) {
        Text(
            stringResource(R.string.transfers_concurrency_description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(
                onClick = onDecrease,
                enabled = state.maxConcurrent > TransferSettingsViewModel.MIN_CONCURRENT,
                modifier = Modifier.size(TouchTarget),
            ) {
                Icon(
                    Icons.Filled.Remove,
                    contentDescription = stringResource(R.string.transfers_decrease),
                )
            }
            Text(
                text = stringResource(
                    R.string.transfers_concurrency_value,
                    state.maxConcurrent,
                ),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.width(48.dp),
            )
            IconButton(
                onClick = onIncrease,
                enabled = state.maxConcurrent < TransferSettingsViewModel.MAX_CONCURRENT,
                modifier = Modifier.size(TouchTarget),
            ) {
                Icon(
                    Icons.Filled.Add,
                    contentDescription = stringResource(R.string.transfers_increase),
                )
            }
            Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun SegmentsCard(
    state: TransferPreferencesModel,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
) {
    SettingsCard(
        title = stringResource(R.string.xfer_segments_title),
        icon = Icons.AutoMirrored.Filled.CallSplit,
    ) {
        Text(
            stringResource(R.string.xfer_segments_description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(
                onClick = onDecrease,
                enabled = state.segments > TransferSettingsViewModel.MIN_SEGMENTS,
                modifier = Modifier.size(TouchTarget),
            ) {
                Icon(
                    Icons.Filled.Remove,
                    contentDescription = stringResource(R.string.xfer_segments_decrease),
                )
            }
            Text(
                text = stringResource(
                    R.string.xfer_segments_value,
                    state.segments,
                ),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.width(48.dp),
            )
            IconButton(
                onClick = onIncrease,
                enabled = state.segments < TransferSettingsViewModel.MAX_SEGMENTS,
                modifier = Modifier.size(TouchTarget),
            ) {
                Icon(
                    Icons.Filled.Add,
                    contentDescription = stringResource(R.string.xfer_segments_increase),
                )
            }
            Spacer(Modifier.weight(1f))
        }
    }
}

/** Skip-editor options for website, image and captured-list downloads (2.9.8). */
@Composable
private fun SkipEditorCard(state: TransferPreferencesModel, viewModel: TransferSettingsViewModel) {
    SettingsCard(
        title = stringResource(R.string.settings_skip_editor_title),
        icon = Icons.Filled.Speed,
    ) {
        ToggleRow(stringResource(R.string.settings_skip_editor_website), state.skipEditorWebsite, viewModel::setSkipEditorWebsite)
        ToggleRow(stringResource(R.string.settings_skip_editor_image), state.skipEditorImage, viewModel::setSkipEditorImage)
        ToggleRow(stringResource(R.string.settings_skip_editor_captured), state.skipEditorCaptured, viewModel::setSkipEditorCaptured)
        ToggleRow(stringResource(R.string.settings_skip_editor_silent), state.skipEditorSilent, viewModel::setSkipEditorSilent)
    }
}

/** Notification channels and lock-screen options (2.20.1, 2.20.3, 2.20.7). */
@Composable
private fun NotificationsCard(state: TransferPreferencesModel, viewModel: TransferSettingsViewModel) {
    SettingsCard(
        title = stringResource(R.string.settings_notifications_title),
        icon = Icons.Filled.Wifi,
    ) {
        ToggleRow(
            label = stringResource(R.string.settings_lock_screen),
            checked = state.showOnLockScreen,
            onChange = viewModel::setShowOnLockScreen,
            description = stringResource(R.string.settings_lock_screen_desc),
        )
        ToggleRow(
            label = stringResource(R.string.settings_per_job_actions),
            checked = state.perJobActions,
            onChange = viewModel::setPerJobActions,
            description = stringResource(R.string.settings_per_job_actions_desc),
        )
    }
}

@Composable
private fun ToggleCard(
    title: String,
    description: String,
    checked: Boolean,
    icon: ImageVector,
    onCheckedChange: (Boolean) -> Unit,
) {
    SettingsCard(title = title, icon = icon) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(12.dp))
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}

@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    description: String? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            if (description != null) {
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            modifier = Modifier
                .heightIn(min = TouchTarget)
                .semantics { contentDescription = label },
        )
    }
}

@Composable
private fun DiagnosticsCard(
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onShare: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        ToggleCard(
            title = stringResource(R.string.transfers_diagnostics_title),
            description = stringResource(R.string.transfers_diagnostics_description),
            checked = enabled,
            icon = Icons.Filled.BugReport,
            onCheckedChange = onEnabledChange,
        )
        OutlinedButton(onClick = onShare, modifier = Modifier.heightIn(min = TouchTarget)) {
            Icon(Icons.Filled.Share, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.transfers_diagnostics_share))
        }
    }
}

/** One titled settings card; the title is a heading for screen-reader navigation. */
@Composable
private fun SettingsCard(
    title: String,
    icon: ImageVector,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.semantics { heading() },
                )
            }
            content()
        }
    }
}
