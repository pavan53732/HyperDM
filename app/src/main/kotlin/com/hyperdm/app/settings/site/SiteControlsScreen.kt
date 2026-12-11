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
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "relaxation-header") {
                SectionHeader(
                    title = "Temporary relaxation",
                    subtitle = "Applies to this tab only, until it expires or you leave the site.",
                )
            }
            item(key = "relaxation") {
                val relaxation = model.relaxation
                if (relaxation == null) {
                    EmptyCard("No active relaxation. Protection is at its normal level for this site.")
                } else {
                    RelaxationCard(relaxation = relaxation, onUndo = onUndoRelaxation)
                }
            }

            item(key = "overrides-header") {
                SectionHeader(
                    title = if (model.overrides.isEmpty()) {
                        "Site overrides"
                    } else {
                        "Site overrides (${model.overrideCount})"
                    },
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
                    title = if (model.exceptions.isEmpty()) {
                        "Popup exceptions"
                    } else {
                        "Popup exceptions (${model.exceptionCount})"
                    },
                    subtitle = "Saved exceptions apply until revoked. One-time approvals from the protection panel are not saved.",
                )
            }
            if (model.exceptions.isEmpty()) {
                item(key = "exceptions-empty") {
                    EmptyCard("No saved popup exceptions. Popup approvals you choose to remember appear here.")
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

/** Active relaxation banner: site, live countdown, and a 48 dp Undo target. */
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
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Relaxed for ${relaxation.siteLabel}",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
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

/** One site's saved overrides: host, summary, and the three protection toggles. */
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
        Column {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = row.siteLabel,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${row.levelLabel} · ${row.toggleSummary}",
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
                label = "Network filtering",
                description = "Blocks ad and tracker requests on this site.",
                checked = row.networkFilteringEnabled,
                onCheckedChange = { onToggleNetworkFiltering(row.siteKey, it) },
            )
            ToggleRow(
                label = "Cosmetic rules",
                description = "Hides leftover ad banners and placeholders.",
                checked = row.cosmeticRulesEnabled,
                onCheckedChange = { onToggleCosmeticRules(row.siteKey, it) },
            )
            ToggleRow(
                label = "Overlay neutralization",
                description = "Defuses deceptive overlays and click traps.",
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
                    text = "Popups allowed",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = row.destinationLabel,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "From ${row.sourceLabel}",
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
