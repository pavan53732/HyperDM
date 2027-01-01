package com.hyperdm.app.features.vault

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
import com.hyperdm.core.vault.PasswordIssue
import com.hyperdm.core.vault.PasswordStrengthLevel
import com.hyperdm.core.vault.PasswordValidationResult
import com.hyperdm.core.vault.VaultFolder

// ---------------------------------------------------------------------------------------------
// Entry editor
// ---------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VaultEditorScreen(
    editor: VaultEditorState,
    folders: List<VaultFolder>,
    viewModel: VaultViewModel,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(
                            if (editor.isNew) R.string.vault_editor_new_title else R.string.vault_editor_edit_title,
                        ),
                    )
                },
                navigationIcon = {
                    IconButton(onClick = { viewModel.closeEditor() }) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.vault_close),
                        )
                    }
                },
                actions = {
                    TextButton(
                        onClick = { viewModel.saveEditor() },
                        enabled = !editor.isSaving,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(
                                if (editor.isSaving) R.string.vault_editor_saving else R.string.vault_save,
                            ),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (editor.isSaving) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            OutlinedTextField(
                value = editor.site,
                onValueChange = { viewModel.onEditorSiteChanged(it) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.vault_editor_site_label)) },
                singleLine = true,
                isError = editor.error == VaultEditorError.SITE_REQUIRED,
                supportingText = if (editor.error == VaultEditorError.SITE_REQUIRED) {
                    { Text(stringResource(R.string.vault_editor_error_site_required)) }
                } else {
                    null
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            OutlinedTextField(
                value = editor.title,
                onValueChange = { viewModel.onEditorTitleChanged(it) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.vault_editor_title_label)) },
                placeholder = { Text(stringResource(R.string.vault_editor_title_placeholder)) },
                singleLine = true,
            )
            OutlinedTextField(
                value = editor.username,
                onValueChange = { viewModel.onEditorUsernameChanged(it) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.vault_editor_username_label)) },
                singleLine = true,
            )
            val validation = editor.validation
            OutlinedTextField(
                value = editor.password,
                onValueChange = { viewModel.onEditorPasswordChanged(it) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.vault_editor_password_label)) },
                singleLine = true,
                visualTransformation = if (editor.passwordVisible) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    IconButton(onClick = { viewModel.toggleEditorPasswordVisibility() }) {
                        Icon(
                            imageVector = if (editor.passwordVisible) {
                                Icons.Filled.VisibilityOff
                            } else {
                                Icons.Filled.Visibility
                            },
                            contentDescription = stringResource(
                                if (editor.passwordVisible) {
                                    R.string.vault_editor_hide_password
                                } else {
                                    R.string.vault_editor_show_password
                                },
                            ),
                        )
                    }
                },
                supportingText = if (validation != null) {
                    { VaultPasswordStrengthSummary(validation) }
                } else {
                    null
                },
            )
            OutlinedButton(
                onClick = { viewModel.openGenerator() },
                enabled = editor.generator == null,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Icon(Icons.Filled.Key, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.vault_editor_generate))
            }
            val generator = editor.generator
            if (generator != null) {
                VaultGeneratorPanel(generator = generator, viewModel = viewModel)
            }
            OutlinedTextField(
                value = editor.notes,
                onValueChange = { viewModel.onEditorNotesChanged(it) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.vault_editor_notes_label)) },
                minLines = 3,
            )
            Text(
                text = stringResource(R.string.vault_editor_folder_label),
                style = MaterialTheme.typography.titleSmall,
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = editor.folderId == null,
                    onClick = { viewModel.onEditorFolderSelected(null) },
                    label = { Text(stringResource(R.string.vault_editor_folder_none)) },
                )
                folders.forEach { folder ->
                    FilterChip(
                        selected = editor.folderId == folder.id,
                        onClick = { viewModel.onEditorFolderSelected(folder.id) },
                        label = { Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
            val editorErrorRes = when (editor.error) {
                VaultEditorError.SAVE_FAILED -> R.string.vault_editor_error_save_failed
                VaultEditorError.AUTH_REQUIRED -> R.string.vault_editor_error_auth_required
                VaultEditorError.KEY_INVALIDATED -> R.string.vault_editor_error_key_invalidated
                else -> null
            }
            if (editorErrorRes != null) {
                Text(
                    text = stringResource(editorErrorRes),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Button(
                onClick = { viewModel.saveEditor() },
                enabled = !editor.isSaving,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(
                        if (editor.isSaving) R.string.vault_editor_saving else R.string.vault_save,
                    ),
                )
            }
        }
    }
}

@Composable
private fun VaultPasswordStrengthSummary(validation: PasswordValidationResult) {
    val level = validation.strength
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        LinearProgressIndicator(
            progress = { strengthFraction(level) },
            modifier = Modifier.fillMaxWidth().height(6.dp),
            color = strengthColor(level),
        )
        Text(
            text = stringResource(R.string.vault_strength_label, strengthLabel(level)),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!validation.isValid) {
            val labels = ArrayList<String>(4)
            for (issue in validation.issues) {
                labels += issueLabel(issue)
            }
            Text(
                text = stringResource(R.string.vault_password_issues, labels.joinToString(", ")),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

private fun strengthFraction(level: PasswordStrengthLevel): Float = when (level) {
    PasswordStrengthLevel.VERY_WEAK -> 0.2f
    PasswordStrengthLevel.WEAK -> 0.4f
    PasswordStrengthLevel.FAIR -> 0.6f
    PasswordStrengthLevel.GOOD -> 0.8f
    PasswordStrengthLevel.STRONG -> 1f
}

@Composable
private fun strengthColor(level: PasswordStrengthLevel): Color = when (level) {
    PasswordStrengthLevel.VERY_WEAK, PasswordStrengthLevel.WEAK -> MaterialTheme.colorScheme.error
    PasswordStrengthLevel.FAIR -> MaterialTheme.colorScheme.tertiary
    PasswordStrengthLevel.GOOD, PasswordStrengthLevel.STRONG -> MaterialTheme.colorScheme.primary
}

@Composable
private fun strengthLabel(level: PasswordStrengthLevel): String = stringResource(
    when (level) {
        PasswordStrengthLevel.VERY_WEAK -> R.string.vault_strength_very_weak
        PasswordStrengthLevel.WEAK -> R.string.vault_strength_weak
        PasswordStrengthLevel.FAIR -> R.string.vault_strength_fair
        PasswordStrengthLevel.GOOD -> R.string.vault_strength_good
        PasswordStrengthLevel.STRONG -> R.string.vault_strength_strong
    },
)

@Composable
private fun issueLabel(issue: PasswordIssue): String = stringResource(
    when (issue) {
        PasswordIssue.TOO_SHORT -> R.string.vault_issue_too_short
        PasswordIssue.TOO_LONG -> R.string.vault_issue_too_long
        PasswordIssue.MISSING_LOWERCASE -> R.string.vault_issue_missing_lowercase
        PasswordIssue.MISSING_UPPERCASE -> R.string.vault_issue_missing_uppercase
        PasswordIssue.MISSING_DIGIT -> R.string.vault_issue_missing_digit
        PasswordIssue.MISSING_SYMBOL -> R.string.vault_issue_missing_symbol
    },
)

// ---------------------------------------------------------------------------------------------
// Generator panel
// ---------------------------------------------------------------------------------------------

@Composable
private fun VaultGeneratorPanel(generator: VaultGeneratorState, viewModel: VaultViewModel) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.vault_generator_title),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { viewModel.closeGenerator() }) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.vault_generator_close),
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { viewModel.onGeneratorLengthChanged(generator.settings.length - 1) },
                    enabled = generator.settings.length > VaultGeneratorSettings.MIN_LENGTH,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Remove,
                        contentDescription = stringResource(R.string.vault_generator_length_decrease),
                    )
                }
                Text(
                    text = stringResource(R.string.vault_generator_length, generator.settings.length),
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyLarge,
                )
                IconButton(
                    onClick = { viewModel.onGeneratorLengthChanged(generator.settings.length + 1) },
                    enabled = generator.settings.length < VaultGeneratorSettings.MAX_LENGTH,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = stringResource(R.string.vault_generator_length_increase),
                    )
                }
            }
            VaultToggleRow(
                label = stringResource(R.string.vault_generator_lowercase),
                checked = generator.settings.includeLowercase,
                onCheckedChange = { viewModel.onGeneratorLowercaseToggled(it) },
            )
            VaultToggleRow(
                label = stringResource(R.string.vault_generator_uppercase),
                checked = generator.settings.includeUppercase,
                onCheckedChange = { viewModel.onGeneratorUppercaseToggled(it) },
            )
            VaultToggleRow(
                label = stringResource(R.string.vault_generator_digits),
                checked = generator.settings.includeDigits,
                onCheckedChange = { viewModel.onGeneratorDigitsToggled(it) },
            )
            VaultToggleRow(
                label = stringResource(R.string.vault_generator_symbols),
                checked = generator.settings.includeSymbols,
                onCheckedChange = { viewModel.onGeneratorSymbolsToggled(it) },
            )
            VaultToggleRow(
                label = stringResource(R.string.vault_generator_exclude_ambiguous),
                checked = generator.settings.excludeAmbiguous,
                onCheckedChange = { viewModel.onGeneratorExcludeAmbiguousToggled(it) },
            )
            val error = generator.error
            if (error != null) {
                Text(
                    text = stringResource(
                        if (error == VaultGeneratorError.NO_CHARACTER_CLASS) {
                            R.string.vault_generator_error_no_class
                        } else {
                            R.string.vault_generator_error_invalid
                        },
                    ),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            val generated = generator.generated
            if (generated != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (generator.revealed) {
                            generated
                        } else {
                            stringResource(R.string.vault_password_hidden)
                        },
                        modifier = Modifier.weight(1f),
                        fontFamily = if (generator.revealed) FontFamily.Monospace else FontFamily.Default,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    IconButton(onClick = { viewModel.toggleGeneratorReveal() }) {
                        Icon(
                            imageVector = if (generator.revealed) {
                                Icons.Filled.VisibilityOff
                            } else {
                                Icons.Filled.Visibility
                            },
                            contentDescription = stringResource(
                                if (generator.revealed) {
                                    R.string.vault_generator_hide
                                } else {
                                    R.string.vault_generator_show
                                },
                            ),
                        )
                    }
                }
                if (!generator.revealed) {
                    Text(
                        text = stringResource(R.string.vault_generator_preview_hidden),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = stringResource(R.string.vault_generator_entropy, generator.entropyBits.toInt()),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { viewModel.regenerateGeneratedPassword() },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.vault_generator_regenerate))
                    }
                    Button(
                        onClick = { viewModel.applyGeneratedPassword() },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.vault_generator_use))
                    }
                }
            } else {
                Button(
                    onClick = { viewModel.regenerateGeneratedPassword() },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.vault_generator_regenerate))
                }
            }
        }
    }
}

