package com.hyperdm.app.features.homepage

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.PendingDestination
import com.hyperdm.app.R
import com.hyperdm.app.browser.PendingOpenUrl
import com.hyperdm.app.browser.PendingUrlBurst
import com.hyperdm.app.features.browseractions.ReverseImageSearch
import com.hyperdm.app.features.browseractions.ReverseImageSearchSheet
import com.hyperdm.app.features.linkgrabber.LinkUrlParser
import com.hyperdm.app.ui.components.hyperGlassCard
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.browser.manage.Bookmark
import com.hyperdm.browser.manage.HistoryEntry
import com.hyperdm.browser.search.SearchEngineCatalog
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadState

/**
 * Homepage / Start Page (2.3.1–2.3.5, 2.3.9): editable/reorderable shortcuts up to 100, website
 * or custom icons, internal & bookmark shortcuts, long-press & multi-select actions, and a
 * simple search-only homepage switch.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomepageScreen(
    onOpenUrl: (String) -> Unit = { url ->
        PendingOpenUrl.set(url)
        PendingDestination.set("browser")
    },
    onOpenUrls: (List<String>) -> Unit = { urls ->
        val httpUrls = urls.mapNotNull { LinkUrlParser.normalize(it) }.take(20)
        if (httpUrls.size == 1) {
            PendingOpenUrl.set(httpUrls.first())
            PendingDestination.set("browser")
        } else if (httpUrls.isNotEmpty()) {
            PendingUrlBurst.set(httpUrls)
            PendingDestination.set("browser")
        }
    },
    onOpenInternalScreen: (InternalScreenTarget) -> Unit = { target ->
        target.defaultRoute?.let { PendingDestination.set(it) }
    },
    searchEngineId: String = SearchEngineCatalog.DEFAULT_ENGINE_ID,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    viewModel: HomepageViewModel = hiltViewModel(),
) {
    val shortcuts by viewModel.shortcuts.collectAsStateWithLifecycle()
    val simpleHomepage by viewModel.simpleHomepage.collectAsStateWithLifecycle()
    val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
    val recentDownloads by viewModel.recentDownloads.collectAsStateWithLifecycle()
    val recentHistory by viewModel.recentHistory.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { viewModel.refreshRecentHistory() }

    var query by rememberSaveable { mutableStateOf("") }
    var editMode by rememberSaveable { mutableStateOf(false) }
    var multiSelect by rememberSaveable { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(emptySet<String>()) }
    var showAddDialog by remember { mutableStateOf(false) }
    var editingShortcut by remember { mutableStateOf<HomepageShortcut?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var overflowOpen by remember { mutableStateOf(false) }
    var showImageSearch by remember { mutableStateOf(false) }
    var imageSearchEnginePickerUrl by remember { mutableStateOf<String?>(null) }
    var noticeFull by remember { mutableStateOf(false) }

    fun submitSearch() {
        val q = query.trim()
        if (q.isEmpty()) return
        val directUrl = if (' ' !in q && ('.' in q || q.startsWith("http", ignoreCase = true))) {
            LinkUrlParser.normalize(if (q.startsWith("http", ignoreCase = true)) q else "https://$q")
        } else null
        onOpenUrl(directUrl ?: SearchEngineCatalog.searchUrl(searchEngineId, q))
    }

    fun openShortcut(shortcut: HomepageShortcut) {
        if (shortcut.kind == ShortcutKind.INTERNAL_SCREEN) {
            InternalScreenTarget.fromId(shortcut.value)?.let(onOpenInternalScreen)
        } else {
            val target = if (shortcut.kind == ShortcutKind.BOOKMARK) {
                bookmarks.firstOrNull { it.id == shortcut.bookmarkId }?.sourceUrl ?: shortcut.value
            } else shortcut.value
            onOpenUrl(target)
        }
    }

    Scaffold(
        modifier = modifier,
        containerColor = HyperDMSemanticColors.midnightCanvas,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.wave9_homepage_title), style = MaterialTheme.typography.titleMedium)
                        if (!simpleHomepage) {
                            Text(
                                stringResource(
                                    R.string.wave9_homepage_shortcut_count,
                                    shortcuts.size,
                                    ShortcutListLogic.MAX_SHORTCUTS,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.wave9_back))
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { showAddDialog = true }) {
                        Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.wave9_homepage_add_shortcut))
                    }
                    Box {
                        IconButton(onClick = { overflowOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = null)
                        }
                        DropdownMenu(expanded = overflowOpen, onDismissRequest = { overflowOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wave9_homepage_add_shortcut)) },
                                onClick = { overflowOpen = false; showAddDialog = true },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wave9_homepage_edit_reorder)) },
                                onClick = { overflowOpen = false; editMode = !editMode; multiSelect = false },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wave9_homepage_multi_select)) },
                                onClick = {
                                    overflowOpen = false
                                    multiSelect = true
                                    editMode = false
                                    selectedIds = emptySet()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wave9_homepage_search_by_image)) },
                                onClick = { overflowOpen = false; showImageSearch = true },
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = HyperDMSemanticColors.toolbar,
                    titleContentColor = HyperDMSemanticColors.onToolbar,
                    navigationIconContentColor = HyperDMSemanticColors.onToolbar,
                    actionIconContentColor = HyperDMSemanticColors.onToolbar,
                ),
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            Column(
                modifier = Modifier
                    .then(
                        if (simpleHomepage) Modifier.align(Alignment.TopCenter).verticalScroll(rememberScrollState())
                        else Modifier.fillMaxSize(),
                    )
                    .padding(horizontal = 16.dp),
            ) {
                Spacer(Modifier.heightIn(min = if (simpleHomepage) 56.dp else 10.dp))
                SearchBarRow(
                    query = query,
                    onQueryChange = { query = it },
                    onSubmit = { submitSearch() },
                    onImageSearch = { showImageSearch = true },
                )
                Spacer(Modifier.size(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.wave9_homepage_simple_toggle), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = simpleHomepage,
                        onCheckedChange = {
                            viewModel.setSimpleHomepage(it)
                            editMode = false
                            multiSelect = false
                        },
                    )
                }

                if (!simpleHomepage) {
                    when {
                        multiSelect -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .hyperGlassCard(shape = RoundedCornerShape(16.dp))
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    stringResource(R.string.wave9_homepage_selected_count, selectedIds.size),
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = {
                                    selectedIds = if (selectedIds.size == shortcuts.size) emptySet() else shortcuts.map { it.id }.toSet()
                                }) { Text(stringResource(R.string.wave9_grabber_select_all)) }
                                TextButton(
                                    enabled = selectedIds.isNotEmpty(),
                                    onClick = {
                                        val urls = shortcuts.filter { it.id in selectedIds }.mapNotNull { s ->
                                            when (s.kind) {
                                                ShortcutKind.WEBSITE -> s.value
                                                ShortcutKind.BOOKMARK ->
                                                    bookmarks.firstOrNull { b -> b.id == s.bookmarkId }?.sourceUrl ?: s.value
                                                ShortcutKind.INTERNAL_SCREEN -> null
                                            }
                                        }
                                        onOpenUrls(urls)
                                    },
                                ) { Text(stringResource(R.string.wave9_grabber_open)) }
                                TextButton(
                                    enabled = selectedIds.isNotEmpty(),
                                    onClick = { confirmDelete = true },
                                ) { Text(stringResource(R.string.wave9_homepage_delete)) }
                                TextButton(onClick = { multiSelect = false; selectedIds = emptySet() }) {
                                    Text(stringResource(R.string.wave9_homepage_done))
                                }
                            }
                        }
                        editMode -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .hyperGlassCard(shape = RoundedCornerShape(16.dp))
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    stringResource(R.string.wave9_homepage_reorder_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = { editMode = false }) {
                                    Text(stringResource(R.string.wave9_homepage_done))
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = HyperDMSemanticColors.hyperPurple.copy(alpha = 0.16f))

                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 104.dp),
                        contentPadding = PaddingValues(top = 12.dp, bottom = 28.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(items = shortcuts, key = { it.id }) { shortcut ->
                            val index = shortcuts.indexOfFirst { it.id == shortcut.id }
                            ShortcutTile(
                                shortcut = shortcut,
                                iconUrls = viewModel.candidateIconUrls(shortcut),
                                viewModel = viewModel,
                                displayTitle = shortcutDisplayTitle(shortcut, bookmarks),
                                editMode = editMode,
                                multiSelect = multiSelect,
                                checked = shortcut.id in selectedIds,
                                canMoveEarlier = index > 0,
                                canMoveLater = index in 0 until shortcuts.lastIndex,
                                onClick = {
                                    if (multiSelect) {
                                        selectedIds = if (shortcut.id in selectedIds) selectedIds - shortcut.id
                                        else selectedIds + shortcut.id
                                    } else if (!editMode) openShortcut(shortcut)
                                },
                                onLongClick = {
                                    if (!multiSelect) {
                                        selectedIds = setOf(shortcut.id)
                                    }
                                },
                                onOpen = { openShortcut(shortcut) },
                                onEdit = { editingShortcut = shortcut },
                                onRemove = { viewModel.removeShortcuts(setOf(shortcut.id)) },
                                onMoveToTop = { viewModel.moveToTop(shortcut.id) },
                                onMoveEarlier = { viewModel.moveBy(shortcut.id, -1) },
                                onMoveLater = { viewModel.moveBy(shortcut.id, 1) },
                                onSelectMultiple = { multiSelect = true; selectedIds = setOf(shortcut.id) },
                            )
                        }
                        item(key = "add-shortcut-tile") {
                            AddShortcutTile(onClick = { showAddDialog = true })
                        }
                        if (!editMode && recentHistory.isNotEmpty()) {
                            item(key = "continue-browsing", span = { GridItemSpan(maxLineSpan) }) {
                                ContinueBrowsingCard(
                                    entries = recentHistory,
                                    onOpenUrl = onOpenUrl,
                                )
                            }
                        }
                        if (!editMode && recentDownloads.isNotEmpty()) {
                            item(key = "recent-downloads", span = { GridItemSpan(maxLineSpan) }) {
                                RecentDownloadsCard(jobs = recentDownloads)
                            }
                        }
                    }
                } else {
                    Spacer(Modifier.heightIn(min = 40.dp))
                }
            }

            if (noticeFull) {
                // Lightweight full-banner alert dialog to make the 100 cap explicit.
                AlertDialog(
                    onDismissRequest = { noticeFull = false },
                    confirmButton = { TextButton(onClick = { noticeFull = false }) { Text(stringResource(R.string.wave9_ok)) } },
                    text = { Text(stringResource(R.string.wave9_shortcut_limit_reached)) },
                )
            }
        }
    }

    if (showAddDialog || editingShortcut != null) {
        ShortcutEditorDialog(
            existing = editingShortcut,
            isFull = shortcuts.size >= ShortcutListLogic.MAX_SHORTCUTS && editingShortcut == null,
            bookmarks = bookmarks,
            onLoadBookmarks = viewModel::refreshBookmarks,
            onDismiss = {
                showAddDialog = false
                editingShortcut = null
            },
            onSave = { title, kind, value, icon, bookmarkId ->
                val editing = editingShortcut
                val ok = if (editing != null) {
                    viewModel.updateShortcut(editing.id, title, value, icon)
                } else {
                    viewModel.addShortcut(title, kind, value, icon, bookmarkId)
                }
                if (ok || editingShortcut != null) {
                    showAddDialog = false
                    editingShortcut = null
                } else {
                    noticeFull = true
                }
            },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            text = { Text(stringResource(R.string.wave9_homepage_confirm_delete, selectedIds.size)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.removeShortcuts(selectedIds)
                    selectedIds = emptySet()
                    confirmDelete = false
                }) { Text(stringResource(R.string.wave9_homepage_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.wave9_cancel)) }
            },
        )
    }

    if (showImageSearch) {
        var imageUrl by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showImageSearch = false },
            title = { Text(stringResource(R.string.wave9_search_by_image)) },
            text = {
                OutlinedTextField(
                    value = imageUrl,
                    onValueChange = { imageUrl = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.wave9_homepage_image_url_label)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = ReverseImageSearch.isValidImageUrl(imageUrl),
                    onClick = {
                        val clean = imageUrl.trim()
                        showImageSearch = false
                        imageSearchEnginePickerUrl = clean
                    },
                ) { Text(stringResource(R.string.wave9_grabber_open)) }
            },
            dismissButton = {
                TextButton(onClick = { showImageSearch = false }) { Text(stringResource(R.string.wave9_cancel)) }
            },
        )
    }

    imageSearchEnginePickerUrl?.let { url ->
        ReverseImageSearchSheet(
            imageUrl = url,
            onDismiss = { imageSearchEnginePickerUrl = null },
            onOpenUrl = { searchUrl ->
                imageSearchEnginePickerUrl = null
                onOpenUrl(searchUrl)
            },
        )
    }
}

@Composable
private fun SearchBarRow(
    query: String,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onImageSearch: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier
            .fillMaxWidth()
            .hyperGlassCard(shape = RoundedCornerShape(28.dp), accentGlow = true)
            .padding(start = 6.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            leadingIcon = {
                Icon(
                    Icons.Filled.Search,
                    contentDescription = null,
                    tint = HyperDMSemanticColors.electricBlue,
                )
            },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            placeholder = { Text(stringResource(R.string.wave9_homepage_search_hint)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
            shape = RoundedCornerShape(24.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                focusedBorderColor = HyperDMSemanticColors.hyperPurple,
                unfocusedBorderColor = Color.Transparent,
                cursorColor = HyperDMSemanticColors.electricBlue,
            ),
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onImageSearch) {
            Icon(
                Icons.Filled.ImageSearch,
                contentDescription = stringResource(R.string.wave9_search_by_image),
                tint = HyperDMSemanticColors.electricBlue,
            )
        }
    }
}

@Composable
private fun ShortcutTile(
    shortcut: HomepageShortcut,
    iconUrls: List<String>,
    viewModel: HomepageViewModel,
    displayTitle: String,
    editMode: Boolean,
    multiSelect: Boolean,
    checked: Boolean,
    canMoveEarlier: Boolean,
    canMoveLater: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
    onMoveToTop: () -> Unit,
    onMoveEarlier: () -> Unit,
    onMoveLater: () -> Unit,
    onSelectMultiple: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }

    Box {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = HyperDMSemanticColors.surfaceCard,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = BorderStroke(
                width = 1.dp,
                color = if (checked) {
                    HyperDMSemanticColors.hyperPurple
                } else {
                    HyperDMSemanticColors.hyperPurple.copy(alpha = 0.18f)
                },
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        onClick = onClick,
                        onLongClick = { menuOpen = true },
                    )
                    .padding(horizontal = 6.dp, vertical = 10.dp),
            ) {
                Box {
                    ShortcutIcon(iconUrls = iconUrls, title = displayTitle, viewModel = viewModel)
                    if (multiSelect) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { onClick() },
                            colors = CheckboxDefaults.colors(
                                checkedColor = HyperDMSemanticColors.hyperPurple,
                                checkmarkColor = Color.White,
                            ),
                            modifier = Modifier.size(22.dp).align(Alignment.TopEnd),
                        )
                    }
                }
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (editMode) {
                    Row(horizontalArrangement = Arrangement.spacedBy(0.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onMoveEarlier, enabled = canMoveEarlier, modifier = Modifier.size(34.dp)) {
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                contentDescription = stringResource(R.string.wave9_homepage_move_up),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        IconButton(onClick = onMoveLater, enabled = canMoveLater, modifier = Modifier.size(34.dp)) {
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = stringResource(R.string.wave9_homepage_move_down),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }

        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.wave9_grabber_open)) },
                onClick = { menuOpen = false; onOpen() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.wave9_homepage_edit_shortcut)) },
                onClick = { menuOpen = false; onEdit() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.wave9_homepage_move_to_top)) },
                onClick = { menuOpen = false; onMoveToTop() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.wave9_homepage_multi_select)) },
                onClick = { menuOpen = false; onSelectMultiple() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.wave9_homepage_delete)) },
                onClick = { menuOpen = false; onRemove() },
            )
        }
    }
}

@Composable
private fun ShortcutIcon(iconUrls: List<String>, title: String, viewModel: HomepageViewModel) {
    val bitmap by produceState<android.graphics.Bitmap?>(initialValue = null, key1 = iconUrls) {
        var loaded: android.graphics.Bitmap? = null
        for (url in iconUrls) {
            loaded = viewModel.loadIconBitmap(url)
            if (loaded != null) break
        }
        value = loaded
    }
    val bmp = bitmap
    if (bmp != null) {
        androidx.compose.foundation.Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)),
        )
    } else {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(HyperDMSemanticColors.hyperPurple.copy(alpha = 0.20f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = title.trim().firstOrNull()?.uppercase() ?: "?",
                style = MaterialTheme.typography.titleMedium,
                color = HyperDMSemanticColors.electricBlue,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun AddShortcutTile(onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = HyperDMSemanticColors.surfaceCard,
        border = BorderStroke(1.dp, HyperDMSemanticColors.hyperPurple.copy(alpha = 0.18f)),
        modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onClick),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(vertical = 14.dp, horizontal = 6.dp),
        ) {
            Icon(
                Icons.Filled.Add,
                contentDescription = null,
                tint = HyperDMSemanticColors.electricBlue,
                modifier = Modifier.size(32.dp),
            )
            Spacer(Modifier.size(6.dp))
            Text(
                text = stringResource(R.string.wave9_homepage_add_shortcut),
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Shared AMOLED-midnight card shell for the homepage widgets. */
@Composable
private fun HomepageWidgetCard(title: String, content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = HyperDMSemanticColors.surfaceCard,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, HyperDMSemanticColors.hyperPurple.copy(alpha = 0.18f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = HyperDMSemanticColors.electricBlue,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
            content()
        }
    }
}

