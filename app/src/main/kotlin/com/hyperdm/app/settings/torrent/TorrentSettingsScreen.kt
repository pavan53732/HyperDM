package com.hyperdm.app.settings.torrent

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.R
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.downloads.torrent.IpFilterLineError
import com.hyperdm.downloads.torrent.IpFilterLineRejection
import com.hyperdm.downloads.torrent.TorrentError
import com.hyperdm.downloads.torrent.TorrentErrorCode
import com.hyperdm.downloads.torrent.TrackerConfig
import com.hyperdm.downloads.torrent.TrackerLineError
import com.hyperdm.downloads.torrent.TrackerLineRejection
import com.hyperdm.downloads.torrent.TrackerSource

/**
 * Interactions the torrent settings screen sends back to [TorrentSettingsViewModel]. Passed as
 * one object so the stateless [TorrentSettingsContent] stays previewable and testable.
 */
data class TorrentSettingsActions(
    val onBack: () -> Unit = {},
    val onRetryLoad: () -> Unit = {},
    val onRetrySave: () -> Unit = {},
    val onTrackerUrlInputChange: (String) -> Unit = {},
    val onTrackerTierInputChange: (Int) -> Unit = {},
    val onAddTracker: () -> Unit = {},
    val onRemoveTracker: (String) -> Unit = {},
    val onSetTrackerEnabled: (String, Boolean) -> Unit = { _, _ -> },
    val onMoveTrackerToTier: (String, Int) -> Unit = { _, _ -> },
    val onClearTrackers: () -> Unit = {},
    val onTrackerImportTextChange: (String) -> Unit = {},
    val onImportTrackerText: () -> Unit = {},
    val onMergeDefaultTrackers: () -> Unit = {},
    val onTrackerListUrlChange: (String) -> Unit = {},
    val onFetchTrackers: () -> Unit = {},
    val onContactAllTrackersChange: (Boolean) -> Unit = {},
    val onPexIncomingChange: (Boolean) -> Unit = {},
    val onPexOutgoingChange: (Boolean) -> Unit = {},
    val onIpFilterTextChange: (String) -> Unit = {},
    val onImportIpFilter: () -> Unit = {},
    val onIpFilterEnabledChange: (Boolean) -> Unit = {},
    val onClearIpFilter: () -> Unit = {},
    val onMoveEnabledChange: (Boolean) -> Unit = {},
    val onMoveDestinationChange: (String) -> Unit = {},
)

/** Stateful entry point wired from the NavHost: collects [TorrentSettingsViewModel.ui]. */
@Composable
fun TorrentSettingsScreen(
    viewModel: TorrentSettingsViewModel,
    onBack: () -> Unit,
) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    TorrentSettingsContent(
        state = state,
        actions = TorrentSettingsActions(
            onBack = onBack,
            onRetryLoad = viewModel::load,
            onRetrySave = viewModel::retrySave,
            onTrackerUrlInputChange = viewModel::onTrackerUrlInputChange,
            onTrackerTierInputChange = viewModel::onTrackerTierInputChange,
            onAddTracker = viewModel::addTracker,
            onRemoveTracker = viewModel::removeTracker,
            onSetTrackerEnabled = viewModel::setTrackerEnabled,
            onMoveTrackerToTier = viewModel::moveTrackerToTier,
            onClearTrackers = viewModel::clearTrackers,
            onTrackerImportTextChange = viewModel::onTrackerImportTextChange,
            onImportTrackerText = viewModel::importTrackerText,
            onMergeDefaultTrackers = viewModel::mergeDefaultTrackers,
            onTrackerListUrlChange = viewModel::onTrackerListUrlChange,
            onFetchTrackers = viewModel::fetchTrackers,
            onContactAllTrackersChange = viewModel::setContactAllTrackers,
            onPexIncomingChange = viewModel::setPexIncoming,
            onPexOutgoingChange = viewModel::setPexOutgoing,
            onIpFilterTextChange = viewModel::onIpFilterTextChange,
            onImportIpFilter = viewModel::importIpFilterText,
            onIpFilterEnabledChange = viewModel::setIpFilterEnabled,
            onClearIpFilter = viewModel::clearIpFilter,
            onMoveEnabledChange = viewModel::setMoveOnCompleteEnabled,
            onMoveDestinationChange = viewModel::onMoveDestinationChange,
        ),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TorrentSettingsContent(
    state: TorrentSettingsUiState,
    actions: TorrentSettingsActions,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.torrent_settings_title)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = HyperDMSemanticColors.toolbar,
                    titleContentColor = HyperDMSemanticColors.onToolbar,
                    navigationIconContentColor = HyperDMSemanticColors.onToolbar,
                ),
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.torrent_settings_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        when (val load = state.loadState) {
            TorrentSettingsLoadState.Loading -> Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Text(
                        text = stringResource(R.string.torrent_settings_loading),
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }

            is TorrentSettingsLoadState.Failed -> Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = stringResource(torrentSettingsErrorRes(load.error)),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Button(
                        onClick = actions.onRetryLoad,
                        modifier = Modifier
                            .padding(top = 12.dp)
                            .heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.torrent_settings_retry))
                    }
                }
            }

            TorrentSettingsLoadState.Ready -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SaveStatus(state, actions)
                TrackersSection(state, actions)
                HorizontalDivider()
                AnnouncePolicySection(state, actions)
                HorizontalDivider()
                IpFilterSection(state, actions)
                HorizontalDivider()
                MoveOnCompleteSection(state, actions)
            }
        }
    }
}