@Composable
private fun VaultToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
        )
        Switch(checked = checked, onCheckedChange = null)
    }
}

// ---------------------------------------------------------------------------------------------
// Dialogs
// ---------------------------------------------------------------------------------------------

@Composable
internal fun VaultDeleteDialog(
    pending: VaultPendingDelete,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (pending.isBulk) {
                    stringResource(R.string.vault_delete_bulk_title, pending.count)
                } else {
                    stringResource(R.string.vault_delete_single_title)
                },
            )
        },
        text = {
            Text(
                if (pending.isBulk) {
                    stringResource(R.string.vault_delete_bulk_body, pending.count)
                } else {
                    stringResource(R.string.vault_delete_single_body, pending.label)
                },
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.vault_delete_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.vault_cancel))
            }
        },
    )
}

@Composable
internal fun VaultConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.vault_cancel))
            }
        },
    )
}

@Composable
internal fun VaultPasswordDialog(
    title: String,
    body: String,
    password: String,
    onPasswordChange: (String) -> Unit,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(body, style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = password,
                    onValueChange = onPasswordChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.vault_backup_password_label)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = password.isNotEmpty(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.vault_cancel))
            }
        },
    )
}

// ---------------------------------------------------------------------------------------------
// Message text
// ---------------------------------------------------------------------------------------------

