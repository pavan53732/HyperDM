package com.hyperdm.app.features.backup

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.R
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.storage.backup.BackupCategory
import com.hyperdm.storage.backup.LocalDirectoryBackupDestination
import java.text.DateFormat
import java.util.Date

/**
 * Backup & Restore screen (2.18.1–2.18.12, 2.25.6): local SAF file, app folder, or extensible
 * custom REST destination; category checklist with Select All; AES-GCM password protection;
 * overwrite-previous-automatic toggle; explicit incomplete-backup warnings; restore checklist
 * with encrypted-backup password prompt and restart-free bookmark/site-settings restore.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScreen(onBack: () -> Unit) {
    val viewModel: BackupViewModel = hiltViewModel()
    val ui by viewModel.ui.collectAsStateWithLifecycle()

    var password by rememberSaveable { mutableStateOf("") }
    var confirmPassword by rememberSaveable { mutableStateOf("") }
    var passwordVisible by rememberSaveable { mutableStateOf(false) }
    var restUrl by rememberSaveable { mutableStateOf("") }
    var restToken by rememberSaveable { mutableStateOf("") }
    var unlockPassword by rememberSaveable { mutableStateOf("") }
    var showRestoreConfirm by remember { mutableStateOf(false) }

    val defaultTimestampName = LocalDirectoryBackupDestination.timestampedFileName(System.currentTimeMillis())
    val createLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri -> if (uri != null) viewModel.backupToLocalUri(uri, password.ifBlank { null }) }

    val openLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> if (uri != null) viewModel.loadRestoreFileFromUri(uri) }

    val passwordMismatch = password.isNotEmpty() && password != confirmPassword

    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = HyperDMSemanticColors.toolbar,
                    titleContentColor = HyperDMSemanticColors.onToolbar,
                    navigationIconContentColor = HyperDMSemanticColors.onToolbar,
                    actionIconContentColor = HyperDMSemanticColors.onToolbar,
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.browserdata_back),
                        )
                    }
                },
                title = {
                    Text(
                        stringResource(R.string.wave8_bk_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (ui.busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

            // 1. Destination
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.wave8_bk_destination), fontWeight = FontWeight.Bold)
                    DestinationRow(
                        label = stringResource(R.string.wave8_bk_dest_saf),
                        selected = ui.destinationMode == BackupDestinationMode.LOCAL_SAF_FILE,
                        onSelect = { viewModel.setDestinationMode(BackupDestinationMode.LOCAL_SAF_FILE) },
                    )
                    DestinationRow(
                        label = stringResource(R.string.wave8_bk_dest_app_folder),
                        selected = ui.destinationMode == BackupDestinationMode.APP_FOLDER,
                        onSelect = { viewModel.setDestinationMode(BackupDestinationMode.APP_FOLDER) },
                    )
                    DestinationRow(
                        label = stringResource(R.string.wave8_bk_dest_rest),
                        selected = ui.destinationMode == BackupDestinationMode.CUSTOM_REST,
                        onSelect = { viewModel.setDestinationMode(BackupDestinationMode.CUSTOM_REST) },
                    )
                    if (ui.destinationMode == BackupDestinationMode.CUSTOM_REST) {
                        OutlinedTextField(
                            value = restUrl,
                            onValueChange = { restUrl = it },
                            singleLine = true,
                            label = { Text(stringResource(R.string.wave8_bk_rest_url_label)) },
                            placeholder = { Text("https://backup.example.invalid/hyperdm") },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                        OutlinedTextField(
                            value = restToken,
                            onValueChange = { restToken = it },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            label = { Text(stringResource(R.string.wave8_bk_rest_token_label)) },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.wave8_bk_overwrite_auto), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                stringResource(R.string.wave8_bk_overwrite_auto_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(checked = ui.overwriteAuto, onCheckedChange = { viewModel.setOverwriteAuto(it) })
                    }
                }
            }

            // 2. Category checklist with Select All
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    val allSelected = ui.selectedCategories.size == BackupCategory.entries.size
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = allSelected,
                            onCheckedChange = { viewModel.setAllCategories(it) },
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            stringResource(R.string.wave8_bk_select_all),
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            stringResource(R.string.wave8_bk_categories_count, ui.selectedCategories.size, BackupCategory.entries.size),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    HorizontalDivider()
                    BackupCategory.entries.forEach { category ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = category in ui.selectedCategories,
                                onCheckedChange = { viewModel.toggleCategory(category) },
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(categoryLabel(category)))
                        }
                    }
                }
            }

            // 3. Password protection
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.padding(end = 6.dp))
                        Text(stringResource(R.string.wave8_bk_password_section), fontWeight = FontWeight.Bold)
                    }
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        singleLine = true,
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        label = { Text(stringResource(R.string.wave8_bk_password_label)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = confirmPassword,
                        onValueChange = { confirmPassword = it },
                        singleLine = true,
                        isError = passwordMismatch,
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        label = { Text(stringResource(R.string.wave8_bk_password_confirm)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { passwordVisible = !passwordVisible }) {
                            Text(
                                stringResource(
                                    if (passwordVisible) R.string.wave8_bk_hide_password else R.string.wave8_bk_show_password,
                                ),
                            )
                        }
                        Text(
                            stringResource(R.string.wave8_bk_password_optional_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (passwordMismatch) {
                        Text(
                            stringResource(R.string.wave8_bk_password_mismatch),
                            color = HyperDMSemanticColors.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            val canRunBackup = !ui.busy && ui.selectedCategories.isNotEmpty() && !passwordMismatch
            Button(
                enabled = canRunBackup,
                onClick = {
                    val pw = password.ifBlank { null }
                    when (ui.destinationMode) {
                        BackupDestinationMode.LOCAL_SAF_FILE -> createLauncher.launch(defaultTimestampName)
                        BackupDestinationMode.APP_FOLDER -> viewModel.backupToAppFolder(pw)
                        BackupDestinationMode.CUSTOM_REST -> viewModel.backupToRest(restUrl, restToken, pw)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.wave8_bk_run_backup)) }

            // 4. Status / incomplete warnings (incomplete is never shown as successful)
            ui.status?.let { status ->
                StatusCard(
                    status = status,
                    onDismiss = { viewModel.consumeStatus() },
                )
            }

            // 5. Password prompt for encrypted restore files
            if (ui.needsRestorePassword) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.wave8_bk_restore_password_title), fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.wave8_bk_restore_password_prompt))
                        OutlinedTextField(
                            value = unlockPassword,
                            onValueChange = { unlockPassword = it },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            label = { Text(stringResource(R.string.wave8_bk_password_label)) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = unlockPassword.isNotEmpty() && !ui.busy,
                                onClick = { viewModel.unlockPendingRestore(unlockPassword); unlockPassword = "" },
                            ) { Text(stringResource(R.string.wave8_bk_decrypt)) }
                            TextButton(
                                onClick = {
                                    unlockPassword = ""
                                    viewModel.dismissRestorePreview()
                                },
                            ) { Text(stringResource(R.string.browserdata_cancel)) }
                        }
                    }
                }
            }

            // 6. Restore preview + category selection
            val preview = ui.restorePreview
            if (preview != null) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.wave8_bk_restore_preview_title), fontWeight = FontWeight.Bold)
                        Text(
                            stringResource(
                                R.string.wave8_bk_restore_created_at,
                                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(preview.createdAtEpochMs)),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (preview.incomplete) {
                            WarningBanner(
                                title = stringResource(R.string.wave8_bk_incomplete_backup_banner),
                                body = stringResource(
                                    R.string.wave8_bk_source_incomplete_warning,
                                    preview.skippedFiles.size,
                                ),
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = ui.restoreCategories.size == preview.categories.size && preview.categories.isNotEmpty(),
                                onCheckedChange = { viewModel.setAllRestoreCategories(it) },
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.wave8_bk_select_all), fontWeight = FontWeight.Medium)
                        }
                        preview.categories.toList().sortedBy { it.ordinal }.forEach { category ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = category in ui.restoreCategories,
                                    onCheckedChange = { viewModel.toggleRestoreCategory(category) },
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(categoryLabel(category)))
                            }
                        }
                        Text(
                            stringResource(R.string.wave8_bk_no_restart_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = !ui.busy && ui.restoreCategories.isNotEmpty(),
                                onClick = { showRestoreConfirm = true },
                            ) { Text(stringResource(R.string.wave8_bk_restore_action)) }
                            TextButton(onClick = { viewModel.dismissRestorePreview() }) {
                                Text(stringResource(R.string.browserdata_cancel))
                            }
                        }
                    }
                }
            }

            // 7. Choose file for restore
            OutlinedButton(
                enabled = !ui.busy,
                onClick = { openLauncher.launch(arrayOf("*/*")) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.wave8_bk_choose_restore_file)) }
            TextButton(
                onClick = { viewModel.loadRestoreFromAppFolder() },
                enabled = !ui.busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.wave8_bk_restore_from_app_folder)) }
        }
    }

    if (showRestoreConfirm) {
        AlertDialog(
            onDismissRequest = { showRestoreConfirm = false },
            title = { Text(stringResource(R.string.wave8_bk_restore_confirm_title)) },
            text = { Text(stringResource(R.string.wave8_bk_restore_confirm_message, ui.restoreCategories.size)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRestoreConfirm = false
                        viewModel.restoreConfirmed()
                    },
                ) { Text(stringResource(R.string.wave8_bk_restore_action)) }
            },
            dismissButton = {
                TextButton(onClick = { showRestoreConfirm = false }) {
                    Text(stringResource(R.string.browserdata_cancel))
                }
            },
        )
    }
}

