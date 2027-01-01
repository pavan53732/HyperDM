package com.hyperdm.app.downloads

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperdm.app.R
import com.hyperdm.app.ui.UiText
import com.hyperdm.app.ui.resolve
import com.hyperdm.downloads.sheet.DownloadSheetModel
import com.hyperdm.downloads.sheet.DownloadSheetState
import com.hyperdm.downloads.sheet.LinkAction
import com.hyperdm.downloads.sheet.QualityOption
import com.hyperdm.downloads.sheet.SheetAvailability
import com.hyperdm.downloads.sheet.SheetSessionRequirement
import com.hyperdm.downloads.sheet.SheetSourceType
import com.hyperdm.downloads.sheet.SheetTrack
import com.hyperdm.downloads.sheet.VideoGroup

/** Orders quality rows by resolution height (or size) without mutating the model's defaults. */
internal fun sortQualities(qualities: List<QualityOption>, descending: Boolean): List<QualityOption> {
    val comparator = compareBy<QualityOption>(
        { it.height ?: it.resolution?.filter(Char::isDigit)?.toIntOrNull() ?: 0 },
        { it.bandwidth ?: 0 },
        { it.estimatedSizeBytes ?: 0L },
    )
    return if (descending) qualities.sortedWith(comparator.reversed()) else qualities.sortedWith(comparator)
}

/**
 * Light label used only when several videos share the sheet.
 *
 * When the group offers more than one quality the header also carries a compact row of
 * quick-select chips (`1080p`, `720p`, `480p`, or a format/audio label) so the best file can be
 * picked in a single tap. The currently selected quality is highlighted; when the caller does not
 * report a selection the highest quality is highlighted instead, so the header always shows where
 * a tap lands. Both new parameters are optional, so existing call sites keep working unchanged.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GroupLabel(
    group: VideoGroup,
    showPageTitle: Boolean = true,
    selectedQualityId: String? = null,
    onSelectQuality: ((qualityId: String) -> Unit)? = null,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = group.displayName?.takeIf { showPageTitle } ?: groupPrimaryLabel(group),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = groupSubtitle(group),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (group.isMain) {
                Spacer(Modifier.width(8.dp))
                MainBadge()
            }
        }
        if (onSelectQuality != null && group.qualities.size > 1) {
            val highlightedId = selectedQualityId
                ?: sortQualities(group.qualities, descending = true).firstOrNull()?.id
            FlowRow(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                group.qualities.forEach { quality ->
                    FilterChip(
                        selected = quality.id == highlightedId,
                        onClick = { onSelectQuality(quality.id) },
                        label = {
                            Text(
                                text = qualityChipLabel(quality),
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                            )
                        },
                    )
                }
            }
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
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/** One detected file row in the file-detector anatomy: icon + size column, then the details. */
@Composable
internal fun QualityFileRow(
    group: VideoGroup,
    quality: QualityOption,
    model: DownloadSheetModel,
    sheetState: DownloadSheetState,
    isSelected: Boolean,
    multiSelectMode: Boolean = false,
    batchChecked: Boolean = false,
    canDownload: Boolean,
    saveForLaterSupported: Boolean,
    previewAvailable: Boolean,
    revealed: Boolean,
    onSelect: () -> Unit,
    onDownloadNow: () -> Unit,
    onSaveForLater: () -> Unit,
    onOpenInEditor: () -> Unit,
    onPreview: () -> Unit,
    onReveal: () -> Unit,
    onCopy: () -> Unit,
    onHideReveal: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val partsCount = quality.segmentCount ?: group.segmentCount
    val selectionState = stringResource(
        if (isSelected) R.string.sheet_selected_state else R.string.sheet_not_selected_state,
    )
    Column(
        Modifier
            .fillMaxWidth()
            .background(
                if (multiSelectMode && batchChecked) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
                else if (isSelected && !multiSelectMode) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.3f)
                else MaterialTheme.colorScheme.surface,
            )
            .selectable(
                selected = if (multiSelectMode) batchChecked else isSelected,
                role = if (multiSelectMode) Role.Checkbox else Role.RadioButton,
                onClick = onSelect,
            )
            .semantics { stateDescription = selectionState }
            .padding(start = 10.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            if (multiSelectMode) {
                Checkbox(
                    checked = batchChecked,
                    onCheckedChange = { onSelect() },
                    modifier = Modifier.size(32.dp).padding(end = 2.dp),
                )
            }
            // Leading column: film icon, estimated size (~2.64GB), segment count (1888 parts).
            Column(
                Modifier.width(74.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    Icons.Filled.Movie,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(30.dp),
                )
                Text(
                    text = rowSizeText(group, quality),
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp),
                )
                if (partsCount != null && partsCount > 0) {
                    Text(
                        text = pluralStringResource(R.plurals.sheet_parts_count, partsCount, partsCount),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = displayRedactedUrl(quality.url, model),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = model.fileNameFor(group, quality),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 1.dp),
                )
                resolutionText(quality)?.let { resolution ->
                    LabeledDetailLine(label = "Resolution: ", value = resolution)
                }
                group.durationMs?.takeIf { it > 0 }?.let { duration ->
                    LabeledDetailLine(label = "Duration: ", value = formatDurationLong(duration))
                }
            }
            Box(Modifier.width(40.dp)) {
                IconButton(
                    onClick = { menuOpen = true },
                    enabled = canDownload,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        Icons.Filled.MoreVert,
                        contentDescription = stringResource(R.string.sheet_more_actions),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                ) {
                    // The row is named after the video title, so the original server-side name
                    // stays available here as read-only information rather than as a third line.
                    model.serverFileName(quality.url)?.let { serverName ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(R.string.sheet_server_name, serverName),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    Icons.Filled.Info,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            enabled = false,
                            onClick = {},
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.sheet_download_now)) },
                        onClick = {
                            menuOpen = false
                            onDownloadNow()
                        },
                    )
                    if (saveForLaterSupported) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.sheet_save_for_later)) },
                            onClick = {
                                menuOpen = false
                                onSaveForLater()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.sheet_open_in_editor)) },
                        onClick = {
                            menuOpen = false
                            onOpenInEditor()
                        },
                    )
                    if (previewAvailable) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.sheet_stream)) },
                            onClick = {
                                menuOpen = false
                                onPreview()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.sheet_preview)) },
                            onClick = {
                                menuOpen = false
                                onPreview()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.sheet_reveal)) },
                        onClick = {
                            menuOpen = false
                            onReveal()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.sheet_copy)) },
                        onClick = {
                            menuOpen = false
                            onCopy()
                        },
                    )
                }
            }
        }
        if (revealed) {
            RevealedUrlBlock(
                url = quality.url,
                onHide = onHideReveal,
                modifier = Modifier.padding(start = 82.dp, top = 6.dp, end = 8.dp),
            )
        }
        // Once a row is selected it also exposes the primary action inline, so the download can
        // start without opening the menu.
        if (isSelected && canDownload) {
            val actions = model.actionsFor(sheetState, group.id, quality.id, saveForLaterSupported)
            ActionRow(
                actions = actions,
                mediaUrl = quality.url,
                preview = null,
                previewUnavailable = false,
                // This row is already the selected quality, so the id arguments are ignored here;
                // the ids stay in the signature because ActionRow is shared with the group view.
                onDownloadNow = { onDownloadNow() },
                onSaveForLater = { onSaveForLater() },
                onReveal = { _, _ -> onReveal() },
                onCopy = { _, _ -> onCopy() },
                modifier = Modifier.padding(start = 82.dp, end = 8.dp),
            )
        }
    }
}

