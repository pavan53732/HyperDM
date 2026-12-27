package com.hyperdm.app.features.userscripts

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.R
import com.hyperdm.browser.userscript.ScriptPermissionChangeReason
import com.hyperdm.browser.userscript.UserscriptInstallError
import com.hyperdm.core.userscript.UserscriptGrantMode
import com.hyperdm.core.userscript.UserscriptLimits
import com.hyperdm.core.userscript.UserscriptParseError
import com.hyperdm.core.userscript.UserscriptRunAt
import com.hyperdm.storage.userscript.UserscriptInstallRejectReason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.text.DateFormat
import java.util.Date

/** Navigation route of the userscript manager screen. */
const val USERSCRIPT_MANAGER_ROUTE: String = "userscripts"

/** Navigation route of the read-only userscript help screen. */
const val USERSCRIPT_HELP_ROUTE: String = "userscripts/help"

/**
 * Contract for the app-shortcut wiring owned by the Captain (MainActivity/manifest).
 *
 * The shortcut intent carries [EXTRA_OPEN_USERSCRIPTS] as a boolean extra; MainActivity maps it
 * to [USERSCRIPT_MANAGER_ROUTE] when the user opens the shortcut.
 */
object UserscriptShortcutContract {
    const val EXTRA_OPEN_USERSCRIPTS: String = "com.hyperdm.app.extra.OPEN_USERSCRIPTS"
    const val ROUTE: String = USERSCRIPT_MANAGER_ROUTE
    val labelRes: Int = R.string.usr_shortcut_label
    val longLabelRes: Int = R.string.usr_shortcut_long_label
}

/**
 * Entry point for the userscript manager route. The Captain supplies the view model backed by
 * the real engine/store adapters; [onBack] pops the route and [onOpenHelp] navigates to
 * [USERSCRIPT_HELP_ROUTE].
 */
@Composable
fun UserscriptManagerEntry(
    viewModel: UserscriptManagerViewModel,
    onBack: () -> Unit,
    onOpenHelp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.load() }

    if (state.logsScriptId != null) {
        BackHandler { viewModel.closeLogs() }
        UserscriptLogsScreen(
            state = state,
            onBack = { viewModel.closeLogs() },
            onRefresh = { viewModel.refreshLogs() },
            onClearScriptLogs = { viewModel.clearLogsForCurrentScript() },
            onClearAllLogs = { viewModel.clearAllLogs() },
            modifier = modifier,
        )
        return
    }

    val snackbarHostState = remember { SnackbarHostState() }
    val noticeText = state.notice?.let { noticeText(it) }
    LaunchedEffect(state.notice) {
        if (noticeText != null) {
            snackbarHostState.showSnackbar(noticeText)
            viewModel.consumeNotice()
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            UserscriptTopBar(
                title = stringResource(R.string.usr_title),
                onBack = onBack,
                actions = {
                    IconButton(onClick = onOpenHelp) {
                        Icon(
                            imageVector = Icons.Filled.List,
                            contentDescription = stringResource(R.string.usr_action_help),
                        )
                    }
                    IconButton(onClick = { viewModel.checkForUpdates() }) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = stringResource(R.string.usr_action_check_updates),
                        )
                    }
                    IconButton(onClick = { viewModel.requestClearAll() }) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = stringResource(R.string.usr_action_clear_all),
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            when {
                state.loading && state.scripts.isEmpty() -> UserscriptLoading()
                state.loadError && state.scripts.isEmpty() -> UserscriptLoadError(onRetry = { viewModel.retryLoad() })
                state.scripts.isEmpty() -> UserscriptEmpty(onInstall = { viewModel.openInstallInput() })
                else -> UserscriptList(
                    state = state,
                    onInstall = { viewModel.openInstallInput() },
                    onToggleEnabled = { id, enabled -> viewModel.setScriptEnabled(id, enabled) },
                    onUninstall = { id -> viewModel.uninstallScript(id) },
                    onOpenLogs = { id -> viewModel.openLogs(id) },
                    onReviewUpdate = { id -> viewModel.openUpdateReview(id) },
                    onCheckUpdates = { viewModel.checkForUpdates() },
                )
            }
        }
    }

    if (state.installInputOpen) {
        UserscriptInstallInputDialog(
            parseErrors = state.installParseErrors,
            onDismiss = { viewModel.closeInstallInput() },
            onReview = { source -> viewModel.prepareInstall(source) },
        )
    }

    state.installReview?.let { review ->
        UserscriptInstallReviewDialog(
            review = review,
            busy = state.installBusy,
            onApprove = { viewModel.approveInstall() },
            onCancel = { viewModel.cancelInstall() },
        )
    }

    state.updateReview?.let { review ->
        UserscriptUpdateReviewDialog(
            review = review,
            busy = state.updating,
            onApprove = { viewModel.approvePendingUpdate() },
            onDecline = { viewModel.declinePendingUpdate() },
            onDismiss = { viewModel.dismissUpdateReview() },
        )
    }

    state.clearPrompt?.let { prompt ->
        UserscriptClearDialog(
            prompt = prompt,
            busy = state.clearing,
            onConfirm = { viewModel.confirmClearAll() },
            onCancel = { viewModel.cancelClearAll() },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UserscriptTopBar(
    title: String,
    onBack: () -> Unit,
    actions: @Composable () -> Unit = {},
) {
    TopAppBar(
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.usr_action_back),
                )
            }
        },
        actions = { actions() },
        colors = TopAppBarDefaults.topAppBarColors(),
    )
}

