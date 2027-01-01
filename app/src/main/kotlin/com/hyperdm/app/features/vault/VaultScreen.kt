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
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Sort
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
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.R
import com.hyperdm.core.vault.VaultEntry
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

    if (uiState.keyInvalidated) {
        VaultConfirmDialog(
            title = stringResource(R.string.vault_key_invalidated_title),
            body = stringResource(R.string.vault_key_invalidated_body),
            confirmLabel = stringResource(R.string.vault_key_invalidated_reset_action),
            onConfirm = { viewModel.confirmResetInvalidatedVault() },
            onDismiss = { viewModel.dismissKeyInvalidatedDialog() },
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











