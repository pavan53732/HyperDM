package com.hyperdm.app.downloads

import android.net.Uri
import android.os.StatFs
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperdm.app.R
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.app.ui.theme.data
import com.hyperdm.downloads.DownloadFileTypes
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadMetrics
import com.hyperdm.downloads.DownloadState
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Row height from docs/UI_BRAND_1DM.md §3. */
private val RowHeight = 64.dp

/**
 * Download properties sheet (2.9.11): host, size, known file type, storage, Wi-Fi-only info,
 * average speed, active time, and SHA-256 with copy and clipboard comparison. Never shows the
 * raw link.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DownloadPropertiesSheet(
    job: DownloadJob,
    destinationLabel: String,
    wifiOnly: Boolean,
    hashState: FileHashState?,
    onLoadHash: () -> Unit,
    onDismiss: () -> Unit,
) {
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    val context = LocalContext.current
    val now = remember(job.updatedAt) { System.currentTimeMillis() }
    var compareResult by remember(job.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(job.id, job.publishedUri) {
        if (job.publishedUri != null) onLoadHash()
    }
    val hash = hashState?.hex
    val hashLoading = hashState?.loading == true ||
        (job.publishedUri != null && hash == null && hashState?.failed != true)
    val activeMs = if (job.activeTimeMs > 0L) {
        job.activeTimeMs
    } else {
        DownloadMetrics.activeMillis(job, now)
    }
    val avgBps = if (activeMs > 0L && job.downloadedBytes > 0L) {
        job.downloadedBytes * 1_000L / activeMs
    } else {
        DownloadMetrics.averageBytesPerSecond(job, now)
    }
    val activeText = formatEta(activeMs / 1000)
    val avgText = avgBps?.let { stringResource(R.string.downloads_speed, bytes(it)) } ?: ""
    val knownType = DownloadFileTypes.describe(job.fileName)
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                stringResource(R.string.downloads_properties_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            PropertyRow(stringResource(R.string.downloads_properties_name), job.fileName)
            PropertyRow(stringResource(R.string.downloads_properties_host), job.hostLabel)
            PropertyRow(
                stringResource(R.string.downloads_properties_state),
                stringResource(job.state.labelRes()),
            )
            PropertyRow(stringResource(R.string.downloads_properties_size), job.sizeLabel())
            PropertyRow(
                stringResource(R.string.downloads_properties_type),
                knownType ?: job.fileName.substringAfterLast('.', "").uppercase(Locale.ROOT),
            )
            PropertyRow(stringResource(R.string.downloads_properties_destination), destinationLabel)
            PropertyRow(
                stringResource(R.string.downloads_properties_wifi_only),
                stringResource(
                    if (wifiOnly) R.string.downloads_properties_wifi_only_on
                    else R.string.downloads_properties_wifi_only_off,
                ),
            )
            PropertyRow(stringResource(R.string.downloads_properties_avg_speed), avgText)
            PropertyRow(stringResource(R.string.downloads_properties_active_time), activeText)
            job.referrer?.let { referrer ->
                PropertyRow(
                    stringResource(R.string.downloads_properties_referrer),
                    com.hyperdm.core.network.UrlRedaction.hostLabel(referrer),
                )
            }
            PropertyRow(
                stringResource(R.string.downloads_properties_sha256),
                when {
                    hashLoading -> stringResource(R.string.downloads_properties_hash_computing)
                    hash != null -> hash
                    else -> stringResource(R.string.downloads_properties_hash_unavailable)
                },
            )
            if (hash != null) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = {
                            val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(
                                android.content.ClipData.newPlainText("sha256", hash),
                            )
                            Toast.makeText(context, R.string.downloads_properties_hash_copied, Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.downloads_properties_hash_copy)) }
                    TextButton(
                        onClick = {
                            val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                            val pasted = clipboard?.primaryClip
                                ?.takeIf { it.itemCount > 0 }
                                ?.getItemAt(0)
                                ?.coerceToText(context)
                                ?.toString()
                                ?.trim()
                                .orEmpty()
                            compareResult = when {
                                pasted.isEmpty() -> context.getString(R.string.downloads_properties_hash_clipboard_empty)
                                hash.equals(pasted.removePrefix("SHA-256:").trim(), ignoreCase = true) ->
                                    context.getString(R.string.downloads_properties_hash_match)
                                else -> context.getString(R.string.downloads_properties_hash_mismatch)
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.downloads_properties_hash_compare)) }
                }
                compareResult?.let { result ->
                    Text(
                        result,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            PropertyRow(
                stringResource(R.string.downloads_properties_created),
                format.format(Date(job.createdAt)),
            )
            PropertyRow(
                stringResource(R.string.downloads_properties_updated),
                format.format(Date(job.updatedAt)),
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.downloads_properties_done)) }
        }
    }
}

@Composable
private fun PropertyRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            value.ifBlank { "—" },
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1.4f),
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Home toolbar actions
// ---------------------------------------------------------------------------------------------

/** 48 dp touch target with a 24 dp glyph, tinted white against the solid purple toolbar. */
@Composable
internal fun HomeToolbarIcon(icon: ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
        Icon(
            icon,
            contentDescription = label,
            modifier = Modifier.size(24.dp),
            tint = HyperDMSemanticColors.onToolbar,
        )
    }
}