@Composable
private fun UserscriptLoading() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator()
        Spacer(Modifier.size(16.dp))
        Text(text = stringResource(R.string.usr_loading), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun UserscriptLoadError(onRetry: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(imageVector = Icons.Filled.Warning, contentDescription = null)
        Spacer(Modifier.size(12.dp))
        Text(
            text = stringResource(R.string.usr_load_error),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.size(12.dp))
        Button(
            onClick = onRetry,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.usr_action_retry))
        }
    }
}

@Composable
private fun UserscriptEmpty(onInstall: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text = stringResource(R.string.usr_empty_title), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.size(8.dp))
        Text(text = stringResource(R.string.usr_empty_body), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.size(16.dp))
        Button(
            onClick = onInstall,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Icon(imageVector = Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.usr_action_install))
        }
    }
}

@Composable
private fun UserscriptList(
    state: UserscriptManagerUiState,
    onInstall: () -> Unit,
    onToggleEnabled: (String, Boolean) -> Unit,
    onUninstall: (String) -> Unit,
    onOpenLogs: (String) -> Unit,
    onReviewUpdate: (String) -> Unit,
    onCheckUpdates: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "install") {
            Button(
                onClick = onInstall,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Icon(imageVector = Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.usr_action_install))
            }
        }
        items(state.scripts, key = { it.id }) { script ->
            UserscriptRow(
                script = script,
                enabled = !state.updating,
                onToggleEnabled = onToggleEnabled,
                onUninstall = onUninstall,
                onOpenLogs = onOpenLogs,
                onReviewUpdate = onReviewUpdate,
                onCheckUpdates = onCheckUpdates,
            )
        }
        if (state.loadError) {
            item(key = "load-error") {
                Text(
                    text = stringResource(R.string.usr_load_error),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun UserscriptRow(
    script: UserscriptSummary,
    enabled: Boolean,
    onToggleEnabled: (String, Boolean) -> Unit,
    onUninstall: (String) -> Unit,
    onOpenLogs: (String) -> Unit,
    onReviewUpdate: (String) -> Unit,
    onCheckUpdates: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        tonalElevation = 1.dp,
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = script.name,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    text = stringResource(
                        if (script.enabled) R.string.usr_state_enabled else R.string.usr_state_paused,
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.size(4.dp))
            Text(
                text = script.version?.let { stringResource(R.string.usr_version_format, it) }
                    ?: stringResource(R.string.usr_version_unknown),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = stringResource(R.string.usr_run_at_value, runAtLabel(script.runAt)),
                style = MaterialTheme.typography.bodySmall,
            )
            script.description?.takeIf { it.isNotBlank() }?.let { description ->
                Spacer(Modifier.size(4.dp))
                Text(text = description, style = MaterialTheme.typography.bodyMedium)
            }
            if (script.hasPendingUpdate) {
                Spacer(Modifier.size(4.dp))
                val pendingVersion = script.pendingUpdateVersion
                val pendingText = if (pendingVersion != null) {
                    stringResource(
                        if (script.pendingApprovalRequired) {
                            R.string.usr_pending_update_approval
                        } else {
                            R.string.usr_pending_update_plain
                        },
                        pendingVersion,
                    )
                } else {
                    stringResource(R.string.usr_pending_update_unknown_version)
                }
                Text(
                    text = pendingText,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.size(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { onToggleEnabled(script.id, !script.enabled) },
                    enabled = enabled,
                ) {
                    Icon(
                        imageVector = if (script.enabled) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = stringResource(
                            if (script.enabled) R.string.usr_action_pause_script else R.string.usr_action_enable_script,
                            script.name,
                        ),
                    )
                }
                IconButton(
                    onClick = { onOpenLogs(script.id) },
                    enabled = enabled,
                ) {
                    Icon(
                        imageVector = Icons.Filled.List,
                        contentDescription = stringResource(R.string.usr_action_view_logs, script.name),
                    )
                }
                if (script.canCheckForUpdates) {
                    IconButton(
                        onClick = onCheckUpdates,
                        enabled = enabled,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = stringResource(R.string.usr_action_check_updates),
                        )
                    }
                }
                if (script.hasPendingUpdate && script.pendingApprovalRequired) {
                    TextButton(
                        onClick = { onReviewUpdate(script.id) },
                        enabled = enabled,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.usr_label_review_update))
                    }
                }
                Spacer(Modifier.weight(1f))
                IconButton(
                    onClick = { onUninstall(script.id) },
                    enabled = enabled,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = stringResource(R.string.usr_action_uninstall_script, script.name),
                    )
                }
            }
        }
    }
}

