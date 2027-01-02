package com.hyperdm.app.features.linkgrabber

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.PendingDestination
import com.hyperdm.app.R
import com.hyperdm.app.browser.PendingOpenUrl
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * Link Grabber (2.6.14–2.6.18, 2.6.25, 2.6.29).
 *
 * [onDownloadLinks] hands the selected links and save options to the download flow. When null,
 * the batch is published to [PendingGrabberDownloadBatch] and the app navigates to Downloads
 * via [PendingDestination].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinkGrabberScreen(
    onBack: () -> Unit,
    onPreviewLink: ((GrabbedLink) -> Unit)? = null,
    onOpenUrl: (String) -> Unit = { url ->
        PendingOpenUrl.set(url)
        PendingDestination.set("browser")
    },
    onDownloadLinks: ((List<GrabbedLink>, GrabberSaveOptions) -> Unit)? = null,
    viewModel: LinkGrabberViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val inputText by viewModel.inputText.collectAsStateWithLifecycle()
    val config by viewModel.config.collectAsStateWithLifecycle()
    val saveOptions by viewModel.saveOptions.collectAsStateWithLifecycle()
    val results by viewModel.results.collectAsStateWithLifecycle()
    val selected by viewModel.selectedUrls.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val showFullName by viewModel.showFullFileName.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val cloudItems by viewModel.cloudItems.collectAsStateWithLifecycle()
    val cloudById = remember(cloudItems) { cloudItems.associateBy { it.id } }
    val selectableResults = results.filter { cloudById[it.url]?.selectable ?: true }

    var showOptions by rememberSaveable { mutableStateOf(false) }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    var showSaveOptions by rememberSaveable { mutableStateOf(false) }
    var overflowOpen by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val noticeMessage = notice?.let { stringResource(it) }
    LaunchedEffect(notice) {
        if (noticeMessage != null) {
            snackbarHostState.showSnackbar(noticeMessage)
            viewModel.consumeNotice()
        }
    }

    // SAF export of links (.txt).
    var pendingExportText by remember { mutableStateOf("") }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val ok = runCatching {
            context.contentResolver.openOutputStream(uri)?.use { stream ->
                stream.write(pendingExportText.toByteArray(Charsets.UTF_8))
            } ?: error("no stream")
        }.isSuccess
        if (!ok) {
            scope.launch {
                snackbarHostState.showSnackbar(
                    context.getString(R.string.wave9_grabber_export_failed),
                )
            }
        }
        pendingExportText = ""
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(R.string.wave9_grabber_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.wave9_back))
                    }
                },
                actions = {
                    if (isScanning) {
                        TextButton(onClick = { viewModel.cancelScan() }) {
                            Text(stringResource(R.string.wave9_grabber_cancel))
                        }
                    }
                    Box {
                        IconButton(onClick = { overflowOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.wave9_grabber_export))
                        }
                        DropdownMenu(expanded = overflowOpen, onDismissRequest = { overflowOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wave9_grabber_export_links)) },
                                onClick = {
                                    overflowOpen = false
                                    pendingExportText = viewModel.exportLinksText(onlySelected = selected.isNotEmpty())
                                    exportLauncher.launch("hyperdm-links-${System.currentTimeMillis()}.txt")
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wave9_grabber_export_page_links)) },
                                onClick = {
                                    overflowOpen = false
                                    pendingExportText = viewModel.exportPageLinksText()
                                    exportLauncher.launch("hyperdm-pages-${System.currentTimeMillis()}.txt")
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wave9_grabber_copy_links)) },
                                onClick = {
                                    overflowOpen = false
                                    clipboard.setText(AnnotatedString(viewModel.exportLinksText(onlySelected = selected.isNotEmpty())))
                                    scope.launch {
                                        snackbarHostState.showSnackbar(
                                            context.getString(R.string.wave9_grabber_copied),
                                        )
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wave9_grabber_share_links)) },
                                onClick = {
                                    overflowOpen = false
                                    val text = viewModel.exportLinksText(onlySelected = selected.isNotEmpty())
                                    if (text.isNotBlank()) {
                                        val send = android.content.Intent(android.content.Intent.ACTION_SEND)
                                            .setType("text/plain")
                                            .putExtra(android.content.Intent.EXTRA_TEXT, text)
                                        // A device with no share handler (or a restricted profile)
                                        // must not take the Activity down with it.
                                        runCatching {
                                            context.startActivity(android.content.Intent.createChooser(send, null))
                                        }
                                    }
                                },
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wave9_grabber_clear)) },
                                onClick = {
                                    overflowOpen = false
                                    viewModel.clearResults()
                                },
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = HyperDMSemanticColors.toolbar,
                    titleContentColor = HyperDMSemanticColors.onToolbar,
                    navigationIconContentColor = HyperDMSemanticColors.onToolbar,
                    actionIconContentColor = HyperDMSemanticColors.onToolbar,
                ),
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val allSelected = selectableResults.isNotEmpty() &&
                            selectableResults.all { it.url in selected }
                        Checkbox(
                            checked = allSelected,
                            onCheckedChange = { viewModel.setSelectAllSelected(it) },
                        )
                        Text(
                            text = if (selected.isEmpty()) stringResource(R.string.wave9_grabber_select_all)
                            else stringResource(R.string.wave9_grabber_selected_count, selected.size),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.clickable {
                                viewModel.setSelectAllSelected(!allSelected)
                            },
                        )
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { showSaveOptions = true }) {
                            Text(stringResource(R.string.wave9_grabber_save_options))
                        }
                        Button(
                            onClick = {
                                val chosen = viewModel.selectedLinks().ifEmpty { selectableResults }
                                if (chosen.isNotEmpty()) {
                                    if (onDownloadLinks != null) {
                                        onDownloadLinks(chosen, saveOptions)
                                    } else {
                                        val count = viewModel.requestDownloadSelected()
                                        if (count > 0) PendingDestination.set("downloads")
                                    }
                                }
                            },
                            enabled = results.isNotEmpty(),
                        ) {
                            Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.wave9_grabber_download_selected, selected.size.ifEmptyCount(results.size)))
                        }
                    }
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (isScanning) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item(key = "grabber-input") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = inputText,
                            onValueChange = viewModel::setInputText,
                            label = { Text(stringResource(R.string.wave9_grabber_url_label)) },
                            minLines = 2,
                            maxLines = 5,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(
                                onClick = {
                                    val clip = clipboard.getText()?.text.orEmpty()
                                    if (clip.isNotBlank()) viewModel.setInputText((inputText + "\n" + clip).trim())
                                },
                            ) {
                                Icon(Icons.Filled.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.wave9_grabber_paste))
                            }
                            if (!isScanning) {
                                Button(onClick = { viewModel.startScan() }) {
                                    Text(stringResource(R.string.wave9_grabber_scan))
                                }
                            } else {
                                OutlinedButton(onClick = { viewModel.cancelScan() }) {
                                    Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.wave9_grabber_cancel))
                                }
                            }
                            TextButton(onClick = { showOptions = !showOptions }) {
                                Icon(Icons.Filled.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.wave9_grabber_options))
                            }
                        }
                        if (isScanning) {
                            Text(
                                text = stringResource(
                                    R.string.wave9_grabber_scan_progress,
                                    progress.currentDepth,
                                    progress.pagesScanned,
                                    results.size,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                if (showOptions) {
                    item(key = "grabber-options") { ScanOptionsCard(config, viewModel::updateConfig) }
                }

                item(key = "grabber-filter-header") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        TextButton(onClick = { showFilters = !showFilters }) {
                            Text(stringResource(R.string.wave9_grabber_filters) + if (showFilters) " ▲" else " ▼")
                        }
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = stringResource(R.string.wave9_grabber_full_filename),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Switch(
                            checked = showFullName,
                            onCheckedChange = viewModel::setShowFullFileName,
                        )
                    }
                }

                if (showFilters || config.fileNameQuery.isNotBlank() || config.regexQuery.isNotBlank()) {
                    item(key = "grabber-filters") {
                        FiltersCard(config, viewModel::updateConfig)
                    }
                }

                item(key = "grabber-kind-chips") {
                    KindChipRow(config, viewModel::updateConfig)
                }

                if (results.isEmpty()) {
                    item(key = "grabber-empty") {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp, horizontal = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(
                                    if (inputText.isBlank() && viewModel.results.value.isEmpty()) R.string.wave9_grabber_empty
                                    else R.string.wave9_grabber_no_matches,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    // Index-prefixed keys: a scan can surface the same URL from several pages,
                    // and a duplicate key would throw.
                    itemsIndexed(items = results, key = { index, item -> "$index:${item.url}" }) { _, link ->
                        val cloudItem = cloudById[link.url]
                        val cloudSelectable = cloudItem?.selectable ?: true
                        // Cloud rows open/preview the share link the user pasted; the row URL is the
                        // internal cloud:// identity and is never handed to the browser or preview.
                        val openTarget = cloudItem?.shareUrl ?: link.url
                        GrabbedLinkRow(
                            link = link,
                            fullFileName = showFullName,
                            selected = cloudSelectable && link.url in selected,
                            cloudItem = cloudItem,
                            onToggle = { if (cloudSelectable) viewModel.toggleSelected(link.url) },
                            onPreview = {
                                if (onPreviewLink != null) {
                                    onPreviewLink(if (cloudItem != null) link.copy(url = openTarget) else link)
                                } else {
                                    com.hyperdm.app.features.browseractions.PendingLinkPreview.set(
                                        com.hyperdm.app.features.browseractions.LinkPreviewRequest(url = openTarget),
                                    )
                                    PendingDestination.set("feature/link-preview")
                                }
                            },
                            onOpen = { onOpenUrl(openTarget) },
                        )
                    }
                    item(key = "bottom-spacer") { Spacer(Modifier.height(16.dp)) }
                }
            }
        }
    }

    if (showSaveOptions) {
        AlertDialog(
            onDismissRequest = { showSaveOptions = false },
            title = { Text(stringResource(R.string.wave9_grabber_save_options)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.wave9_grabber_save_editor), modifier = Modifier.weight(1f))
                        Switch(
                            checked = saveOptions.openEditor,
                            onCheckedChange = { v -> viewModel.updateSaveOptions { it.copy(openEditor = v) } },
                        )
                    }
                    OutlinedTextField(
                        value = saveOptions.fileNamePrefix,
                        onValueChange = { v -> viewModel.updateSaveOptions { it.copy(fileNamePrefix = v) } },
                        label = { Text(stringResource(R.string.wave9_grabber_save_prefix)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = saveOptions.fileNameSuffix,
                        onValueChange = { v -> viewModel.updateSaveOptions { it.copy(fileNameSuffix = v) } },
                        label = { Text(stringResource(R.string.wave9_grabber_save_suffix)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.wave9_grabber_save_skip_dup), modifier = Modifier.weight(1f))
                        Switch(
                            checked = saveOptions.skipExistingFileNames,
                            onCheckedChange = { v -> viewModel.updateSaveOptions { it.copy(skipExistingFileNames = v) } },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSaveOptions = false }) { Text(stringResource(R.string.wave9_grabber_close)) }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScanOptionsCard(
    config: LinkGrabberConfig,
    update: ((LinkGrabberConfig) -> LinkGrabberConfig) -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.wave9_grabber_depth, config.sanitizedDepth),
                style = MaterialTheme.typography.bodyMedium,
            )
            Slider(
                value = config.sanitizedDepth.toFloat(),
                onValueChange = { v -> update { it.copy(maxDepth = v.toInt()) } },
                valueRange = 0f..LinkGrabberConfig.MAX_DEPTH.toFloat(),
                steps = LinkGrabberConfig.MAX_DEPTH - 1,
            )
            Text(
                text = stringResource(R.string.wave9_grabber_threads, config.sanitizedThreadCount),
                style = MaterialTheme.typography.bodyMedium,
            )
            Slider(
                value = config.sanitizedThreadCount.toFloat(),
                onValueChange = { v -> update { it.copy(threadCount = v.toInt()) } },
                valueRange = 1f..LinkGrabberConfig.MAX_THREADS.toFloat(),
            )
            OutlinedTextField(
                value = config.includeRulesText,
                onValueChange = { v -> update { it.copy(includeRulesText = v) } },
                label = { Text(stringResource(R.string.wave9_grabber_include_rules)) },
                minLines = 1,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = config.skipUrlRulesText,
                onValueChange = { v -> update { it.copy(skipUrlRulesText = v) } },
                label = { Text(stringResource(R.string.wave9_grabber_skip_rules)) },
                minLines = 1,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )
            SwitchRow(
                label = stringResource(R.string.wave9_grabber_skip_existing),
                checked = config.skipIfFileExists,
                onChange = { v -> update { it.copy(skipIfFileExists = v) } },
            )
            SwitchRow(
                label = stringResource(R.string.wave9_grabber_follow_pages),
                checked = config.followWebPages,
                onChange = { v -> update { it.copy(followWebPages = v) } },
            )
            SwitchRow(
                label = stringResource(R.string.wave9_grabber_probe_files),
                checked = config.probeRemoteFiles,
                onChange = { v -> update { it.copy(probeRemoteFiles = v) } },
            )
        }
    }
}

