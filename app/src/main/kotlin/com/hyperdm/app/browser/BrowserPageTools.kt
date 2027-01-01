package com.hyperdm.app.browser

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.hyperdm.app.R
import com.hyperdm.browser.tabs.FindInPageState
import java.io.File

@Composable
internal fun FindInPageBar(
    query: String,
    state: FindInPageState,
    onQueryChange: (String) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 4.dp,
        shadowElevation = 4.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text(stringResource(R.string.browser_find_in_page_hint)) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            if (query.isNotEmpty()) {
                Text(
                    text = "${state.currentMatch}/${state.totalMatches}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            IconButton(onClick = onPrevious, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = stringResource(R.string.browser_find_previous))
            }
            IconButton(onClick = onNext, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = stringResource(R.string.browser_find_next))
            }
            IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.close))
            }
        }
    }
}

@Composable
internal fun PageSourceDialog(
    title: String,
    html: String,
    onDismiss: () -> Unit,
) {
    var search by remember { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current
    val filteredLines = remember(html, search) {
        if (search.isBlank()) {
            html
        } else {
            val q = search.trim().lowercase()
            html.lineSequence().filter { it.lowercase().contains(q) }.joinToString("\n")
        }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.95f).fillMaxHeight(0.88f),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
        ) {
            Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title.ifBlank { stringResource(R.string.browser_view_page_source) },
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                    )
                    IconButton(onClick = { clipboard.setText(AnnotatedString(html)) }) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = stringResource(R.string.browser_copy_link))
                    }
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.close))
                    }
                }
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text(stringResource(R.string.browser_find_in_page_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Surface(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(
                        text = filteredLines.take(250_000),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(8.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun AddToHomescreenDialog(
    defaultTitle: String,
    url: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var title by remember(defaultTitle) { mutableStateOf(defaultTitle) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.browser_add_to_homescreen)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.start_shortcut_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = url,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val label = title.ifBlank { defaultTitle.ifBlank { url } }
                    val shortcut = ShortcutInfoCompat.Builder(context, "homescreen_${url.hashCode()}")
                        .setShortLabel(label)
                        .setLongLabel(label)
                        .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
                        .setIntent(
                            Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            },
                        )
                        .build()
                    runCatching { ShortcutManagerCompat.requestPinShortcut(context, shortcut, null) }
                    onDismiss()
                },
            ) {
                Text(stringResource(R.string.browser_add))
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { title = defaultTitle }) {
                    Text(stringResource(R.string.browser_reset))
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.start_cancel))
                }
            }
        },
    )
}

@Composable
internal fun LoginExternalBrowserDialog(
    url: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var showTutorial by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.browser_login_external_browser)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.browser_login_external_desc),
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(COOKIE_HELPER_SCRIPT))
                        Toast.makeText(
                            context,
                            context.getString(R.string.browser_script_copied),
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                ) {
                    Text(stringResource(R.string.browser_copy_script))
                }
                TextButton(onClick = { showTutorial = !showTutorial }) {
                    Text(stringResource(R.string.browser_tutorial))
                }
                if (showTutorial) {
                    Text(
                        text = stringResource(R.string.browser_login_external_desc),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    BrowserPageTools.shareLinkToBrowser(context, url)
                    onDismiss()
                },
            ) {
                Text(stringResource(R.string.browser_open))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.start_cancel))
            }
        },
    )
}

@Composable
internal fun ExitBrowserConfirmDialog(
    onDismiss: () -> Unit,
    onConfirmExit: (dontShowAgain: Boolean) -> Unit,
) {
    var dontShowAgain by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.browser_exit_confirm_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.browser_exit_confirm_message))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = dontShowAgain,
                        onCheckedChange = { dontShowAgain = it },
                    )
                    Text(stringResource(R.string.browser_dont_show_again))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirmExit(dontShowAgain) }) {
                Text(stringResource(R.string.browser_yes))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.start_cancel))
            }
        },
    )
}

@Composable
internal fun ImportCookiesDialog(
    onDismiss: () -> Unit,
    onImport: (String) -> Unit,
) {
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val loaded = runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    input.readNBytes(256 * 1024).toString(Charsets.UTF_8)
                }
            }.getOrNull()
            if (!loaded.isNullOrBlank()) {
                text = loaded
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.browser_import_cookies)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text(stringResource(R.string.browser_import_cookies_hint)) },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(onClick = { picker.launch(arrayOf("text/plain", "*/*")) }) {
                    Text(stringResource(R.string.import_filters))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (text.isNotBlank()) onImport(text)
                    onDismiss()
                },
                enabled = text.isNotBlank(),
            ) {
                Text(stringResource(R.string.browser_add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.start_cancel))
            }
        },
    )
}

@Composable
internal fun QrScanConfirmDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.browser_qr_info_title)) },
        text = { Text(stringResource(R.string.browser_qr_info_message)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.browser_yes))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.browser_no))
            }
        },
    )
}

@Composable
internal fun UserscriptsDisclaimerDialog(
    onDismiss: () -> Unit,
    onAgree: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.browser_userscripts_disclaimer_title)) },
        text = { Text(stringResource(R.string.browser_userscripts_disclaimer_message)) },
        confirmButton = {
            TextButton(onClick = onAgree) {
                Text(stringResource(R.string.browser_i_agree))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.browser_cancel))
            }
        },
    )
}