@Composable
private fun UserscriptInstallInputDialog(
    parseErrors: List<UserscriptParseError>,
    onDismiss: () -> Unit,
    onReview: (String) -> Unit,
) {
    var source by rememberSaveable { mutableStateOf("") }
    var importError by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                when (val outcome = readImportedSource(context, uri)) {
                    is ImportOutcome.Text -> {
                        source = outcome.text
                        importError = null
                    }

                    ImportOutcome.TooLarge -> importError = "too-large"
                    ImportOutcome.Failed -> importError = "failed"
                }
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.usr_install_dialog_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = source,
                    onValueChange = { source = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.usr_install_source_label)) },
                    placeholder = { Text(stringResource(R.string.usr_install_source_hint)) },
                    minLines = 4,
                    maxLines = 8,
                )
                OutlinedButton(
                    onClick = { picker.launch(arrayOf("text/plain", "application/javascript", "*/*")) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.usr_install_import_file))
                }
                importError?.let { error ->
                    Text(
                        text = stringResource(
                            if (error == "too-large") {
                                R.string.usr_install_import_too_large
                            } else {
                                R.string.usr_install_import_failed
                            },
                        ),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (parseErrors.isNotEmpty()) {
                    HorizontalDivider()
                    Text(
                        text = stringResource(R.string.usr_install_parse_errors_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    parseErrors.forEach { error ->
                        Text(
                            text = parseErrorText(error),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onReview(source) },
                enabled = source.isNotBlank(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.usr_install_review_action))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.usr_action_cancel))
            }
        },
    )
}

