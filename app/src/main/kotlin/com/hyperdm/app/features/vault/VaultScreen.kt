package com.hyperdm.app.features.vault

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.R
import com.hyperdm.core.vault.PasswordIssue
import com.hyperdm.core.vault.PasswordStrengthLevel
import com.hyperdm.core.vault.PasswordValidationResult
import com.hyperdm.core.vault.VaultEntry
import com.hyperdm.core.vault.VaultFolder
import com.hyperdm.core.vault.VaultFolderFilter
import com.hyperdm.core.vault.VaultSortOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Wave 13 password vault screen (catalog 2.13.1 / 2.13.2 / 2.13.4, worker W13-06).
 *
 * States rendered: loading, locked (PIN / biometric unlock), empty, filtered-empty, error with
 * retry, list grouped by site (multi-account), entry editor with notes, folder chips and
 * strength meter, password generator panel, selection mode with confirmed bulk delete, and
 * CSV / encrypted backup export-import through the Storage Access Framework.
 *
 * Secret hygiene: passwords are hidden unless the user taps reveal, generated passwords are
 * hidden until revealed, PIN and backup passwords live only in local composable state and are
 * cleared after use, and no secret is written to logs or saved state.
 *
 * Accessibility: every icon button has a string content description, touch targets are at
 * least 48 dp, toggles use the switch role with a clickable row label, and all user-facing
 * text comes from `strings_wave13_vault.xml`.
 */