@Composable
internal fun OverflowItem(label: String, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label, style = MaterialTheme.typography.bodyMedium) },
        onClick = onClick,
    )
}

@Composable
private fun RowMenuItem(label: String, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label, style = MaterialTheme.typography.bodyMedium) },
        onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp),
    )
}

// ---------------------------------------------------------------------------------------------
// Status tabs, warning bar, speed dial
// ---------------------------------------------------------------------------------------------

/** 48dp counter tabs with a 2dp amber underline on the active one; no pill. */
@Composable
internal fun StatusTabRow(
    selectedFilter: DownloadFilter,
    counts: Map<DownloadFilter, Int>,
    onSelect: (DownloadFilter) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .horizontalScroll(rememberScrollState()),
    ) {
        DownloadFilter.entries.forEach { filter ->
            val active = filter == selectedFilter
            Box(
                Modifier
                    .fillMaxHeight()
                    .clickable(role = Role.Tab, onClick = { onSelect(filter) })
                    .semantics { selected = active }
                    .padding(horizontal = 14.dp),
            ) {
                Text(
                    text = stringResource(
                        R.string.downloads_tab_counter,
                        stringResource(filter.labelRes).uppercase(),
                        counts[filter] ?: 0,
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (active) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    modifier = Modifier.align(Alignment.Center),
                )
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(
                            if (active) {
                                HyperDMSemanticColors.tabIndicator
                            } else {
                                Color.Transparent
                            }
                        ),
                )
            }
        }
    }
}

/** One-line tappable bar for a fixable destination problem, in place of a modal or toast. */
@Composable
internal fun DestinationWarningBar(text: String, onFix: () -> Unit, onDismiss: () -> Unit) {
    // The orange surface is light, so near-black content keeps readable contrast.
    val content = Color(0xFF231400)
    Surface(color = HyperDMSemanticColors.failure, contentColor = content) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = onFix)
                .padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Warning, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(Gutter))
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = stringResource(R.string.downloads_dismiss_warning),
                )
            }
        }
    }
}

/**
 * Main FAB with an expandable stack of action chips: add link and add from clipboard.
 * Both chips call real flows; no disabled placeholders are shown.
 */
@Composable
internal fun SpeedDial(
    expanded: Boolean,
    onToggle: () -> Unit,
    onAddLink: () -> Unit,
    onAddFromClipboard: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(Gutter),
    ) {
        if (expanded) {
            SpeedDialAction(
                icon = Icons.Filled.Link,
                label = stringResource(R.string.downloads_add_link),
                enabled = true,
                onClick = onAddLink,
            )
            SpeedDialAction(
                icon = Icons.Filled.ContentPaste,
                label = stringResource(R.string.downloads_add_from_clipboard),
                enabled = true,
                onClick = onAddFromClipboard,
            )
        }
        FloatingActionButton(onClick = onToggle) {
            Icon(
                if (expanded) Icons.Filled.Close else Icons.Filled.Add,
                contentDescription = if (expanded) {
                    stringResource(R.string.downloads_cancel)
                } else {
                    stringResource(R.string.downloads_speed_dial)
                },
            )
        }
    }
}