@Composable
private fun SaveStatus(state: TorrentSettingsUiState, actions: TorrentSettingsActions) {
    val saveError = state.saveError ?: return
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(torrentSettingsErrorRes(saveError)),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        OutlinedButton(
            onClick = actions.onRetrySave,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.torrent_settings_save_retry))
        }
    }
}

// ---- Trackers -----------------------------------------------------------------------------

@Composable
private fun TrackersSection(state: TorrentSettingsUiState, actions: TorrentSettingsActions) {
    SectionHeader(stringResource(R.string.torrent_settings_trackers_title))
    Text(
        text = stringResource(
            R.string.torrent_settings_trackers_summary,
            state.trackerCount,
            state.enabledTrackerCount,
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    if (state.trackers.isEmpty()) {
        Text(
            text = stringResource(R.string.torrent_settings_trackers_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        for (tracker in state.trackers) {
            TrackerRow(tracker, actions)
        }
        OutlinedButton(
            onClick = actions.onClearTrackers,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.torrent_settings_trackers_clear))
        }
    }

    Text(
        text = stringResource(R.string.torrent_settings_tracker_add_label),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(top = 4.dp),
    )
    OutlinedTextField(
        value = state.trackerUrlInput,
        onValueChange = actions.onTrackerUrlInputChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        placeholder = { Text(stringResource(R.string.torrent_settings_tracker_add_hint)) },
    )
    TierStepper(
        tier = state.trackerTierInput,
        onTierChange = actions.onTrackerTierInputChange,
    )
    state.trackerInputError?.let { issue ->
        Text(
            text = issueText(issue),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    state.trackerInputFeedback?.let { feedback ->
        val text = when (feedback) {
            is TrackerInputFeedback.Added -> stringResource(R.string.torrent_settings_tracker_added)
            is TrackerInputFeedback.Duplicate -> stringResource(R.string.torrent_settings_tracker_duplicate)
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    Button(
        onClick = actions.onAddTracker,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Text(stringResource(R.string.torrent_settings_tracker_add_button))
    }

    HorizontalDivider()
    Text(
        text = stringResource(R.string.torrent_settings_trackers_import_title),
        style = MaterialTheme.typography.titleSmall,
    )
    OutlinedTextField(
        value = state.trackersImportText,
        onValueChange = actions.onTrackerImportTextChange,
        modifier = Modifier.fillMaxWidth(),
        minLines = 3,
        placeholder = { Text(stringResource(R.string.torrent_settings_trackers_import_hint)) },
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(
            onClick = actions.onImportTrackerText,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.torrent_settings_trackers_import_button))
        }
        OutlinedButton(
            onClick = actions.onMergeDefaultTrackers,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.torrent_settings_trackers_merge_defaults))
        }
    }

    TrackerImportSummaryView(state.lastTrackerImport)

    HorizontalDivider()
    Text(
        text = stringResource(R.string.torrent_settings_trackers_fetch_title),
        style = MaterialTheme.typography.titleSmall,
    )
    OutlinedTextField(
        value = state.trackerListUrl,
        onValueChange = actions.onTrackerListUrlChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(stringResource(R.string.torrent_settings_trackers_fetch_label)) },
        placeholder = { Text(stringResource(R.string.torrent_settings_trackers_fetch_hint)) },
    )
    Button(
        onClick = actions.onFetchTrackers,
        enabled = !state.fetchingTrackers,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Text(
            stringResource(
                if (state.fetchingTrackers) R.string.torrent_settings_trackers_fetching
                else R.string.torrent_settings_trackers_fetch_button,
            ),
        )
    }
    state.trackerFetchError?.let { error ->
        Text(
            text = stringResource(fetchErrorRes(error)),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun TrackerRow(tracker: TrackerConfig, actions: TorrentSettingsActions) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = tracker.url,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(
                            R.string.torrent_settings_tracker_tier_value,
                            tracker.tier,
                        ) + " · " + stringResource(trackerSourceRes(tracker.source)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val switchDescription = stringResource(R.string.torrent_settings_tracker_enable_desc)
                Switch(
                    checked = tracker.enabled,
                    onCheckedChange = { actions.onSetTrackerEnabled(tracker.url, it) },
                    modifier = Modifier.semantics { contentDescription = switchDescription },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { actions.onMoveTrackerToTier(tracker.url, tracker.tier - 1) },
                    enabled = tracker.tier > 0,
                ) {
                    Icon(
                        Icons.Default.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.torrent_settings_tracker_tier_down_desc),
                    )
                }
                IconButton(
                    onClick = { actions.onMoveTrackerToTier(tracker.url, tracker.tier + 1) },
                    enabled = tracker.tier < MAX_TRACKER_TIER,
                ) {
                    Icon(
                        Icons.Default.KeyboardArrowUp,
                        contentDescription = stringResource(R.string.torrent_settings_tracker_tier_up_desc),
                    )
                }
                Box(Modifier.weight(1f))
                IconButton(onClick = { actions.onRemoveTracker(tracker.url) }) {
                    Icon(
                        Icons.Default.DeleteOutline,
                        contentDescription = stringResource(R.string.torrent_settings_tracker_remove_desc),
                    )
                }
            }
        }
    }
}