@Composable
private fun UserscriptInstallReviewDialog(
    review: UserscriptInstallReview,
    busy: Boolean,
    onApprove: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onCancel() },
        title = { Text(stringResource(R.string.usr_review_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(text = stringResource(R.string.usr_review_intro), style = MaterialTheme.typography.bodyMedium)
                ReviewField(stringResource(R.string.usr_review_name), review.name)
                review.version?.let { ReviewField(stringResource(R.string.usr_review_version), it) }
                review.description?.takeIf { it.isNotBlank() }?.let {
                    ReviewField(stringResource(R.string.usr_review_description), it)
                }
                review.author?.takeIf { it.isNotBlank() }?.let {
                    ReviewField(stringResource(R.string.usr_review_author), it)
                }
                review.namespace?.takeIf { it.isNotBlank() }?.let {
                    ReviewField(stringResource(R.string.usr_review_namespace), it)
                }
                ReviewField(stringResource(R.string.usr_review_run_at), runAtLabel(review.runAt))
                ReviewField(stringResource(R.string.usr_review_script_id), review.scriptId)
                Text(
                    text = stringResource(
                        when (review.grantMode) {
                            UserscriptGrantMode.NONE -> R.string.usr_grant_mode_none
                            UserscriptGrantMode.NAMED -> R.string.usr_grant_mode_named
                            UserscriptGrantMode.UNSPECIFIED -> R.string.usr_grant_mode_unspecified
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = stringResource(
                        if (review.noFrames) R.string.usr_review_no_frames else R.string.usr_review_frames,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (review.hasUpdateUrl) {
                    Text(
                        text = stringResource(R.string.usr_review_has_update_url),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (review.hasDownloadUrl) {
                    Text(
                        text = stringResource(R.string.usr_review_has_download_url),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                HorizontalDivider()
                Text(
                    text = stringResource(R.string.usr_review_permissions_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                if (review.permissionGroups.isEmpty()) {
                    Text(
                        text = stringResource(R.string.usr_review_no_permissions),
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    review.permissionGroups.forEach { group ->
                        Text(
                            text = permissionGroupLabel(group.kind),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        group.entries.forEach { entry ->
                            Text(text = "• $entry", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onApprove,
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.usr_review_approve))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onCancel,
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.usr_review_cancel))
            }
        },
    )
}

@Composable
private fun ReviewField(label: String, value: String) {
    Column {
        Text(text = label, style = MaterialTheme.typography.labelMedium)
        Text(text = value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun UserscriptUpdateReviewDialog(
    review: UserscriptUpdateReview,
    busy: Boolean,
    onApprove: () -> Unit,
    onDecline: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.usr_update_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val versioned = review.availableVersion != null && review.approvedVersion != null
                Text(
                    text = if (versioned) {
                        stringResource(
                            R.string.usr_update_body_versioned,
                            review.availableVersion ?: "",
                            review.approvedVersion ?: "",
                        )
                    } else {
                        stringResource(R.string.usr_update_body_generic)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                ReviewField(stringResource(R.string.usr_review_name), review.name)
                review.approvedVersion?.let {
                    ReviewField(stringResource(R.string.usr_update_approved_version), it)
                }
                review.availableVersion?.let {
                    ReviewField(stringResource(R.string.usr_review_version), it)
                }
                ReviewField(stringResource(R.string.usr_update_approved_at), formatTime(review.approvedAtEpochMs))
                ReviewField(stringResource(R.string.usr_update_detected_at), formatTime(review.detectedAtEpochMs))
                HorizontalDivider()
                Text(
                    text = stringResource(R.string.usr_update_changes_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                if (review.changes.isEmpty()) {
                    Text(
                        text = stringResource(R.string.usr_update_no_changes),
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    review.changes.forEach { change ->
                        val reason = changeReasonLabel(change.reason)
                        val text = when {
                            change.widensAccess -> stringResource(R.string.usr_update_change_adds, "${change.target} ($reason)")
                            change.removesAccess -> stringResource(R.string.usr_update_change_removes, "${change.target} ($reason)")
                            else -> stringResource(R.string.usr_update_change_changes, "${change.target} ($reason)")
                        }
                        Text(text = text, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onApprove,
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.usr_update_approve))
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = onDecline,
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.usr_update_decline))
                }
                TextButton(
                    onClick = onDismiss,
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.usr_update_dismiss))
                }
            }
        },
    )
}

@Composable
private fun UserscriptClearDialog(
    prompt: UserscriptClearPrompt,
    busy: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onCancel() },
        title = { Text(stringResource(R.string.usr_clear_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(
                        R.string.usr_clear_dialog_body,
                        prompt.scriptCount,
                        prompt.pendingUpdateCount,
                        prompt.logCount,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(stringResource(R.string.usr_clear_dialog_script_count, prompt.scriptCount))
                Text(stringResource(R.string.usr_clear_dialog_pending_count, prompt.pendingUpdateCount))
                Text(stringResource(R.string.usr_clear_dialog_log_count, prompt.logCount))
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.usr_clear_dialog_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onCancel,
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.usr_clear_dialog_cancel))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UserscriptLogsScreen(
    state: UserscriptManagerUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onClearScriptLogs: () -> Unit,
    onClearAllLogs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = state.logsScriptName?.let { stringResource(R.string.usr_logs_title, it) }
                            ?: stringResource(R.string.usr_logs_title_unknown),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.usr_action_back),
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = stringResource(R.string.usr_action_refresh),
                        )
                    }
                    IconButton(onClick = onClearScriptLogs) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = stringResource(R.string.usr_logs_action_clear_script),
                        )
                    }
                    IconButton(onClick = onClearAllLogs) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = stringResource(R.string.usr_logs_action_clear_all),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            Text(
                text = stringResource(R.string.usr_logs_privacy_note),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            when {
                state.logsLoading -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }

                state.logsError -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(R.string.usr_logs_error),
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.size(12.dp))
                    Button(onClick = onRefresh, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.usr_action_retry))
                    }
                }

                state.logs.isEmpty() -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.usr_logs_empty),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.logs, key = { it.sequence }) { line ->
                        UserscriptLogRow(line)
                    }
                }
            }
        }
    }
}

