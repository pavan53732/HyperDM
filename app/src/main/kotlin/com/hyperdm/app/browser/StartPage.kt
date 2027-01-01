package com.hyperdm.app.browser

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperdm.app.R
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.app.ui.theme.data
import com.hyperdm.browser.search.AddressInputResolver
import com.hyperdm.browser.search.AddressSuggestion
import com.hyperdm.browser.search.ResolvedAddress
import com.hyperdm.browser.search.SearchEngineCatalog

/**
 * The browser start page: shown when there is no tab selected.
 *
 * It is deliberately hermetic: no network, no bookmarks, no persistence beyond
 * [rememberSaveable]. Everything it does is reported through the two callbacks.
 *
 * @param onOpenUrl receives a normalized URL (or search URL) to open in a new tab.
 * @param onOpenDownloads opens the downloads surface.
 * @param modifier layout modifier applied to the scrolling page container.
 */
@Composable
fun StartPage(
    onOpenUrl: (String) -> Unit,
    onOpenDownloads: () -> Unit,
    modifier: Modifier = Modifier,
    searchEngineId: String = SearchEngineCatalog.DEFAULT_ENGINE_ID,
    suggestions: List<AddressSuggestion> = emptyList(),
    onQueryChanged: (String) -> Unit = {},
    onSearchFocused: () -> Unit = {},
    onSubmitInput: (String) -> Unit = { input ->
        when (val resolved = AddressInputResolver().resolve(input, searchEngineId)) {
            is ResolvedAddress.Url -> onOpenUrl(resolved.url)
            is ResolvedAddress.Search -> onOpenUrl(resolved.url)
            null -> Unit
        }
    },
    onSuggestionSelected: (AddressSuggestion) -> Unit = {},
    onEngineSelected: (String) -> Unit = {},
) {
    var query by rememberSaveable { mutableStateOf("") }
    var searchFocused by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val shortcutsStore = remember(context) { StartPageShortcutsStore(context) }
    var shortcuts by rememberSaveable(stateSaver = shortcutListSaver) {
        mutableStateOf(shortcutsStore.load(DEFAULT_SHORTCUTS))
    }
    var editingShortcuts by rememberSaveable { mutableStateOf(false) }
    var showAddShortcut by rememberSaveable { mutableStateOf(false) }
    // A link found on the clipboard when the page appeared; null once opened or dismissed.
    var clipboardLink by remember { mutableStateOf<String?>(null) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    // Read the clipboard once per appearance. The text is only ever matched against the
    // openable schemes and rendered as a host, so a copied token never reaches a log or the UI.
    LaunchedEffect(Unit) {
        clipboardLink = readClipboardLink(context)
    }

    // Every mutation goes through here so the grid and the stored copy never diverge.
    fun updateShortcuts(next: List<StartShortcut>) {
        shortcuts = next
        shortcutsStore.save(next)
    }

    fun submitAddress() {
        val input = query.trim()
        if (input.isEmpty()) return
        onSubmitInput(input)
        query = ""
        onQueryChanged("")
        searchFocused = false
        focusManager.clearFocus()
        keyboard?.hide()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 24.dp),
    ) {
        BrandMark()
        Spacer(Modifier.height(24.dp))
        clipboardLink?.let { link ->
            SmartClipboardPill(
                url = link,
                onOpen = {
                    clipboardLink = null
                    onOpenUrl(link)
                },
                onDismiss = { clipboardLink = null },
                modifier = Modifier.padding(bottom = 12.dp),
            )
        }
        OutlinedTextField(
            value = query,
            onValueChange = {
                query = it
                onQueryChanged(it)
            },
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { state ->
                    if (state.isFocused != searchFocused) {
                        searchFocused = state.isFocused
                        if (state.isFocused) {
                            onSearchFocused()
                        } else {
                            onQueryChanged("")
                        }
                    }
                },
            singleLine = true,
            shape = MaterialTheme.shapes.medium,
            textStyle = MaterialTheme.typography.bodyLarge,
            placeholder = { Text(stringResource(R.string.start_search_placeholder)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                IconButton(onClick = { submitAddress() }, enabled = query.isNotBlank()) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = stringResource(R.string.start_go),
                    )
                }
            },
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { submitAddress() }),
        )
        if (searchFocused) {
            AddressSuggestionsPanel(
                suggestions = suggestions,
                engineId = searchEngineId,
                onSuggestionClick = { suggestion ->
                    query = ""
                    onQueryChanged("")
                    searchFocused = false
                    focusManager.clearFocus()
                    onSuggestionSelected(suggestion)
                },
                onEngineSelected = onEngineSelected,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Spacer(Modifier.height(20.dp))
        // Only actions with a callback are rendered; the signature stays at two callbacks.
        QuickActionCard(
            icon = Icons.Filled.Download,
            title = stringResource(R.string.start_quick_downloads),
            subtitle = stringResource(R.string.start_quick_downloads_subtitle),
            onClick = onOpenDownloads,
        )
        Spacer(Modifier.height(24.dp))
        ShortcutsSection(
            shortcuts = shortcuts,
            editing = editingShortcuts,
            onToggleEditing = {
                // Entering edit mode is a mode change, so it gets the same long-press tick the
                // gesture itself would produce.
                if (!editingShortcuts) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
                editingShortcuts = !editingShortcuts
            },
            onOpen = { shortcut -> onOpenUrl(shortcut.url) },
            onRemove = { shortcut ->
                val next = shortcuts - shortcut
                updateShortcuts(next)
                if (next.isEmpty()) editingShortcuts = false
            },
            onAdd = { showAddShortcut = true },
        )
    }

    if (showAddShortcut) {
        AddShortcutDialog(
            onDismiss = { showAddShortcut = false },
            onAdd = { label, address ->
                if (shortcuts.size < MAX_SHORTCUTS) {
                    val url = when (
                        val resolved = AddressInputResolver().resolve(address, searchEngineId)
                    ) {
                        is ResolvedAddress.Url -> resolved.url
                        is ResolvedAddress.Search -> resolved.url
                        null -> ""
                    }
                    if (url.isNotBlank()) {
                        // Re-adding an address updates its label instead of duplicating the tile.
                        updateShortcuts(
                            shortcuts.filterNot { it.url == url } + StartShortcut(label, url),
                        )
                    }
                }
                showAddShortcut = false
            },
        )
    }
}

