package com.hyperdm.app.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Launch
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
import com.hyperdm.app.ui.UiText
import com.hyperdm.app.ui.resolve
import com.hyperdm.browser.protection.ApprovalTimeoutPolicy
import com.hyperdm.browser.protection.BlockEvent
import com.hyperdm.browser.protection.BlockReason
import com.hyperdm.browser.protection.ProtectionLevel
import com.hyperdm.browser.protection.TabProtectionState
import kotlinx.coroutines.delay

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
    val levelLabel: UiText,
    val blockedCount: Int,
    val pendingCount: Int,
    val relaxation: RelaxationUi?,
    val events: List<UiText>,
    val eventDetails: List<ProtectionEventUi> = emptyList(),
)

/**
 * Structured form of one recent block, used by the timeline rows. [reason] selects
 * the icon and short label, [host] is already reduced to a host, and [atEpochMs]
 * lets the UI render a relative time. It carries the same redaction guarantees as
 * the display strings in [ProtectionPanelModel.events].
 */
data class ProtectionEventUi(
    val reason: BlockReason,
    val host: String,
    val atEpochMs: Long,
)

/** Display-ready temporary relaxation row with its remaining lifetime. */
data class RelaxationUi(
    val siteLabel: String?,
    val remainingLabel: UiText,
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
        ProtectionLevel.STANDARD -> UiText.of(R.string.protection_level_standard)
        ProtectionLevel.RELAXED -> UiText.of(R.string.protection_level_relaxed)
    }
    val relaxation = state.relaxation?.let { record ->
        RelaxationUi(
            siteLabel = hostOnly(record.site.value),
            remainingLabel = remainingLabel(record.expiresAtEpochMs, nowMs),
            canUndo = true,
        )
    }
    val recent = state.recentBlocks
        .sortedByDescending { it.atEpochMs }
        .take(ApprovalTimeoutPolicy.MAX_RECENT_BLOCKS)
    return ProtectionPanelModel(
        levelLabel = levelLabel,
        blockedCount = state.recentBlocks.size,
        pendingCount = state.pendingApprovals.size,
        relaxation = relaxation,
        events = recent.map(::describeBlock),
        eventDetails = recent.map { event ->
            ProtectionEventUi(
                reason = event.reason,
                host = hostOnly(event.destinationHost).orEmpty(),
                atEpochMs = event.atEpochMs,
            )
        },
    )
}

private fun remainingLabel(expiresAtEpochMs: Long, nowMs: Long): UiText {
    if (expiresAtEpochMs <= 0L) return UiText.of(R.string.protection_until_leave)
    val remainingMs = expiresAtEpochMs - nowMs
    if (remainingMs <= 0L) return UiText.of(R.string.protection_expired)
    // Round up so an active record never displays "0m 0s".
    val totalSeconds = (remainingMs + 999L) / 1000L
    return UiText.of(
        R.string.protection_expires_in,
        totalSeconds / 60,
        totalSeconds % 60,
    )
}

private fun describeBlock(event: BlockEvent): UiText {
    val host = hostText(event.destinationHost)
    return when (event.reason) {
        BlockReason.AD_RULE, BlockReason.FILTER_RULE -> UiText.of(R.string.protection_blocked_ad_on, host)
        BlockReason.UNWANTED_NAVIGATION, BlockReason.NETWORK_REQUEST ->
            UiText.of(R.string.protection_blocked_navigation_on, host)
        BlockReason.UNSOLICITED_POPUP -> UiText.of(R.string.protection_popup_blocked_on, host)
        BlockReason.EXTERNAL_APP_LAUNCH -> UiText.of(R.string.protection_app_launch_blocked_on, host)
        BlockReason.DRIVE_BY_DOWNLOAD -> UiText.of(R.string.protection_download_blocked_on, host)
    }
}

/** A displayable host, or the localized "unknown site" placeholder. */
private fun hostText(raw: String): Any =
    hostOnly(raw) ?: UiText.of(R.string.protection_unknown_site)

