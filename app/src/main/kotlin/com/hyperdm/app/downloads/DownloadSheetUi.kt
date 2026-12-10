package com.hyperdm.app.downloads

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.datasource.DataSource
import com.hyperdm.core.network.UrlRedaction
import com.hyperdm.downloads.sheet.DownloadSheetModel
import com.hyperdm.downloads.sheet.DownloadSheetState
import com.hyperdm.downloads.sheet.LinkAction
import com.hyperdm.downloads.sheet.QualityOption
import com.hyperdm.downloads.sheet.SheetAvailability
import com.hyperdm.downloads.sheet.SheetSessionRequirement
import com.hyperdm.downloads.sheet.SheetSourceType
import com.hyperdm.downloads.sheet.VideoGroup

/**
 * Native download sheet UI. Reads the JVM-testable [DownloadSheetState] from the view model and
 * renders only redacted labels; full URLs appear only after an explicit Reveal action.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadSheetContent(
    state: DownloadSheetState,
    saveForLaterSupported: Boolean,
    revealed: Pair<String, String>?,
    onDismiss: () -> Unit,
    onSelectQuality: (videoId: String, qualityId: String) -> Unit,
    onDownloadNow: (videoId: String) -> Unit,
    onSaveForLater: (videoId: String) -> Unit,
    onReveal: (videoId: String, qualityId: String) -> Unit,
    onCopy: (videoId: String, qualityId: String) -> Unit,
    onHideReveal: () -> Unit,
    previewSource: PreviewSource? = null,
    previewDataSourceFactory: DataSource.Factory? = null,
    onPreviewShown: () -> Unit = {},
    onPreviewClosed: () -> Unit = {},
) {
    val model = remember { DownloadSheetModel() }
    var previewKey by remember { mutableStateOf<Pair<String, String>?>(null) }

    fun closePreview() {
        if (previewKey != null) {
            previewKey = null
            onPreviewClosed()
        }
    }

    // The preview lives only for the selected candidate: a quality change or a disappearing
    // group closes it, and the player is disposed with the composable.
    LaunchedEffect(previewKey, state.selectedQualities, state.videos) {
        val key = previewKey ?: return@LaunchedEffect
        val group = state.videos.firstOrNull { it.id == key.first }
        if (group == null ||
            group.qualities.isEmpty() ||
            model.selectedQuality(state, group).id != key.second
        ) {
            previewKey = null
            onPreviewClosed()
        }
    }

    val activePreviewQuality = previewKey?.let { (videoId, qualityId) ->
        state.videos.firstOrNull { it.id == videoId }?.qualities?.firstOrNull { it.id == qualityId }
    }
    val activePreviewSource = previewSource

    ModalBottomSheet(onDismissRequest = { closePreview(); onDismiss() }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Text(
                "Download (${state.confirmedVideoCount})",
                style = MaterialTheme.typography.titleLarge,
            )
            if (previewKey != null &&
                activePreviewQuality != null &&
                activePreviewSource != null &&
                activePreviewQuality.url == activePreviewSource.url
            ) {
                MediaPreview(
                    source = activePreviewSource,
                    dataSourceFactory = previewDataSourceFactory,
                    onClose = { closePreview() },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                )
            }
            if (state.videos.isEmpty() && state.possibleLinks.isEmpty()) {
                Text(
                    "No video detected yet. Press Play on the page.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            } else {
                LazyColumn(
                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.videos, key = { it.id }) { group ->
                        VideoGroupCard(
                            group = group,
                            model = model,
                            state = state,
                            saveForLaterSupported = saveForLaterSupported,
                            revealed = revealed,
                            onSelectQuality = onSelectQuality,
                            onDownloadNow = onDownloadNow,
                            onSaveForLater = onSaveForLater,
                            onReveal = onReveal,
                            onCopy = onCopy,
                            onHideReveal = onHideReveal,
                            previewSource = previewSource,
                            onPreview = { videoId, qualityId ->
                                previewKey = videoId to qualityId
                                onPreviewShown()
                            },
                        )
                    }
                    if (state.possibleLinks.isNotEmpty()) {
                        item(key = "possible-header") {
                            Text(
                                "Possible links",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                            )
                        }
                        items(state.possibleLinks, key = { "possible:" + it.id }) { group ->
                            PossibleLinkCard(group)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoGroupCard(
    group: VideoGroup,
    model: DownloadSheetModel,
    state: DownloadSheetState,
    saveForLaterSupported: Boolean,
    revealed: Pair<String, String>?,
    onSelectQuality: (String, String) -> Unit,
    onDownloadNow: (String) -> Unit,
    onSaveForLater: (String) -> Unit,
    onReveal: (String, String) -> Unit,
    onCopy: (String, String) -> Unit,
    onHideReveal: () -> Unit,
    previewSource: PreviewSource?,
    onPreview: (videoId: String, qualityId: String) -> Unit,
) {
    val selected = model.selectedQuality(state, group)
    val availability = group.availability
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = group.displayName ?: group.hostLabel,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = groupSubtitle(group),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            unavailableStatus(group)?.let { status ->
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            if (group.sessionRequirement == SheetSessionRequirement.REQUIRED &&
                availability == SheetAvailability.AVAILABLE
            ) {
                Text(
                    "Session required — the source may need the page open.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }

            group.tracks.takeIf { it.isNotEmpty() }?.let { tracks ->
                Text(
                    "Links",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(top = 10.dp),
                )
                tracks.forEach { track ->
                    Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
                        Text(
                            track.label ?: track.kind,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            UrlRedaction.hostLabel(track.url),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            if (group.qualities.size > 1) {
                Text(
                    "Quality",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
                )
                group.qualities.forEach { quality ->
                    QualityRow(
                        quality = quality,
                        selected = quality.id == selected.id,
                        onClick = { onSelectQuality(group.id, quality.id) },
                    )
                }
            }

            val actions = model.actionsFor(state, group.id, selected.id, saveForLaterSupported)
            if (actions.isNotEmpty() && availability == SheetAvailability.AVAILABLE) {
                QualityActionsRow(
                    actions = actions,
                    onDownloadNow = onDownloadNow,
                    onSaveForLater = onSaveForLater,
                    onReveal = onReveal,
                    onCopy = onCopy,
                )
            }

            // Preview is offered only for the candidate the caller supplied a source for, and
            // only when its URL is reusable. Non-reusable sources show a status and never
            // issue a request.
            if (previewSource != null &&
                availability == SheetAvailability.AVAILABLE &&
                previewSource.url == selected.url
            ) {
                if (previewAllowed(
                        confirmed = true,
                        available = true,
                        reusable = previewSource.reusable,
                    )
                ) {
                    TextButton(
                        onClick = { onPreview(group.id, selected.id) },
                        modifier = Modifier.padding(top = 2.dp),
                    ) {
                        Text("Preview")
                    }
                } else {
                    Text(
                        "Preview unavailable",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }

            if (revealed == (group.id to selected.id)) {
                RevealedUrlBlock(url = selected.url, onHide = onHideReveal)
            }
        }
    }
}

@Composable
private fun QualityRow(
    quality: QualityOption,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.small,
        border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                quality.resolution ?: "Default quality",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Text(quality.label, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun QualityActionsRow(
    actions: List<LinkAction>,
    onDownloadNow: (String) -> Unit,
    onSaveForLater: (String) -> Unit,
    onReveal: (String, String) -> Unit,
    onCopy: (String, String) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        actions.forEach { action ->
            when (action) {
                is LinkAction.DownloadNow -> Button(onClick = { onDownloadNow(action.videoId) }) {
                    Text("Download now")
                }
                is LinkAction.SaveForLater -> TextButton(onClick = { onSaveForLater(action.videoId) }) {
                    Text("Save for later")
                }
                is LinkAction.RevealUrl -> TextButton(onClick = { onReveal(action.videoId, action.qualityId) }) {
                    Text("Reveal URL")
                }
                is LinkAction.CopyUrl -> TextButton(onClick = { onCopy(action.videoId, action.qualityId) }) {
                    Text("Copy link")
                }
            }
        }
    }
}

@Composable
private fun RevealedUrlBlock(url: String, onHide: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Text("Full media URL", style = MaterialTheme.typography.labelSmall)
        Text(
            url,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.fillMaxWidth(),
        )
        TextButton(onClick = onHide) { Text("Hide") }
    }
}

@Composable
private fun PossibleLinkCard(group: VideoGroup) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text(
                group.displayName ?: group.hostLabel,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "Possible link — not confirmed yet. Play the video or confirm it to download.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** Quiet "Video ready" shortcut shown once per document when a video becomes available. */
