package com.hyperdm.app.downloads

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.datasource.DataSource
import com.hyperdm.app.R
import com.hyperdm.downloads.sheet.CaptureListFilter
import com.hyperdm.downloads.sheet.CaptureMediaType
import com.hyperdm.downloads.sheet.DownloadSheetModel
import com.hyperdm.downloads.sheet.DownloadSheetState
import com.hyperdm.downloads.sheet.SheetLabels
import com.hyperdm.downloads.sheet.matchesCaptureFilter
import com.hyperdm.downloads.sheet.SheetAvailability
import com.hyperdm.downloads.sheet.SheetTally
import com.hyperdm.downloads.sheet.SheetTallyReason
import com.hyperdm.downloads.sheet.VideoGroup

/**
 * Download sheet, laid out as a file-detector list: a bold "File(s) detected!" header with the
 * detected count, then one flat full-bleed row per detected file (quality). Each row keeps the
 * file-detector anatomy — a type icon and the size in a narrow leading column, then the redacted
 * link, file name, Resolution, Format and Duration, with a 3-dot menu at the trailing edge — and
 * the sheet closes with CLEAR ALL / SORT / CLOSE. Only redacted labels are rendered; full URLs
 * appear only after an explicit Reveal action.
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
    showPageTitle: Boolean = true,
    batchSelectedIds: Set<String> = emptySet(),
    batchCap: Int = 20,
    onToggleBatch: (String) -> Unit = {},
    onConfirmBatch: () -> Unit = {},
    onClearBatch: () -> Unit = {},
    onResetSelection: () -> Unit = {},
    captureControls: (@Composable () -> Unit)? = null,
    captureEnabled: Boolean = true,
    onEnableCapture: () -> Unit = {},
    onOpenInEditor: (videoId: String, qualityId: String) -> Unit = { _, _ -> },
) {
    val model = remember { DownloadSheetModel() }
    var previewKey by remember { mutableStateOf<Pair<String, String>?>(null) }
    var sortDescending by remember { mutableStateOf(true) }
    var filterQuery by rememberSaveable { mutableStateOf("") }
    var filterRegex by rememberSaveable { mutableStateOf(false) }
    var filterKind by rememberSaveable { mutableStateOf(CaptureMediaType.ALL) }
    var filterMinDuration by rememberSaveable { mutableStateOf("") }
    var filterMaxDuration by rememberSaveable { mutableStateOf("") }
    var filterMinSize by rememberSaveable { mutableStateOf("") }
    var filterMaxSize by rememberSaveable { mutableStateOf("") }
    var filtersExpanded by rememberSaveable { mutableStateOf(false) }
    var filterBarVisible by rememberSaveable { mutableStateOf(false) }
    var convertTsToMp4 by rememberSaveable { mutableStateOf(true) }
    var multiSelectMode by rememberSaveable { mutableStateOf(false) }
    var selectedQualityKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    val filter = CaptureListFilter(
        query = filterQuery,
        useRegex = filterRegex,
        mediaType = filterKind,
        minDurationSeconds = filterMinDuration.trim().toIntOrNull(),
        maxDurationSeconds = filterMaxDuration.trim().toIntOrNull(),
        minSizeMiB = filterMinSize.trim().toDoubleOrNull(),
        maxSizeMiB = filterMaxSize.trim().toDoubleOrNull(),
    )
    val filterActive = filter.query.isNotBlank() || filter.useRegex ||
        filter.mediaType != CaptureMediaType.ALL ||
        filter.minDurationSeconds != null || filter.maxDurationSeconds != null ||
        filter.minSizeMiB != null || filter.maxSizeMiB != null
    val invalidRegex = filter.useRegex && runCatching { Regex(filter.query) }.isFailure
    val visibleState = remember(state, filter, filterActive) {
        if (filterActive) {
            state.copy(
                videos = state.videos.filter { it.matchesCaptureFilter(filter) },
                possibleLinks = state.possibleLinks.filter { it.matchesCaptureFilter(filter) },
            )
        } else {
            state
        }
    }
    val hasAnyFiles = state.videos.isNotEmpty() || state.possibleLinks.isNotEmpty()
    val hasVisibleFiles = visibleState.videos.isNotEmpty() || visibleState.possibleLinks.isNotEmpty()
    val clearFilters: () -> Unit = {
        filterQuery = ""
        filterRegex = false
        filterKind = CaptureMediaType.ALL
        filterMinDuration = ""
        filterMaxDuration = ""
        filterMinSize = ""
        filterMaxSize = ""
    }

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
    val detectedCount = model.detectedFileCount(state)
    // A single video needs no group label: the list is simply its files, as in the
    // file-detector sheet. The label only appears when several videos share the sheet.
    val showGroupLabels = visibleState.videos.size > 1

    val allVisibleQualityKeys = remember(visibleState.videos) {
        visibleState.videos.flatMap { group ->
            group.qualities.map { quality -> "${group.id}:${quality.id}" }
        }.toSet()
    }
    val allSelected = allVisibleQualityKeys.isNotEmpty() && selectedQualityKeys.containsAll(allVisibleQualityKeys)
    // Estimated total for the batch selection. Zero when no selected group reports a size, in
    // which case the summary bar simply omits the size line instead of showing "0B".
    val batchTotalBytes = remember(state.possibleLinks, batchSelectedIds) {
        state.possibleLinks
            .filter { it.id in batchSelectedIds }
            .sumOf { it.estimatedSizeBytes ?: 0L }
    }

    ModalBottomSheet(onDismissRequest = { closePreview(); onDismiss() }) {
        Column(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                SheetHeader(
                    detectedCount = detectedCount,
                    tally = state.tally,
                    hasAnyFiles = hasAnyFiles,
                    filterActive = filterActive || filterBarVisible,
                    onToggleFilter = { filterBarVisible = !filterBarVisible },
                    onReset = {
                        clearFilters()
                        selectedQualityKeys = emptySet()
                        multiSelectMode = false
                        closePreview()
                        onHideReveal()
                        onResetSelection()
                    },
                    onClose = { closePreview(); onDismiss() },
                )
                if (!captureEnabled) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(com.hyperdm.app.R.string.browser_capture_paused_banner),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.weight(1f).padding(end = 8.dp),
                            )
                            TextButton(onClick = onEnableCapture) {
                                Text(stringResource(com.hyperdm.app.R.string.browser_capture_enable_action))
                            }
                        }
                    }
                }
                captureControls?.invoke()
                if (hasAnyFiles) {
                    // Convert ts -> mp4/aac toggle row (1DM Plus reference layout)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { convertTsToMp4 = !convertTsToMp4 }
                            .padding(top = 6.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = convertTsToMp4,
                            onCheckedChange = { convertTsToMp4 = it },
                            modifier = Modifier.size(32.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.sheet_convert_ts_to_mp4),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    // Multi-select + Select all row (1DM Plus reference layout)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            Modifier
                                .weight(1f)
                                .clickable {
                                    multiSelectMode = !multiSelectMode
                                    if (!multiSelectMode) selectedQualityKeys = emptySet()
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = multiSelectMode,
                                onCheckedChange = {
                                    multiSelectMode = it
                                    if (!it) selectedQualityKeys = emptySet()
                                },
                                modifier = Modifier.size(32.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.sheet_select_files_to_download),
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Row(
                            Modifier.clickable(enabled = multiSelectMode && allVisibleQualityKeys.isNotEmpty()) {
                                selectedQualityKeys = if (allSelected) emptySet() else allVisibleQualityKeys
                            },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = multiSelectMode && allSelected,
                                enabled = multiSelectMode && allVisibleQualityKeys.isNotEmpty(),
                                onCheckedChange = { checked ->
                                    selectedQualityKeys = if (checked) allVisibleQualityKeys else emptySet()
                                },
                                modifier = Modifier.size(32.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.sheet_select_all),
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                                color = if (multiSelectMode) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                            )
                        }
                    }
                    // Orange advisory banner (1DM Plus reference layout)
                    val advisory = buildAnnotatedString {
                        append(stringResource(R.string.sheet_preview_advisory_prefix))
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                            append(stringResource(R.string.sheet_preview_advisory_stream))
                        }
                        append(stringResource(R.string.sheet_preview_advisory_or))
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                            append(stringResource(R.string.sheet_preview_advisory_preview))
                        }
                        append(stringResource(R.string.sheet_preview_advisory_suffix))
                    }
                    Text(
                        text = advisory,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                        ),
                        color = Color(0xFFE07A2F),
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp),
                    )
                    if (multiSelectMode && selectedQualityKeys.isNotEmpty()) {
                        Row(
                            Modifier.fillMaxWidth().padding(bottom = 4.dp),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                onClick = {
                                    selectedQualityKeys.forEach { key ->
                                        val vid = key.substringBefore(':')
                                        val qid = key.substringAfter(':')
                                        onSelectQuality(vid, qid)
                                        onDownloadNow(vid)
                                    }
                                    selectedQualityKeys = emptySet()
                                    multiSelectMode = false
                                },
                                shape = RoundedCornerShape(4.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                            ) {
                                Text(stringResource(R.string.sheet_download_now) + " (${selectedQualityKeys.size})")
                            }
                        }
                    }
                }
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
                AnimatedVisibility(
                    visible = hasAnyFiles && (filterBarVisible || filterActive),
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    SheetFilterBar(
                        query = filterQuery,
                        onQueryChange = { filterQuery = it },
                        regex = filterRegex,
                        onRegexChange = { filterRegex = it },
                        kind = filterKind,
                        onKindChange = { filterKind = it },
                        expanded = filtersExpanded,
                        onToggleExpanded = { filtersExpanded = !filtersExpanded },
                        minDuration = filterMinDuration,
                        onMinDurationChange = { filterMinDuration = it },
                        maxDuration = filterMaxDuration,
                        onMaxDurationChange = { filterMaxDuration = it },
                        minSize = filterMinSize,
                        onMinSizeChange = { filterMinSize = it },
                        maxSize = filterMaxSize,
                        onMaxSizeChange = { filterMaxSize = it },
                        invalidRegex = invalidRegex,
                        active = filterActive,
                        onClear = clearFilters,
                    )
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                if (!hasAnyFiles) {
                    EmptySheetState()
                } else if (!hasVisibleFiles) {
                    FilteredEmptyState(onClear = clearFilters)
                } else {
                    // Sorted row order is computed once per state/sort change, outside the lazy scope.
                    val sortedByGroup = remember(visibleState.videos, sortDescending) {
                        visibleState.videos.associate { it.id to sortQualities(it.qualities, sortDescending) }
                    }
                    LazyColumn(Modifier.fillMaxWidth()) {
                        visibleState.videos.forEach { group ->
                            if (showGroupLabels) {
                                item(key = "group:" + group.id) {
                                    GroupLabel(
                                        group = group,
                                        showPageTitle = showPageTitle,
                                        selectedQualityId = model.selectedQuality(state, group).id,
                                        onSelectQuality = { qualityId ->
                                            onSelectQuality(group.id, qualityId)
                                        },
                                    )
                                }
                            }
                            items(
                                items = sortedByGroup[group.id] ?: group.qualities,
                                key = { group.id + ":" + it.id },
                            ) { quality ->
                                val offer = previewOffer(
                                    previewSource = previewSource,
                                    selectedUrl = quality.url,
                                    availability = group.availability,
                                )
                                val rowKey = "${group.id}:${quality.id}"
                                val isBatchChecked = rowKey in selectedQualityKeys
                                QualityFileRow(
                                    group = group,
                                    quality = quality,
                                    model = model,
                                    sheetState = state,
                                    isSelected = quality.id ==
                                        model.selectedQuality(state, group).id,
                                    multiSelectMode = multiSelectMode,
                                    batchChecked = isBatchChecked,
                                    canDownload = group.availability == SheetAvailability.AVAILABLE,
                                    saveForLaterSupported = saveForLaterSupported,
                                    previewAvailable = offer == PreviewOffer.AVAILABLE,
                                    revealed = revealed == (group.id to quality.id),
                                    onSelect = {
                                        if (multiSelectMode) {
                                            selectedQualityKeys = if (isBatchChecked) {
                                                selectedQualityKeys - rowKey
                                            } else {
                                                selectedQualityKeys + rowKey
                                            }
                                        } else {
                                            onSelectQuality(group.id, quality.id)
                                        }
                                    },
                                    onDownloadNow = {
                                        onSelectQuality(group.id, quality.id)
                                        onDownloadNow(group.id)
                                    },
                                    onSaveForLater = {
                                        onSelectQuality(group.id, quality.id)
                                        onSaveForLater(group.id)
                                    },
                                    onOpenInEditor = {
                                        onSelectQuality(group.id, quality.id)
                                        onOpenInEditor(group.id, quality.id)
                                    },
                                    onPreview = {
                                        onSelectQuality(group.id, quality.id)
                                        previewKey = group.id to quality.id
                                        onPreviewShown()
                                    },
                                    onReveal = {
                                        onSelectQuality(group.id, quality.id)
                                        onReveal(group.id, quality.id)
                                    },
                                    onCopy = {
                                        onSelectQuality(group.id, quality.id)
                                        onCopy(group.id, quality.id)
                                    },
                                    onHideReveal = onHideReveal,
                                )
                            }
                            item(key = "status:" + group.id) {
                                GroupStatus(group)
                            }
                            if (group.tracks.isNotEmpty()) {
                                item(key = "tracks:" + group.id) {
                                    TrackStrip(group.tracks)
                                }
                            }
                        }
                        if (visibleState.possibleLinks.isNotEmpty()) {
                            item(key = "possible-header") {
                                SectionHeader(
                                    title = stringResource(R.string.sheet_possible_links),
                                    count = visibleState.possibleLinks.size,
                                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
                                )
                            }
                            item(key = "batch-bar") {
                                BatchBar(
                                    selectedCount = batchSelectedIds.size,
                                    cap = batchCap,
                                    onConfirm = onConfirmBatch,
                                    onClear = onClearBatch,
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                            }
                            items(visibleState.possibleLinks, key = { "possible:" + it.id }) { group ->
                                val selected = group.id in batchSelectedIds
                                PossibleLinkRow(
                                    group = group,
                                    selected = selected,
                                    selectable = selected || batchSelectedIds.size < batchCap,
                                    showPageTitle = showPageTitle,
                                    onToggle = { onToggleBatch(group.id) },
                                )
                            }
                        }
                        item(key = "bottom-spacer") { Spacer(Modifier.height(8.dp)) }
                    }
                }
            }
            // Sticky batch summary: stays pinned above the footer while the list scrolls, so the
            // selection count, its estimated size and the primary action are always reachable.
            AnimatedVisibility(
                visible = batchSelectedIds.isNotEmpty(),
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                BatchSummaryBar(
                    selectedCount = batchSelectedIds.size,
                    totalBytes = batchTotalBytes,
                    onDownloadSelected = onConfirmBatch,
                )
            }
            SheetFooter(
                sortDescending = sortDescending,
                onClearAll = {
                    closePreview()
                    onHideReveal()
                    onResetSelection()
                },
                onSort = { sortDescending = !sortDescending },
                onClose = { closePreview(); onDismiss() },
            )
        }
    }
}

/**
 * File-detector header: the bold "File(s) detected!" title with the count beside it, the
 * "Select any file to download" line, the RESET pill on that same line, and the close control.
 */