@Composable
fun VaultScreen(
    viewModel: VaultViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // W13-09: HyperDM's own unlock / PIN / vault editor fields must never be targeted by a
    // third-party autofill provider while this route is shown.
    val vaultRootView = LocalView.current
    DisposableEffect(vaultRootView) {
        val previous = vaultRootView.importantForAutofill
        vaultRootView.importantForAutofill =
            AutofillCompatHelper.importantForAutofillFor(AutofillSurface.VAULT_PRIVATE)
        onDispose { vaultRootView.importantForAutofill = previous }
    }

    val csvFileName = stringResource(R.string.vault_export_csv_file_name)
    val backupFileName = stringResource(R.string.vault_export_backup_file_name)

    // One-shot export/import session state; passwords are kept in memory only while a dialog
    // or picker is open and cleared right after the transfer is started.
    var pendingExportUri by remember { mutableStateOf<Uri?>(null) }
    var pendingExportPassword by remember { mutableStateOf("") }
    var pendingImportBytes by remember { mutableStateOf<ByteArray?>(null) }
    var showExportCsvConfirm by remember { mutableStateOf(false) }
    var backupDialog by remember { mutableStateOf<BackupDialogKind?>(null) }
    var backupPassword by remember { mutableStateOf("") }

    val createCsvDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        if (uri != null) {
            pendingExportUri = uri
            viewModel.exportCsv()
        }
    }
    val createBackupDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val password = pendingExportPassword
        pendingExportPassword = ""
        if (uri != null) {
            pendingExportUri = uri
            viewModel.exportBackup(password)
        }
    }
    val openCsvDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val text = withContext(Dispatchers.IO) { readText(context, uri) }
                if (text == null) viewModel.onTransferReadFailed() else viewModel.importCsv(text)
            }
        }
    }
    val openBackupDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val bytes = withContext(Dispatchers.IO) { readBytes(context, uri) }
                if (bytes == null) {
                    viewModel.onTransferReadFailed()
                } else {
                    pendingImportBytes = bytes
                    backupPassword = ""
                    backupDialog = BackupDialogKind.IMPORT
                }
            }
        }
    }

    // Writes the one-shot export payload produced by the ViewModel to the picked document.
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            val uri = pendingExportUri
            pendingExportUri = null
            if (uri != null) {
                val written = withContext(Dispatchers.IO) { writeEvent(context, uri, event) }
                if (!written) viewModel.onTransferWriteFailed()
            }
        }
    }

    // Lockout countdown and background auto-lock are driven by the W13-03 session clock.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START || event == Lifecycle.Event.ON_RESUME) {
                viewModel.onTimerTick()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val locked = uiState.lock as? VaultLockUiState.Locked
    val lockedOut = locked?.isLockedOut == true
    LaunchedEffect(lockedOut) {
        if (lockedOut) {
            while (true) {
                delay(1_000L)
                viewModel.onTimerTick()
            }
        }
    }

    BackHandler(enabled = uiState.editor != null || uiState.selectionMode) {
        when {
            uiState.editor != null -> viewModel.closeEditor()
            uiState.selectionMode -> viewModel.exitSelectionMode()
            else -> Unit
        }
    }

    when (val lock = uiState.lock) {
        VaultLockUiState.Loading -> VaultLoadingScreen(modifier)
        is VaultLockUiState.Locked -> VaultLockPanel(
            lock = lock,
            feedback = uiState.unlockFeedback,
            viewModel = viewModel,
            modifier = modifier,
        )
        is VaultLockUiState.Open, is VaultLockUiState.Unlocked -> {
            val editor = uiState.editor
            if (editor != null) {
                VaultEditorScreen(
                    editor = editor,
                    folders = uiState.folders,
                    viewModel = viewModel,
                    modifier = modifier,
                )
            } else {
                VaultListScreen(
                    state = uiState,
                    viewModel = viewModel,
                    onBack = onBack,
                    onExportCsv = { showExportCsvConfirm = true },
                    onExportBackup = {
                        backupPassword = ""
                        backupDialog = BackupDialogKind.EXPORT
                    },
                    onImportCsv = { openCsvDocument.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain")) },
                    onImportBackup = { openBackupDocument.launch(arrayOf("*/*")) },
                    modifier = modifier,
                )
            }
        }
    }

    val pendingDelete = uiState.pendingDelete
    if (pendingDelete != null && uiState.canAccessEntries) {
        VaultDeleteDialog(
            pending = pendingDelete,
            onConfirm = { viewModel.confirmDelete() },
            onDismiss = { viewModel.dismissDelete() },
        )
    }

    if (uiState.canAccessEntries) {
        if (showExportCsvConfirm) {
            VaultConfirmDialog(
                title = stringResource(R.string.vault_export_csv_title),
                body = stringResource(R.string.vault_export_csv_body),
                confirmLabel = stringResource(R.string.vault_confirm),
                onConfirm = {
                    showExportCsvConfirm = false
                    createCsvDocument.launch(csvFileName)
                },
                onDismiss = { showExportCsvConfirm = false },
            )
        }
        when (backupDialog) {
            BackupDialogKind.EXPORT -> VaultPasswordDialog(
                title = stringResource(R.string.vault_export_backup_title),
                body = stringResource(R.string.vault_export_backup_body),
                password = backupPassword,
                onPasswordChange = { backupPassword = it },
                confirmLabel = stringResource(R.string.vault_confirm),
                onConfirm = {
                    pendingExportPassword = backupPassword
                    backupPassword = ""
                    backupDialog = null
                    createBackupDocument.launch(backupFileName)
                },
                onDismiss = {
                    backupPassword = ""
                    backupDialog = null
                },
            )
            BackupDialogKind.IMPORT -> {
                val bytes = pendingImportBytes
                VaultPasswordDialog(
                    title = stringResource(R.string.vault_import_backup_title),
                    body = stringResource(R.string.vault_import_backup_body),
                    password = backupPassword,
                    onPasswordChange = { backupPassword = it },
                    confirmLabel = stringResource(R.string.vault_confirm),
                    onConfirm = {
                        val password = backupPassword
                        backupPassword = ""
                        backupDialog = null
                        pendingImportBytes = null
                        if (bytes != null) viewModel.importBackup(bytes, password)
                    },
                    onDismiss = {
                        backupPassword = ""
                        pendingImportBytes = null
                        backupDialog = null
                    },
                )
            }
            null -> Unit
        }
    }
}

private enum class BackupDialogKind { EXPORT, IMPORT }

