package com.hyperdm.app.features.scheduler

import android.app.AlarmManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.hyperdm.app.R
import com.hyperdm.app.downloads.DownloadAutomationSettings
import com.hyperdm.app.downloads.DownloadAutomationStore
import com.hyperdm.app.ui.theme.data
import com.hyperdm.app.ui.theme.dataLabel
import com.hyperdm.storage.media.SafTreeDestination
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

private val TouchTarget = 48.dp
private const val MAX_DELAY_MINUTES = 5_256_000L

@HiltViewModel
class SchedulerViewModel @Inject constructor(
    private val store: SchedulerStore,
    private val automation: DownloadAutomationStore,
) : ViewModel() {
    val jobs: StateFlow<List<ScheduledJob>> = store.jobs.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList(),
    )

    /** Global after-completion automation (2.19.5, 2.19.6). */
    val automationSettings: StateFlow<DownloadAutomationSettings> = automation.settings

    fun setMoveEnabled(enabled: Boolean) = automation.update { it.copy(moveEnabled = enabled) }
    fun setMoveTreeUri(uri: String?) = automation.update { it.copy(moveTreeUri = uri) }
    fun setRenamePrefix(prefix: String) = automation.update { it.copy(renamePrefix = prefix) }
    fun setExtension(extension: String) = automation.update { it.copy(extension = extension) }
    fun setRemoveLink(remove: Boolean) = automation.update { it.copy(removeLink = remove) }

    suspend fun add(
        url: String,
        fileName: String?,
        runAtEpochMs: Long,
        action: ScheduledAction = ScheduledAction.DOWNLOAD,
        retryOnFailure: Boolean = true,
        maxConcurrent: Int? = null,
        completion: CompletionAutomationOptions = CompletionAutomationOptions(),
    ): Boolean = store.addWithCompletion(
        url, fileName, runAtEpochMs, action, retryOnFailure, completion, maxConcurrent,
    )

    suspend fun remove(id: String): Boolean = store.remove(id)
    fun cleanUrl(url: String): String? = store.cleanUrl(url)
    fun clearJobs() { viewModelScope.launch { store.clear() } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SchedulerScreen(
    onBack: () -> Unit,
    onRunNow: (String) -> Unit,
    viewModel: SchedulerViewModel = hiltViewModel(),
) {
    val jobs by viewModel.jobs.collectAsStateWithLifecycle()
    val automation by viewModel.automationSettings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var url by remember { mutableStateOf("") }
    var fileName by remember { mutableStateOf("") }
    var delay by remember { mutableStateOf("") }
    var action by remember { mutableStateOf(ScheduledAction.DOWNLOAD) }
    var retry by remember { mutableStateOf(true) }
    var limit by remember { mutableStateOf("") }
    var rename by remember { mutableStateOf("") }
    var moveTree by remember { mutableStateOf<String?>(null) }
    var removeLink by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var exactAlarmNotice by remember { mutableStateOf(false) }

    val invalidDelay = stringResource(R.string.scheduler_error_delay)
    val invalidLink = stringResource(R.string.scheduler_error_link)
    val invalidLimit = stringResource(R.string.scheduler2_error_limit)

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, SafTreeDestination.GRANT_FLAGS)
            }.onSuccess {
                moveTree = uri.toString()
            }.onFailure {
                error = context.getString(R.string.scheduler_completion_permission_error)
            }
        }
    }

    val pickAutomationFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val kept = runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }.isSuccess
            if (kept) {
                viewModel.setMoveTreeUri(uri.toString())
            } else {
                scope.launch {
                    snackbarHostState.showSnackbar(
                        context.getString(R.string.scheduler2_folder_access_failed),
                    )
                }
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.scheduler_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, stringResource(R.string.scheduler_back))
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::clearJobs, enabled = jobs.isNotEmpty()) {
                        Icon(Icons.Filled.ClearAll, stringResource(R.string.scheduler_clear_all_action))
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text(
                    text = stringResource(R.string.scheduler_section_new),
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ScheduledAction.entries.forEach { option ->
                        FilterChip(
                            selected = action == option,
                            onClick = { action = option; error = null },
                            label = {
                                Text(
                                    stringResource(
                                        when (option) {
                                            ScheduledAction.DOWNLOAD -> R.string.scheduler_action_download
                                            ScheduledAction.OPEN_URL -> R.string.scheduler_action_open_url
                                            ScheduledAction.PAUSE_ALL -> R.string.scheduler_action_pause_all
                                        },
                                    ),
                                )
                            },
                        )
                    }
                }
            }
            item {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it; error = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.scheduler_url_label)) },
                    placeholder = { Text(stringResource(R.string.scheduler_url_placeholder)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
            }
            item {
                OutlinedTextField(
                    value = fileName,
                    onValueChange = { fileName = it; error = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.scheduler_file_name_label)) },
                    placeholder = { Text(stringResource(R.string.scheduler_file_name_placeholder)) },
                    singleLine = true,
                )
            }
            item {
                OutlinedTextField(
                    value = delay,
                    onValueChange = { delay = it; error = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.scheduler_delay_label)) },
                    placeholder = { Text(stringResource(R.string.scheduler_delay_placeholder)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.scheduler2_retry_label),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(checked = retry, onCheckedChange = { retry = it })
                }
            }
            if (action == ScheduledAction.DOWNLOAD) {
                item {
                    OutlinedTextField(
                        value = limit,
                        onValueChange = { limit = it; error = null },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.scheduler2_limit_label)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                }
                item {
                    OutlinedTextField(
                        value = rename,
                        onValueChange = { rename = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.scheduler_completion_rename)) },
                        singleLine = true,
                    )
                }
                item {
                    TextButton(onClick = { folderPicker.launch(null) }) {
                        Text(
                            stringResource(
                                if (moveTree == null) R.string.scheduler_completion_move
                                else R.string.scheduler_completion_folder_selected,
                            ),
                        )
                    }
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = removeLink, onCheckedChange = { removeLink = it })
                        Text(stringResource(R.string.scheduler_completion_remove_link), Modifier.padding(start = 8.dp))
                    }
                }
            }
            item {
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Button(
                    onClick = {
                        val minutes = delay.trim().toLongOrNull()
                        if (minutes == null || minutes < 0 || minutes > MAX_DELAY_MINUTES) {
                            error = invalidDelay
                            return@Button
                        }
                        val limitValue = limit.trim().takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
                        if (action == ScheduledAction.DOWNLOAD && limitValue !in 0..SchedulerStore.MAX_LIMIT) {
                            error = invalidLimit
                            return@Button
                        }
                        val runAt = System.currentTimeMillis() + minutes * 60_000L
                        scope.launch {
                            val added = viewModel.add(
                                url = url,
                                fileName = fileName.takeIf { it.isNotBlank() },
                                runAtEpochMs = runAt,
                                action = action,
                                retryOnFailure = retry,
                                maxConcurrent = if (action == ScheduledAction.DOWNLOAD && limitValue > 0) limitValue else null,
                                completion = if (action == ScheduledAction.DOWNLOAD) {
                                    CompletionAutomationOptions(
                                        renameTo = rename.trim().takeIf { it.isNotEmpty() },
                                        moveToTreeUri = moveTree,
                                        removeLink = removeLink,
                                    )
                                } else {
                                    CompletionAutomationOptions()
                                },
                            )
                            if (added) {
                                url = ""; fileName = ""; delay = ""; limit = ""
                                rename = ""; moveTree = null; removeLink = false; error = null
                                if (Build.VERSION.SDK_INT >= 31) {
                                    val am = context.getSystemService(AlarmManager::class.java)
                                    if (am != null && !am.canScheduleExactAlarms()) exactAlarmNotice = true
                                }
                            } else {
                                error = invalidLink
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.scheduler_add), modifier = Modifier.padding(start = 5.dp))
                }
            }

            item {
                AutomationCard(
                    settings = automation,
                    onMoveEnabled = viewModel::setMoveEnabled,
                    onChooseFolder = { pickAutomationFolder.launch(null) },
                    onRenamePrefix = viewModel::setRenamePrefix,
                    onExtension = viewModel::setExtension,
                    onRemoveLink = viewModel::setRemoveLink,
                )
            }

            item {
                Text(
                    text = stringResource(R.string.scheduler_scheduled_count, jobs.size),
                    style = MaterialTheme.typography.dataLabel,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
            if (jobs.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.scheduler_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 20.dp),
                    )
                }
            } else {
                items(items = jobs, key = { it.id }) { job ->
                    ScheduledJobRow(
                        job = job,
                        onRemove = { scope.launch { viewModel.remove(job.id) } },
                        onRunNow = { viewModel.cleanUrl(job.url)?.let(onRunNow) },
                    )
                }
            }
        }
    }

    if (exactAlarmNotice) {
        AlertDialog(
            onDismissRequest = { exactAlarmNotice = false },
            confirmButton = {
                TextButton(onClick = { exactAlarmNotice = false }) {
                    Text(stringResource(android.R.string.ok))
                }
            },
            title = { Text(stringResource(R.string.scheduler_alarm_permission_title)) },
            text = { Text(stringResource(R.string.scheduler_alarm_permission_text)) },
        )
    }
}