@Composable
internal fun AddBookmarkDialog(
    defaultTitle: String,
    url: String,
    onDismiss: () -> Unit,
    onSave: (folder: String) -> Unit,
) {
    var folder by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.browser_add_bookmark)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = defaultTitle.ifBlank { url },
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                )
                OutlinedTextField(
                    value = folder,
                    onValueChange = { folder = it },
                    placeholder = { Text(stringResource(R.string.browser_bookmark_folder_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(folder.trim()) }) {
                Text(stringResource(R.string.browser_yes))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.browser_cancel))
            }
        },
    )
}

@Composable
internal fun BookmarkAllTabsDialog(
    tabCount: Int,
    onDismiss: () -> Unit,
    onAdd: (folder: String) -> Unit,
) {
    var folder by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.browser_select_bookmark_folder)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "${stringResource(R.string.browser_bookmark_all_tabs)} ($tabCount)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = folder,
                    onValueChange = { folder = it },
                    placeholder = { Text(stringResource(R.string.browser_enter_folder_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onAdd(folder.trim()) }) {
                Text(stringResource(R.string.browser_add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.browser_cancel))
            }
        },
    )
}

@Composable
internal fun CustomDnsDialog(
    initialEnabled: Boolean,
    initialDisconnectOnExit: Boolean,
    onDismiss: () -> Unit,
    onSave: (enabled: Boolean, ipv4: String, ipv6: String, disconnectOnExit: Boolean) -> Unit,
) {
    var enabled by remember(initialEnabled) { mutableStateOf(initialEnabled) }
    var disconnectOnExit by remember(initialDisconnectOnExit) { mutableStateOf(initialDisconnectOnExit) }
    var ipv4 by remember { mutableStateOf(DEFAULT_DNS_IPV4) }
    var ipv6 by remember { mutableStateOf(DEFAULT_DNS_IPV6) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.browser_custom_dns_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.browser_enable_custom_dns),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = enabled,
                        onCheckedChange = { enabled = it },
                    )
                }
                OutlinedTextField(
                    value = ipv4,
                    onValueChange = { ipv4 = it },
                    label = { Text("IPv4") },
                    singleLine = true,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = ipv6,
                    onValueChange = { ipv6 = it },
                    label = { Text("IPv6") },
                    singleLine = true,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = disconnectOnExit,
                        onCheckedChange = { disconnectOnExit = it },
                        enabled = enabled,
                    )
                    Text(
                        text = stringResource(R.string.browser_disconnect_dns_exit),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(enabled, ipv4.trim(), ipv6.trim(), disconnectOnExit) },
            ) {
                Text(stringResource(R.string.browser_yes))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.browser_cancel))
            }
        },
    )
}

private const val DEFAULT_DNS_IPV4 = "1.1.1.1 (Cloudflare)"
private const val DEFAULT_DNS_IPV6 = "2606:4700:4700::1111 (Cloudflare)"

private const val COOKIE_HELPER_SCRIPT = "javascript:navigator.clipboard.writeText(document.cookie)"

internal object BrowserPageTools {
    fun openInApp(context: Context, url: String): Boolean {
        val uri = Uri.parse(url)
        val intent = Intent(Intent.ACTION_VIEW, uri)
        val handlers = context.packageManager
            .queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .filter { it.activityInfo.packageName != context.packageName }
        if (handlers.isEmpty()) {
            Toast.makeText(
                context,
                context.getString(R.string.browser_open_in_app_none),
                Toast.LENGTH_SHORT,
            ).show()
            return false
        }
        val chooser = Intent.createChooser(intent, context.getString(R.string.browser_open_in_app))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
        return true
    }

    fun shareLinkToBrowser(context: Context, url: String): Boolean {
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
        val browsers = context.packageManager
            .queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY)
            .filter { it.activityInfo.packageName != context.packageName }
        if (browsers.isEmpty()) {
            Toast.makeText(
                context,
                context.getString(R.string.browser_no_other_browser),
                Toast.LENGTH_SHORT,
            ).show()
            return false
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        val chooser = Intent.createChooser(intent, context.getString(R.string.browser_share_to_browser))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
        return true
    }

    fun openSourceWith(context: Context, html: String): Boolean {
        return runCatching {
            val dir = File(context.cacheDir, "shared_source").apply { mkdirs() }
            val file = File(dir, "page-source.txt")
            file.writeText(html, Charsets.UTF_8)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "text/plain")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = Intent.createChooser(intent, context.getString(R.string.browser_view_page_source_with))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }

    fun printPage(context: Context, title: String, url: String, html: String): Boolean {
        val printManager = context.getSystemService(PrintManager::class.java) ?: return false
        val jobName = title.ifBlank { "HyperDM Page" }.take(64)
        val webView = WebView(context)
        webView.settings.javaScriptEnabled = false
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                val adapter = webView.createPrintDocumentAdapter(jobName)
                printManager.print(jobName, adapter, PrintAttributes.Builder().build())
            }
        }
        webView.loadDataWithBaseURL(url, html, "text/html", "UTF-8", null)
        return true
    }
}
