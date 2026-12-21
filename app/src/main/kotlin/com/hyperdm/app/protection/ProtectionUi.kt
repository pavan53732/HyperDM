package com.hyperdm.app.protection

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
import com.hyperdm.app.ui.resolve
import com.hyperdm.browser.protection.ExplicitLinkNotice
import com.hyperdm.browser.protection.PendingApproval
import com.hyperdm.browser.protection.TabProtectionState
import kotlinx.coroutines.delay

// ------------------------------------------------------------------ one-time approval chip

/**
 * "Open anyway?" chip for the first eligible blocked request per activation.
 *
 * Shows the destination host and the requested disposition, and counts down over
 * the expiry computed by the state machine (8s base, or the accessible
 * recommended timeout on API 29+, or no expiry when accessibility is enabled on
 * API 26-28). Auto-dismisses at expiry.
 */
@Composable
fun ApprovalChip(
    approval: PendingApproval,
    onApprove: (PendingApproval) -> Unit,
    onDismiss: (PendingApproval) -> Unit,
    modifier: Modifier = Modifier,
) {
    val expiresAt = approval.expiresAtEpochMs
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    if (expiresAt != null) {
        LaunchedEffect(expiresAt) {
            while (true) {
                now = System.currentTimeMillis()
                delay(250)
            }
        }
        LaunchedEffect(expiresAt) {
            val wait = expiresAt - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            onDismiss(approval)
        }
    }
    val remaining = expiresAt?.let {
        val total = (it - approval.shownAtEpochMs).toFloat().coerceAtLeast(1f)
        ((it - now).toFloat() / total).coerceIn(0f, 1f)
    }
    val remainingLabel = stringResource(R.string.protection_open_anyway_title)

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        shadowElevation = 4.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                stringResource(R.string.protection_open_anyway_title),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "${approval.destinationHost} · ${approval.disposition.label().resolve()}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = { onApprove(approval) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.protection_open_anyway))
                }
                TextButton(
                    onClick = { onDismiss(approval) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.protection_not_now))
                }
            }
            if (remaining != null) {
                LinearProgressIndicator(
                    progress = { remaining },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .semantics {
                            contentDescription = remainingLabel
                            stateDescription = "${(remaining * 100).toInt()}%"
                        },
                )
            }
        }
    }
}

// ------------------------------------------------------ quiet explicit-link notice

/**
 * Quiet "Blocked by ad protection" notice with a one-time Proceed for the exact
 * HTTP(S) destination. Shown only for visible links the user deliberately
 * activated and matched by an ad rule.
 */
@Composable
fun QuietBlockedNotice(
    notice: ExplicitLinkNotice,
    onProceed: (ExplicitLinkNotice) -> Unit,
    onDismiss: (ExplicitLinkNotice) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.medium,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.protection_blocked_by_ad),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = notice.destinationHost,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(
                onClick = { onProceed(notice) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.protection_proceed))
            }
            IconButton(onClick = { onDismiss(notice) }) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = stringResource(R.string.protection_dismiss),
                )
            }
        }
    }
}

// ------------------------------------------------------ Protection relaxed indicator

/** "Protection relaxed" indicator shown while temporary relaxation is active. */
@Composable
fun ProtectionRelaxedIndicator(
    site: String?,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
                text = if (site != null) {
                    stringResource(R.string.protection_relaxed_for_site, site)
                } else {
                    stringResource(R.string.protection_relaxed)
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onUndo,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.protection_undo))
            }
        }
    }
}

// ------------------------------------------------------------------ protection panel

/**
 * Protection panel summary: current level, "Page broken?" / Undo controls, and
 * recent block reasons (bounded, newest first).
 */
@Composable
fun ProtectionPanel(
    state: TabProtectionState,
    onPageBroken: () -> Unit,
    onUndo: () -> Unit,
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
            Text(
                stringResource(R.string.protection_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            if (state.relaxed) {
                ProtectionRelaxedIndicator(state.relaxedSite?.value, onUndo)
            } else {
                TextButton(
                    onClick = onPageBroken,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.protection_page_broken))
                }
                Text(
                    text = stringResource(R.string.protection_temporarily_off),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            HorizontalDivider()
            if (state.recentBlocks.isEmpty()) {
                Text(
                    text = stringResource(R.string.protection_no_blocks),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    stringResource(R.string.protection_recently_blocked),
                    style = MaterialTheme.typography.labelMedium,
                )
                state.recentBlocks.take(8).forEach { block ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = block.reason.label().resolve(),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${block.destinationHost} · ${relativeTime(block.atEpochMs).resolve()}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