private fun readText(context: android.content.Context, uri: Uri): String? = try {
    context.contentResolver.openInputStream(uri)?.use { stream ->
        stream.readBytes().toString(Charsets.UTF_8)
    }
} catch (_: Exception) {
    null
}

private fun readBytes(context: android.content.Context, uri: Uri): ByteArray? = try {
    context.contentResolver.openInputStream(uri)?.use { stream -> stream.readBytes() }
} catch (_: Exception) {
    null
}

private fun writeEvent(context: android.content.Context, uri: Uri, event: VaultTransferEvent): Boolean = try {
    val stream = context.contentResolver.openOutputStream(uri, "wt")
    if (stream == null) {
        false
    } else {
        stream.use { output ->
            when (event) {
                is VaultTransferEvent.SaveCsv -> output.write(event.csv.toByteArray(Charsets.UTF_8))
                is VaultTransferEvent.SaveBackup -> output.write(event.bytes)
            }
        }
        true
    }
} catch (_: Exception) {
    false
}

// ---------------------------------------------------------------------------------------------
// Lock / loading states
// ---------------------------------------------------------------------------------------------

@Composable
private fun VaultLoadingScreen(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircularProgressIndicator()
            Text(stringResource(R.string.vault_loading), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun VaultLockPanel(
    lock: VaultLockUiState.Locked,
    feedback: VaultUnlockFeedback?,
    viewModel: VaultViewModel,
    modifier: Modifier = Modifier,
) {
    var pin by remember { mutableStateOf("") }
    val lockedOut = lock.isLockedOut
    Column(
        modifier = modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Filled.Lock,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.vault_lock_title), style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.vault_lock_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        if (lock.pinEnabled) {
            OutlinedTextField(
                value = pin,
                onValueChange = { input -> pin = input.filter { it in '0'..'9' }.take(12) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.vault_lock_pin_label)) },
                singleLine = true,
                enabled = !lockedOut,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = {
                    val candidate = pin
                    pin = ""
                    viewModel.unlockWithPin(candidate)
                },
                enabled = !lockedOut && pin.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.vault_lock_unlock))
            }
        }
        if (lock.biometricEnabled && lock.biometricAvailable) {
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = { viewModel.unlockWithBiometric() },
                enabled = !lockedOut,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Icon(Icons.Filled.Fingerprint, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.vault_lock_unlock_biometric))
            }
        }
        if (lockedOut) {
            Spacer(Modifier.height(12.dp))
            val seconds = ((lock.lockoutRemainingMillis + 999L) / 1000L).toInt()
            Text(
                text = if (seconds > 0) {
                    stringResource(R.string.vault_lock_feedback_locked_out, seconds)
                } else {
                    stringResource(R.string.vault_lock_feedback_locked_out_short)
                },
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
        }
        val feedbackText: String? = if (feedback != null) vaultUnlockFeedbackText(feedback) else null
        if (feedbackText != null) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = feedbackText,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun vaultUnlockFeedbackText(feedback: VaultUnlockFeedback): String = when (feedback) {
    VaultUnlockFeedback.PinRequired -> stringResource(R.string.vault_lock_feedback_pin_required)
    is VaultUnlockFeedback.IncorrectPin ->
        stringResource(R.string.vault_lock_feedback_incorrect, feedback.remainingAttempts)
    is VaultUnlockFeedback.LockedOut -> stringResource(R.string.vault_lock_feedback_locked_out_short)
    is VaultUnlockFeedback.PinPolicyViolation ->
        stringResource(R.string.vault_lock_feedback_policy, pinPolicyReasonText(feedback.reason))
    is VaultUnlockFeedback.BiometricIssue -> when (feedback.issue) {
        VaultBiometricIssue.NOT_ENABLED -> stringResource(R.string.vault_lock_feedback_biometric_not_enabled)
        VaultBiometricIssue.UNAVAILABLE -> stringResource(R.string.vault_lock_feedback_biometric_unavailable)
        VaultBiometricIssue.FAILED -> stringResource(R.string.vault_lock_feedback_biometric_failed)
        VaultBiometricIssue.CANCELED -> stringResource(R.string.vault_lock_feedback_biometric_canceled)
    }
    VaultUnlockFeedback.Failed -> stringResource(R.string.vault_lock_feedback_failed)
}

@Composable
private fun pinPolicyReasonText(reason: VaultPinPolicyViolation): String = stringResource(
    when (reason) {
        VaultPinPolicyViolation.TOO_SHORT -> R.string.vault_lock_policy_too_short
        VaultPinPolicyViolation.TOO_LONG -> R.string.vault_lock_policy_too_long
        VaultPinPolicyViolation.NON_DIGIT -> R.string.vault_lock_policy_non_digit
        VaultPinPolicyViolation.TRIVIAL -> R.string.vault_lock_policy_trivial
    },
)

// ---------------------------------------------------------------------------------------------
// List screen
// ---------------------------------------------------------------------------------------------

@Composable
private fun VaultListScreen(
    state: VaultUiState,
    viewModel: VaultViewModel,
    onBack: () -> Unit,
    onExportCsv: () -> Unit,
    onExportBackup: () -> Unit,
    onImportCsv: () -> Unit,
    onImportBackup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val message = state.message
    val messageText: String? = if (message != null) vaultMessageText(message) else null
    LaunchedEffect(state.messageId, messageText) {
        if (messageText != null) {
            snackbarHostState.showSnackbar(messageText)
            viewModel.dismissMessage()
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            VaultListTopBar(
                state = state,
                viewModel = viewModel,
                onBack = onBack,
                onExportCsv = onExportCsv,
                onExportBackup = onExportBackup,
                onImportCsv = onImportCsv,
                onImportBackup = onImportBackup,
            )
        },
        floatingActionButton = {
            if (!state.selectionMode) {
                FloatingActionButton(onClick = { viewModel.openAddEditor() }) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = stringResource(R.string.vault_empty_add),
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            if (state.transferBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            OutlinedTextField(
                value = state.searchText,
                onValueChange = { viewModel.onSearchTextChanged(it) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                label = { Text(stringResource(R.string.vault_search_label)) },
                placeholder = { Text(stringResource(R.string.vault_search_placeholder)) },
                singleLine = true,
                leadingIcon = {
                    Icon(Icons.Filled.Search, contentDescription = null)
                },
                trailingIcon = if (state.searchText.isNotEmpty()) {
                    {
                        IconButton(onClick = { viewModel.onSearchTextChanged("") }) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.vault_search_clear),
                            )
                        }
                    }
                } else {
                    null
                },
            )
            VaultFilterRow(state = state, viewModel = viewModel)
            when (state.contentPhase) {
                VaultContentPhase.LOADING -> VaultLoadingScreen()
                VaultContentPhase.ERROR -> VaultStatusPanel(
                    title = stringResource(R.string.vault_load_error_title),
                    body = stringResource(R.string.vault_load_error_body),
                    actionLabel = stringResource(R.string.vault_retry),
                    onAction = { viewModel.retryLoad() },
                )
                VaultContentPhase.EMPTY -> VaultStatusPanel(
                    title = stringResource(R.string.vault_empty_title),
                    body = stringResource(R.string.vault_empty_body),
                    actionLabel = stringResource(R.string.vault_empty_add),
                    onAction = { viewModel.openAddEditor() },
                )
                VaultContentPhase.CONTENT -> {
                    if (state.isFilteredEmpty) {
                        VaultStatusPanel(
                            title = stringResource(R.string.vault_filtered_empty_title),
                            body = stringResource(R.string.vault_filtered_empty_body),
                            actionLabel = stringResource(R.string.vault_clear_filters),
                            onAction = { viewModel.clearFilters() },
                        )
                    } else {
                        VaultEntryList(state = state, viewModel = viewModel)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VaultListTopBar(
    state: VaultUiState,
    viewModel: VaultViewModel,
    onBack: () -> Unit,
    onExportCsv: () -> Unit,
    onExportBackup: () -> Unit,
    onImportCsv: () -> Unit,
    onImportBackup: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    if (state.selectionMode) {
        TopAppBar(
            title = { Text(stringResource(R.string.vault_selection_count, state.selectedCount)) },
            navigationIcon = {
                IconButton(onClick = { viewModel.exitSelectionMode() }) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.vault_selection_exit),
                    )
                }
            },
            actions = {
                IconButton(onClick = { viewModel.selectAllVisible() }) {
                    Icon(
                        imageVector = Icons.Filled.SelectAll,
                        contentDescription = stringResource(R.string.vault_selection_select_all),
                    )
                }
                IconButton(
                    onClick = { viewModel.requestBulkDelete() },
                    enabled = state.selectedCount > 0,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = stringResource(R.string.vault_selection_delete),
                    )
                }
            },
        )
    } else {
        TopAppBar(
            title = { Text(stringResource(R.string.vault_title)) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.vault_back),
                    )
                }
            },
            actions = {
                if (state.lock is VaultLockUiState.Unlocked) {
                    IconButton(onClick = { viewModel.lockNow() }) {
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = stringResource(R.string.vault_lock_now),
                        )
                    }
                }
                IconButton(onClick = { viewModel.openAddEditor() }) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = stringResource(R.string.vault_empty_add),
                    )
                }
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = stringResource(R.string.vault_more_actions),
                        )
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.vault_menu_export_csv)) },
                            enabled = !state.transferBusy,
                            onClick = {
                                menuOpen = false
                                onExportCsv()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.vault_menu_export_backup)) },
                            enabled = !state.transferBusy,
                            onClick = {
                                menuOpen = false
                                onExportBackup()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.vault_menu_import_csv)) },
                            enabled = !state.transferBusy,
                            onClick = {
                                menuOpen = false
                                onImportCsv()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.vault_menu_import_backup)) },
                            enabled = !state.transferBusy,
                            onClick = {
                                menuOpen = false
                                onImportBackup()
                            },
                        )
                    }
                }
            },
        )
    }
}