/** Label + bold value detail line matching 1DM Plus, e.g. `Resolution: **1920x800**`. */
@Composable
private fun LabeledDetailLine(label: String, value: String) {
    Text(
        text = buildAnnotatedString {
            append(label)
            withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)) {
                append(value)
            }
        },
        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Small grey detail line, e.g. `Resolution: 3840x2160`. */
@Composable
private fun DetailLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun rowSizeText(group: VideoGroup, quality: QualityOption): String {
    quality.estimatedSizeBytes?.takeIf { it > 0L }?.let {
        return stringResource(R.string.sheet_fix_approx_size, formatSize(it))
    }
    group.contentLength?.takeIf { it > 0L }?.let { return formatSize(it) }
    group.estimatedSizeBytes?.takeIf { it > 0L }?.let {
        return stringResource(R.string.sheet_fix_approx_size, formatSize(it))
    }
    return stringResource(R.string.sheet_size_unknown)
}

private fun resolutionText(quality: QualityOption): String? {
    val width = quality.width
    val height = quality.height
    if (width != null && height != null && width > 0 && height > 0) return "${width}x$height"
    return quality.resolution?.trim()?.takeIf { it.isNotEmpty() }
}

/** Group-level notices, printed under the group's files rather than inside each row. */
@Composable
internal fun GroupStatus(group: VideoGroup) {
    val status = unavailableStatus(group) ?: return
    if (group.availability == SheetAvailability.AVAILABLE) return
    Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        StatusNote(status.resolve(), isError = true)
    }
    if (group.sessionRequirement == SheetSessionRequirement.REQUIRED) {
        StatusNote(stringResource(R.string.sheet_session_required), isError = false)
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
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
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
internal fun TrackStrip(tracks: List<SheetTrack>) {
    FlowRow(
        Modifier.padding(start = 92.dp, end = 16.dp, bottom = 6.dp, top = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        tracks.forEach { track ->
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.small,
            ) {
                Row(
                    Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        // The icon follows the track kind, so audio never looks like a subtitle.
                        when (track.kind.lowercase()) {
                            "audio" -> Icons.Filled.MusicNote
                            "subtitles", "subtitle", "captions", "caption" ->
                                Icons.Filled.ClosedCaption
                            else -> Icons.Filled.Subtitles
                        },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(13.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = buildString {
                            append(track.label ?: track.kind)
                            track.language?.let {
                                append(stringResource(R.string.sheet_separator)).append(it)
                            }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        }
    }
}

internal enum class PreviewOffer { AVAILABLE, UNAVAILABLE }

internal fun previewOffer(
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
internal fun ActionRow(
    actions: List<LinkAction>,
    mediaUrl: String,
    preview: (() -> Unit)?,
    previewUnavailable: Boolean,
    onDownloadNow: (String) -> Unit,
    onSaveForLater: (String) -> Unit,
    onReveal: (String, String) -> Unit,
    onCopy: (String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    // FlowRow wraps the row on narrow phones (360 dp) instead of clipping actions.
    FlowRow(
        modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        preview?.let { onPreview ->
            OutlinedButton(
                onClick = onPreview,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.sheet_preview))
            }
        }
        actions.forEach { action ->
            when (action) {
                is LinkAction.DownloadNow -> Button(
                    onClick = { onDownloadNow(action.videoId) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.sheet_download_now))
                }

                is LinkAction.SaveForLater -> TextButton(
                    onClick = { onSaveForLater(action.videoId) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Icon(Icons.Filled.BookmarkAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.sheet_save_for_later))
                }

                is LinkAction.RevealUrl -> TextButton(
                    onClick = { onReveal(action.videoId, action.qualityId) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Icon(Icons.Filled.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.sheet_reveal))
                }

                is LinkAction.CopyUrl -> {
                    TextButton(
                        onClick = { onCopy(action.videoId, action.qualityId) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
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
                modifier = Modifier.padding(vertical = 10.dp),
            )
        }
    }
}

/** Footer bar in the file-detector pattern: CLEAR ALL, SORT and CLOSE as plain text actions. */
@Composable
internal fun SheetFooter(
    sortDescending: Boolean,
    onClearAll: () -> Unit,
    onSort: () -> Unit,
    onClose: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FooterAction(
                text = stringResource(R.string.sheet_clear_all),
                onClick = onClearAll,
            )
            FooterAction(
                text = stringResource(R.string.sheet_sort),
                onClick = onSort,
                trailingIcon = {
                    Icon(
                        if (sortDescending) Icons.Filled.ArrowDownward else Icons.Filled.ArrowUpward,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                },
            )
            FooterAction(
                text = stringResource(R.string.sheet_footer_close),
                onClick = onClose,
            )
        }
    }
}

@Composable
private fun FooterAction(
    text: String,
    onClick: () -> Unit,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    TextButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        colors = ButtonDefaults.textButtonColors(
            contentColor = MaterialTheme.colorScheme.primary,
        ),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge.copy(letterSpacing = 0.5.sp),
            fontWeight = FontWeight.SemiBold,
        )
        trailingIcon?.let {
            Spacer(Modifier.width(4.dp))
            it()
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
        modifier = Modifier.size(40.dp),
    ) {
        Icon(
            Icons.Filled.Share,
            contentDescription = stringResource(R.string.sheet_share_content_description),
            modifier = Modifier.size(18.dp),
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
        modifier = Modifier.size(40.dp),
    ) {
        Icon(
            Icons.Filled.OpenInBrowser,
            contentDescription = stringResource(R.string.sheet_open_content_description),
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun RevealedUrlBlock(url: String, onHide: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = MaterialTheme.shapes.small,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 10.dp, top = 4.dp, end = 4.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.sheet_full_media_url),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onHide, modifier = Modifier.size(40.dp)) {
                    Icon(
                        Icons.Filled.VisibilityOff,
                        contentDescription = stringResource(R.string.sheet_hide_full_url),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Text(
                url,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.fillMaxWidth().padding(end = 6.dp),
            )
        }
    }
}

@Composable
internal fun PossibleLinkRow(
    group: VideoGroup,
    selected: Boolean,
    selectable: Boolean,
    showPageTitle: Boolean = true,
    onToggle: () -> Unit,
) {
    val label = group.displayName?.takeIf { showPageTitle } ?: groupPrimaryLabel(group)
    Column(
        Modifier
            .fillMaxWidth()
            .background(
                if (selected) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
                else MaterialTheme.colorScheme.surface,
            )
            .toggleable(
                value = selected,
                enabled = selectable,
                role = Role.Checkbox,
                onValueChange = { onToggle() },
            )
            .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Checkbox(checked = selected, enabled = selectable, onCheckedChange = null)
            Spacer(Modifier.width(4.dp))
            Icon(
                Icons.Filled.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp).padding(top = 3.dp),
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    label,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    groupSubtitle(group),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.sheet_possible_link_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

/** Bounded batch controls above the Possible links: counter, clear and explicit confirm. */
@Composable
internal fun BatchBar(
    selectedCount: Int,
    cap: Int,
    onConfirm: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth().padding(bottom = 4.dp),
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

/** Fixed, redacted format token for a group, derived from its source type or content type. */
@Composable
private fun groupFormatLabel(group: VideoGroup): String? {
    val base = group.qualities.firstOrNull()?.contentType
        ?.substringBefore(';')?.trim()?.lowercase()
    return when {
        group.sourceType == SheetSourceType.HLS -> "HLS"
        group.sourceType == SheetSourceType.DASH -> "DASH"
        base == "video/mp4" -> "MP4"
        base == "video/webm" -> "WebM"
        base == "video/quicktime" -> "MOV"
        base == "video/x-matroska" -> "MKV"
        base == "video/ogg" -> "OGG"
        base?.startsWith("audio/") == true -> "Audio"
        else -> null
    }
}

/** Redacted format token for one quality row (container/stream kind, never a URL). */
private fun qualityFormatLabel(quality: QualityOption): String? {
    val base = quality.contentType?.substringBefore(';')?.trim()?.lowercase()
    return when {
        quality.sourceType == SheetSourceType.HLS ->
            if (base?.startsWith("audio/") == true) "HLS (Audio)" else "HLS (MP4)"
        quality.sourceType == SheetSourceType.DASH ->
            if (base?.startsWith("audio/") == true) "DASH (Audio)" else "DASH (MP4)"
        base == "video/mp4" -> "MP4"
        base == "video/webm" -> "WebM"
        base == "video/quicktime" -> "MOV"
        base == "video/x-matroska" -> "MKV"
        base == "video/ogg" -> "OGG"
        base?.startsWith("audio/") == true -> "Audio"
        base?.startsWith("image/") == true -> "Image"
        else -> null
    }
}

/** Compact chip label for one quality: `1080p`, `720p`, or a format/audio fallback. */
@Composable
private fun qualityChipLabel(quality: QualityOption): String {
    val height = quality.height ?: quality.resolution?.filter(Char::isDigit)?.toIntOrNull()
    if (height != null && height > 0) return "${height}p"
    return qualityFormatLabel(quality)
        ?: quality.resolution?.trim()?.takeIf { it.isNotEmpty() }
        ?: stringResource(R.string.sheet_quality_chip_auto)
}

internal fun groupPrimaryLabel(group: VideoGroup): String =
    group.technicalMetadata?.takeIf { it.isNotBlank() } ?: group.hostLabel

@Composable
private fun groupSubtitle(group: VideoGroup): String {
    val separator = stringResource(R.string.sheet_separator)
    val metadata = group.technicalMetadata?.takeIf { it.isNotBlank() }
    val parts = mutableListOf(metadata ?: group.hostLabel)
    if (metadata == null) groupFormatLabel(group)?.let { parts += it }
    val size = group.contentLength?.let(::formatSize)
        ?: group.estimatedSizeBytes?.takeIf { it > 0L }
            ?.let { stringResource(R.string.sheet_fix_approx_size, formatSize(it)) }
    size?.let { parts += it }
    group.durationMs?.let { parts += formatDuration(it) }
    return parts.joinToString(separator)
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

/** Duration in the compact file-detector style, e.g. `10m08s` or `1h02m05s`. */
private fun formatDurationLong(ms: Long): String {
    val totalSeconds = ms / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) "${hours}h%02dm%02ds".format(minutes, seconds)
    else "${minutes}m%02ds".format(seconds)
}

/** 1DM Plus style scheme-prefixed redacted display URL, never exposing signed query params. */
private fun displayRedactedUrl(url: String, model: DownloadSheetModel): String {
    val base = model.redactedUrl(url)
    val scheme = runCatching { java.net.URI(url).scheme?.lowercase() }.getOrNull()
    return if ((scheme == "http" || scheme == "https") && !base.startsWith("$scheme://")) {
        "$scheme://$base"
    } else {
        base
    }
}

internal fun formatSize(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> "%.2fGB".format(bytes / 1_000_000_000.0)
    bytes >= 1_000_000L -> "%.1fMB".format(bytes / 1_000_000.0)
    bytes >= 1_000L -> "%.0fKB".format(bytes / 1_000.0)
    else -> "${bytes}B"
}
