package com.hyperdm.app.settings.site

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.R
import com.hyperdm.app.ui.resolve
import com.hyperdm.app.ui.theme.HyperDMSemanticColors

/** Minimum touch target for every interactive row and button. */
private val TouchTarget = 48.dp

/**
 * Browser settings → Site protection.
 *
 * Three grouped sections: the active temporary relaxation with its countdown and Undo,
 * per-site overrides with their three protection toggles, and saved popup exceptions with
 * Revoke. Every section has an empty state, all copy is user-facing, and every interactive
 * row is at least 48 dp tall. Hosts are single-line with ellipsis and controls share the
 * remaining width, so the screen stays usable at 360 dp and with large font scales.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SiteControlsScreen(
    model: SiteControlsModel,
    onToggleNetworkFiltering: (String, Boolean) -> Unit,
    onToggleCosmeticRules: (String, Boolean) -> Unit,
    onToggleOverlayNeutralization: (String, Boolean) -> Unit,
    onSetProtectionLevel: (String, Boolean) -> Unit,
    onUndoRelaxation: () -> Unit,
    onRevokeException: (String, String) -> Unit,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.site_title)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = HyperDMSemanticColors.toolbar,
                    titleContentColor = HyperDMSemanticColors.onToolbar,
                    navigationIconContentColor = HyperDMSemanticColors.onToolbar,
                    actionIconContentColor = HyperDMSemanticColors.onToolbar,
                ),
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.site_back),
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(
                start = 10.dp,
                end = 10.dp,
                top = 5.dp,
                bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            item(key = "relaxation-header") {
                SectionHeader(
                    title = stringResource(R.string.site_relaxation_header),
                    subtitle = stringResource(R.string.site_relaxation_subtitle),
                )
            }
            item(key = "relaxation") {
                val relaxation = model.relaxation
                if (relaxation == null) {
                    EmptyCard(stringResource(R.string.site_no_relaxation))
                } else {
                    RelaxationCard(relaxation = relaxation, onUndo = onUndoRelaxation)
                }
            }

            item(key = "overrides-header") {
                SectionHeader(
                    title = if (model.overrides.isEmpty()) {
                        stringResource(R.string.site_overrides_header)
                    } else {
                        stringResource(R.string.site_overrides_header_count, model.overrideCount)
                    },
                    subtitle = stringResource(R.string.site_overrides_subtitle),
                )
            }
            if (model.overrides.isEmpty()) {
                item(key = "overrides-empty") {
                    EmptyCard(stringResource(R.string.site_no_overrides))
                }
            } else {
                items(model.overrides, key = { "site-${it.siteKey}" }) { row ->
                    SiteOverrideCard(
                        row = row,
                        onToggleNetworkFiltering = onToggleNetworkFiltering,
                        onToggleCosmeticRules = onToggleCosmeticRules,
                        onToggleOverlayNeutralization = onToggleOverlayNeutralization,
                        onSetProtectionLevel = onSetProtectionLevel,
                    )
                }
            }

            item(key = "exceptions-header") {
                SectionHeader(
                    title = if (model.exceptions.isEmpty()) {
                        stringResource(R.string.site_exceptions_header)
                    } else {
                        stringResource(R.string.site_exceptions_header_count, model.exceptionCount)
                    },
                    subtitle = stringResource(R.string.site_exceptions_subtitle),
                )
            }
            if (model.exceptions.isEmpty()) {
                item(key = "exceptions-empty") {
                    EmptyCard(stringResource(R.string.site_no_exceptions))
                }
            } else {
                items(
                    model.exceptions,
                    key = { "exception-${it.sourceSite}-${it.destinationOrigin}" },
                ) { row ->
                    ExceptionRowCard(row = row, onRevoke = onRevokeException)
                }
            }
        }
    }
}

/** Convenience overload that binds the screen to its [SiteControlsViewModel]. */
@Composable
fun SiteControlsScreen(
    viewModel: SiteControlsViewModel,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val model by viewModel.ui.collectAsStateWithLifecycle()
    SiteControlsScreen(
        model = model,
        onToggleNetworkFiltering = viewModel::setNetworkFiltering,
        onToggleCosmeticRules = viewModel::setCosmeticRules,
        onToggleOverlayNeutralization = viewModel::setOverlayNeutralization,
        onSetProtectionLevel = viewModel::setProtectionLevel,
        onUndoRelaxation = viewModel::undoRelaxation,
        onRevokeException = viewModel::revokeException,
        onBack = onBack,
        modifier = modifier,
    )
}