@Composable
private fun TierStepper(tier: Int, onTierChange: (Int) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(R.string.torrent_settings_tracker_tier_label),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        IconButton(
            onClick = { onTierChange((tier - 1).coerceAtLeast(0)) },
            enabled = tier > 0,
        ) {
            Icon(
                Icons.Default.KeyboardArrowDown,
                contentDescription = stringResource(R.string.torrent_settings_tracker_tier_down_desc),
            )
        }
        Text(
            text = stringResource(R.string.torrent_settings_tracker_tier_value, tier),
            style = MaterialTheme.typography.bodyMedium,
        )
        IconButton(
            onClick = { onTierChange((tier + 1).coerceAtMost(MAX_TRACKER_TIER)) },
            enabled = tier < MAX_TRACKER_TIER,
        ) {
            Icon(
                Icons.Default.KeyboardArrowUp,
                contentDescription = stringResource(R.string.torrent_settings_tracker_tier_up_desc),
            )
        }
    }
}

@Composable
private fun TrackerImportSummaryView(summary: TrackerImportSummary?) {
    if (summary == null) return
    val error = summary.error
    if (error != null) {
        Text(
            text = stringResource(torrentSettingsErrorRes(error)),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
        return
    }
    Text(
        text = stringResource(
            R.string.torrent_settings_trackers_import_summary,
            summary.added,
            summary.duplicates,
            summary.skippedLines,
            summary.rejected.size,
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    TrackerRejections(summary.rejected)
}

@Composable
private fun TrackerRejections(rejected: List<TrackerLineRejection>) {
    if (rejected.isEmpty()) return
    Text(
        text = stringResource(R.string.torrent_settings_rejections_title),
        style = MaterialTheme.typography.titleSmall,
    )
    for (rejection in rejected.take(MAX_RENDERED_REJECTIONS)) {
        Text(
            text = stringResource(
                R.string.torrent_settings_rejection_line,
                rejection.lineNumber,
                stringResource(trackerLineErrorRes(rejection.reason)),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    val hidden = rejected.size - MAX_RENDERED_REJECTIONS
    if (hidden > 0) {
        Text(
            text = stringResource(R.string.torrent_settings_rejections_more, hidden),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---- Announce and PeX ---------------------------------------------------------------------

@Composable
private fun AnnouncePolicySection(state: TorrentSettingsUiState, actions: TorrentSettingsActions) {
    SectionHeader(stringResource(R.string.torrent_settings_pex_title))
    ToggleRow(
        title = stringResource(R.string.torrent_settings_contact_all_title),
        summary = stringResource(R.string.torrent_settings_contact_all_summary),
        checked = state.announcePolicy.contactsAllTrackers,
        onCheckedChange = actions.onContactAllTrackersChange,
    )
    ToggleRow(
        title = stringResource(R.string.torrent_settings_pex_incoming_title),
        summary = stringResource(R.string.torrent_settings_pex_incoming_summary),
        checked = state.announcePolicy.enableIncomingPex,
        onCheckedChange = actions.onPexIncomingChange,
    )
    ToggleRow(
        title = stringResource(R.string.torrent_settings_pex_outgoing_title),
        summary = stringResource(R.string.torrent_settings_pex_outgoing_summary),
        checked = state.announcePolicy.enableOutgoingPex,
        onCheckedChange = actions.onPexOutgoingChange,
    )
}

@Composable
private fun ToggleRow(
    title: String,
    summary: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                modifier = Modifier.semantics { contentDescription = title },
            )
        }
    }
}

// ---- IP filter ----------------------------------------------------------------------------

@Composable
private fun IpFilterSection(state: TorrentSettingsUiState, actions: TorrentSettingsActions) {
    SectionHeader(stringResource(R.string.torrent_settings_ip_filter_title))
    ToggleRow(
        title = stringResource(R.string.torrent_settings_ip_filter_enable),
        summary = stringResource(R.string.torrent_settings_ip_filter_enable_summary),
        checked = state.ipFilterEnabled,
        onCheckedChange = actions.onIpFilterEnabledChange,
    )
    Text(
        text = if (state.ipFilterRuleCount == 0) {
            stringResource(R.string.torrent_settings_ip_filter_empty)
        } else {
            pluralStringResource(
                R.plurals.torrent_settings_ip_filter_rule_count,
                state.ipFilterRuleCount,
                state.ipFilterRuleCount,
            )
        },
        style = MaterialTheme.typography.bodyMedium,
    )
    if (!state.ipFilterEnabled && state.ipFilterRuleCount > 0) {
        Text(
            text = stringResource(R.string.torrent_settings_ip_filter_disabled_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    OutlinedTextField(
        value = state.ipFilterText,
        onValueChange = actions.onIpFilterTextChange,
        modifier = Modifier.fillMaxWidth(),
        minLines = 3,
        label = { Text(stringResource(R.string.torrent_settings_ip_filter_paste_label)) },
        placeholder = { Text(stringResource(R.string.torrent_settings_ip_filter_paste_hint)) },
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(
            onClick = actions.onImportIpFilter,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.torrent_settings_ip_filter_import_button))
        }
        OutlinedButton(
            onClick = actions.onClearIpFilter,
            enabled = state.ipFilterRuleCount > 0,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.torrent_settings_ip_filter_clear_button))
        }
    }
    state.lastIpFilterImport?.let { summary ->
        val error = summary.error
        if (error != null) {
            Text(
                text = stringResource(torrentSettingsErrorRes(error)),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        } else {
            Text(
                text = stringResource(
                    R.string.torrent_settings_ip_filter_summary,
                    summary.importedRuleCount,
                    summary.mergedRuleCount,
                    summary.skippedLines,
                    summary.rejected.size,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IpFilterRejections(summary.rejected)
    }
}

@Composable
private fun IpFilterRejections(rejected: List<IpFilterLineRejection>) {
    if (rejected.isEmpty()) return
    Text(
        text = stringResource(R.string.torrent_settings_rejections_title),
        style = MaterialTheme.typography.titleSmall,
    )
    for (rejection in rejected.take(MAX_RENDERED_REJECTIONS)) {
        Text(
            text = stringResource(
                R.string.torrent_settings_rejection_line,
                rejection.lineNumber,
                stringResource(ipFilterLineErrorRes(rejection.reason)),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    val hidden = rejected.size - MAX_RENDERED_REJECTIONS
    if (hidden > 0) {
        Text(
            text = stringResource(R.string.torrent_settings_rejections_more, hidden),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---- Move on complete ---------------------------------------------------------------------

@Composable
private fun MoveOnCompleteSection(state: TorrentSettingsUiState, actions: TorrentSettingsActions) {
    SectionHeader(stringResource(R.string.torrent_settings_move_title))
    ToggleRow(
        title = stringResource(R.string.torrent_settings_move_enable),
        summary = stringResource(R.string.torrent_settings_move_enable_summary),
        checked = state.moveOnCompleteEnabled,
        onCheckedChange = actions.onMoveEnabledChange,
    )
    OutlinedTextField(
        value = state.moveDestination,
        onValueChange = actions.onMoveDestinationChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        isError = state.moveDestinationError != null,
        label = { Text(stringResource(R.string.torrent_settings_move_destination_label)) },
        placeholder = { Text(stringResource(R.string.torrent_settings_move_destination_hint)) },
    )
    state.moveDestinationError?.let { error ->
        Text(
            text = stringResource(torrentSettingsErrorRes(error)),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    if (!state.moveOnCompleteEnabled && state.moveDestinationError == null) {
        Text(
            text = stringResource(R.string.torrent_settings_move_destination_inactive),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---- Shared pieces and string mapping -----------------------------------------------------

private const val MAX_RENDERED_REJECTIONS = 20

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.semantics { heading() },
    )
}

@Composable
private fun issueText(issue: TorrentSettingsIssue): String = when (issue) {
    is TorrentSettingsIssue.TrackerLine -> stringResource(trackerLineErrorRes(issue.reason))
    is TorrentSettingsIssue.Settings -> stringResource(torrentSettingsErrorRes(issue.error))
}

/** Maps the frozen W11-03 [TrackerLineError] to its localized explanation. */
@StringRes
fun trackerLineErrorRes(reason: TrackerLineError): Int = when (reason) {
    TrackerLineError.EMPTY -> R.string.torrent_settings_tracker_error_empty
    TrackerLineError.TOO_LONG -> R.string.torrent_settings_tracker_error_too_long
    TrackerLineError.MALFORMED_URL -> R.string.torrent_settings_tracker_error_malformed
    TrackerLineError.UNSUPPORTED_SCHEME -> R.string.torrent_settings_tracker_error_scheme
    TrackerLineError.MISSING_HOST -> R.string.torrent_settings_tracker_error_missing_host
    TrackerLineError.EMBEDDED_CREDENTIALS -> R.string.torrent_settings_tracker_error_credentials
    TrackerLineError.ENTRY_LIMIT_REACHED -> R.string.torrent_settings_tracker_error_limit
}

/** Maps the frozen W11-03 [IpFilterLineError] to its localized explanation. */
@StringRes
fun ipFilterLineErrorRes(reason: IpFilterLineError): Int = when (reason) {
    IpFilterLineError.LINE_TOO_LONG -> R.string.torrent_settings_ip_error_line_too_long
    IpFilterLineError.EMPTY_ADDRESS -> R.string.torrent_settings_ip_error_empty_address
    IpFilterLineError.INVALID_ADDRESS -> R.string.torrent_settings_ip_error_invalid_address
    IpFilterLineError.IPV6_UNSUPPORTED -> R.string.torrent_settings_ip_error_ipv6
    IpFilterLineError.INVALID_CIDR_PREFIX -> R.string.torrent_settings_ip_error_cidr
    IpFilterLineError.REVERSED_RANGE -> R.string.torrent_settings_ip_error_reversed
    IpFilterLineError.RULE_LIMIT_REACHED -> R.string.torrent_settings_ip_error_limit
}

/** Maps the frozen [TrackerSource] to its localized label. */
@StringRes
fun trackerSourceRes(source: TrackerSource): Int = when (source) {
    TrackerSource.TORRENT -> R.string.torrent_settings_tracker_source_torrent
    TrackerSource.USER -> R.string.torrent_settings_tracker_source_user
    TrackerSource.DEFAULT_LIST -> R.string.torrent_settings_tracker_source_default
    TrackerSource.FETCHED -> R.string.torrent_settings_tracker_source_fetched
}

/** Maps the frozen [TorrentError] of a tracker-list fetch to its localized message. */
@StringRes
fun fetchErrorRes(error: TorrentError): Int = when (error.code) {
    TorrentErrorCode.INVALID_TRACKER_URL -> R.string.torrent_settings_trackers_fetch_invalid_url
    else -> R.string.torrent_settings_trackers_fetch_failed
}

/** Maps this screen's settings-level [TorrentSettingsError] values to localized messages. */
@StringRes
fun torrentSettingsErrorRes(error: TorrentSettingsError): Int = when (error) {
    TorrentSettingsError.TRACKER_TIER_OUT_OF_RANGE -> R.string.torrent_settings_tracker_tier_invalid
    TorrentSettingsError.TRACKER_LIMIT_REACHED -> R.string.torrent_settings_tracker_error_limit
    TorrentSettingsError.TRACKER_TEXT_TOO_LARGE -> R.string.torrent_settings_trackers_import_too_large
    TorrentSettingsError.IP_FILTER_TEXT_BLANK -> R.string.torrent_settings_ip_filter_error_blank
    TorrentSettingsError.IP_FILTER_TEXT_TOO_LARGE -> R.string.torrent_settings_ip_filter_error_too_large
    TorrentSettingsError.IP_FILTER_NO_VALID_RULES -> R.string.torrent_settings_ip_filter_error_no_rules
    TorrentSettingsError.MOVE_DESTINATION_BLANK -> R.string.torrent_settings_move_error_blank
    TorrentSettingsError.MOVE_DESTINATION_TOO_LONG -> R.string.torrent_settings_move_error_too_long
    TorrentSettingsError.MOVE_DESTINATION_INVALID -> R.string.torrent_settings_move_error_invalid
    TorrentSettingsError.MOVE_DESTINATION_TRAVERSAL -> R.string.torrent_settings_move_error_traversal
    TorrentSettingsError.MOVE_DESTINATION_NOT_ABSOLUTE -> R.string.torrent_settings_move_error_not_absolute
    TorrentSettingsError.MOVE_DESTINATION_UNSUPPORTED_SCHEME -> R.string.torrent_settings_move_error_scheme
    TorrentSettingsError.MOVE_DESTINATION_CREDENTIALS -> R.string.torrent_settings_move_error_credentials
    TorrentSettingsError.DEFAULT_TRACKERS_UNAVAILABLE -> R.string.torrent_settings_trackers_defaults_unavailable
    TorrentSettingsError.SETTINGS_LOAD_FAILED -> R.string.torrent_settings_load_failed
    TorrentSettingsError.SETTINGS_SAVE_FAILED -> R.string.torrent_settings_save_failed
}