@Composable
private fun VaultFilterRow(state: VaultUiState, viewModel: VaultViewModel) {
    var sortOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = state.folderFilter == VaultFolderFilter.All,
                onClick = { viewModel.onFolderFilterSelected(VaultFolderFilter.All) },
                label = { Text(stringResource(R.string.vault_filter_all)) },
            )
            FilterChip(
                selected = state.folderFilter == VaultFolderFilter.Unfiled,
                onClick = { viewModel.onFolderFilterSelected(VaultFolderFilter.Unfiled) },
                label = { Text(stringResource(R.string.vault_filter_unfiled)) },
            )
            state.folders.forEach { folder ->
                val selected = state.folderFilter == VaultFolderFilter.InFolder(folder.id)
                FilterChip(
                    selected = selected,
                    onClick = { viewModel.onFolderFilterSelected(VaultFolderFilter.InFolder(folder.id)) },
                    label = { Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
        }
        Box {
            IconButton(onClick = { sortOpen = true }) {
                Icon(
                    imageVector = Icons.Filled.Sort,
                    contentDescription = stringResource(R.string.vault_sort),
                )
            }
            DropdownMenu(expanded = sortOpen, onDismissRequest = { sortOpen = false }) {
                VaultSortOrder.entries.forEach { order ->
                    DropdownMenuItem(
                        text = { Text(vaultSortLabel(order)) },
                        leadingIcon = {
                            if (state.sortOrder == order) {
                                Icon(Icons.Filled.Check, contentDescription = null)
                            } else {
                                Spacer(Modifier.size(24.dp))
                            }
                        },
                        onClick = {
                            sortOpen = false
                            viewModel.onSortOrderSelected(order)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun vaultSortLabel(order: VaultSortOrder): String = stringResource(
    when (order) {
        VaultSortOrder.TITLE_ASC -> R.string.vault_sort_title_asc
        VaultSortOrder.TITLE_DESC -> R.string.vault_sort_title_desc
        VaultSortOrder.SITE_ASC -> R.string.vault_sort_site_asc
        VaultSortOrder.RECENTLY_UPDATED -> R.string.vault_sort_recently_updated
        VaultSortOrder.RECENTLY_USED -> R.string.vault_sort_recently_used
    },
)

@Composable
private fun VaultEntryList(state: VaultUiState, viewModel: VaultViewModel) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 96.dp),
    ) {
        item(key = "count") {
            Text(
                text = stringResource(R.string.vault_list_count, state.totalEntryCount),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        state.siteGroups.forEach { group ->
            item(key = "site-${group.siteKey}") {
                VaultSiteGroupHeader(
                    group = group,
                    onAddAccount = if (state.selectionMode) {
                        null
                    } else {
                        { viewModel.openAddEditor(group.siteKey) }
                    },
                )
            }
            items(items = group.entries, key = { entry -> entry.id }) { entry ->
                VaultEntryRow(
                    entry = entry,
                    selectionMode = state.selectionMode,
                    selected = entry.id in state.selectedIds,
                    onOpen = { viewModel.openEditEditor(entry.id) },
                    onToggle = { viewModel.toggleSelection(entry.id) },
                    onLongPress = { viewModel.enterSelectionMode(entry.id) },
                    onDelete = { viewModel.requestDeleteEntry(entry.id) },
                )
            }
        }
    }
}

@Composable
private fun VaultSiteGroupHeader(group: VaultSiteGroup, onAddAccount: (() -> Unit)?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(start = 16.dp, end = 8.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = group.siteKey,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (group.isMultiAccount) {
                Text(
                    text = stringResource(R.string.vault_entry_accounts_count, group.entries.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (onAddAccount != null) {
            IconButton(onClick = onAddAccount) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = stringResource(R.string.vault_entry_add_account, group.siteKey),
                )
            }
        }
    }
    HorizontalDivider()
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VaultEntryRow(
    entry: VaultEntry,
    selectionMode: Boolean,
    selected: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onLongPress: () -> Unit,
    onDelete: () -> Unit,
) {
    val label = entry.title.ifBlank { entry.site }
    val clickLabel = stringResource(
        if (selectionMode) R.string.vault_entry_select else R.string.vault_entry_open,
        label,
    )
    val longClickLabel = stringResource(R.string.vault_entry_select, label)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .combinedClickable(
                onClickLabel = clickLabel,
                onLongClickLabel = longClickLabel,
                onClick = { if (selectionMode) onToggle() else onOpen() },
                onLongClick = { if (selectionMode) onToggle() else onLongPress() },
            )
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectionMode) {
            Checkbox(
                checked = selected,
                onCheckedChange = { onToggle() },
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp, vertical = 8.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = vaultEntrySecondaryLine(entry),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (entry.hasNotes) {
                Text(
                    text = stringResource(R.string.vault_entry_notes_badge),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        if (!selectionMode) {
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = stringResource(R.string.vault_entry_delete, label),
                )
            }
        }
    }
}

private fun vaultEntrySecondaryLine(entry: VaultEntry): String =
    if (entry.username.isBlank()) entry.site else "${entry.username} · ${entry.site}"

@Composable
private fun VaultStatusPanel(
    title: String,
    body: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onAction, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(actionLabel)
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Entry editor
// ---------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VaultEditorScreen(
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
            if (editor.error == VaultEditorError.SAVE_FAILED) {
                Text(
                    text = stringResource(R.string.vault_editor_error_save_failed),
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
private fun VaultDeleteDialog(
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
private fun VaultConfirmDialog(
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
private fun VaultPasswordDialog(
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
private fun vaultMessageText(message: VaultMessage): String = when (message) {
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
private fun vaultErrorText(error: VaultError): String = stringResource(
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
        VaultError.TRANSFER_FAILED -> R.string.vault_error_transfer_failed
    },
)
