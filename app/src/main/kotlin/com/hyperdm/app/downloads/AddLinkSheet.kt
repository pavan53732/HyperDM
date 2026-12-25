package com.hyperdm.app.downloads

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
import com.hyperdm.app.features.downloadeditor.DownloadEditorOrigin
import com.hyperdm.app.features.downloadeditor.FilenameExtensionEditor
import com.hyperdm.app.features.downloadeditor.MultiLinkBatchParser
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.app.ui.theme.data
import com.hyperdm.downloads.DownloadFileTypes
import com.hyperdm.downloads.LinkBatchParser
import com.hyperdm.downloads.TransferPreferencesModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 1DM-style download editor: link with copy/share, referer page, save-as name with extension,
 * detected size, destination with inline free space, wrapping option chips wired to the real
 * transfer preferences, a parts slider (1-32), download/upload speed limits, and a 48 dp bottom
 * action bar with ADD / CANCEL / CONNECT.
 *
 * The raw link never appears in logs or diagnostics. Only the host label is shown in errors.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AddLinkSheet(
    destinationLabel: String,
    storage: Pair<Long, Long>?,
    options: TransferPreferencesModel,
    isSupported: (String) -> Boolean,
    probe: suspend (String) -> LinkProbe?,
    onOptionsChange: (TransferPreferencesModel) -> Unit,
    onDismiss: () -> Unit,
    onAdd: suspend (
        urls: List<String>,
        fileName: String?,
        referrer: String?,
        moveAfter: Boolean,
        options: TransferPreferencesModel,
        origin: DownloadEditorOrigin,
    ) -> Boolean,
    initialUrl: String = "",
    initialFileName: String = "",
    initialReferrer: String = "",
    editing: Boolean = false,
    moveAfterDownload: Boolean = false,
    onMoveAfterDownloadChange: (Boolean) -> Unit = {},
    origin: DownloadEditorOrigin = DownloadEditorOrigin.MANUAL,
) {
    // Deliberately not rememberSaveable: a typed URL must not survive process death.
    var url by remember { mutableStateOf(initialUrl) }
    var referrer by remember { mutableStateOf(initialReferrer) }
    var fileName by remember { mutableStateOf(initialFileName) }
    var submitting by remember { mutableStateOf(false) }
    var connecting by remember { mutableStateOf(false) }
    var connectionError by remember { mutableStateOf(false) }
    var probeResult by remember { mutableStateOf<LinkProbe?>(null) }
    var probedUrl by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // ModalBottomSheet measures content with unbounded height, so the scroll area is bounded
    // explicitly to keep the bottom action bar on screen at every display size.
    val sheetHeight = (LocalConfiguration.current.screenHeightDp * 0.88f).dp
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // Text with two or more http(s) links becomes a batch: ADD adds every parsed link (2.9.3).
    val parsedLinks = remember(url, editing) {
        if (editing) {
            emptyList()
        } else {
            (LinkBatchParser.parse(url) + MultiLinkBatchParser.parse(url).links).distinct()
        }
    }
    val batchMode = parsedLinks.size > 1
    val singleValid = isSupported(url)
    val valid = if (batchMode) true else singleValid
    val showUrlError = !batchMode && url.isNotBlank() && !singleValid
    val referrerError = referrer.isNotBlank() && !isSupported(referrer)

    // Ask the server for the size and suggested name after the user pauses typing.
    LaunchedEffect(url) {
        val link = url.trim()
        connectionError = false
        if (batchMode || !isSupported(link)) {
            probeResult = null
            probedUrl = ""
            return@LaunchedEffect
        }
        delay(350)
        val result = probe(link)
        probeResult = result
        probedUrl = link
        val suggested = result?.suggestedFileName
        if (fileName.isBlank() && !suggested.isNullOrBlank()) {
            fileName = suggested
        }
    }

    val suggestedName = probeResult?.suggestedFileName
    val extension = remember(url, suggestedName, fileName, editing) {
        if (editing) {
            DownloadFileTypes.extensionFrom(fileName) ?: DownloadFileTypes.extensionFrom(url)
        } else {
            DownloadFileTypes.detectExtension(fileName, suggestedName, url)
        }
    }
    // The website gave no usable extension: offer the quick file-type picker (2.9.4).
    val showExtensionPicker = !batchMode && valid &&
        DownloadFileTypes.needsExtensionPicker(url, suggestedName)
    val detectedSize = remember(url, probeResult, probedUrl) {
        if (probedUrl != url.trim()) null else probeResult?.contentLength
    }
    val probing = !batchMode && singleValid && probedUrl != url.trim()

    fun resolvedFileName(): String? {
        val typed = fileName.trim().takeIf { it.isNotEmpty() } ?: return null
        val picked = extension ?: run {
            // 2.9.4: rank a missing extension from the probed HEAD Content-Type, without
            // silently guessing one when the MIME type is unknown.
            val mime = probeResult?.mimeType
            if (FilenameExtensionEditor.extensionForMime(mime) == null) return typed
            val ranked = FilenameExtensionEditor.resolve(
                typed,
                suggestedName,
                url.trim(),
                mime,
            )
            ".${ranked.fileName.substringAfterLast('.')}"
        }
        return if (DownloadFileTypes.extensionFrom(typed) == null) "$typed$picked" else typed
    }

    fun applyPickedExtension(type: DownloadFileTypes.Type) {
        val base = fileName.ifBlank {
            suggestedName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }
                ?: url.trim().substringBefore('#').substringBefore('?').substringAfterLast('/')
                    .substringBeforeLast('.', "")
                    .ifBlank { "download" }
        }
        fileName = DownloadFileTypes.applyExtension(base, type.extension)
    }

    fun submit(connectFirst: Boolean) {
        if (!valid || submitting || connecting || referrerError) return
        onOptionsChange(options)
        val urls = if (batchMode) parsedLinks else listOf(url.trim())
        if (connectFirst) {
            connecting = true
            connectionError = false
            scope.launch {
                val result = probe(urls.first())
                connecting = false
                if (result == null) {
                    connectionError = true
                    return@launch
                }
                submitting = true
                if (
                    !onAdd(
                        urls,
                        resolvedFileName(),
                        referrer.trim().takeIf { it.isNotEmpty() },
                        moveAfterDownload,
                        options,
                        origin,
                    )
                ) {
                    submitting = false
                }
            }
        } else {
            submitting = true
            scope.launch {
                if (
                    !onAdd(
                        urls,
                        resolvedFileName(),
                        referrer.trim().takeIf { it.isNotEmpty() },
                        moveAfterDownload,
                        options,
                        origin,
                    )
                ) {
                    submitting = false
                }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!submitting && !connecting) onDismiss() },
        sheetState = sheetState,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .height(sheetHeight)
                .padding(horizontal = 15.dp),
        ) {
            Text(
                stringResource(
                    if (editing) R.string.downloads_edit_title else R.string.downloads_editor_title,
                ),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = 5.dp, bottom = 5.dp),
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // --- Link with copy / share actions --------------------------------------
                EditorLabel(stringResource(R.string.downloads_link_label))
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    singleLine = !batchMode,
                    maxLines = if (batchMode) 5 else 1,
                    enabled = !editing,
                    isError = showUrlError,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Next,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (showUrlError) {
                    Text(
                        stringResource(R.string.downloads_url_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = HyperDMSemanticColors.error,
                    )
                }
                if (batchMode) {
                    Text(
                        stringResource(R.string.downloads_batch_detected, parsedLinks.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!editing) {
                        IconButton(
                            onClick = {
                                val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                                val text = clipboard?.primaryClip
                                    ?.takeIf { it.itemCount > 0 }
                                    ?.getItemAt(0)
                                    ?.coerceToText(context)
                                    ?.toString()
                                    ?.trim()
                                    .orEmpty()
                                if (text.isNotEmpty()) {
                                    url = text
                                } else {
                                    Toast.makeText(context, R.string.downloads_clipboard_empty, Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                Icons.Filled.ContentPaste,
                                contentDescription = stringResource(R.string.downloads_paste_action),
                            )
                        }
                    }
                    val hasLink = url.isNotBlank()
                    IconButton(
                        onClick = {
                            val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(
                                android.content.ClipData.newPlainText("download link", url.trim()),
                            )
                            Toast.makeText(context, R.string.downloads_link_copied, Toast.LENGTH_SHORT).show()
                        },
                        enabled = hasLink,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            Icons.Filled.ContentCopy,
                            contentDescription = stringResource(R.string.downloads_link_copy),
                        )
                    }
                    IconButton(
                        onClick = {
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, url.trim())
                            }
                            try {
                                context.startActivity(
                                    Intent.createChooser(send, context.getString(R.string.downloads_link_share)),
                                )
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(
                                    context,
                                    R.string.downloads_no_share_app,
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                        enabled = hasLink,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            Icons.Filled.Share,
                            contentDescription = stringResource(R.string.downloads_link_share),
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = when {
                            batchMode -> ""
                            probing -> stringResource(R.string.downloads_size_probing)
                            detectedSize != null -> stringResource(
                                R.string.downloads_size_detected,
                                formatSize(detectedSize),
                            )
                            valid -> stringResource(R.string.downloads_size_unknown)
                            else -> ""
                        },
                        style = MaterialTheme.typography.data,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }

                // --- Referer page -------------------------------------------------------
                EditorLabel(stringResource(R.string.downloads_referrer_label))
                OutlinedTextField(
                    value = referrer,
                    onValueChange = { referrer = it },
                    singleLine = true,
                    isError = referrerError,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Next,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (referrerError) {
                    Text(
                        stringResource(R.string.downloads_referrer_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = HyperDMSemanticColors.error,
                    )
                }

                // --- Save as with extension (single link only) -------------------------
                if (!batchMode) {
                    EditorLabel(
                        if (extension != null) {
                            stringResource(R.string.downloads_save_as_with_ext, extension)
                        } else {
                            stringResource(R.string.downloads_save_as_label)
                        },
                    )
                    OutlinedTextField(
                        value = fileName,
                        onValueChange = { fileName = it },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (showExtensionPicker) {
                        EditorLabel(stringResource(R.string.downloads_file_type_label))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            DownloadFileTypes.PICKER.forEach { type ->
                                val current = DownloadFileTypes.extensionFrom(fileName)
                                FilterChip(
                                    selected = current == type.extension,
                                    onClick = { applyPickedExtension(type) },
                                    label = { Text(type.extension.removePrefix(".").uppercase()) },
                                    leadingIcon = if (current == type.extension) {
                                        { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                    } else {
                                        null
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                    }
                }

                // --- Destination with inline free space ---------------------------------
                StorageRow(destinationLabel = destinationLabel, storage = storage)

                // --- Option chips, wired to real preferences ----------------------------
                EditorLabel(stringResource(R.string.downloads_options_label))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    OptionChip(
                        label = stringResource(R.string.downloads_option_wifi_only),
                        checked = options.wifiOnly,
                    ) { onOptionsChange(options.copy(wifiOnly = it)) }
                    OptionChip(
                        label = stringResource(R.string.downloads_option_retry),
                        checked = options.retryOnFailure,
                    ) { onOptionsChange(options.copy(retryOnFailure = it)) }
                    OptionChip(
                        label = stringResource(R.string.downloads_option_proxy),
                        checked = options.useProxy,
                    ) { onOptionsChange(options.copy(useProxy = it)) }
                    OptionChip(
                        label = stringResource(R.string.downloads_option_hidden),
                        checked = options.hiddenFile,
                    ) { onOptionsChange(options.copy(hiddenFile = it)) }
                    OptionChip(
                        label = stringResource(R.string.downloads_option_advanced),
                        checked = options.advancedMethod,
                    ) { onOptionsChange(options.copy(advancedMethod = it)) }
                    if (!editing) {
                        OptionChip(
                            label = stringResource(R.string.downloads_move_after),
                            checked = moveAfterDownload,
                        ) { onMoveAfterDownloadChange(it) }
                    }
                }

                // --- Parts slider 1-32 --------------------------------------------------
                SliderRow(
                    label = stringResource(R.string.downloads_parts_label),
                    valueText = stringResource(R.string.downloads_parts_value, options.segments),
                ) {
                    Slider(
                        value = options.segments.toFloat(),
                        onValueChange = {
                            onOptionsChange(
                                options.copy(
                                    segments = it.roundToInt().coerceIn(
                                        TransferPreferencesModel.MIN_SEGMENTS,
                                        TransferPreferencesModel.MAX_SEGMENTS,
                                    ),
                                ),
                            )
                        },
                        valueRange = TransferPreferencesModel.MIN_SEGMENTS.toFloat()..
                            TransferPreferencesModel.MAX_SEGMENTS.toFloat(),
                        steps = TransferPreferencesModel.MAX_SEGMENTS -
                            TransferPreferencesModel.MIN_SEGMENTS - 1,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                // --- Download and upload speed limits -----------------------------------
                SpeedLimitRow(
                    label = stringResource(R.string.downloads_download_limit_label),
                    kbps = options.downloadLimitKbps,
                    onChange = { onOptionsChange(options.copy(downloadLimitKbps = it)) },
                )
                SpeedLimitRow(
                    label = stringResource(R.string.downloads_upload_limit_label),
                    kbps = options.uploadLimitKbps,
                    onChange = { onOptionsChange(options.copy(uploadLimitKbps = it)) },
                )

                if (connectionError) {
                    Text(
                        stringResource(R.string.downloads_connect_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = HyperDMSemanticColors.error,
                    )
                }
                Spacer(Modifier.width(1.dp))
            }

            // --- Bottom action bar: ADD / CANCEL / CONNECT, 48 dp each -------------------
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onDismiss,
                    enabled = !submitting && !connecting,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.downloads_cancel))
                }
                OutlinedButton(
                    onClick = { submit(connectFirst = false) },
                    enabled = valid && !referrerError && !submitting && !connecting,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.downloads_action_add))
                }
                Button(
                    onClick = { submit(connectFirst = true) },
                    enabled = valid && !referrerError && !submitting && !connecting,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) {
                    Text(
                        if (connecting) {
                            stringResource(R.string.downloads_connecting)
                        } else {
                            stringResource(R.string.downloads_action_connect)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun EditorLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 5.dp),
    )
}

@Composable
private fun OptionChip(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val state = stringResource(if (checked) R.string.downloads_sheet_selected else R.string.downloads_sheet_not_selected)
    FilterChip(
        selected = checked,
        onClick = { onChange(!checked) },
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = if (checked) {
            { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
        } else {
            null
        },
        modifier = Modifier
            .heightIn(min = 48.dp)
            .semantics {
                stateDescription = state
            },
    )
}

@Composable
private fun SliderRow(label: String, valueText: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(
                valueText,
                style = MaterialTheme.typography.data,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        content()
    }
}

/** Discrete speed limits from unlimited to 32 MiB/s. */
private val SpeedStepsKbps = listOf(0, 64, 128, 256, 512, 1024, 2048, 4096, 8192, 16384, 32768)

@Composable
private fun SpeedLimitRow(label: String, kbps: Int, onChange: (Int) -> Unit) {
    val index = remember(kbps) {
        val exact = SpeedStepsKbps.indexOf(kbps)
        if (exact >= 0) exact else SpeedStepsKbps.indexOfLast { it <= kbps }.coerceAtLeast(0)
    }
    val unlimitedLabel = stringResource(R.string.downloads_speed_unlimited)
    val valueLabel = if (kbps <= 0) unlimitedLabel else formatSpeedLimit(kbps)
    SliderRow(
        label = label,
        valueText = valueLabel,
    ) {
        Slider(
            value = index.toFloat(),
            onValueChange = { onChange(SpeedStepsKbps[it.roundToInt().coerceIn(0, SpeedStepsKbps.lastIndex)]) },
            valueRange = 0f..SpeedStepsKbps.lastIndex.toFloat(),
            steps = SpeedStepsKbps.size - 2,
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = label
                    stateDescription = valueLabel
                },
        )
    }
}

/** Storage path with free space inline, e.g. "Downloads/HyperDM   6.48 GB / 9.70 GB · 66% free". */
@Composable
private fun StorageRow(destinationLabel: String, storage: Pair<Long, Long>?) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                stringResource(R.string.downloads_storage_location),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                destinationLabel,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = if (storage == null || storage.second <= 0) {
                stringResource(R.string.downloads_storage_unavailable)
            } else {
                val (free, total) = storage
                stringResource(
                    R.string.downloads_storage_space,
                    formatSize(free),
                    formatSize(total),
                    (free * 100 / total).toInt(),
                )
            },
            style = MaterialTheme.typography.data,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
        )
    }
}

private fun formatSize(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> "%.2f GB".format(bytes / 1_000_000_000.0)
    bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1_000_000.0)
    bytes >= 1_000 -> "%.0f KB".format(bytes / 1_000.0)
    else -> "$bytes B"
}

private fun formatSpeedLimit(kbps: Int): String = when {
    kbps >= 1024 -> "%.0f MB/s".format(kbps / 1024.0)
    else -> "$kbps KB/s"
}