/** Active relaxation banner: site, live countdown, and a 48 dp Undo target. */
@Composable
private fun RelaxationCard(relaxation: RelaxationRow, onUndo: () -> Unit) {
    val siteLabel = relaxation.siteLabel.ifBlank {
        stringResource(R.string.site_unknown_site)
    }
    val undoDescription = stringResource(R.string.site_undo_relaxation, siteLabel)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.tertiaryContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.site_relaxed_for, siteLabel),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = relaxation.remainingLabel.resolve(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(
                onClick = onUndo,
                modifier = Modifier
                    .heightIn(min = TouchTarget)
                    .semantics { contentDescription = undoDescription },
            ) {
                Text(stringResource(R.string.site_undo))
            }
        }
    }
}

/** One site's saved overrides: host, summary, and the three protection toggles. */
@Composable
private fun SiteOverrideCard(
    row: SiteOverrideRow,
    onToggleNetworkFiltering: (String, Boolean) -> Unit,
    onToggleCosmeticRules: (String, Boolean) -> Unit,
    onToggleOverlayNeutralization: (String, Boolean) -> Unit,
    onSetProtectionLevel: (String, Boolean) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = row.siteLabel.ifBlank { stringResource(R.string.site_unknown_site) },
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${row.levelLabel.resolve()} · ${row.toggleSummary.resolve()}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (row.relaxed) {
                        MaterialTheme.colorScheme.tertiary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ToggleRow(
                label = stringResource(R.string.site_toggle_protection_level),
                description = stringResource(R.string.site_toggle_protection_level_description),
                checked = row.relaxed,
                onCheckedChange = { onSetProtectionLevel(row.siteKey, it) },
            )
            ToggleRow(
                label = stringResource(R.string.site_toggle_network_filtering),
                description = stringResource(R.string.site_toggle_network_filtering_description),
                checked = row.networkFilteringEnabled,
                onCheckedChange = { onToggleNetworkFiltering(row.siteKey, it) },
            )
            ToggleRow(
                label = stringResource(R.string.site_toggle_cosmetic_rules),
                description = stringResource(R.string.site_toggle_cosmetic_rules_description),
                checked = row.cosmeticRulesEnabled,
                onCheckedChange = { onToggleCosmeticRules(row.siteKey, it) },
            )
            ToggleRow(
                label = stringResource(R.string.site_toggle_overlay_neutralization),
                description = stringResource(R.string.site_toggle_overlay_neutralization_description),
                checked = row.overlayNeutralizationEnabled,
                onCheckedChange = { onToggleOverlayNeutralization(row.siteKey, it) },
            )
        }
    }
}

/**
 * One 48 dp toggle row with a one-line description. The row owns the toggle action with
 * [Role.Switch]; the trailing Switch is visual only so the whole row stays one
 * accessible target.
 */
@Composable
private fun ToggleRow(
    label: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = TouchTarget)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** One saved popup exception: destination origin, source site, and Revoke. */
@Composable
private fun ExceptionRowCard(row: ExceptionRow, onRevoke: (String, String) -> Unit) {
    val sourceLabel = row.sourceLabel.ifBlank { stringResource(R.string.site_unknown_site) }
    val destinationLabel = row.destinationLabel.ifBlank { stringResource(R.string.site_unknown_site) }
    val revokeDescription =
        stringResource(R.string.site_revoke_exception, destinationLabel, sourceLabel)
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = TouchTarget)
                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.site_popups_allowed),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = destinationLabel,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.site_from_source, sourceLabel),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(
                onClick = { onRevoke(row.sourceSite, row.destinationOrigin) },
                modifier = Modifier
                    .heightIn(min = TouchTarget)
                    .semantics { contentDescription = revokeDescription },
            ) {
                Text(stringResource(R.string.site_revoke))
            }
        }
    }
}

/** Section title with a short explanatory subtitle. */
@Composable
private fun SectionHeader(title: String, subtitle: String) {
    Column(
        modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Neutral placeholder shown when a section has no entries. */
@Composable
private fun EmptyCard(text: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(16.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