@Composable
private fun DestinationRow(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        RadioButton(selected = selected, onClick = onSelect)
        Spacer(Modifier.width(4.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun StatusCard(status: BackupUiStatus, onDismiss: () -> Unit) {
    when (status) {
        is BackupUiStatus.BackupComplete -> Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text(stringResource(R.string.wave8_bk_status_backup_complete), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                if (!status.location.isNullOrBlank()) {
                    Text(
                        status.location,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        is BackupUiStatus.BackupIncomplete -> Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.wave8_bk_status_backup_incomplete),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    stringResource(R.string.wave8_bk_incomplete_skipped_detail, status.skippedFiles.size),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodyMedium,
                )
                status.skippedFiles.take(8).forEach { name ->
                    Text("• $name", color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall)
                }
                if (status.skippedFiles.size > 8) {
                    Text(
                        stringResource(R.string.wave8_bk_and_more, status.skippedFiles.size - 8),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        is BackupUiStatus.RestoreComplete -> Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text(stringResource(R.string.wave8_bk_status_restore_complete), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.wave8_bk_restore_items_done, status.totalItems), style = MaterialTheme.typography.bodySmall)
            }
        }
        is BackupUiStatus.RestoreIncomplete -> Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        ) {
            Column(Modifier.padding(12.dp)) {
                Text(
                    stringResource(R.string.wave8_bk_status_restore_incomplete),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    stringResource(R.string.wave8_bk_restore_incomplete_detail, status.failedItems, status.skippedFiles),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        is BackupUiStatus.Error -> Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.errorContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                val msg = when (status.kind) {
                    BackupErrorKind.WRONG_PASSWORD_OR_CORRUPT -> R.string.wave8_bk_error_wrong_password
                    BackupErrorKind.PASSWORD_REQUIRED -> R.string.wave8_bk_error_password_required
                    BackupErrorKind.UNSUPPORTED_FILE -> R.string.wave8_bk_error_unsupported_file
                    BackupErrorKind.IO_FAILED -> R.string.wave8_bk_error_io
                    BackupErrorKind.INVALID_REST_URL -> R.string.wave8_bk_error_rest_url
                    BackupErrorKind.EMPTY_SELECTION -> R.string.wave8_bk_error_empty_selection
                }
                Text(
                    stringResource(msg),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.wave8_bk_dismiss))
                }
            }
        }
    }
}

@Composable
private fun WarningBanner(title: String, body: String) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(8.dp)) {
            Text(title, color = MaterialTheme.colorScheme.onErrorContainer, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
            Text(body, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun categoryLabel(category: BackupCategory): Int = when (category) {
    BackupCategory.BOOKMARKS -> R.string.wave8_bk_cat_bookmarks
    BackupCategory.HISTORY -> R.string.wave8_bk_cat_history
    BackupCategory.SITE_SETTINGS -> R.string.wave8_bk_cat_site_settings
    BackupCategory.SETTINGS -> R.string.wave8_bk_cat_settings
    BackupCategory.SAVED_PAGES -> R.string.wave8_bk_cat_saved_pages
}
