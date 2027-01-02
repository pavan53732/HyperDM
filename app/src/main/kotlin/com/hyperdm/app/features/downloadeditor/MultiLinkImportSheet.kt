package com.hyperdm.app.features.downloadeditor

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
import android.widget.Toast
import kotlinx.coroutines.launch

/** Preview/selection is separate from clipboard access and queue insertion. */
@Composable
fun MultiLinkImportSheet(
    initialText: String,
    onDismiss: () -> Unit,
    onImport: suspend (List<String>) -> Boolean,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember(initialText) { mutableStateOf(initialText) }
    var busy by remember { mutableStateOf(false) }
    val checked = remember { mutableStateMapOf<String, Boolean>() }
    val batch = remember(text) { MultiLinkBatchParser().parse(text) }
    val selected = batch.links.filter { checked[it] != false }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                text = stream.bufferedReader().readText()
            }
        } catch (_: Exception) {
            Toast.makeText(context, R.string.downloads_import_read_failed, Toast.LENGTH_SHORT).show()
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.downloads_import_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
                    label = { Text(stringResource(R.string.downloads_import_links_label)) },
                )
                Text(stringResource(R.string.downloads_import_preview))
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
                    // Index-prefixed keys: pasted text may repeat a URL, and a duplicate key
                    // would throw.
                    itemsIndexed(batch.links, key = { index, item -> "$index:$item" }) { _, link ->
                        Row {
                            Checkbox(checked = checked[link] != false, onCheckedChange = { checked[link] = it })
                            Text(link, maxLines = 2, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Text(stringResource(R.string.downloads_import_count, selected.size))
                if (batch.rejectedCount > 0 || batch.truncated) {
                    Text(stringResource(R.string.downloads_import_warning), color = MaterialTheme.colorScheme.error)
                }
                Row {
                    TextButton(onClick = {
                        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                        val clip = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
                        text = clip?.coerceToText(context)?.toString().orEmpty()
                    }) { Text(stringResource(R.string.downloads_import_clipboard)) }
                    TextButton(onClick = { filePicker.launch(arrayOf("text/*", "application/json")) }) {
                        Text(stringResource(R.string.downloads_import_file))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = selected.isNotEmpty() && !busy,
                onClick = {
                    busy = true
                    scope.launch {
                        if (onImport(selected)) onDismiss() else busy = false
                    }
                },
            ) { Text(stringResource(R.string.downloads_action_add)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.downloads_cancel)) }
        },
    )
}
