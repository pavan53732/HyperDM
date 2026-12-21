package com.hyperdm.app.downloads

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.datasource.DataSource
import com.hyperdm.app.R
import com.hyperdm.app.ui.UiText
import com.hyperdm.app.ui.theme.data
import com.hyperdm.app.ui.theme.dataLabel
import com.hyperdm.app.ui.resolve
import com.hyperdm.core.network.UrlRedaction
import com.hyperdm.downloads.sheet.DownloadSheetModel
import com.hyperdm.downloads.sheet.DownloadSheetState
import com.hyperdm.downloads.sheet.LinkAction
import com.hyperdm.downloads.sheet.QualityOption
import com.hyperdm.downloads.sheet.SheetAvailability
import com.hyperdm.downloads.sheet.SheetSessionRequirement
import com.hyperdm.downloads.sheet.SheetSourceType
import com.hyperdm.downloads.sheet.SheetTrack
import com.hyperdm.downloads.sheet.VideoGroup

/**
 * Native download sheet UI. Reads the JVM-testable [DownloadSheetState] from the view model and
 * renders only redacted labels; full URLs appear only after an explicit Reveal action.
 *
 * Layout: a titled header with the confirmed count, an optional preview player, then grouped
 * "Ready" and "Possible links" sections. Each confirmed group shows track chips, selectable
 * quality chips and one wrapping action row, so the sheet stays usable at 360 dp.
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
    batchSelectedIds: Set<String> = emptySet(),
    batchCap: Int = 20,
    onToggleBatch: (String) -> Unit = {},
    onConfirmBatch: () -> Unit = {},
    onClearBatch: () -> Unit = {},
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
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            SheetHeader(
                confirmedCount = state.confirmedVideoCount,
                possibleCount = state.possibleLinks.size,
                hasConfirmedGroups = state.videos.isNotEmpty(),
                onClose = { closePreview(); onDismiss() },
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
                EmptySheetState()
            } else {
                LazyColumn(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (state.videos.isNotEmpty()) {
                        item(key = "ready-header") {
                            SectionHeader(stringResource(R.string.sheet_ready_header), state.videos.size)
                        }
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
                    }
                    if (state.possibleLinks.isNotEmpty()) {
                        item(key = "possible-header") {
                            SectionHeader(
                                title = stringResource(R.string.sheet_possible_links),
                                count = state.possibleLinks.size,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                        item(key = "batch-bar") {
                            BatchBar(
                                selectedCount = batchSelectedIds.size,
                                cap = batchCap,
                                onConfirm = onConfirmBatch,
                                onClear = onClearBatch,
                            )
                        }
                        items(state.possibleLinks, key = { "possible:" + it.id }) { group ->
                            val selected = group.id in batchSelectedIds
                            PossibleLinkCard(
                                group = group,
                                selected = selected,
                                // At the cap an unchecked row is not tappable, so the limit is
                                // visible instead of a silent no-op.
                                selectable = selected || batchSelectedIds.size < batchCap,
                                onToggle = { onToggleBatch(group.id) },
                            )
                        }
                    }
                    item(key = "bottom-spacer") { Spacer(Modifier.height(8.dp)) }
                }
            }
        }
    }
}

@Composable
private fun SheetHeader(
    confirmedCount: Int,
    possibleCount: Int,
    hasConfirmedGroups: Boolean,
    onClose: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.sheet_title),
                    // Sheet title is 18sp in the 1DM layout grammar.
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp),
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.width(8.dp))
                CountPill(count = confirmedCount, label = stringResource(R.string.sheet_ready))
            }
            Text(
                text = headerSummary(confirmedCount, possibleCount, hasConfirmedGroups).resolve(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // 48 dp target: the default IconButton size, made explicit here.
        IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
            Icon(
                Icons.Filled.Close,
                contentDescription = stringResource(R.string.sheet_close),
            )
        }
    }
}

@Composable
private fun CountPill(count: Int, label: String) {
    val hasCount = count > 0
    Surface(
        color = if (hasCount) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = MaterialTheme.shapes.extraSmall,
    ) {
        Text(
            text = stringResource(R.string.sheet_count, count, label),
            style = MaterialTheme.typography.labelMedium,
            color = if (hasCount) MaterialTheme.colorScheme.onPrimaryContainer
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun SectionHeader(title: String, count: Int, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.width(8.dp))
        Text(
            count.toString(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun EmptySheetState() {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.Outlined.Inbox,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(48.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.sheet_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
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
    val selected = group.qualities.firstOrNull()?.let { model.selectedQuality(state, group) }
    val availability = group.availability
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            GroupHeader(group)

            unavailableStatus(group)?.let { status ->
                StatusNote(status.resolve(), isError = true)
            }
            if (group.sessionRequirement == SheetSessionRequirement.REQUIRED &&
                availability == SheetAvailability.AVAILABLE
            ) {
                StatusNote(
                    stringResource(R.string.sheet_session_required),
                    isError = false,
                )
            }

            if (group.tracks.isNotEmpty()) {
                Text(
                    stringResource(R.string.sheet_tracks),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
                )
                TrackChips(group.tracks)
            }

            if (group.qualities.isNotEmpty()) {
                Text(
                    stringResource(R.string.sheet_quality),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
                )
                QualityChips(
                    qualities = group.qualities,
                    selectedId = selected?.id,
                    onSelect = { qualityId -> onSelectQuality(group.id, qualityId) },
                )
                selected?.let { quality ->
                    Text(
                        stringResource(
                            R.string.sheet_selected,
                            quality.resolution ?: quality.label,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }

            if (selected != null) {
                val actions = model.actionsFor(state, group.id, selected.id, saveForLaterSupported)
                val offer = previewOffer(
                    previewSource = previewSource,
                    selectedUrl = selected.url,
                    availability = availability,
                )
                if (availability == SheetAvailability.AVAILABLE &&
                    (actions.isNotEmpty() || offer != null)
                ) {
                    ActionRow(
                        actions = actions,
                        mediaUrl = selected.url,
                        preview = if (offer == PreviewOffer.AVAILABLE) {
                            { onPreview(group.id, selected.id) }
                        } else {
                            null
                        },
                        previewUnavailable = offer == PreviewOffer.UNAVAILABLE,
                        onDownloadNow = onDownloadNow,
                        onSaveForLater = onSaveForLater,
                        onReveal = onReveal,
                        onCopy = onCopy,
                    )
                }

                if (revealed == (group.id to selected.id)) {
                    RevealedUrlBlock(url = selected.url, onHide = onHideReveal)
                }
            }
        }
    }
}

@Composable
private fun GroupHeader(group: VideoGroup) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.size(36.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Filled.Movie,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = group.displayName ?: group.hostLabel,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = groupSubtitle(group),
                style = MaterialTheme.typography.data,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (group.isMain) {
            Spacer(Modifier.width(8.dp))
            MainBadge()
        }
    }
}

@Composable
private fun MainBadge() {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = MaterialTheme.shapes.extraSmall,
    ) {
        Text(
            stringResource(R.string.sheet_main),
            style = MaterialTheme.typography.dataLabel,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun StatusNote(text: String, isError: Boolean) {
    val container = if (isError) MaterialTheme.colorScheme.errorContainer
    else MaterialTheme.colorScheme.surfaceContainerHighest
    val content = if (isError) MaterialTheme.colorScheme.onErrorContainer
    else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        color = container,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (isError) Icons.Filled.ErrorOutline else Icons.Filled.Info,
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(text, style = MaterialTheme.typography.bodySmall, color = content)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrackChips(tracks: List<SheetTrack>) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        tracks.forEach { track ->
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.small,
            ) {
                Row(
                    Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        // The icon follows the track kind, so audio never looks like a subtitle.
                        when (track.kind.lowercase()) {
                            "audio" -> Icons.Filled.MusicNote
                            "subtitles", "subtitle", "captions", "caption" ->
                                Icons.Filled.Subtitles
                            else -> Icons.Filled.ClosedCaption
                        },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = buildString {
                            append(track.label ?: track.kind)
                            track.language?.let { append(" · ").append(it) }
                        },
                        style = MaterialTheme.typography.dataLabel,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QualityChips(
    qualities: List<QualityOption>,
    selectedId: String?,
    onSelect: (qualityId: String) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        qualities.forEach { quality ->
            val isSelected = quality.id == selectedId
            val selectionState = stringResource(
                if (isSelected) R.string.sheet_selected_state
                else R.string.sheet_not_selected_state,
            )
            FilterChip(
                selected = isSelected,
                onClick = { onSelect(quality.id) },
                label = {
                    Text(
                        quality.resolution ?: quality.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = if (isSelected) {
                    {
                        Icon(
                            Icons.Filled.Check,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                } else {
                    null
                },
                // Selection is announced as text and shown with a check icon, never colour only.
                modifier = Modifier.semantics { stateDescription = selectionState },
            )
        }
    }
}

private enum class PreviewOffer { AVAILABLE, UNAVAILABLE }

private fun previewOffer(
    previewSource: PreviewSource?,
    selectedUrl: String,
    availability: SheetAvailability,
): PreviewOffer? {
    if (availability != SheetAvailability.AVAILABLE) return null
    if (previewSource == null || previewSource.url != selectedUrl) return null
    return if (previewAllowed(confirmed = true, available = true, reusable = previewSource.reusable)) {
        PreviewOffer.AVAILABLE
    } else {
        PreviewOffer.UNAVAILABLE
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActionRow(
    actions: List<LinkAction>,
    mediaUrl: String,
    preview: (() -> Unit)?,
    previewUnavailable: Boolean,
    onDownloadNow: (String) -> Unit,
    onSaveForLater: (String) -> Unit,
    onReveal: (String, String) -> Unit,
    onCopy: (String, String) -> Unit,
) {
    // FlowRow wraps the row on narrow phones (360 dp) instead of clipping actions.
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        preview?.let { onPreview ->
            OutlinedButton(
                onClick = onPreview,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.sheet_preview))
            }
        }
        actions.forEach { action ->
            when (action) {
                is LinkAction.DownloadNow -> Button(
                    onClick = { onDownloadNow(action.videoId) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.sheet_download_now))
                }

                is LinkAction.SaveForLater -> OutlinedButton(
                    onClick = { onSaveForLater(action.videoId) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Filled.BookmarkAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.sheet_save_for_later))
                }

                is LinkAction.RevealUrl -> TextButton(
                    onClick = { onReveal(action.videoId, action.qualityId) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Filled.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.sheet_reveal))
                }

                is LinkAction.CopyUrl -> {
                    TextButton(
                        onClick = { onCopy(action.videoId, action.qualityId) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    ) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.sheet_copy))
                    }
                    ShareMediaLinkButton(url = mediaUrl)
                    OpenMediaLinkButton(url = mediaUrl)
                }
            }
        }
        if (previewUnavailable) {
            Text(
                stringResource(R.string.sheet_preview_unavailable_link),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 14.dp),
            )
        }
    }
}

/**
 * Shares the selected media URL through the system chooser. Sharing is an explicit user action:
 * the raw URL only leaves the app after this button is pressed, and it is never logged.
 */
