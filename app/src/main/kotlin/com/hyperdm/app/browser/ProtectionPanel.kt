package com.hyperdm.app.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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

/**
 * Protection panel card: level, counts, the active relaxation row with Undo, the
 * recent block list, and Relax/Standard actions.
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
        modifier = modifier.fillMaxWidth(),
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
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = "Close protection panel")
                }
            }
            Text(model.levelLabel, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = "${model.blockedCount} blocked · ${model.pendingCount} awaiting approval",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            model.relaxation?.let { relaxation ->
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "Relaxed for ${relaxation.siteLabel}",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = relaxation.remainingLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                            )
                        }
                        TextButton(onClick = onUndo, enabled = relaxation.canUndo) {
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
                model.events.forEach { event ->
                    Text(
                        text = event,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val relaxation = model.relaxation
                if (relaxation == null) {
                    Button(onClick = onRelax, modifier = Modifier.weight(1f)) {
                        Text("Relax")
                    }
                } else {
                    Button(
                        onClick = onUndo,
                        enabled = relaxation.canUndo,
                        modifier = Modifier.weight(1f),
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
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Protection relaxed for ${relaxation.siteLabel}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = relaxation.remainingLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
            TextButton(onClick = onUndo, enabled = relaxation.canUndo) {
                Text("Undo")
            }
        }
    }
}
