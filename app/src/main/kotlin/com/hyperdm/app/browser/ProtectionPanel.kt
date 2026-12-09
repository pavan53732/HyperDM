package com.hyperdm.app.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyperdm.browser.protection.ApprovalTimeoutPolicy
import com.hyperdm.browser.protection.BlockEvent
import com.hyperdm.browser.protection.BlockReason
import com.hyperdm.browser.protection.ProtectionLevel
import com.hyperdm.browser.protection.TabProtectionState

// --------------------------------------------------------------------- pure model
//
// Everything in this section is plain Kotlin (no Compose types) so the JVM unit
// tests can exercise it directly. The composables below consume the model.

/**
 * Display-ready snapshot of one tab's protection panel.
 *
 * [events] are short, redacted descriptions (host only, newest first), never full
 * URLs. [relaxation] is null when the tab is not temporarily relaxed.
 */
data class ProtectionPanelModel(
    val levelLabel: String,
    val blockedCount: Int,
    val pendingCount: Int,
    val relaxation: RelaxationUi?,
    val events: List<String>,
)

/** Display-ready temporary relaxation row with its remaining lifetime. */
data class RelaxationUi(
    val siteLabel: String,
    val remainingLabel: String,
    val canUndo: Boolean,
)

/**
 * Builds the panel model for [state] at [nowMs].
 *
 * A relaxation record with a non-positive [com.hyperdm.browser.protection.RelaxationRecord.expiresAtEpochMs]
 * is treated as non-expiring ("until you leave the site"); otherwise the label
 * counts down and becomes "expired" at or past the expiry. Event hosts are
 * reduced to the host component, and only the newest
 * [ApprovalTimeoutPolicy.MAX_RECENT_BLOCKS] events are kept.
 */
fun panelModel(state: TabProtectionState, nowMs: Long): ProtectionPanelModel {
    val levelLabel = when (state.level) {
        ProtectionLevel.STANDARD -> "Standard protection"
        ProtectionLevel.RELAXED -> "Protection relaxed"
    }
    val relaxation = state.relaxation?.let { record ->
        RelaxationUi(
            siteLabel = hostOnly(record.site.value),
            remainingLabel = remainingLabel(record.expiresAtEpochMs, nowMs),
            canUndo = true,
        )
    }
    val events = state.recentBlocks
        .sortedByDescending { it.atEpochMs }
        .take(ApprovalTimeoutPolicy.MAX_RECENT_BLOCKS)
        .map(::describeBlock)
    return ProtectionPanelModel(
        levelLabel = levelLabel,
        blockedCount = state.recentBlocks.size,
        pendingCount = state.pendingApprovals.size,
        relaxation = relaxation,
        events = events,
    )
}

private fun remainingLabel(expiresAtEpochMs: Long, nowMs: Long): String {
    if (expiresAtEpochMs <= 0L) return "until you leave the site"
    val remainingMs = expiresAtEpochMs - nowMs
    if (remainingMs <= 0L) return "expired"
    // Round up so an active record never displays "0m 0s".
    val totalSeconds = (remainingMs + 999L) / 1000L
    return "expires in ${totalSeconds / 60}m ${totalSeconds % 60}s"
}

private fun describeBlock(event: BlockEvent): String {
    val host = hostOnly(event.destinationHost)
    return when (event.reason) {
        BlockReason.AD_RULE -> "Blocked ad on $host"
        BlockReason.UNWANTED_NAVIGATION -> "Blocked navigation on $host"
        BlockReason.UNSOLICITED_POPUP -> "Popup blocked on $host"
        BlockReason.EXTERNAL_APP_LAUNCH -> "App launch blocked on $host"
        BlockReason.DRIVE_BY_DOWNLOAD -> "Download blocked on $host"
    }
}

/**
 * Reduces an arbitrary destination string to its host: drops the scheme,
 * credentials, port, path, query, and fragment. The protection state already
 * stores hosts, so this is a defensive guarantee that the panel never renders a
 * full URL or credential material.
 */
private fun hostOnly(raw: String): String {
    var value = raw.trim()
    if (value.isEmpty()) return "unknown site"
    val scheme = value.indexOf("://")
    if (scheme >= 0) value = value.substring(scheme + 3)
    value = value.substringBefore('/').substringBefore('?').substringBefore('#')
    value = value.substringAfterLast('@')
    value = if (value.startsWith("[")) {
        val end = value.indexOf(']')
        if (end > 0) value.substring(0, end + 1) else value
    } else {
        value.substringBefore(':')
    }
    return value.ifBlank { "unknown site" }
}

// ----------------------------------------------------------------------- composables

/** Longest the recent-block list may grow before it scrolls instead of the panel. */
private val EventListMaxHeight = 320.dp

/**
 * Protection panel card: level, counts, the active relaxation row with Undo, the
 * recent block list, and Relax/Standard actions.
 *
 * The card fills the available width with a small horizontal margin. The event list
 * is bounded and scrolls, so a long block history cannot push the actions off-screen
 * on a 360 dp phone.
 */
@Composable
fun ProtectionPanel(
    model: ProtectionPanelModel,
    onUndo: () -> Unit,
    onRelax: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.padding(horizontal = 8.dp).fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        tonalElevation = 3.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Protection",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Close protection panel")
                }
            }
            Text(model.levelLabel, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = "${model.blockedCount} blocked · ${model.pendingCount} awaiting approval",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            model.relaxation?.let { relaxation ->
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "Relaxed for ${relaxation.siteLabel}",
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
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
                            enabled = relaxation.canUndo,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription = "Undo relaxation for ${relaxation.siteLabel}"
                                },
                        ) {
                            Text("Undo")
                        }
                    }
                }
            }
            HorizontalDivider()
            if (model.events.isEmpty()) {
                Text(
                    text = "No blocks yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text("Recently blocked", style = MaterialTheme.typography.labelMedium)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = EventListMaxHeight)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    model.events.forEach { event ->
                        Text(
                            text = event,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val relaxation = model.relaxation
                if (relaxation == null) {
                    Button(
                        onClick = onRelax,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .semantics { stateDescription = "Protection is currently standard" },
                    ) {
                        Text("Relax")
                    }
                } else {
                    Button(
                        onClick = onUndo,
                        enabled = relaxation.canUndo,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .semantics { stateDescription = "Protection is currently relaxed" },
                    ) {
                        Text("Standard")
                    }
                }
            }
        }
    }
}

/**
 * Compact "protection relaxed" bar shown while temporary relaxation is active.
 * Renders nothing when the model has no relaxation.
 *
 * The site label and countdown share the remaining width with ellipsis, leaving a
 * 48 dp Undo target, so the bar stays on one line at 360 dp.
 */
@Composable
fun ProtectionRelaxedBar(
    model: ProtectionPanelModel,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val relaxation = model.relaxation ?: return
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = MaterialTheme.shapes.medium,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                Text(
                    text = "Protection relaxed for ${relaxation.siteLabel}",
                    style = MaterialTheme.typography.bodyMedium,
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
                enabled = relaxation.canUndo,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .semantics {
                        contentDescription = "Undo relaxation for ${relaxation.siteLabel}"
                    },
            ) {
                Text("Undo")
            }
        }
    }
}