@Composable
private fun ShareMediaLinkButton(url: String) {
    val context = LocalContext.current
    IconButton(
        onClick = {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, url)
            }
            try {
                context.startActivity(
                    Intent.createChooser(send, context.getString(R.string.sheet_share_chooser)),
                )
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(
                    context,
                    context.getString(R.string.sheet_no_share_app),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        },
        modifier = Modifier.size(48.dp),
    ) {
        Icon(
            Icons.Filled.Share,
            contentDescription = stringResource(R.string.sheet_share_content_description),
        )
    }
}

/**
 * Opens the selected media URL with ACTION_VIEW. The action is hidden when the platform reports
 * no handler, so the row never offers a button that can only fail.
 */
@Composable
private fun OpenMediaLinkButton(url: String) {
    val context = LocalContext.current
    val viewIntent = remember(url) {
        Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
    }
    val hasHandler = remember(url, context) {
        runCatching { viewIntent.resolveActivity(context.packageManager) != null }
            .getOrDefault(false)
    }
    if (!hasHandler) return
    IconButton(
        onClick = {
            try {
                context.startActivity(viewIntent)
            } catch (e: ActivityNotFoundException) {
                // The handler can disappear between resolution and the tap.
                Toast.makeText(
                    context,
                    context.getString(R.string.sheet_no_open_app),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        },
        modifier = Modifier.size(48.dp),
    ) {
        Icon(
            Icons.Filled.OpenInBrowser,
            contentDescription = stringResource(R.string.sheet_open_content_description),
        )
    }
}

@Composable
private fun RevealedUrlBlock(url: String, onHide: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
    ) {
        Column(Modifier.padding(start = 12.dp, top = 6.dp, end = 6.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.sheet_full_media_url),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onHide, modifier = Modifier.size(48.dp)) {
                    Icon(
                        Icons.Filled.VisibilityOff,
                        contentDescription = stringResource(R.string.sheet_hide_full_url),
                    )
                }
            }
            Text(
                url,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.fillMaxWidth().padding(end = 6.dp),
            )
        }
    }
}

