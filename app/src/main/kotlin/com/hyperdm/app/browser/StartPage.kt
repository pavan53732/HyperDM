package com.hyperdm.app.browser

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
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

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
) {
    var query by rememberSaveable { mutableStateOf("") }
    var shortcuts by rememberSaveable(stateSaver = shortcutListSaver) {
        mutableStateOf(DEFAULT_SHORTCUTS)
    }
    var editingShortcuts by rememberSaveable { mutableStateOf(false) }
    var showAddShortcut by rememberSaveable { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    fun submitAddress() {
        val input = query.trim()
        if (input.isEmpty()) return
        onOpenUrl(normalizeAddress(input))
        query = ""
        focusManager.clearFocus()
        keyboard?.hide()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BrandMark()
        Spacer(Modifier.height(28.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = CircleShape,
            textStyle = MaterialTheme.typography.bodyLarge,
            label = { Text("Search or enter address") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                IconButton(onClick = { submitAddress() }, enabled = query.isNotBlank()) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Go")
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { submitAddress() }),
        )
        Spacer(Modifier.height(28.dp))
        // Only actions with a callback are rendered; the signature stays at two callbacks.
        QuickActionCard(
            icon = Icons.Filled.Download,
            title = "Downloads",
            subtitle = "Transfers and saved media",
            onClick = onOpenDownloads,
        )
        Spacer(Modifier.height(28.dp))
        ShortcutsSection(
            shortcuts = shortcuts,
            editing = editingShortcuts,
            onToggleEditing = { editingShortcuts = !editingShortcuts },
            onOpen = { shortcut -> onOpenUrl(shortcut.url) },
            onRemove = { shortcut ->
                shortcuts = shortcuts - shortcut
                if (shortcuts.isEmpty()) editingShortcuts = false
            },
            onAdd = { showAddShortcut = true },
        )
    }

    if (showAddShortcut) {
        AddShortcutDialog(
            onDismiss = { showAddShortcut = false },
            onAdd = { label, address ->
                if (shortcuts.size < MAX_SHORTCUTS) {
                    val url = normalizeAddress(address)
                    // Re-adding an address updates its label instead of duplicating the tile.
                    shortcuts = shortcuts.filterNot { it.url == url } + Shortcut(label, url)
                }
                showAddShortcut = false
            },
        )
    }
}

/** Large vector mark plus the product wordmark; decorative icon, readable text. */
@Composable
private fun BrandMark() {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            modifier = Modifier.size(96.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Filled.Download,
                    contentDescription = null,
                    modifier = Modifier.size(48.dp),
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = "HyperDM",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = "Browse, download, keep.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** One full-width entry point for a top-level destination. */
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
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick, role = Role.Button)
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondary,
                contentColor = MaterialTheme.colorScheme.onSecondary,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.padding(10.dp).size(24.dp),
                )
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleMedium)
                Text(text = subtitle, style = MaterialTheme.typography.bodySmall)
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** Editable grid of saved shortcuts, two per row so it stays safe at 360 dp. */
@Composable
private fun ShortcutsSection(
    shortcuts: List<Shortcut>,
    editing: Boolean,
    onToggleEditing: () -> Unit,
    onOpen: (Shortcut) -> Unit,
    onRemove: (Shortcut) -> Unit,
    onAdd: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Shortcuts",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            TextButton(onClick = onToggleEditing) {
                Text(if (editing) "Done" else "Edit")
            }
        }
        if (editing) {
            Text(
                text = "Tap a shortcut to remove it.",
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
                Text("Add shortcut")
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
    shortcut: Shortcut,
    editing: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClickLabel = if (editing) "Remove ${shortcut.label}" else "Open ${shortcut.label}",
                    onLongClickLabel = if (editing) "Finish editing shortcuts" else "Edit shortcuts",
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
                style = MaterialTheme.typography.bodySmall,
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
        title = { Text("Add shortcut") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Name") },
                )
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Address") },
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
                Text("Add")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

/** Display form of a shortcut URL: host only, no scheme or `www.` prefix. */
private fun Shortcut.hostLabel(): String =
    url.substringAfter("://").substringBefore('/').removePrefix("www.")

/**
 * Mirrors BrowserScreen's private `normalize`: an explicit http(s) URL is kept, text with
 * spaces becomes a search, a bare host gets a scheme, and anything else is searched.
 */
private fun normalizeAddress(input: String): String = when {
    input.startsWith("http://") || input.startsWith("https://") -> input
    input.contains(' ') -> "https://www.google.com/search?q=${input.replace(' ', '+')}"
    input.contains('.') -> "https://$input"
    else -> "https://www.google.com/search?q=$input"
}

/** A user-created shortcut; only label and URL are persisted. */
private data class Shortcut(val label: String, val url: String)

/** Flattens the shortcut list to label/URL pairs so [rememberSaveable] can store it in a Bundle. */
private val shortcutListSaver: Saver<List<Shortcut>, Any> = listSaver<List<Shortcut>, String>(
    save = { shortcuts -> shortcuts.flatMap { listOf(it.label, it.url) } },
    restore = { saved ->
        saved.chunked(2).mapNotNull { pair ->
            if (pair.size == 2) Shortcut(pair[0], pair[1]) else null
        }
    },
)

/** Keeps the shortcut grid at a phone-friendly size. */
private const val MAX_SHORTCUTS = 6

/** Starting tiles; editable and removable, and nothing here touches the network. */
private val DEFAULT_SHORTCUTS = listOf(
    Shortcut("DuckDuckGo", "https://duckduckgo.com"),
    Shortcut("Wikipedia", "https://www.wikipedia.org"),
    Shortcut("GitHub", "https://github.com"),
    Shortcut("Internet Archive", "https://archive.org"),
)