@Composable
private fun UserscriptLogRow(line: UserscriptLogLine) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = logLevelLabel(line.level),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text(text = line.message, style = MaterialTheme.typography.bodySmall)
        if (line.truncated) {
            Text(
                text = stringResource(R.string.usr_log_truncated),
                style = MaterialTheme.typography.labelSmall,
            )
        }
        HorizontalDivider()
    }
}

// ---------------------------------------------------------------------------------------------
// Text helpers (all callers are @Composable)
// ---------------------------------------------------------------------------------------------

@Composable
private fun runAtLabel(runAt: UserscriptRunAt): String = stringResource(
    when (runAt) {
        UserscriptRunAt.DOCUMENT_START -> R.string.usr_run_at_start
        UserscriptRunAt.DOCUMENT_BODY -> R.string.usr_run_at_body
        UserscriptRunAt.DOCUMENT_END -> R.string.usr_run_at_end
        UserscriptRunAt.DOCUMENT_IDLE -> R.string.usr_run_at_idle
    },
)

@Composable
private fun permissionGroupLabel(kind: UserscriptPermissionGroupKind): String = stringResource(
    when (kind) {
        UserscriptPermissionGroupKind.GRANTS -> R.string.usr_perm_grants
        UserscriptPermissionGroupKind.MATCHES -> R.string.usr_perm_matches
        UserscriptPermissionGroupKind.EXCLUDES_MATCH -> R.string.usr_perm_excludes_match
        UserscriptPermissionGroupKind.INCLUDES -> R.string.usr_perm_includes
        UserscriptPermissionGroupKind.EXCLUDES -> R.string.usr_perm_excludes
        UserscriptPermissionGroupKind.CONNECTS -> R.string.usr_perm_connects
        UserscriptPermissionGroupKind.REQUIRES -> R.string.usr_perm_requires
        UserscriptPermissionGroupKind.RESOURCES -> R.string.usr_perm_resources
    },
)