@Composable
private fun PossibleLinkCard(
    group: VideoGroup,
    selected: Boolean,
    selectable: Boolean,
    onToggle: () -> Unit,
) {
    val label = group.displayName ?: group.hostLabel
    Surface(
        color = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .toggleable(
                    value = selected,
                    enabled = selectable,
                    role = Role.Checkbox,
                    onValueChange = { onToggle() },
                )
                .padding(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Checkbox(checked = selected, enabled = selectable, onCheckedChange = null)
            Spacer(Modifier.width(6.dp))
            Icon(
                Icons.Filled.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp).padding(top = 2.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    label,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    groupSubtitle(group),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.sheet_possible_link_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

/** Bounded batch controls above the Possible links: counter, clear and explicit confirm. */
@Composable
private fun BatchBar(
    selectedCount: Int,
    cap: Int,
    onConfirm: () -> Unit,
    onClear: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.sheet_batch_counter, selectedCount, cap),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        TextButton(onClick = onClear, enabled = selectedCount > 0) {
            Text(stringResource(R.string.sheet_batch_clear))
        }
        Button(onClick = onConfirm, enabled = selectedCount > 0) {
            Text(stringResource(R.string.sheet_batch_confirm))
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
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Filled.Download,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onTertiaryContainer,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.sheet_video_ready),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
                Text(
                    stringResource(R.string.sheet_video_ready_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = stringResource(R.string.sheet_dismiss_video_ready),
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
        }
    }
}

private fun headerSummary(
    confirmedCount: Int,
    possibleCount: Int,
    hasConfirmedGroups: Boolean,
): UiText = when {
    confirmedCount > 0 && possibleCount > 0 ->
        UiText.plural(R.plurals.sheet_possible_also, possibleCount, possibleCount)

    confirmedCount > 0 -> UiText.of(R.string.sheet_choose_quality)
    hasConfirmedGroups -> UiText.of(R.string.sheet_no_downloadable)
    possibleCount > 0 -> UiText.of(R.string.sheet_no_confirmed)
    else -> UiText.of(R.string.sheet_nothing_detected)
}

@Composable
private fun groupSubtitle(group: VideoGroup): String {
    val parts = mutableListOf(group.hostLabel)
    val streamType = when (group.sourceType) {
        SheetSourceType.HLS -> "HLS"
        SheetSourceType.DASH -> "DASH"
        else -> null
    }
    streamType?.let { parts += it }
    group.durationMs?.let { parts += formatDuration(it) }
    group.contentLength?.let { bytes ->
        val size = formatSize(bytes)
        // For streams the length is only the manifest's own Content-Length, so it is an estimate.
        parts += if (streamType != null) {
            stringResource(R.string.sheet_fix_approx_size, size)
        } else {
            size
        }
    }
    return parts.joinToString(" · ")
}

private fun unavailableStatus(group: VideoGroup): UiText? = when (group.availability) {
    SheetAvailability.LIVE -> UiText.of(R.string.sheet_live)
    SheetAvailability.DRM -> UiText.of(R.string.sheet_drm)
    SheetAvailability.UNSUPPORTED -> UiText.of(R.string.sheet_unsupported)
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