/**
 * Masthead: a small ink logotype and the wordmark, left-aligned like an instrument's label
 * plate. The decorative glyph is not announced; the wordmark carries the name.
 */
@Composable
private fun BrandMark() {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                modifier = Modifier.size(30.dp),
                shape = MaterialTheme.shapes.small,
                // The mark keeps the toolbar's solid brand purple in both schemes.
                color = HyperDMSemanticColors.toolbar,
                contentColor = HyperDMSemanticColors.onToolbar,
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.Download,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontSize = 26.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.8).sp,
                ),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.start_tagline),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** One full-width entry point, drawn as a bordered ledger row rather than a tinted card. */
@Composable
private fun QuickActionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick, role = Role.Button)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier.size(36.dp),
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(20.dp))
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.data,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Editable grid of saved shortcuts, two per row so it stays safe at 360 dp. */
@Composable
private fun ShortcutsSection(
    shortcuts: List<StartShortcut>,
    editing: Boolean,
    onToggleEditing: () -> Unit,
    onOpen: (StartShortcut) -> Unit,
    onRemove: (StartShortcut) -> Unit,
    onAdd: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.start_shortcuts),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            TextButton(onClick = onToggleEditing) {
                Text(
                    stringResource(
                        if (editing) R.string.start_done else R.string.start_edit,
                    ),
                )
            }
        }
        if (editing) {
            Text(
                text = stringResource(R.string.start_remove_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            shortcuts.chunked(2).forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    row.forEach { shortcut ->
                        ShortcutTile(
                            shortcut = shortcut,
                            editing = editing,
                            onClick = { if (editing) onRemove(shortcut) else onOpen(shortcut) },
                            onLongClick = onToggleEditing,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
        if (!editing && shortcuts.size < MAX_SHORTCUTS) {
            Spacer(Modifier.height(12.dp))
            FilledTonalButton(
                onClick = onAdd,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.start_add_shortcut))
            }
        }
    }
}

/**
 * One shortcut tile. Tapping opens it (or removes it while editing); long-pressing toggles
 * edit mode, and the Edit/Done button offers the same action for accessibility.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShortcutTile(
    shortcut: StartShortcut,
    editing: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClickLabel = stringResource(
                        if (editing) R.string.start_remove_shortcut else R.string.start_open_shortcut,
                        shortcut.label,
                    ),
                    onLongClickLabel = stringResource(
                        if (editing) R.string.start_finish_editing else R.string.start_edit_shortcuts,
                    ),
                    onLongClick = onLongClick,
                    onClick = onClick,
                )
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Language,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.weight(1f))
                if (editing) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Text(
                text = shortcut.label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = shortcut.hostLabel(),
                style = MaterialTheme.typography.data,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Local-only add form; nothing leaves the page until the URL is opened. */
@Composable
private fun AddShortcutDialog(
    onDismiss: () -> Unit,
    onAdd: (label: String, address: String) -> Unit,
) {
    var label by rememberSaveable { mutableStateOf("") }
    var address by rememberSaveable { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.start_add_shortcut)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.start_shortcut_name)) },
                )
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.start_shortcut_address)) },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done,
                    ),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onAdd(label.trim(), address.trim()) },
                enabled = label.isNotBlank() && address.isNotBlank(),
            ) {
                Text(stringResource(R.string.start_add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.start_cancel))
            }
        },
    )
}