@Composable
private fun SheetHeader(
    detectedCount: Int,
    tally: SheetTally,
    hasAnyFiles: Boolean,
    filterActive: Boolean,
    onToggleFilter: () -> Unit,
    onReset: () -> Unit,
    onClose: () -> Unit,
) {
    // Expansion is remembered per sheet, not per state update, so a new interception does not
    // collapse a breakdown the user just opened.
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 2.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.sheet_files_detected),
                style = MaterialTheme.typography.titleLarge.copy(
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                ),
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            IconButton(onClick = onToggleFilter, modifier = Modifier.size(44.dp)) {
                Icon(
                    Icons.Filled.FilterList,
                    contentDescription = stringResource(R.string.sheet_filter_toggle),
                    tint = if (filterActive) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.sheet_select_any_file),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(12.dp))
            Button(
                onClick = onReset,
                enabled = hasAnyFiles,
                shape = RoundedCornerShape(4.dp),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
            ) {
                Text(
                    stringResource(R.string.sheet_reset),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        TallyBreakdown(tally = tally, expanded = expanded, onToggle = { expanded = !expanded })
    }
}

/**
 * The "why so few files?" explainer under the sheet subtitle.
 *
 * It appears only once the page has actually offered a media response ([SheetTally.intercepted]
 * above zero), so a blank tab stays quiet and the line always has an honest number to show. The
 * summary is a tap target; the breakdown lists only the reasons that accounted for something,
 * largest first, each against a muted count. Nothing here can reveal or download a rejected link:
 * the tally carries counts only.
 */