/**
 * Reduces an arbitrary destination string to its host: drops the scheme,
 * credentials, port, path, query, and fragment. The protection state already
 * stores hosts, so this is a defensive guarantee that the panel never renders a
 * full URL or credential material.
 */
private fun hostOnly(raw: String): String? {
    var value = raw.trim()
    if (value.isEmpty()) return null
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
    return value.ifBlank { null }
}

// ----------------------------------------------------------------------- composables

/** Longest the recent-block list may grow before it scrolls instead of the panel. */
private val EventListMaxHeight = 320.dp

/** How often relative timestamps refresh while the panel is on screen. */
private const val RelativeTimeRefreshMs = 15_000L

/** Short label for a timeline row; mirrors the prefix of [describeBlock]. */
private fun eventLabel(reason: BlockReason): UiText = when (reason) {
    BlockReason.AD_RULE, BlockReason.FILTER_RULE -> UiText.of(R.string.protection_event_ad)
    BlockReason.UNWANTED_NAVIGATION, BlockReason.NETWORK_REQUEST ->
        UiText.of(R.string.protection_event_navigation)
    BlockReason.UNSOLICITED_POPUP -> UiText.of(R.string.protection_event_popup)
    BlockReason.EXTERNAL_APP_LAUNCH -> UiText.of(R.string.protection_event_app_launch)
    BlockReason.DRIVE_BY_DOWNLOAD -> UiText.of(R.string.protection_event_download)
}

/** Icon for a timeline row, matching [eventLabel]. */
private fun eventIcon(reason: BlockReason): ImageVector = when (reason) {
    BlockReason.AD_RULE, BlockReason.FILTER_RULE -> Icons.Default.Block
    BlockReason.UNWANTED_NAVIGATION, BlockReason.NETWORK_REQUEST -> Icons.Default.SwapHoriz
    BlockReason.UNSOLICITED_POPUP -> Icons.Default.OpenInNew
    BlockReason.EXTERNAL_APP_LAUNCH -> Icons.Default.Launch
    BlockReason.DRIVE_BY_DOWNLOAD -> Icons.Default.Download
}

/**
 * Compact relative time ("just now", "12s ago", "3m ago"), or null when the event
 * has no usable timestamp. Kept pure so the model and UI agree on formatting.
 */
private fun relativeTimeLabel(atEpochMs: Long, nowMs: Long): UiText? {
    if (atEpochMs <= 0L) return null
    val seconds = ((nowMs - atEpochMs) / 1000L).coerceAtLeast(0L)
    return when {
        seconds < 5L -> UiText.of(R.string.protection_just_now)
        seconds < 60L -> UiText.of(R.string.protection_seconds_ago, seconds)
        seconds < 3600L -> UiText.of(R.string.protection_minutes_ago, seconds / 60L)
        else -> UiText.of(R.string.protection_hours_ago, seconds / 3600L)
    }
}