@Composable
fun VideoReadyBanner(onOpenSheet: () -> Unit, onDismiss: () -> Unit) {
    Surface(
        onClick = onOpenSheet,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Video ready — open downloads",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onDismiss) {
                Icon(Icons.Filled.Close, contentDescription = "Dismiss Video ready")
            }
        }
    }
}

private fun groupSubtitle(group: VideoGroup): String {
    val parts = mutableListOf(group.hostLabel)
    when (group.sourceType) {
        SheetSourceType.HLS -> parts += "HLS"
        SheetSourceType.DASH -> parts += "DASH"
        else -> {}
    }
    group.durationMs?.let { parts += formatDuration(it) }
    group.contentLength?.let { parts += formatSize(it) }
    return parts.joinToString(" · ")
}

private fun unavailableStatus(group: VideoGroup): String? = when (group.availability) {
    SheetAvailability.LIVE -> "Live or ongoing stream — download unavailable"
    SheetAvailability.DRM -> "DRM protected — download unavailable"
    SheetAvailability.UNSUPPORTED -> "Unsupported source — download unavailable"
    SheetAvailability.AVAILABLE -> null
}

private fun formatDuration(ms: Long): String {
    val totalSeconds = ms / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds)
    else "%d:%02d".format(minutes, seconds)
}

private fun formatSize(bytes: Long): String = when {
    bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1_000_000.0)
    bytes >= 1_000 -> "%.0f KB".format(bytes / 1_000.0)
    else -> "$bytes B"
}
