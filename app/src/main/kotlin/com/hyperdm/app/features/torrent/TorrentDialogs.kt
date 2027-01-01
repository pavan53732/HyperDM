package com.hyperdm.app.features.torrent

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.hyperdm.app.R
import com.hyperdm.app.ui.resolve
import com.hyperdm.downloads.torrent.TorrentFileEntry
import com.hyperdm.downloads.torrent.TorrentJobState
import com.hyperdm.downloads.torrent.TorrentPriority
import kotlin.math.roundToInt

private val TouchTarget = 48.dp

@Composable
internal fun AddTorrentDialog(
    state: TorrentUiState,
    viewModel: TorrentViewModel,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val errorText = state.addInputError?.toUiText()?.resolve()

    val torrentFilePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val bytes = runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream -> readTorrentBytes(stream) }
            }.getOrNull()
            if (bytes != null) {
                viewModel.addTorrentFileBytes(bytes)
                onDismiss()
            } else {
                viewModel.onTorrentFileReadFailed()
            }
        }
    }

    val saveFolderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            if (persistTreePermission(context, uri)) {
                viewModel.setSaveFolder(uri.toString())
            } else {
                viewModel.onFolderPermissionFailed()
            }
        }
    }

    val autoSaveFolderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            if (persistTreePermission(context, uri)) {
                viewModel.setAutoSaveFolder(uri.toString())
            } else {
                viewModel.onFolderPermissionFailed()
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!state.isAdding) onDismiss() },
        title = { Text(stringResource(R.string.w11_add_title)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = state.addInput,
                    onValueChange = viewModel::onAddInputChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.w11_add_input_label)) },
                    isError = errorText != null,
                    supportingText = if (errorText != null) {
                        {
                            // W11-10 F-05: the add-field error is announced when it appears.
                            Text(
                                errorText,
                                modifier = Modifier.semantics {
                                    liveRegion = LiveRegionMode.Polite
                                },
                            )
                        }
                    } else {
                        null
                    },
                    minLines = 2,
                    maxLines = 4,
                    enabled = !state.engineUnavailable,
                )

                OutlinedButton(
                    onClick = { torrentFilePicker.launch(arrayOf("*/*")) },
                    enabled = !state.isAdding && !state.engineUnavailable,
                    modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget),
                ) {
                    Icon(Icons.Filled.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.w11_add_file), modifier = Modifier.padding(start = 6.dp))
                }

                SwitchRow(
                    label = stringResource(R.string.w11_add_start_paused),
                    checked = state.addStartPaused,
                    onCheckedChange = viewModel::setAddStartPaused,
                    enabled = !state.engineUnavailable,
                )

                Text(
                    text = stringResource(R.string.w11_add_boundary_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = stringResource(R.string.w11_add_boundary_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SwitchRow(
                    label = stringResource(R.string.w11_add_boundary_first),
                    checked = state.prioritizeFirstPiece,
                    onCheckedChange = viewModel::setPrioritizeFirstPiece,
                    enabled = !state.engineUnavailable,
                )
                SwitchRow(
                    label = stringResource(R.string.w11_add_boundary_last),
                    checked = state.prioritizeLastPiece,
                    onCheckedChange = viewModel::setPrioritizeLastPiece,
                    enabled = !state.engineUnavailable,
                )

                Text(
                    text = stringResource(R.string.w11_add_save_folder_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                val saveFolderName = state.saveFolderUri?.let { torrentFolderDisplayName(it) }
                Text(
                    text = if (saveFolderName != null) {
                        stringResource(R.string.w11_add_save_folder_chosen, saveFolderName)
                    } else {
                        stringResource(R.string.w11_add_save_folder_default)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = { saveFolderPicker.launch(state.saveFolderUri?.let(Uri::parse)) },
                        enabled = !state.engineUnavailable,
                        modifier = Modifier.heightIn(min = TouchTarget),
                    ) {
                        Text(stringResource(R.string.w11_add_save_folder_choose))
                    }
                    if (state.saveFolderUri != null) {
                        TextButton(
                            onClick = { viewModel.setSaveFolder(null) },
                            enabled = !state.engineUnavailable,
                            modifier = Modifier.heightIn(min = TouchTarget),
                        ) {
                            Text(stringResource(R.string.w11_add_save_folder_clear))
                        }
                    }
                }

                Text(
                    text = stringResource(R.string.w11_add_auto_save_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = stringResource(R.string.w11_add_auto_save_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val autoSaveFolderName = state.autoSaveFolderUri?.let { torrentFolderDisplayName(it) }
                Text(
                    text = if (autoSaveFolderName != null) {
                        stringResource(R.string.w11_add_auto_save_folder_chosen, autoSaveFolderName)
                    } else {
                        stringResource(R.string.w11_add_auto_save_folder_none)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = {
                            autoSaveFolderPicker.launch(state.autoSaveFolderUri?.let(Uri::parse))
                        },
                        enabled = !state.engineUnavailable,
                        modifier = Modifier.heightIn(min = TouchTarget),
                    ) {
                        Text(stringResource(R.string.w11_add_auto_save_folder_choose))
                    }
                    if (state.autoSaveFolderUri != null) {
                        TextButton(
                            onClick = { viewModel.setAutoSaveFolder(null) },
                            enabled = !state.engineUnavailable,
                            modifier = Modifier.heightIn(min = TouchTarget),
                        ) {
                            Text(stringResource(R.string.w11_add_auto_save_folder_clear))
                        }
                    }
                }
                SwitchRow(
                    label = stringResource(R.string.w11_add_auto_save_title),
                    checked = state.autoSaveEnabled,
                    onCheckedChange = viewModel::setAutoSaveEnabled,
                    enabled = !state.engineUnavailable,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { if (viewModel.submitAddText()) onDismiss() },
                enabled = state.canSubmitAdd,
                modifier = Modifier.heightIn(min = TouchTarget),
            ) {
                Text(
                    stringResource(
                        if (state.isAdding) R.string.w11_add_in_progress else R.string.w11_add_submit,
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !state.isAdding,
                modifier = Modifier.heightIn(min = TouchTarget),
            ) {
                Text(stringResource(R.string.w11_cancel))
            }
        },
    )
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val stateText = stringResource(
        if (checked) R.string.w11_switch_on else R.string.w11_switch_off,
    )
    // W11-10 F-06: the whole row is one switch control with its label merged in and a spoken
    // on/off state; the trailing Switch is decorative so TalkBack does not see two controls.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = TouchTarget)
            .toggleable(
                value = checked,
                role = Role.Switch,
                enabled = enabled,
                onValueChange = onCheckedChange,
            )
            .semantics(mergeDescendants = true) { stateDescription = stateText },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

@Composable
internal fun TorrentFilesDialog(
    job: TorrentJobState,
    isBusy: Boolean,
    engineUnavailable: Boolean,
    viewModel: TorrentViewModel,
    onDismiss: () -> Unit,
) {
    var priorityMenuIndex by remember(job.id) { mutableStateOf<Int?>(null) }
    val filesEnabled = !isBusy && !engineUnavailable
    val folders = remember(job.files) { TorrentListProjection.fileFolders(job.files) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.w11_detail_title),
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    text = job.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.w11_status_description, stringResource(job.status.labelRes)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val saveFolder = job.saveDirectory?.let { torrentFolderDisplayName(it) }
                    ?: stringResource(R.string.w11_folder_default)
                Text(
                    text = stringResource(R.string.w11_detail_save_folder, saveFolder),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (job.files.isEmpty()) {
                    Text(
                        text = stringResource(R.string.w11_detail_no_files),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                } else {
                    Text(
                        text = stringResource(R.string.w11_detail_files_count, job.files.size),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = { viewModel.setAllFilePriorities(job.id, TorrentPriority.NORMAL) },
                            enabled = filesEnabled,
                            modifier = Modifier.heightIn(min = TouchTarget),
                        ) {
                            Text(stringResource(R.string.w11_detail_select_all_files))
                        }
                        TextButton(
                            onClick = { viewModel.setAllFilePriorities(job.id, TorrentPriority.SKIP) },
                            enabled = filesEnabled,
                            modifier = Modifier.heightIn(min = TouchTarget),
                        ) {
                            Text(stringResource(R.string.w11_detail_skip_all_files))
                        }
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        folders.forEach { folder ->
                            item(key = "folder:${folder.folderPath}") {
                                Text(
                                    text = folder.folderPath.ifEmpty {
                                        stringResource(R.string.w11_folder_root)
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                            items(
                                items = folder.files,
                                key = { file -> "file:${file.index}" },
                            ) { file ->
                                FileEntryRow(
                                    jobId = job.id,
                                    file = file,
                                    enabled = filesEnabled,
                                    menuOpen = priorityMenuIndex == file.index,
                                    onMenuOpenChange = { isOpen: Boolean ->
                                        priorityMenuIndex = if (isOpen) file.index else null
                                    },
                                    onToggleSelected = { viewModel.toggleFileSelected(job.id, file) },
                                    onPriority = { priority ->
                                        priorityMenuIndex = null
                                        viewModel.setFilePriority(job.id, file.index, priority)
                                    },
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.heightIn(min = TouchTarget),
                    ) {
                        Text(stringResource(R.string.w11_close))
                    }
                }
            }
        }
    }
}

@Composable
private fun FileEntryRow(
    jobId: String,
    file: TorrentFileEntry,
    enabled: Boolean,
    menuOpen: Boolean,
    onMenuOpenChange: (Boolean) -> Unit,
    onToggleSelected: () -> Unit,
    onPriority: (TorrentPriority) -> Unit,
) {
    val context = LocalContext.current
    val name = TorrentListProjection.fileName(file)
    val priorityLabel = stringResource(file.priority.labelRes)
    val selectDescription = stringResource(R.string.w11_detail_file_select_cd, name)
    val priorityDescription = stringResource(R.string.w11_priority_menu_cd, name, priorityLabel)
    val percent = (file.progress * 100f).roundToInt()
    val progressDescription = stringResource(R.string.w11_detail_file_progress_cd, name, percent)

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = file.isSelected,
                onCheckedChange = { onToggleSelected() },
                enabled = enabled,
                modifier = Modifier.semantics { contentDescription = selectDescription },
            )
            Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = if (file.isSelected) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(
                            R.string.w11_detail_file_size,
                            formatByteCount(context, file.sizeBytes),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (file.isComplete) {
                        Icon(
                            Icons.Filled.Check,
                            contentDescription = stringResource(R.string.w11_detail_file_complete),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                    } else if (percent > 0) {
                        Text(
                            text = stringResource(R.string.w11_detail_file_progress, percent),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Box {
                TextButton(
                    onClick = { onMenuOpenChange(true) },
                    enabled = enabled,
                    modifier = Modifier
                        .heightIn(min = TouchTarget)
                        .semantics { contentDescription = priorityDescription },
                ) {
                    Text(priorityLabel)
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { onMenuOpenChange(false) },
                ) {
                    TorrentPriority.entries.forEach { priority ->
                        DropdownMenuItem(
                            text = { Text(stringResource(priority.labelRes)) },
                            onClick = { onPriority(priority) },
                            trailingIcon = {
                                if (priority == file.priority) {
                                    Icon(Icons.Filled.Check, contentDescription = null)
                                }
                            },
                            modifier = Modifier.heightIn(min = TouchTarget),
                        )
                    }
                }
            }
        }
        if (file.progress > 0f) {
            // W11-10 F-07: the per-file progress bar has a named progress semantics and is thick
            // enough to read (8 dp instead of the previous 3 dp hairline).
            LinearProgressIndicator(
                progress = { file.progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .semantics {
                        contentDescription = progressDescription
                        progressBarRangeInfo = ProgressBarRangeInfo(file.progress, 0f..1f)
                    },
            )
        }
    }
}

@Composable
internal fun RemoveTorrentDialog(
    pending: TorrentRemovalRequest,
    jobs: List<TorrentJobState>,
    onKeepFiles: () -> Unit,
    onDeleteFiles: () -> Unit,
    onCancel: () -> Unit,
) {
    val single = jobs.singleOrNull()?.takeIf { pending.jobIds.size == 1 }
    val title = if (single != null) {
        stringResource(R.string.w11_remove_title)
    } else {
        stringResource(R.string.w11_remove_title_bulk, pending.jobIds.size)
    }
    val body = if (single != null) {
        stringResource(R.string.w11_remove_body_single, single.displayName)
    } else {
        stringResource(R.string.w11_remove_body_bulk)
    }

    Dialog(onDismissRequest = onCancel) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(text = title, style = MaterialTheme.typography.headlineSmall)
                Text(text = body, style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = stringResource(R.string.w11_remove_delete_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = onKeepFiles,
                    modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget),
                ) {
                    Text(stringResource(R.string.w11_remove_keep_files))
                }
                Button(
                    onClick = onDeleteFiles,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget),
                ) {
                    Text(stringResource(R.string.w11_remove_delete_files))
                }
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget),
                ) {
                    Text(stringResource(R.string.w11_cancel))
                }
            }
        }
    }
}

/** Persists the read/write grant for a SAF tree so the engine can use the folder later. */
internal fun persistTreePermission(context: Context, uri: Uri): Boolean = runCatching {
    context.contentResolver.takePersistableUriPermission(
        uri,
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
    )
}.isSuccess

/** System-localized short size, e.g. "1.4 MB". */
internal fun formatByteCount(context: Context, bytes: Long): String =
    Formatter.formatShortFileSize(context, bytes.coerceAtLeast(0L))