@Composable
private fun ContinueBrowsingCard(
    entries: List<HistoryEntry>,
    onOpenUrl: (String) -> Unit,
) {
    HomepageWidgetCard(title = stringResource(R.string.wave9_homepage_continue_browsing)) {
        entries.forEach { entry ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onOpenUrl(entry.sourceUrl) }
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = entry.title.ifBlank { entry.urlLabel },
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = entry.urlLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun RecentDownloadsCard(jobs: List<DownloadJob>) {
    HomepageWidgetCard(title = stringResource(R.string.wave9_homepage_recent_downloads)) {
        jobs.forEach { job ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            ) {
                Text(
                    text = job.fileName,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                DownloadStateBadge(state = job.state)
            }
        }
    }
}

@Composable
private fun DownloadStateBadge(state: DownloadState) {
    val color = when (state) {
        DownloadState.COMPLETED -> HyperDMSemanticColors.success
        DownloadState.FAILED,
        DownloadState.ACTION_REQUIRED,
        DownloadState.CANCELLED,
        -> HyperDMSemanticColors.warning
        else -> HyperDMSemanticColors.electricBlue
    }
    val label = stringResource(
        when (state) {
            DownloadState.QUEUED -> R.string.wave9_homepage_dl_state_queued
            DownloadState.HELD -> R.string.wave9_homepage_dl_state_held
            DownloadState.RUNNING -> R.string.wave9_homepage_dl_state_running
            DownloadState.PAUSED -> R.string.wave9_homepage_dl_state_paused
            DownloadState.RETRY_PENDING -> R.string.wave9_homepage_dl_state_retry_pending
            DownloadState.FINALIZING -> R.string.wave9_homepage_dl_state_finalizing
            DownloadState.COMPLETED -> R.string.wave9_homepage_dl_state_completed
            DownloadState.FAILED -> R.string.wave9_homepage_dl_state_failed
            DownloadState.ACTION_REQUIRED -> R.string.wave9_homepage_dl_state_action_required
            DownloadState.CANCELLED -> R.string.wave9_homepage_dl_state_cancelled
        },
    )
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = color.copy(alpha = 0.16f),
        contentColor = color,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShortcutEditorDialog(
    existing: HomepageShortcut?,
    isFull: Boolean,
    bookmarks: List<Bookmark>,
    onLoadBookmarks: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (title: String, kind: ShortcutKind, value: String, icon: String?, bookmarkId: String?) -> Unit,
) {
    var kind by remember(existing) { mutableStateOf(existing?.kind ?: ShortcutKind.WEBSITE) }
    var title by remember(existing) { mutableStateOf(existing?.title.orEmpty()) }
    var url by remember(existing) { mutableStateOf(if (existing?.kind != ShortcutKind.INTERNAL_SCREEN) existing?.value.orEmpty() else "") }
    var icon by remember(existing) { mutableStateOf(existing?.customIconUrl.orEmpty()) }
    var selectedScreen by remember(existing) {
        mutableStateOf(existing?.internalTarget ?: InternalScreenTarget.BOOKMARKS)
    }
    var selectedBookmark by remember(existing, bookmarks) {
        mutableStateOf(existing?.bookmarkId?.let { id -> bookmarks.firstOrNull { it.id == id } })
    }
    var bookmarkQuery by remember { mutableStateOf("") }

    val filteredBookmarks = remember(bookmarks, bookmarkQuery) {
        val q = bookmarkQuery.trim().lowercase()
        if (q.isEmpty()) bookmarks else bookmarks.filter {
            it.title.lowercase().contains(q) || it.urlLabel.lowercase().contains(q)
        }
    }

    val screenLabel = stringResource(labelResForScreen(selectedScreen))
    val validValue = when (kind) {
        ShortcutKind.WEBSITE -> LinkUrlParser.normalize(url) != null
        ShortcutKind.INTERNAL_SCREEN -> true
        ShortcutKind.BOOKMARK -> selectedBookmark != null || (url.isNotBlank() && LinkUrlParser.normalize(url) != null)
    }

    LaunchedEffect(kind) {
        if (kind == ShortcutKind.BOOKMARK) onLoadBookmarks()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(if (existing != null) R.string.wave9_homepage_edit_shortcut else R.string.wave9_homepage_add_shortcut),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (existing == null && isFull) {
                    Text(
                        text = stringResource(R.string.wave9_shortcut_limit_reached),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (existing == null || kind != ShortcutKind.INTERNAL_SCREEN) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                        FilterChip(
                            selected = kind == ShortcutKind.WEBSITE,
                            onClick = { kind = ShortcutKind.WEBSITE },
                            label = { Text(stringResource(R.string.wave9_homepage_tab_website)) },
                            enabled = existing == null || kind == ShortcutKind.WEBSITE,
                        )
                        FilterChip(
                            selected = kind == ShortcutKind.INTERNAL_SCREEN,
                            onClick = { kind = ShortcutKind.INTERNAL_SCREEN },
                            label = { Text(stringResource(R.string.wave9_homepage_tab_internal)) },
                            enabled = existing == null || kind == ShortcutKind.INTERNAL_SCREEN,
                        )
                        FilterChip(
                            selected = kind == ShortcutKind.BOOKMARK,
                            onClick = { kind = ShortcutKind.BOOKMARK },
                            label = { Text(stringResource(R.string.wave9_homepage_tab_bookmark)) },
                            enabled = existing == null || kind == ShortcutKind.BOOKMARK,
                        )
                    }
                }

                when (kind) {
                    ShortcutKind.WEBSITE -> {
                        OutlinedTextField(
                            value = title,
                            onValueChange = { title = it },
                            label = { Text(stringResource(R.string.wave9_homepage_field_title)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = url,
                            onValueChange = { url = it },
                            label = { Text(stringResource(R.string.wave9_homepage_field_url)) },
                            singleLine = true,
                            enabled = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = icon,
                            onValueChange = { icon = it },
                            label = { Text(stringResource(R.string.wave9_homepage_field_icon)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    ShortcutKind.INTERNAL_SCREEN -> {
                        Text(stringResource(R.string.wave9_homepage_choose_screen), style = MaterialTheme.typography.labelLarge)
                        LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
                            items(InternalScreenTarget.entries, key = { it.id }) { target ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth()
                                        .clickable { selectedScreen = target }
                                        .padding(vertical = 4.dp),
                                ) {
                                    RadioButton(selected = selectedScreen == target, onClick = { selectedScreen = target })
                                    Text(stringResource(labelResForScreen(target)), style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                    ShortcutKind.BOOKMARK -> {
                        OutlinedTextField(
                            value = bookmarkQuery,
                            onValueChange = { bookmarkQuery = it },
                            label = { Text(stringResource(R.string.wave9_homepage_bookmarks_filter)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (filteredBookmarks.isEmpty()) {
                            Text(stringResource(R.string.wave9_homepage_bookmarks_empty), style = MaterialTheme.typography.bodySmall)
                        } else {
                            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp)) {
                                items(filteredBookmarks, key = { it.id }) { bookmark ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth()
                                            .clickable {
                                                selectedBookmark = bookmark
                                                if (title.isBlank()) title = bookmark.title
                                                url = bookmark.sourceUrl
                                            }
                                            .padding(vertical = 4.dp),
                                    ) {
                                        RadioButton(
                                            selected = selectedBookmark?.id == bookmark.id,
                                            onClick = {
                                                selectedBookmark = bookmark
                                                if (title.isBlank()) title = bookmark.title
                                                url = bookmark.sourceUrl
                                            },
                                        )
                                        Column(Modifier.weight(1f)) {
                                            Text(bookmark.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                            Text(bookmark.urlLabel, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = validValue && (!isFull || existing != null),
                onClick = {
                    when (kind) {
                        ShortcutKind.WEBSITE -> onSave(title, kind, url, icon.takeIf { it.isNotBlank() }, null)
                        ShortcutKind.INTERNAL_SCREEN -> {
                            val label = screenLabel
                            onSave(
                                title.ifBlank { label },
                                kind,
                                selectedScreen.id,
                                icon.takeIf { it.isNotBlank() },
                                null,
                            )
                        }
                        ShortcutKind.BOOKMARK -> {
                            val b = selectedBookmark
                            onSave(
                                if (title.isNotBlank()) title else b?.title.orEmpty(),
                                kind,
                                b?.sourceUrl ?: url,
                                icon.takeIf { it.isNotBlank() },
                                b?.id,
                            )
                        }
                    }
                },
            ) { Text(stringResource(R.string.wave9_homepage_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.wave9_cancel)) }
        },
    )
}

@androidx.annotation.StringRes
fun labelResForScreen(target: InternalScreenTarget): Int = when (target) {
    InternalScreenTarget.BOOKMARKS -> R.string.wave9_screen_bookmarks
    InternalScreenTarget.HISTORY -> R.string.wave9_screen_history
    InternalScreenTarget.DOWNLOADS -> R.string.wave9_screen_downloads
    InternalScreenTarget.USERSCRIPTS -> R.string.wave9_screen_userscripts
    InternalScreenTarget.LINK_GRABBER -> R.string.wave9_screen_link_grabber
    InternalScreenTarget.SCHEDULER -> R.string.wave9_screen_scheduler
    InternalScreenTarget.CLIPBOARD_LINKS -> R.string.wave9_screen_clipboard_links
    InternalScreenTarget.PAGE_RESOURCES -> R.string.wave9_screen_page_resources
    InternalScreenTarget.QR_SCAN -> R.string.wave9_screen_qr_scan
    InternalScreenTarget.SETTINGS -> R.string.wave9_screen_settings
    InternalScreenTarget.SEARCH_ENGINE -> R.string.wave9_screen_search_engine
    InternalScreenTarget.BROWSER_SETTINGS -> R.string.wave9_screen_browser_settings
    InternalScreenTarget.PRIVACY_SETTINGS -> R.string.wave9_screen_privacy
    InternalScreenTarget.FILTER_SETTINGS -> R.string.wave9_screen_filters
    InternalScreenTarget.SITE_CONTROLS -> R.string.wave9_screen_site_controls
    InternalScreenTarget.MEDIA_DETECTION -> R.string.wave9_screen_media_detection
    InternalScreenTarget.AI_RANKING -> R.string.wave9_screen_ai_ranking
    InternalScreenTarget.ABOUT -> R.string.wave9_screen_about
}

@Composable
private fun shortcutDisplayTitle(shortcut: HomepageShortcut, bookmarks: List<Bookmark>): String {
    val internal = shortcut.internalTarget
    if (shortcut.kind == ShortcutKind.INTERNAL_SCREEN && internal != null) {
        return if (shortcut.title.isBlank() || shortcut.title == shortcut.value ||
            shortcut.title == internal.id || shortcut.title == internal.name
        ) {
            stringResource(labelResForScreen(internal))
        } else shortcut.title
    }
    if (shortcut.kind == ShortcutKind.BOOKMARK) {
        val match = bookmarks.firstOrNull { it.id == shortcut.bookmarkId }
        return match?.title?.takeIf { it.isNotBlank() } ?: shortcut.title
    }
    return shortcut.title
}