@Composable
private fun changeReasonLabel(reason: ScriptPermissionChangeReason): String = stringResource(
    when (reason) {
        ScriptPermissionChangeReason.GRANT_ADDED -> R.string.usr_change_grant_added
        ScriptPermissionChangeReason.GRANT_REMOVED -> R.string.usr_change_grant_removed
        ScriptPermissionChangeReason.MATCH_ADDED -> R.string.usr_change_match_added
        ScriptPermissionChangeReason.MATCH_REMOVED -> R.string.usr_change_match_removed
        ScriptPermissionChangeReason.INCLUDE_ADDED -> R.string.usr_change_include_added
        ScriptPermissionChangeReason.INCLUDE_REMOVED -> R.string.usr_change_include_removed
        ScriptPermissionChangeReason.EXCLUDE_MATCH_ADDED -> R.string.usr_change_exclude_match_added
        ScriptPermissionChangeReason.EXCLUDE_MATCH_REMOVED -> R.string.usr_change_exclude_match_removed
        ScriptPermissionChangeReason.EXCLUDE_ADDED -> R.string.usr_change_exclude_added
        ScriptPermissionChangeReason.EXCLUDE_REMOVED -> R.string.usr_change_exclude_removed
        ScriptPermissionChangeReason.CONNECT_ADDED -> R.string.usr_change_connect_added
        ScriptPermissionChangeReason.CONNECT_REMOVED -> R.string.usr_change_connect_removed
        ScriptPermissionChangeReason.REQUIRE_ADDED -> R.string.usr_change_require_added
        ScriptPermissionChangeReason.REQUIRE_REMOVED -> R.string.usr_change_require_removed
        ScriptPermissionChangeReason.REQUIRE_INTEGRITY_CHANGED -> R.string.usr_change_require_integrity_changed
        ScriptPermissionChangeReason.RESOURCE_ADDED -> R.string.usr_change_resource_added
        ScriptPermissionChangeReason.RESOURCE_REMOVED -> R.string.usr_change_resource_removed
    },
)

@Composable
private fun logLevelLabel(level: UserscriptUiLogLevel): String = stringResource(
    when (level) {
        UserscriptUiLogLevel.DEBUG -> R.string.usr_log_level_debug
        UserscriptUiLogLevel.INFO -> R.string.usr_log_level_info
        UserscriptUiLogLevel.WARN -> R.string.usr_log_level_warn
        UserscriptUiLogLevel.ERROR -> R.string.usr_log_level_error
    },
)

@Composable
private fun parseErrorText(error: UserscriptParseError): String {
    val line = error.line
    return if (line != null) {
        stringResource(R.string.usr_parse_error_with_line, line, error.detail)
    } else {
        error.detail
    }
}

@Composable
private fun rejectReasonText(reason: UserscriptInstallRejectReason): String = stringResource(
    when (reason) {
        UserscriptInstallRejectReason.INVALID_ID -> R.string.usr_reject_invalid_id
        UserscriptInstallRejectReason.ID_TOO_LONG -> R.string.usr_reject_id_too_long
        UserscriptInstallRejectReason.TOO_MANY_SCRIPTS -> R.string.usr_reject_too_many_scripts
    },
)

@Composable
private fun runtimeErrorText(error: UserscriptInstallError): String = stringResource(
    when (error) {
        UserscriptInstallError.INVALID_SCRIPT_ID -> R.string.usr_runtime_error_invalid_id
        UserscriptInstallError.EMPTY_SOURCE -> R.string.usr_runtime_error_empty_source
        UserscriptInstallError.SCRIPT_TOO_LARGE -> R.string.usr_runtime_error_too_large
        UserscriptInstallError.DUPLICATE_SCRIPT_ID -> R.string.usr_runtime_error_duplicate
        UserscriptInstallError.UNKNOWN_SCRIPT -> R.string.usr_runtime_error_unknown
        UserscriptInstallError.TOO_MANY_SCRIPTS -> R.string.usr_runtime_error_too_many
    },
)

