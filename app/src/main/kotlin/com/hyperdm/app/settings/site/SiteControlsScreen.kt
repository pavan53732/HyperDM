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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Minimum touch target for every interactive row and button. */
private val TouchTarget = 48.dp

/**
 * Browser settings → Site protection.
 *
 * Lists sites with saved overrides (network filtering, cosmetic rules, overlay
 * neutralization), the active temporary relaxation with Undo, and saved popup exceptions
 * with Revoke. All copy is user-facing and every row is at least 48 dp tall, so the screen
 * stays usable at 360 dp and with large font scales.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SiteControlsScreen(
    model: SiteControlsModel,
    onToggleNetworkFiltering: (String, Boolean) -> Unit,
    onToggleCosmeticRules: (String, Boolean) -> Unit,
    onToggleOverlayNeutralization: (String, Boolean) -> Unit,
    onUndoRelaxation: () -> Unit,
    onRevokeException: (String, String) -> Unit,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text("Site protection") },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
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
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            model.relaxation?.let { relaxation ->
                item(key = "relaxation") {
                    RelaxationCard(relaxation = relaxation, onUndo = onUndoRelaxation)
                }
            }

            item(key = "overrides-header") {
                SectionHeader(
                    title = "Site overrides",
                    subtitle = "Protection settings saved for individual sites.",
                )
            }
            if (model.overrides.isEmpty()) {
                item(key = "overrides-empty") {
                    EmptyCard("No site overrides yet. Change a site's protection settings and it will appear here.")
                }
            } else {
                items(model.overrides, key = { "site-${it.siteKey}" }) { row ->
                    SiteOverrideCard(
                        row = row,
                        onToggleNetworkFiltering = onToggleNetworkFiltering,
                        onToggleCosmeticRules = onToggleCosmeticRules,
                        onToggleOverlayNeutralization = onToggleOverlayNeutralization,
                    )
                }
            }

            item(key = "exceptions-header") {
                SectionHeader(
                    title = "Popup exceptions",
                    subtitle = "Saved exceptions apply until revoked. One-time approvals from the protection panel are not saved.",
                )
            }
            if (model.exceptions.isEmpty()) {
                item(key = "exceptions-empty") {
                    EmptyCard("No saved popup exceptions.")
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
        onUndoRelaxation = viewModel::undoRelaxation,
        onRevokeException = viewModel::revokeException,
        onBack = onBack,
        modifier = modifier,
    )
}

@Composable
private fun RelaxationCard(relaxation: RelaxationRow, onUndo: () -> Unit) {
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
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Relaxed for ${relaxation.siteLabel}",
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = relaxation.remainingLabel,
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
                    .semantics {
                        contentDescription = "Undo relaxation for ${relaxation.siteLabel}"
                    },
            ) {
                Text("Undo")
            }
        }
    }
}

@Composable
private fun SiteOverrideCard(
    row: SiteOverrideRow,
    onToggleNetworkFiltering: (String, Boolean) -> Unit,
    onToggleCosmeticRules: (String, Boolean) -> Unit,
    onToggleOverlayNeutralization: (String, Boolean) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(vertical = 8.dp)) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = row.siteLabel,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = row.levelLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = row.toggleSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ToggleRow(
                label = "Network filtering",
                checked = row.networkFilteringEnabled,
                onCheckedChange = { onToggleNetworkFiltering(row.siteKey, it) },
            )
            ToggleRow(
                label = "Cosmetic rules",
                checked = row.cosmeticRulesEnabled,
                onCheckedChange = { onToggleCosmeticRules(row.siteKey, it) },
            )
            ToggleRow(
                label = "Overlay neutralization",
                checked = row.overlayNeutralizationEnabled,
                onCheckedChange = { onToggleOverlayNeutralization(row.siteKey, it) },
            )
        }
    }
}

/**
 * One 48 dp toggle row. The row owns the toggle action with [Role.Switch]; the trailing
 * Switch is visual only so the whole row stays one accessible target.
 */
@Composable
private fun ToggleRow(
    label: String,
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
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun ExceptionRowCard(row: ExceptionRow, onRevoke: (String, String) -> Unit) {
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
            Text(
                text = row.label,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(
                onClick = { onRevoke(row.sourceSite, row.destinationOrigin) },
                modifier = Modifier
                    .heightIn(min = TouchTarget)
                    .semantics {
                        contentDescription =
                            "Revoke popup exception for ${row.destinationLabel} from ${row.sourceLabel}"
                    },
            ) {
                Text("Revoke")
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, subtitle: String) {
    Column(
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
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