/**
 * Dismissible "you copied a link" pill shown above the search field.
 *
 * Only the host is rendered: a copied URL's path or query string can carry a signed token, so the
 * full address is never displayed, announced, or logged. Magnet links have no host and fall back
 * to a generic label.
 */
@Composable
private fun SmartClipboardPill(
    url: String,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val host = remember(url) { clipboardLinkHost(url) }
    val label = host ?: stringResource(R.string.start_clipboard_pill_magnet)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.ContentPaste,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = stringResource(R.string.start_clipboard_pill_message, label),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onOpen) {
                Text(stringResource(R.string.start_clipboard_pill_open))
            }
            IconButton(onClick = onDismiss) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.start_clipboard_pill_dismiss),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * Primary clip text when it is an openable link, otherwise null.
 *
 * The text is trimmed and scheme-checked only; it is never logged, persisted, or rendered in
 * full. Oversized clips are ignored so a copied document cannot be mistaken for a link.
 */
private fun readClipboardLink(context: Context): String? {
    val manager = context.getSystemService(ClipboardManager::class.java) ?: return null
    val clip = manager.primaryClip ?: return null
    if (clip.itemCount == 0) return null
    val text = clip.getItemAt(0).coerceToText(context)?.toString()?.trim() ?: return null
    if (text.isEmpty() || text.length > MAX_CLIPBOARD_LINK_CHARS) return null
    return text.takeIf { isOpenableLink(it) }
}

private fun isOpenableLink(text: String): Boolean =
    text.startsWith("http://", ignoreCase = true) ||
        text.startsWith("https://", ignoreCase = true) ||
        text.startsWith("magnet:", ignoreCase = true)

/** Host of an http(s) link, or null for anything else (magnet links have no host). */
private fun clipboardLinkHost(url: String): String? {
    if (!url.startsWith("http://", ignoreCase = true) &&
        !url.startsWith("https://", ignoreCase = true)
    ) {
        return null
    }
    return runCatching { java.net.URI(url).host }.getOrNull()?.takeIf { it.isNotBlank() }
}

/** Display form of a shortcut URL: host only, no scheme or `www.` prefix. */
private fun StartShortcut.hostLabel(): String =
    url.substringAfter("://").substringBefore('/').removePrefix("www.")

/** Flattens the shortcut list to label/URL pairs so [rememberSaveable] can store it in a Bundle. */
private val shortcutListSaver: Saver<List<StartShortcut>, Any> =
    listSaver<List<StartShortcut>, String>(
        save = { shortcuts -> shortcuts.flatMap { listOf(it.label, it.url) } },
        restore = { saved ->
            saved.chunked(2).mapNotNull { pair ->
                if (pair.size == 2) StartShortcut(pair[0], pair[1]) else null
            }
        },
    )

/** Keeps the shortcut grid at a phone-friendly size. */
private const val MAX_SHORTCUTS = 6

/** Anything longer is a copied document, not a link, and is ignored by the clipboard pill. */
private const val MAX_CLIPBOARD_LINK_CHARS = 2048

/** Starting tiles; editable and removable, and nothing here touches the network. */
private val DEFAULT_SHORTCUTS = listOf(
    StartShortcut("DuckDuckGo", "https://duckduckgo.com"),
    StartShortcut("Wikipedia", "https://www.wikipedia.org"),
    StartShortcut("GitHub", "https://github.com"),
    StartShortcut("Internet Archive", "https://archive.org"),
)