@Composable
private fun TallyBreakdown(tally: SheetTally, expanded: Boolean, onToggle: () -> Unit) {
    if (tally.intercepted <= 0) return
    // Defensive: the tally already excludes zero counts, but a zero line would be meaningless
    // here, so the renderer refuses to draw one even if the contract ever loosens.
    val reasons = tally.reasons.filter { it.second > 0 }
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                // Only offer the toggle when there is a breakdown to open.
                .then(
                    if (reasons.isEmpty()) Modifier else Modifier.clickable(onClick = onToggle),
                )
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(
                    R.string.sheet_tally_summary,
                    tally.intercepted,
                    tally.downloadable,
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (reasons.isNotEmpty()) {
                Text(
                    text = stringResource(
                        if (expanded) R.string.sheet_tally_collapse else R.string.sheet_tally_expand,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = if (expanded) Icons.Filled.ArrowUpward else Icons.Filled.ArrowDownward,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        AnimatedVisibility(
            visible = expanded && reasons.isNotEmpty(),
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(Modifier.fillMaxWidth().padding(start = 2.dp, bottom = 4.dp)) {
                reasons.forEach { (reason, count) ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = stringResource(reason.labelRes()),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.sheet_tally_reason_count, count),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/** Localized label for one breakdown line. */
private fun SheetTallyReason.labelRes(): Int = when (this) {
    SheetTallyReason.SEGMENTS -> R.string.sheet_tally_segments
    SheetTallyReason.NON_MEDIA -> R.string.sheet_tally_non_media
    SheetTallyReason.NON_SUCCESS -> R.string.sheet_tally_non_success
    SheetTallyReason.DUPLICATES -> R.string.sheet_tally_duplicates
    SheetTallyReason.STALE_DOCUMENT -> R.string.sheet_tally_stale_document
}

/**
 * Sticky bar for the Possible-links batch selection: how many links are picked, their estimated
 * total size when the page reported one, and the single primary action that starts the batch.
 * The action confirms with a long-press haptic so a bulk download never starts by accident.
 */
@Composable
private fun BatchSummaryBar(
    selectedCount: Int,
    totalBytes: Long,
    onDownloadSelected: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
        shadowElevation = 6.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.sheet_batch_summary_selected, selectedCount),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                if (totalBytes > 0L) {
                    Text(
                        text = stringResource(
                            R.string.sheet_batch_summary_total,
                            formatSize(totalBytes),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Button(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onDownloadSelected()
                },
                shape = RoundedCornerShape(4.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Icon(
                    Icons.Filled.Download,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.sheet_batch_download_selected))
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, count: Int, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp),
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SheetFilterBar(
    query: String,
    onQueryChange: (String) -> Unit,
    regex: Boolean,
    onRegexChange: (Boolean) -> Unit,
    kind: CaptureMediaType,
    onKindChange: (CaptureMediaType) -> Unit,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    minDuration: String,
    onMinDurationChange: (String) -> Unit,
    maxDuration: String,
    onMaxDurationChange: (String) -> Unit,
    minSize: String,
    onMinSizeChange: (String) -> Unit,
    maxSize: String,
    onMaxSizeChange: (String) -> Unit,
    invalidRegex: Boolean,
    active: Boolean,
    onClear: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text(stringResource(R.string.sheet_filter_hint)) },
            leadingIcon = {
                Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
            },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = stringResource(R.string.sheet_filter_clear_query),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            },
            isError = invalidRegex,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            TextButton(onClick = onToggleExpanded) {
                Icon(Icons.Filled.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(if (expanded) R.string.sheet_filter_hide else R.string.sheet_filter_show))
            }
            FilterChip(
                selected = regex,
                onClick = { onRegexChange(!regex) },
                label = { Text(stringResource(R.string.sheet_filter_regex)) },
            )
            if (active) {
                TextButton(onClick = onClear) {
                    Text(stringResource(R.string.sheet_filter_clear))
                }
            }
        }
        if (invalidRegex) {
            Text(
                stringResource(R.string.sheet_filter_invalid_regex),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (expanded) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(CaptureMediaType.ALL, CaptureMediaType.VIDEO, CaptureMediaType.AUDIO).forEach { option ->
                    FilterChip(
                        selected = kind == option,
                        onClick = { onKindChange(option) },
                        label = {
                            Text(stringResource(when (option) {
                                CaptureMediaType.ALL -> R.string.sheet_filter_kind_all
                                CaptureMediaType.VIDEO -> R.string.sheet_filter_kind_video
                                CaptureMediaType.AUDIO -> R.string.sheet_filter_kind_audio
                            }))
                        },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SheetFilterNumberField(minDuration, R.string.sheet_filter_min_duration, Modifier.weight(1f), onMinDurationChange)
                SheetFilterNumberField(maxDuration, R.string.sheet_filter_max_duration, Modifier.weight(1f), onMaxDurationChange)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SheetFilterNumberField(minSize, R.string.sheet_filter_min_size, Modifier.weight(1f), onMinSizeChange)
                SheetFilterNumberField(maxSize, R.string.sheet_filter_max_size, Modifier.weight(1f), onMaxSizeChange)
            }
        }
    }
}

@Composable
private fun SheetFilterNumberField(value: String, label: Int, modifier: Modifier, onValue: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        modifier = modifier,
        singleLine = true,
        label = { Text(stringResource(label)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )
}

@Composable
private fun FilteredEmptyState(onClear: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.sheet_filter_no_results),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onClear) {
            Text(stringResource(R.string.sheet_filter_clear))
        }
    }
}

@Composable
private fun EmptySheetState() {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 48.dp),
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