@Composable
private fun FiltersCard(
    config: LinkGrabberConfig,
    update: ((LinkGrabberConfig) -> LinkGrabberConfig) -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                value = config.fileNameQuery,
                onValueChange = { v -> update { it.copy(fileNameQuery = v) } },
                label = { Text(stringResource(R.string.wave9_grabber_filter_filename)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = config.regexQuery,
                    onValueChange = { v -> update { it.copy(regexQuery = v, useRegex = true) } },
                    label = { Text(stringResource(R.string.wave9_grabber_filter_regex)) },
                    isError = config.useRegex && !LinkGrabberFilter.isFilterValid(config),
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = config.useRegex,
                    onCheckedChange = { v -> update { it.copy(useRegex = v) } },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SizeBoundField(
                    label = stringResource(R.string.wave9_grabber_min_size),
                    bytes = config.minSizeBytes,
                    onBytesChange = { b -> update { it.copy(minSizeBytes = b) } },
                    modifier = Modifier.weight(1f),
                )
                SizeBoundField(
                    label = stringResource(R.string.wave9_grabber_max_size),
                    bytes = config.maxSizeBytes,
                    onBytesChange = { b -> update { it.copy(maxSizeBytes = b) } },
                    modifier = Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LongBoundField(
                    label = stringResource(R.string.wave9_grabber_min_time),
                    value = config.minDurationSeconds,
                    onValueChange = { v -> update { it.copy(minDurationSeconds = v) } },
                    modifier = Modifier.weight(1f),
                )
                LongBoundField(
                    label = stringResource(R.string.wave9_grabber_max_time),
                    value = config.maxDurationSeconds,
                    onValueChange = { v -> update { it.copy(maxDurationSeconds = v) } },
                    modifier = Modifier.weight(1f),
                )
            }
            OutlinedTextField(
                value = config.extensionRulesText,
                onValueChange = { v -> update { it.copy(extensionRulesText = v) } },
                label = { Text(stringResource(R.string.wave9_grabber_ext_rules)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (!LinkGrabberFilter.isFilterValid(config)) {
                Text(
                    text = stringResource(R.string.wave9_grabber_invalid_filter),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun KindChipRow(config: LinkGrabberConfig, update: ((LinkGrabberConfig) -> LinkGrabberConfig) -> Unit) {
    val kinds = listOf(
        null to R.string.wave9_grabber_kind_all,
        LinkKind.VIDEO to R.string.wave9_grabber_kind_video,
        LinkKind.AUDIO to R.string.wave9_grabber_kind_audio,
        LinkKind.IMAGE to R.string.wave9_grabber_kind_image,
        LinkKind.SUBTITLE to R.string.wave9_grabber_kind_subtitle,
        LinkKind.ARCHIVE to R.string.wave9_grabber_kind_archive,
        LinkKind.DOCUMENT to R.string.wave9_grabber_kind_doc,
        LinkKind.WEB_PAGE to R.string.wave9_grabber_kind_page,
        LinkKind.OTHER to R.string.wave9_grabber_kind_other,
    )
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        kinds.forEach { (kind, labelRes) ->
            val selected = if (kind == null) config.kinds.isEmpty() else kind in config.kinds
            FilterChip(
                selected = selected,
                onClick = {
                    if (kind == null) update { it.copy(kinds = emptySet()) }
                    else update {
                        val next = if (kind in it.kinds) it.kinds - kind else it.kinds + kind
                        it.copy(kinds = next)
                    }
                },
                label = { Text(stringResource(labelRes)) },
            )
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun SizeBoundField(label: String, bytes: Long?, onBytesChange: (Long?) -> Unit, modifier: Modifier = Modifier) {
    var text by remember(bytes) {
        mutableStateOf(bytes?.let { "%.2f".format(Locale.US, it / 1048576.0).trimEnd('0').trimEnd('.') } ?: "")
    }
    OutlinedTextField(
        value = text,
        onValueChange = { v ->
            text = v.filter { it.isDigit() || it == '.' }
            onBytesChange(text.toDoubleOrNull()?.let { (it * 1048576.0).toLong() })
        },
        label = { Text(label) },
        singleLine = true,
        modifier = modifier,
    )
}

@Composable
private fun LongBoundField(label: String, value: Long?, onValueChange: (Long?) -> Unit, modifier: Modifier = Modifier) {
    var text by remember(value) { mutableStateOf(value?.toString() ?: "") }
    OutlinedTextField(
        value = text,
        onValueChange = { v ->
            text = v.filter { it.isDigit() }
            onValueChange(text.toLongOrNull())
        },
        label = { Text(label) },
        singleLine = true,
        modifier = modifier,
    )
}

@Composable
private fun GrabbedLinkRow(
    link: GrabbedLink,
    fullFileName: Boolean,
    selected: Boolean,
    cloudItem: CloudGrabberItem? = null,
    onToggle: () -> Unit,
    onPreview: () -> Unit,
    onOpen: () -> Unit,
) {
    val selectable = cloudItem?.selectable ?: true
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (selectable) Modifier.clickable(onClick = onToggle) else Modifier)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Checkbox(checked = selected, onCheckedChange = { onToggle() }, enabled = selectable)
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = link.fileName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = if (fullFileName) 6 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (cloudItem != null && !cloudItem.selectable) {
                    Text(
                        text = cloudStateReason(cloudItem.state),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                val meta = buildList {
                    if (link.sizeBytes != null && link.sizeBytes > 0) add(formatSize(link.sizeBytes))
                    if (link.durationSeconds != null && link.durationSeconds > 0) add(formatDuration(link.durationSeconds))
                    link.mimeType?.substringBefore(';')?.takeIf { it.isNotBlank() }?.let(::add)
                    link.lastModifiedEpochMs?.let {
                        add(SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(it)))
                    }
                }.joinToString(" · ")
                if (meta.isNotEmpty()) {
                    Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (link.kind != LinkKind.WEB_PAGE || link.pageTitle != null) {
                    Text(
                        text = link.pageTitle ?: link.sourcePageUrl.orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = onPreview, modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 6.dp)) {
                        Icon(Icons.Filled.PlayCircle, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.wave9_grabber_preview), style = MaterialTheme.typography.labelSmall)
                    }
                    TextButton(onClick = onOpen, modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 6.dp)) {
                        Icon(Icons.Filled.OpenInBrowser, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.wave9_grabber_open), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun cloudStateReason(state: CloudGrabberItemState): String = stringResource(
    when (state) {
        CloudGrabberItemState.READY -> R.string.wave12_grabber_cloud_ready
        CloudGrabberItemState.BEARER_AUTH_REQUIRED -> R.string.wave12_grabber_cloud_bearer_required
        CloudGrabberItemState.RESTRICTED -> R.string.wave12_grabber_cloud_restricted
        CloudGrabberItemState.AUTH_REQUIRED -> R.string.wave12_grabber_cloud_auth_required
        CloudGrabberItemState.FAILED -> R.string.wave12_grabber_cloud_failed
        CloudGrabberItemState.UNSUPPORTED -> R.string.wave12_grabber_cloud_unsupported
    },
)

private fun formatSize(bytes: Long): String = when {
    bytes >= 1073741824L -> "%.2f GB".format(Locale.US, bytes / 1073741824.0)
    bytes >= 1048576L -> "%.2f MB".format(Locale.US, bytes / 1048576.0)
    bytes >= 1024L -> "%.1f KB".format(Locale.US, bytes / 1024.0)
    else -> "$bytes B"
}

private fun formatDuration(seconds: Long): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(Locale.US, h, m, s) else "%d:%02d".format(Locale.US, m, s)
}

private fun Int.ifEmptyCount(fallback: Int): Int = if (this > 0) this else fallback