@Composable
private fun SpeedDialAction(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = if (enabled) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        contentColor = if (enabled) {
            MaterialTheme.colorScheme.onSurface
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
        },
        shadowElevation = 3.dp,
    ) {
        Row(
            Modifier.padding(start = 16.dp, end = 20.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Gutter),
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Download rows
// ---------------------------------------------------------------------------------------------

@Composable
internal fun JobRow(
    job: DownloadJob,
    rate: TransferRate?,
    selected: Boolean,
    selectionMode: Boolean,
    onSelect: () -> Unit,
    onLongPress: () -> Unit,
    onPause: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onDownloadNow: () -> Unit,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onAction: (JobMenuAction) -> Unit,
) {
    val fraction = job.progressFraction()
    val running = job.state == DownloadState.RUNNING || job.state == DownloadState.FINALIZING
    val fill = if (running) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else Color.Transparent
    val progressState = fraction?.let {
        stringResource(R.string.downloads_progress_state, (it * 100).toInt())
    }
    var menuOpen by remember { mutableStateOf(false) }
    Surface(
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        shape = MaterialTheme.shapes.small,
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (selectionMode) {
                    Modifier.semantics { this.selected = selected }
                } else {
                    Modifier
                },
            )
            .then(
                if (selectionMode) {
                    Modifier.combinedClickable(onClick = onSelect, onLongClick = onLongPress)
                } else {
                    Modifier.combinedClickable(onClick = {}, onLongClick = onLongPress)
                },
            ),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = RowHeight)
                .semantics {
                    if (progressState != null) stateDescription = progressState
                }
                // Progress is the row surface itself, not a separate bar.
                .drawBehind {
                    val value = fraction ?: return@drawBehind
                    if (value > 0f) {
                        drawRect(color = fill, size = Size(size.width * value, size.height))
                    }
                },
        ) {
            val visualState = when (job.state) {
                DownloadState.COMPLETED -> DownloadVisualState.COMPLETED
                DownloadState.FAILED, DownloadState.ACTION_REQUIRED, DownloadState.CANCELLED -> DownloadVisualState.FAILED
                DownloadState.PAUSED, DownloadState.HELD -> DownloadVisualState.PAUSED
                DownloadState.QUEUED, DownloadState.RUNNING, DownloadState.RETRY_PENDING, DownloadState.FINALIZING -> DownloadVisualState.ACTIVE
            }
            val thumbnail = rememberDownloadThumbnail(
                pathOrUri = job.publishedUri ?: job.tempPath,
                fileName = job.fileName,
                completed = job.state == DownloadState.COMPLETED,
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = RowHeight)
                    .padding(start = Gutter),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier.size(52.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    FileThumbnailTile(
                        thumbnail = thumbnail,
                        fileName = job.fileName,
                        tileSize = 42.dp,
                        cornerRadius = 12.dp,
                    )
                    AnimatedDownloadRing(
                        progress = fraction ?: 0f,
                        state = visualState,
                        diameter = 52.dp,
                        strokeWidth = 3.5.dp,
                    )
                }
                Spacer(Modifier.width(Gutter))
                Column(
                    Modifier
                        .weight(1f)
                        .padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = job.fileName,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    JobMetaLine(job = job, rate = rate)
                    if (fraction != null &&
                        (running || job.state == DownloadState.PAUSED)
                    ) {
                        SegmentMapBar(
                            progress = fraction,
                            active = running,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (selectionMode) {
                        Icon(
                            if (selected) Icons.Filled.Check else Icons.Filled.Add,
                            contentDescription = null,
                            modifier = Modifier
                                .size(24.dp)
                                .padding(end = Gutter),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                    when (job.state) {
                        DownloadState.COMPLETED -> {
                            JobAction(
                                Icons.AutoMirrored.Filled.OpenInNew,
                                stringResource(R.string.downloads_action_open),
                                onOpen,
                            )
                            JobAction(
                                Icons.Filled.Share,
                                stringResource(R.string.downloads_action_share),
                                onShare,
                            )
                        }
                        DownloadState.QUEUED,
                        DownloadState.RUNNING,
                        DownloadState.RETRY_PENDING,
                        DownloadState.HELD,
                        DownloadState.PAUSED,
                        DownloadState.FAILED,
                        DownloadState.ACTION_REQUIRED ->
                            DownloadPillActionButton(
                                state = visualState,
                                onPause = onPause,
                                onResume = if (job.state == DownloadState.HELD) onDownloadNow else onRetry,
                                onRetry = onRetry,
                            )
                        DownloadState.FINALIZING, DownloadState.CANCELLED -> Unit
                    }
                    if (job.state != DownloadState.COMPLETED && job.state != DownloadState.FINALIZING) {
                        JobAction(
                            Icons.Filled.Close,
                            stringResource(R.string.downloads_action_cancel),
                            onCancel,
                        )
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(48.dp)) {
                            Icon(
                                Icons.Filled.MoreVert,
                                contentDescription = stringResource(R.string.downloads_menu, job.fileName),
                            )
                        }
                        DropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                        ) {
                            RowMenuItem(stringResource(R.string.downloads_menu_move_up)) {
                                menuOpen = false
                                onAction(JobMenuAction.MOVE_UP)
                            }
                            RowMenuItem(stringResource(R.string.downloads_menu_move_down)) {
                                menuOpen = false
                                onAction(JobMenuAction.MOVE_DOWN)
                            }
                            if (job.state == DownloadState.PAUSED ||
                                job.state == DownloadState.HELD ||
                                job.state == DownloadState.FAILED ||
                                job.state == DownloadState.ACTION_REQUIRED
                            ) {
                                RowMenuItem(stringResource(R.string.downloads_menu_resume)) {
                                    menuOpen = false
                                    onAction(JobMenuAction.RESUME)
                                }
                            }
                            if (job.state != DownloadState.COMPLETED &&
                                job.state != DownloadState.FINALIZING &&
                                job.state != DownloadState.CANCELLED
                            ) {
                                RowMenuItem(stringResource(R.string.downloads_menu_refresh_link)) {
                                    menuOpen = false
                                    onAction(JobMenuAction.REFRESH)
                                }
                            }
                            if (job.state == DownloadState.FAILED &&
                                (job.url.contains(".m3u8") || job.url.contains(".mpd"))
                            ) {
                                RowMenuItem(stringResource(R.string.downloads_menu_force_merge)) {
                                    menuOpen = false
                                    onAction(JobMenuAction.FORCE_MERGE)
                                }
                            }
                            RowMenuItem(stringResource(R.string.downloads_menu_change_settings)) {
                                menuOpen = false
                                onAction(JobMenuAction.SETTINGS)
                            }
                            RowMenuItem(stringResource(R.string.downloads_menu_redownload)) {
                                menuOpen = false
                                onAction(JobMenuAction.REDOWNLOAD)
                            }
                            RowMenuItem(stringResource(R.string.downloads_menu_copy_link)) {
                                menuOpen = false
                                onAction(JobMenuAction.COPY_LINK)
                            }
                            RowMenuItem(stringResource(R.string.downloads_menu_remove)) {
                                menuOpen = false
                                onAction(JobMenuAction.REMOVE)
                            }
                            RowMenuItem(stringResource(R.string.downloads_menu_properties)) {
                                menuOpen = false
                                onAction(JobMenuAction.PROPERTIES)
                            }
                        }
                    }
                    }
                }
            }
        }
    }
}