@Composable
private fun ScheduledJobRow(
    job: ScheduledJob,
    onRemove: () -> Unit,
    onRunNow: () -> Unit,
) {
    val runNowLabel = stringResource(R.string.scheduler_run_now_action)
    val removeLabel = stringResource(R.string.scheduler_remove_action)
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    text = job.fileName ?: job.url,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.scheduler_run_at, formatRunAt(job.runAtEpochMs)) +
                        " · " + stringResource(
                            when (job.action) {
                                ScheduledAction.DOWNLOAD -> R.string.scheduler2_run_kind_download
                                ScheduledAction.OPEN_URL -> R.string.scheduler2_run_kind_open
                                ScheduledAction.PAUSE_ALL -> R.string.scheduler_action_pause_all
                            },
                        ),
                    style = MaterialTheme.typography.data,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(
                onClick = onRunNow,
                modifier = Modifier.size(TouchTarget).semantics { contentDescription = runNowLabel },
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
            IconButton(
                onClick = onRemove,
                modifier = Modifier.size(TouchTarget).semantics { contentDescription = removeLabel },
            ) {
                Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** Global after-completion automation: move, rename, extension map, remove link (2.19.5). */
@Composable
private fun AutomationCard(
    settings: DownloadAutomationSettings,
    onMoveEnabled: (Boolean) -> Unit,
    onChooseFolder: () -> Unit,
    onRenamePrefix: (String) -> Unit,
    onExtension: (String) -> Unit,
    onRemoveLink: (Boolean) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(text = stringResource(R.string.scheduler2_automation_title), style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    stringResource(R.string.scheduler2_move_label),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(checked = settings.moveEnabled, onCheckedChange = onMoveEnabled)
            }
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = settings.moveTreeUri?.let(::automationFolderLabel)
                        ?: stringResource(R.string.scheduler2_move_folder_none),
                    style = MaterialTheme.typography.data,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onChooseFolder, modifier = Modifier.heightIn(min = TouchTarget)) {
                    Text(stringResource(R.string.scheduler2_choose_folder))
                }
            }
            OutlinedTextField(
                value = settings.renamePrefix,
                onValueChange = onRenamePrefix,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.scheduler2_rename_label)) },
                placeholder = { Text(stringResource(R.string.scheduler2_rename_hint)) },
                singleLine = true,
            )
            OutlinedTextField(
                value = settings.extension,
                onValueChange = onExtension,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.scheduler2_extension_label)) },
                singleLine = true,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    stringResource(R.string.scheduler2_remove_link_label),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(checked = settings.removeLink, onCheckedChange = onRemoveLink)
            }
        }
    }
}

private fun automationFolderLabel(treeUri: String): String {
    val segment = android.net.Uri.parse(treeUri).lastPathSegment ?: return treeUri
    return android.net.Uri.decode(segment).substringAfter(':').ifBlank { treeUri }
}

private fun formatRunAt(epochMs: Long): String =
    SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(epochMs))