@Composable
internal fun vaultMessageText(message: VaultMessage): String = when (message) {
    is VaultMessage.EntrySaved -> stringResource(R.string.vault_message_saved, message.title)
    is VaultMessage.Deleted -> if (message.count == 1) {
        stringResource(R.string.vault_message_deleted_one)
    } else {
        stringResource(R.string.vault_message_deleted_many, message.count)
    }
    is VaultMessage.Imported -> if (message.skippedCount > 0) {
        stringResource(R.string.vault_message_imported_skipped, message.entryCount, message.skippedCount)
    } else {
        stringResource(R.string.vault_message_imported, message.entryCount)
    }
    is VaultMessage.ExportReady -> when (message.kind) {
        VaultTransferKind.CSV -> stringResource(R.string.vault_message_export_ready_csv, message.entryCount)
        VaultTransferKind.ENCRYPTED_BACKUP ->
            stringResource(R.string.vault_message_export_ready_backup, message.entryCount)
    }
    is VaultMessage.Failure -> vaultErrorText(message.error)
}

@Composable
internal fun vaultErrorText(error: VaultError): String = stringResource(
    when (error) {
        VaultError.LOAD_FAILED -> R.string.vault_error_load
        VaultError.SAVE_FAILED -> R.string.vault_error_save
        VaultError.DELETE_FAILED -> R.string.vault_error_delete
        VaultError.ENTRY_NOT_FOUND -> R.string.vault_error_entry_not_found
        VaultError.IMPORT_FAILED -> R.string.vault_error_import_failed
        VaultError.EXPORT_FAILED -> R.string.vault_error_export_failed
        VaultError.EMPTY_INPUT -> R.string.vault_error_empty_input
        VaultError.UNRECOGNIZED_FORMAT -> R.string.vault_error_unrecognized_format
        VaultError.MALFORMED_INPUT -> R.string.vault_error_malformed_input
        VaultError.TOO_LARGE -> R.string.vault_error_too_large
        VaultError.PASSWORD_REQUIRED -> R.string.vault_error_password_required
        VaultError.WEAK_PASSWORD -> R.string.vault_error_weak_password
        VaultError.WRONG_PASSWORD_OR_CORRUPT -> R.string.vault_error_wrong_password_or_corrupt
        VaultError.UNSUPPORTED_FORMAT -> R.string.vault_error_unsupported_format
        VaultError.CRYPTO_UNAVAILABLE -> R.string.vault_error_crypto_unavailable
        VaultError.AUTH_REQUIRED -> R.string.vault_error_auth_required
        VaultError.KEY_INVALIDATED -> R.string.vault_error_key_invalidated
        VaultError.TRANSFER_FAILED -> R.string.vault_error_transfer_failed
    },
)