/**
 * One 11sp meta line: status (sans) then size/percent and speed/ETA (the monospace data
 * voice). Fields sit about 5dp apart, and the line ellipsizes instead of wrapping.
 */
@Composable
private fun JobMetaLine(job: DownloadJob, rate: TransferRate?) {
    val failed = job.state.isFailed
    val status = job.errorReason?.takeIf { it.isNotBlank() }
        ?: stringResource(job.state.labelRes())
    val size = job.sizeLabel()
    val fraction = job.progressFraction()
    val percent = if (fraction != null) {
        stringResource(R.string.downloads_progress_percent, (fraction * 100).toInt())
    } else {
        null
    }
    val rateText: String? = if (rate == null) {
        null
    } else {
        val speed = stringResource(R.string.downloads_speed, bytes(rate.bytesPerSecond))
        val eta = rate.etaSeconds
        if (eta != null) stringResource(R.string.downloads_speed_eta, speed, formatEta(eta)) else speed
    }
    val mono = MaterialTheme.typography.data
    val monoStyle = SpanStyle(fontFamily = mono.fontFamily, letterSpacing = 0.sp)
    val text: AnnotatedString = buildAnnotatedString {
        withStyle(if (failed) SpanStyle(color = HyperDMSemanticColors.error) else SpanStyle()) {
            append(status)
        }
        if (size.isNotEmpty()) {
            append("  ")
            withStyle(monoStyle) { append(size) }
        }
        if (percent != null) {
            append(" ")
            withStyle(monoStyle) { append(percent) }
        }
        if (rateText != null) {
            append("  ")
            withStyle(monoStyle) { append(rateText) }
        }
    }
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, letterSpacing = 0.sp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun FileTypeIcon(fileName: String) {
    Box(
        Modifier
            .size(32.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            fileTypeIcon(fileName),
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun JobAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    // IconButton keeps Material's 48dp minimum touch target, as the spec requires.
    IconButton(onClick = onClick) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(22.dp))
    }
}

private fun DownloadJob.progressFraction(): Float? =
    if (totalBytes > 0) {
        (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
    } else {
        null
    }

@Composable
private fun DownloadJob.sizeLabel(): String = when {
    state == DownloadState.COMPLETED && totalBytes > 0 -> bytes(totalBytes)
    totalBytes > 0 -> stringResource(
        R.string.downloads_size_of_total,
        bytes(downloadedBytes),
        bytes(totalBytes),
    )
    downloadedBytes > 0 -> bytes(downloadedBytes)
    else -> ""
}

/** A header or a job in the single LazyColumn; [key] keeps both stable across updates. */
internal sealed interface DownloadRow {
    val key: String

    data class Section(val state: DownloadState, val count: Int) : DownloadRow {
        override val key: String get() = "section:${state.name}"
    }

    data class Job(val job: DownloadJob) : DownloadRow {
        override val key: String get() = "job:${job.id}"
    }
}

/** Active transfers first, finished ones last, so a running job is never buried. */
internal val sectionOrder: List<DownloadState> = listOf(
    DownloadState.RUNNING,
    DownloadState.FINALIZING,
    DownloadState.QUEUED,
    DownloadState.RETRY_PENDING,
    DownloadState.HELD,
    DownloadState.PAUSED,
    DownloadState.ACTION_REQUIRED,
    DownloadState.FAILED,
    DownloadState.COMPLETED,
    DownloadState.CANCELLED,
)

internal fun buildRows(jobs: List<DownloadJob>, grouped: Boolean): List<DownloadRow> {
    if (!grouped) return jobs.map(DownloadRow::Job)
    val byState = jobs.groupBy { it.state }
    return sectionOrder.flatMap { state ->
        val group = byState[state].orEmpty()
        if (group.isEmpty()) {
            emptyList()
        } else {
            listOf(DownloadRow.Section(state, group.size)) + group.map(DownloadRow::Job)
        }
    }
}

@Composable
internal fun SectionHeader(state: DownloadState, count: Int) {
    Text(
        text = stringResource(R.string.downloads_section_header, stringResource(state.labelRes()), count),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp),
    )
}

// ---------------------------------------------------------------------------------------------
// Destination, empty state
// ---------------------------------------------------------------------------------------------

@Composable
internal fun DestinationBar(label: String, onChange: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.downloads_storage_location),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(Gutter))
        Text(
            text = label,
            style = MaterialTheme.typography.data,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onChange, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.downloads_change))
        }
    }
}

