package com.hyperdm.app.settings.integration

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.lifecycleScope
import com.hyperdm.app.MainActivity
import com.hyperdm.app.R
import com.hyperdm.app.downloads.DownloadForegroundService
import com.hyperdm.app.ui.theme.HyperDMTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Compact dialog used by the Quick Settings download tile and "New download" launcher shortcut
 * (2.21.9, 2.23.8). Runs as a foreground Activity so reading the clipboard on Android 10+ is
 * permitted by the system.
 */
class QuickDownloadActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            HyperDMTheme {
                QuickDownloadDialog(
                    onDismiss = { finish() },
                    onSubmit = { url, fileName -> submit(url, fileName) },
                    onOpenDownloads = {
                        val intent = Intent(this, MainActivity::class.java).apply {
                            action = DownloadForegroundService.ACTION_OPEN_DOWNLOADS
                            putExtra(
                                DownloadForegroundService.EXTRA_OPEN_DESTINATION,
                                DownloadForegroundService.DESTINATION_DOWNLOADS,
                            )
                        }
                        runCatching { startActivity(intent) }
                        finish()
                    },
                )
            }
        }
    }

    private fun submit(url: String, fileName: String?) {
        val request = CustomDownloadRequest(
            items = listOf(CustomDownloadItem(url.trim(), fileName?.trim()?.ifBlank { null })),
            headers = emptyMap(),
            referrer = null,
            forceEditor = false,
            secureOnly = false,
            hideBrowserOption = false,
        )
        lifecycleScope.launch {
            val (enqueued, failed) = withContext(Dispatchers.IO) {
                enqueueCustomDownloads(applicationContext, request)
            }
            val message = if (enqueued > 0) {
                getString(R.string.w10_intent_enqueued, enqueued)
            } else {
                getString(R.string.w10_intent_enqueue_failed)
            }
            Toast.makeText(this@QuickDownloadActivity, message, Toast.LENGTH_LONG).show()
            if (failed == 0 && enqueued > 0) finish()
        }
    }
}

@Composable
private fun QuickDownloadDialog(
    onDismiss: () -> Unit,
    onSubmit: (String, String?) -> Unit,
    onOpenDownloads: () -> Unit,
) {
    val context = LocalContext.current
    var url by remember { mutableStateOf("") }
    var fileName by remember { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    val trimmed = url.trim()
    val valid = CustomDownloadIntentParser.isValidHttpUrl(trimmed)

    Dialog(onDismissRequest = { if (!submitting) onDismiss() }) {
        Card {
            Column(
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    stringResource(R.string.w10_quick_download_title),
                    style = MaterialTheme.typography.titleLarge,
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.w10_url_label)) },
                    singleLine = true,
                    isError = url.isNotBlank() && !valid,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(if (valid || url.isBlank()) R.string.w10_quick_download_hint else R.string.w10_url_invalid),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val text = clipboard?.primaryClip
                                ?.takeIf { it.itemCount > 0 }
                                ?.getItemAt(0)
                                ?.text
                                ?.toString()
                            if (!text.isNullOrBlank()) {
                                val firstToken = text.trim().split(Regex("\\s+")).firstOrNull().orEmpty()
                                url = firstToken
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.w10_paste))
                    }
                }
                OutlinedTextField(
                    value = fileName,
                    onValueChange = { fileName = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.w10_optional_filename)) },
                    singleLine = true,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onOpenDownloads, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.w10_open_downloads))
                    }
                    TextButton(
                        onClick = onDismiss,
                        enabled = !submitting,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.w10_cancel))
                    }
                    Button(
                        onClick = {
                            submitting = true
                            onSubmit(trimmed, fileName)
                        },
                        enabled = valid && !submitting,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.w10_download_action))
                    }
                }
            }
        }
    }
}
