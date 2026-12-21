package com.hyperdm.app.features.history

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.hyperdm.app.R
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.app.ui.theme.data
import com.hyperdm.app.ui.theme.dataLabel
import com.hyperdm.browser.manage.HistoryEntry
import com.hyperdm.browser.manage.HistoryPersistence
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

/**
 * Holds the visit list for [HistoryScreen]. [HistoryPersistence] is synchronous and backed by
 * Room, so every store call runs on [Dispatchers.IO] rather than blocking the main thread.
 * Only the redacted [HistoryEntry.urlLabel] and sanitized [HistoryEntry.title] reach the UI;
 * [HistoryEntry.sourceUrl] goes straight to the open callback and is never rendered.
 */
@HiltViewModel
internal class HistoryViewModel @Inject constructor(
    private val persistence: HistoryPersistence,
) : ViewModel() {

    private val _history = MutableStateFlow<List<HistoryEntry>>(emptyList())
    val history: StateFlow<List<HistoryEntry>> = _history.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _history.value = persistence.loadAll().sortedWith(
                compareByDescending<HistoryEntry> { it.visitedAtEpochMs }.thenByDescending { it.id },
            )
        }
    }

    fun remove(entry: HistoryEntry) {
        viewModelScope.launch(Dispatchers.IO) {
            persistence.remove(entry.id)
            _history.value = _history.value.filterNot { it.id == entry.id }
        }
    }

    fun clearAll() {
        viewModelScope.launch(Dispatchers.IO) {
            persistence.clear()
            _history.value = emptyList()
        }
    }
}

/**
 * Visit history: a searchable, newest-first list with a real open action, a per-row remove
 * action, and a confirmed "Clear all" action in the toolbar. The empty state distinguishes
 * "never visited anything" from "no search match".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(onBack: () -> Unit, onOpenUrl: (String) -> Unit) {
    val viewModel: HistoryViewModel = hiltViewModel()
    val history by viewModel.history.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var showClearDialog by rememberSaveable { mutableStateOf(false) }

    val visible = remember(history, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            history
        } else {
            history.filter {
                it.title.lowercase().contains(q) || it.urlLabel.lowercase().contains(q)
            }
        }
    }
    val untitled = stringResource(R.string.browserdata_untitled)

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
                    val backLabel = stringResource(R.string.browserdata_back)
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.semantics { contentDescription = backLabel },
                    ) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = null)
                    }
                },
                title = {
                    Text(
                        text = stringResource(R.string.browserdata_history_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    val clearLabel = stringResource(R.string.browserdata_clear_all_content_desc)
                    val clearState = pluralStringResource(
                        R.plurals.browserdata_clear_all_state,
                        history.size,
                        history.size,
                    )
                    IconButton(
                        onClick = { showClearDialog = true },
                        enabled = history.isNotEmpty(),
                        modifier = Modifier.semantics {
                            contentDescription = clearLabel
                            stateDescription = clearState
                        },
                    ) {
                        Icon(Icons.Filled.Delete, contentDescription = null)
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            val resultsLabel = pluralStringResource(
                R.plurals.browserdata_results,
                visible.size,
                visible.size,
            )
            val searchLabel = stringResource(R.string.browserdata_search_content_desc)
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 5.dp)
                    .semantics {
                        contentDescription = searchLabel
                        stateDescription = resultsLabel
                    },
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
                placeholder = { Text(stringResource(R.string.browserdata_search_history)) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        val clearQueryLabel = stringResource(R.string.browserdata_clear_search)
                        IconButton(
                            onClick = { query = "" },
                            modifier = Modifier.semantics { contentDescription = clearQueryLabel },
                        ) {
                            Icon(Icons.Filled.Clear, contentDescription = null)
                        }
                    }
                },
            )
            HorizontalDivider()

            if (visible.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (history.isEmpty()) {
                            stringResource(R.string.browserdata_no_history)
                        } else {
                            stringResource(R.string.browserdata_no_history_matches, query)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    items(items = visible, key = { it.id }, contentType = { "history" }) { entry ->
                        HistoryRow(
                            entry = entry,
                            untitled = untitled,
                            onOpen = { onOpenUrl(entry.sourceUrl) },
                            onRemove = { viewModel.remove(entry) },
                        )
                    }
                }
            }
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text(stringResource(R.string.browserdata_clear_all_title)) },
            text = {
                Text(stringResource(R.string.browserdata_clear_all_message, history.size))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearDialog = false
                        viewModel.clearAll()
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = HyperDMSemanticColors.error,
                    ),
                ) {
                    Text(stringResource(R.string.browserdata_clear_all))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text(stringResource(R.string.browserdata_cancel))
                }
            },
        )
    }
}

/** One 64dp history card: redacted host, title, visit time, and two 48dp actions. */
@Composable
private fun HistoryRow(
    entry: HistoryEntry,
    untitled: String,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
) {
    val title = entry.title.ifBlank { untitled }
    val visitedAt = stringResource(
        R.string.browserdata_visited_at,
        formatTimestamp(entry.visitedAtEpochMs),
    )
    val openLabel = stringResource(R.string.browserdata_open_label, title)
    val removeLabel = stringResource(R.string.browserdata_remove_label, title)
    val colors = MaterialTheme.colorScheme

    Surface(
        shape = MaterialTheme.shapes.small,
        color = colors.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(start = 10.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Filled.History,
                contentDescription = null,
                tint = colors.secondary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = entry.urlLabel,
                    style = MaterialTheme.typography.data,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = visitedAt,
                    style = MaterialTheme.typography.dataLabel,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(5.dp))
            IconButton(
                onClick = onOpen,
                modifier = Modifier
                    .size(48.dp)
                    .semantics {
                        contentDescription = openLabel
                        stateDescription = visitedAt
                    },
            ) {
                Icon(
                    Icons.Filled.OpenInBrowser,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(24.dp),
                )
            }
            IconButton(
                onClick = onRemove,
                modifier = Modifier
                    .size(48.dp)
                    .semantics {
                        contentDescription = removeLabel
                        stateDescription = visitedAt
                    },
            ) {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = null,
                    tint = HyperDMSemanticColors.error,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
}

/** Locale-aware medium date + short time; machine figures use the monospace data styles. */
@Composable
private fun formatTimestamp(epochMs: Long): String = remember(epochMs) {
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.getDefault())
        .format(Date(epochMs))
}