@Composable
private fun noticeText(notice: UserscriptNotice): String {
    val name = notice.scriptName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.usr_title)
    return when (notice.kind) {
        UserscriptNotice.Kind.INSTALLED -> stringResource(R.string.usr_notice_installed, name)
        UserscriptNotice.Kind.INSTALL_PARSE_FAILED -> stringResource(R.string.usr_notice_install_parse_failed)
        UserscriptNotice.Kind.INSTALL_DUPLICATE_ID -> stringResource(R.string.usr_notice_install_duplicate, name)
        UserscriptNotice.Kind.INSTALL_REJECTED -> {
            val detail = notice.rejectReason?.let { rejectReasonText(it) }
                ?: stringResource(R.string.usr_notice_operation_failed)
            stringResource(R.string.usr_notice_install_rejected, detail)
        }

        UserscriptNotice.Kind.INSTALL_FAILED -> {
            val detail = notice.runtimeError?.let { runtimeErrorText(it) }
                ?: stringResource(R.string.usr_notice_operation_failed)
            stringResource(R.string.usr_notice_install_failed, detail)
        }

        UserscriptNotice.Kind.UPDATE_APPROVED -> stringResource(R.string.usr_notice_update_approved, name)
        UserscriptNotice.Kind.UPDATE_DECLINED -> stringResource(R.string.usr_notice_update_declined, name)
        UserscriptNotice.Kind.UPDATE_APPROVAL_FAILED -> {
            val detail = notice.runtimeError?.let { runtimeErrorText(it) }
                ?: notice.parseErrors.firstOrNull()?.let { parseErrorText(it) }
                ?: stringResource(R.string.usr_notice_operation_failed)
            stringResource(R.string.usr_notice_update_approval_failed, name, detail)
        }

        UserscriptNotice.Kind.UPDATE_CHECK_DONE -> stringResource(
            R.string.usr_notice_update_check_done,
            notice.count,
            notice.appliedCount,
            notice.pendingCount,
            notice.failedCount,
        )

        UserscriptNotice.Kind.UPDATE_CHECK_FAILED -> stringResource(R.string.usr_notice_update_check_failed)
        UserscriptNotice.Kind.UPDATE_CHECK_UNAVAILABLE -> stringResource(R.string.usr_notice_update_check_unavailable)
        UserscriptNotice.Kind.SCRIPT_ENABLED -> stringResource(R.string.usr_notice_enabled, name)
        UserscriptNotice.Kind.SCRIPT_PAUSED -> stringResource(R.string.usr_notice_paused, name)
        UserscriptNotice.Kind.SCRIPT_UNINSTALLED -> stringResource(R.string.usr_notice_uninstalled, name)
        UserscriptNotice.Kind.SCRIPT_UNKNOWN -> stringResource(R.string.usr_notice_unknown_script)
        UserscriptNotice.Kind.CLEAR_CONFIRMED -> stringResource(R.string.usr_notice_clear_confirmed, notice.count)
        UserscriptNotice.Kind.LOGS_CLEARED -> stringResource(R.string.usr_notice_logs_cleared, notice.count)
        UserscriptNotice.Kind.OPERATION_FAILED -> stringResource(R.string.usr_notice_operation_failed)
    }
}

private fun formatTime(epochMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(epochMs))

// ---------------------------------------------------------------------------------------------
// Source import
// ---------------------------------------------------------------------------------------------

private sealed interface ImportOutcome {
    data class Text(val text: String) : ImportOutcome
    data object TooLarge : ImportOutcome
    data object Failed : ImportOutcome
}

private suspend fun readImportedSource(context: Context, uri: Uri): ImportOutcome =
    withContext(Dispatchers.IO) {
        try {
            val limit = UserscriptLimits.MAX_SCRIPT_BYTES
            val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > limit) return@withContext ImportOutcome.TooLarge
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            } ?: return@withContext ImportOutcome.Failed
            ImportOutcome.Text(String(bytes, Charsets.UTF_8))
        } catch (e: Exception) {
            ImportOutcome.Failed
        }
    }