/**
 * Empty list placeholder: an icon badge, a filter-aware title and the two actions a user
 * actually wants at that moment (add a link, or paste one from the clipboard).
 *
 * [onPasteFromClipboard] is optional so callers that only offer "add link" keep working.
 */
@Composable
internal fun EmptyState(
    filter: DownloadFilter,
    onAddLink: () -> Unit,
    onPasteFromClipboard: (() -> Unit)? = null,
) {
    val (icon, titleRes) = when (filter) {
        DownloadFilter.ALL -> Icons.Filled.Download to R.string.downloads_empty_all_title
        DownloadFilter.ACTIVE -> Icons.Filled.Schedule to R.string.downloads_empty_active_title
        DownloadFilter.DONE -> Icons.Filled.Check to R.string.downloads_empty_done_title
        DownloadFilter.FAILED -> Icons.Filled.ErrorOutline to R.string.downloads_empty_failed_title
    }
    Box(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            ),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                    modifier = Modifier.size(64.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            icon,
                            contentDescription = null,
                            modifier = Modifier.size(30.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Text(
                    text = stringResource(titleRes),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(R.string.downloads_empty_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Row(
                    Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(onClick = onAddLink) {
                        Icon(
                            Icons.Filled.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.downloads_empty_add_link))
                    }
                    if (onPasteFromClipboard != null) {
                        OutlinedButton(onClick = onPasteFromClipboard) {
                            Icon(
                                Icons.Filled.ContentPaste,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.downloads_empty_paste))
                        }
                    }
                }
            }
        }
    }
}