/** Rounded level pill: tertiary while relaxed, primary while standard. */
@Composable
private fun LevelPill(model: ProtectionPanelModel) {
    val relaxed = model.relaxation != null
    val container = if (relaxed) {
        MaterialTheme.colorScheme.tertiaryContainer
    } else {
        MaterialTheme.colorScheme.primaryContainer
    }
    val content = if (relaxed) {
        MaterialTheme.colorScheme.onTertiaryContainer
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer
    }
    Surface(color = container, contentColor = content, shape = CircleShape) {
        Text(
            text = model.levelLabel.resolve(),
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

/** One timeline row: reason icon, short label with host, and a relative time. */
@Composable
private fun EventRow(event: ProtectionEventUi, nowMs: Long) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Surface(
            modifier = Modifier.size(28.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = eventIcon(event.reason),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = eventLabel(event.reason).resolve(),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = event.host.ifBlank { stringResource(R.string.protection_unknown_site) },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        relativeTimeLabel(event.atEpochMs, nowMs)?.let { time ->
            Spacer(Modifier.width(8.dp))
            Text(
                text = time.resolve(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/**
 * Protection panel card: a shield header with a level pill and counts, the active
 * relaxation card with countdown and Undo, a bounded timeline of recent blocks, and
 * a Relax/Standard action at the bottom.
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
    pendingPopupOrigin: String? = null,
    onAllowPopup: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val standardState = stringResource(R.string.protection_standard_state)
    val relaxedState = stringResource(R.string.protection_relaxed_state)
    val paneTitleText = stringResource(R.string.browser_fix_protection_pane_title)
    if (model.eventDetails.isNotEmpty()) {
        LaunchedEffect(model.eventDetails) {
            while (true) {
                nowMs = System.currentTimeMillis()
                delay(RelativeTimeRefreshMs)
            }
        }
    }

    Surface(
        modifier = modifier
            .padding(horizontal = 8.dp)
            .fillMaxWidth()
            // Pane semantics: assistive technology announces this card as its own pane,
            // so the browser page behind the overlay is treated as a separate surface.
            .semantics { paneTitle = paneTitleText },
        shape = MaterialTheme.shapes.large,
        tonalElevation = 3.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Shield,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.protection_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.protection_close_panel),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LevelPill(model)
                Text(
                    text = stringResource(
                        R.string.protection_blocked_awaiting,
                        model.blockedCount,
                        model.pendingCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            model.relaxation?.let { relaxation ->
                val siteLabel = relaxation.siteLabel ?: stringResource(R.string.protection_unknown_site)
                val undoDescription =
                    stringResource(R.string.protection_undo_relaxation, siteLabel)
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.LockOpen,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                            Text(
                                text = stringResource(R.string.protection_relaxed_for, siteLabel),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = relaxation.remainingLabel.resolve(),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(
                            onClick = onUndo,
                            enabled = relaxation.canUndo,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = undoDescription },
                        ) {
                            Text(stringResource(R.string.protection_undo))
                        }
                    }
                }
            }
            HorizontalDivider()
            pendingPopupOrigin?.let { origin ->
                // A saved exception is exact (source site -> destination origin) and is
                // consulted before an unsolicited popup is blocked.
                val host = hostOnly(origin) ?: stringResource(R.string.protection_unknown_site)
                TextButton(
                    onClick = onAllowPopup,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.protection_allow_popups_to, host))
                }
            }
            Text(
                stringResource(R.string.protection_recently_blocked),
                style = MaterialTheme.typography.labelMedium,
            )
            when {
                model.eventDetails.isNotEmpty() -> Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = EventListMaxHeight)
                        .verticalScroll(rememberScrollState()),
                ) {
                    model.eventDetails.forEach { event -> EventRow(event, nowMs) }
                }

                model.events.isNotEmpty() -> Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = EventListMaxHeight)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    model.events.forEach { event ->
                        Text(
                            text = event.resolve(),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                else -> Text(
                    text = stringResource(R.string.protection_no_blocks),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val relaxation = model.relaxation
            if (relaxation == null) {
                Button(
                    onClick = onRelax,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .semantics { stateDescription = standardState },
                ) {
                    Icon(
                        imageVector = Icons.Default.LockOpen,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.protection_relax))
                }
            } else {
                Button(
                    onClick = onUndo,
                    enabled = relaxation.canUndo,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .semantics { stateDescription = relaxedState },
                ) {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.protection_standard))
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
    val siteLabel = relaxation.siteLabel ?: stringResource(R.string.protection_unknown_site)
    val undoDescription = stringResource(R.string.protection_undo_relaxation, siteLabel)
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = MaterialTheme.shapes.medium,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.LockOpen,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                Text(
                    text = stringResource(R.string.protection_relaxed_for_site, siteLabel),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = relaxation.remainingLabel.resolve(),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(
                onClick = onUndo,
                enabled = relaxation.canUndo,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = undoDescription },
            ) {
                Text(stringResource(R.string.protection_undo))
            }
        }
    }
}
