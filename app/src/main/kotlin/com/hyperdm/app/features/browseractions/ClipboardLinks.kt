package com.hyperdm.app.features.browseractions

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.app.ui.theme.data

/**
 * Extraction of http/https links from the clipboard, plus the screen that presents them.
 *
 * The clipboard is untrusted input: it is read as plain text only, every candidate is parsed and
 * validated, credentials and fragments are removed, and nothing from it is ever logged. The UI
 * renders hosts only, so a path or signed query string can never appear on screen or in an
 * accessibility label.
 */
object ClipboardLinks {

    /** Hard bound on how many links one read may return. */
    private const val MAX_LINKS = 20

    /** Matches an absolute http/https URL up to whitespace or a surrounding quote/bracket. */
    private val URL_REGEX = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

    /** Trailing prose punctuation that the regex would otherwise swallow. */
    private val TRAILING_PUNCTUATION = charArrayOf('.', ',', ';', ':', '!', '?', ')', ']', '}')

    /**
     * Reads the primary clip as plain text and returns validated, normalised http/https links.
     *
     * Credentials and fragments are stripped; duplicates are dropped preserving first-seen order;
     * the result is capped at [MAX_LINKS]. Any failure (empty/non-text clip, malformed data) yields
     * an empty list. The raw clipboard text is never logged or retained.
     */
    fun readHttpLinks(clipboard: ClipboardManager): List<String> = try {
        val text = clipboard.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.text
            ?.toString()
            ?: return emptyList()

        val result = LinkedHashSet<String>(MAX_LINKS)
        for (match in URL_REGEX.findAll(text)) {
            val normalised = normalise(match.value) ?: continue
            if (result.add(normalised) && result.size >= MAX_LINKS) break
        }
        result.toList()
    } catch (t: Throwable) {
        emptyList()
    }

    /**
     * Validates one candidate and rebuilds it from scheme, host, port, path and query only.
     *
     * Rebuilding instead of mutating the Uri drops any userInfo (credentials) and fragment. The
     * encoded path/query are kept verbatim so the link still resolves to the same resource.
     */
    private fun normalise(candidate: String): String? {
        val trimmed = candidate.trimEnd(*TRAILING_PUNCTUATION)
        if (trimmed.isBlank()) return null

        val uri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host
        if (host.isNullOrBlank()) return null

        val rebuilt = StringBuilder(scheme).append("://").append(host)
        val port = uri.port
        if (port > 0) rebuilt.append(':').append(port)
        uri.encodedPath?.let { rebuilt.append(it) }
        uri.encodedQuery?.let { rebuilt.append('?').append(it) }
        return rebuilt.toString()
    }
}

/**
 * Host-only view of validated clipboard links.
 *
 * [onOpenLinks] receives the selected validated URLs; [onOpenUrl] opens a single link from its
 * row. Back navigation is delegated to [onBack]. No navigation route or browser wiring lives here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClipboardLinksScreen(
    onBack: () -> Unit,
    onOpenLinks: (List<String>) -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val context = LocalContext.current
    val clipboard = remember(context) {
        context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    }
    // Plain remember, not rememberSaveable: a link can carry a signed token and must not be
    // written into saved instance state.
    var links by remember { mutableStateOf(emptyList<String>()) }
    var selected by remember { mutableStateOf(emptySet<String>()) }

    val allSelected = links.isNotEmpty() && selected.size == links.size
    val selectedLinks = remember(links, selected) { links.filter { it in selected } }

    fun setAll(checked: Boolean) {
        selected = if (checked) links.toSet() else emptySet()
    }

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
                            contentDescription = stringResource(R.string.actions_back),
                        )
                    }
                },
                title = { Text(stringResource(R.string.actions_title)) },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.actions_selected_count, selectedLinks.size),
                        style = MaterialTheme.typography.data,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(10.dp))
                    Button(
                        onClick = { onOpenLinks(selectedLinks) },
                        enabled = selectedLinks.isNotEmpty(),
                        modifier = Modifier.height(48.dp),
                    ) {
                        Text(
                            stringResource(R.string.actions_open_selected, selectedLinks.size),
                            maxLines = 1,
                        )
                    }
                }
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = {
                        val found = clipboard?.let(ClipboardLinks::readHttpLinks).orEmpty()
                        links = found
                        // All links are selected on read, matching "open all clipboard links";
                        // the select-all checkbox can clear or reselect them.
                        selected = found.toSet()
                    },
                    modifier = Modifier.height(48.dp),
                ) {
                    Icon(
                        Icons.Filled.ContentPaste,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(stringResource(R.string.actions_read_clipboard), maxLines = 1)
                }
                Spacer(Modifier.width(10.dp))
                Row(
                    modifier = Modifier
                        .height(48.dp)
                        .toggleable(
                            value = allSelected,
                            role = Role.Checkbox,
                            enabled = links.isNotEmpty(),
                            onValueChange = { setAll(it) },
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = allSelected,
                        onCheckedChange = null,
                        enabled = links.isNotEmpty(),
                    )
                    Text(
                        text = stringResource(R.string.actions_select_all),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                    )
                }
            }
            HorizontalDivider()

            if (links.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.actions_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(vertical = 5.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    // Index-prefixed keys: the same host can legitimately appear twice in one
                    // clipboard read, and a duplicate key would throw.
                    itemsIndexed(items = links, key = { index, item -> "$index:$item" }) { _, url ->
                        val host = hostLabel(url)
                        val openLabel = stringResource(R.string.actions_open_link, host)
                        val selectLabel = stringResource(R.string.actions_select_link, host)
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(56.dp)
                                    .padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = url in selected,
                                    onCheckedChange = {
                                        selected = if (url in selected) selected - url else selected + url
                                    },
                                    modifier = Modifier.semantics { contentDescription = selectLabel },
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = host,
                                    style = MaterialTheme.typography.data,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable { onOpenUrl(url) },
                                )
                                IconButton(
                                    onClick = { onOpenUrl(url) },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .semantics { contentDescription = openLabel },
                                ) {
                                    Icon(
                                        Icons.Filled.OpenInNew,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Host only — a link's path, query and credentials are never rendered or read aloud. */
@Composable
private fun hostLabel(url: String): String {
    val host = remember(url) {
        runCatching { Uri.parse(url).host }.getOrNull()?.takeIf { it.isNotBlank() }
    }
    return host ?: stringResource(R.string.actions_host_fallback)
}