@Composable
internal fun rememberStorageSpace(destination: String?): Pair<Long, Long>? {
    val context = LocalContext.current
    return remember(destination) {
        // A SAF tree does not report free space through the platform API, so the app's own
        // volume stands in as a proxy: it is the same physical storage for the default
        // destination and for trees on primary storage (not for a removable card).
        val path = if (destination == null) {
            context.getExternalFilesDir(null) ?: context.filesDir
        } else {
            context.filesDir
        }
        runCatching {
            StatFs(path.absolutePath).let { it.availableBytes to it.totalBytes }
        }.getOrNull()
    }
}

// ---------------------------------------------------------------------------------------------
// Formatting helpers
// ---------------------------------------------------------------------------------------------

@Composable
internal fun bytes(value: Long): String = when {
    value >= 1_000_000_000 -> stringResource(R.string.downloads_size_gb, value / 1_000_000_000.0)
    value >= 1_000_000 -> stringResource(R.string.downloads_size_mb, value / 1_000_000.0)
    value >= 1_000 -> stringResource(R.string.downloads_size_kb, value / 1_000.0)
    else -> stringResource(R.string.downloads_size_bytes, value)
}

private fun formatEta(seconds: Long): String {
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val rest = seconds % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, rest)
    else "%d:%02d".format(minutes, rest)
}

private fun fileTypeIcon(fileName: String): ImageVector =
    when (fileName.substringAfterLast('.', "").lowercase()) {
        "mp4", "mkv", "webm", "avi", "mov", "m4v", "3gp" -> Icons.Filled.Movie
        "mp3", "m4a", "ogg", "wav", "flac", "aac", "opus" -> Icons.Filled.MusicNote
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic" -> Icons.Filled.Image
        "pdf" -> Icons.Filled.PictureAsPdf
        "zip", "rar", "7z", "tar", "gz" -> Icons.Filled.FolderZip
        "apk", "apks", "xapk" -> Icons.Filled.Android
        "srt", "vtt", "ass", "ssa" -> Icons.Filled.Subtitles
        "txt", "md", "json", "xml", "csv", "log" -> Icons.Filled.Description
        else -> Icons.AutoMirrored.Filled.InsertDriveFile
    }

private fun DownloadState.labelRes(): Int = when (this) {
    DownloadState.QUEUED -> R.string.downloads_state_queued
    DownloadState.HELD -> R.string.downloads_state_held
    DownloadState.RUNNING -> R.string.downloads_state_running
    DownloadState.PAUSED -> R.string.downloads_state_paused
    DownloadState.RETRY_PENDING -> R.string.downloads_state_retrying
    DownloadState.FINALIZING -> R.string.downloads_state_finishing
    DownloadState.COMPLETED -> R.string.downloads_state_completed
    DownloadState.FAILED -> R.string.downloads_state_failed
    DownloadState.ACTION_REQUIRED -> R.string.downloads_state_needs_action
    DownloadState.CANCELLED -> R.string.downloads_state_cancelled
}

/** Human-readable tail of a SAF tree URI (`content://…/tree/primary%3ADownload%2FHyperDM`). */
internal fun folderLabel(treeUri: String): String {
    val segment = Uri.parse(treeUri).lastPathSegment ?: return treeUri
    return Uri.decode(segment).substringAfter(':').ifBlank { treeUri }
}
