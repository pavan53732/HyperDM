package com.hyperdm.app.features.bookmarks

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
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import com.hyperdm.browser.manage.Bookmark
import com.hyperdm.browser.manage.BookmarkPersistence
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
 * Holds the bookmark list for [BookmarksScreen]. [BookmarkPersistence] is synchronous and backed
 * by Room, so every store call runs on [Dispatchers.IO] rather than blocking the main thread.
 * Only the redacted [Bookmark.urlLabel] and sanitized [Bookmark.title] are ever handed to the UI;
 * [Bookmark.sourceUrl] is passed straight to the open callback and never rendered.
 */
@HiltViewModel
internal class BookmarksViewModel @Inject constructor(
    private val persistence: BookmarkPersistence,
) : ViewModel() {

    private val _bookmarks = MutableStateFlow<List<Bookmark>>(emptyList())
    val bookmarks: StateFlow<List<Bookmark>> = _bookmarks.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _bookmarks.value = persistence.loadAll().sortedWith(
                compareByDescending<Bookmark> { it.savedAtEpochMs }.thenByDescending { it.id },
            )
        }
    }

    fun remove(bookmark: Bookmark) {
        viewModelScope.launch(Dispatchers.IO) {
            persistence.remove(bookmark.id)
            _bookmarks.value = _bookmarks.value.filterNot { it.id == bookmark.id }
        }
    }
}

/**
 * Bookmark manager: a searchable, newest-first list with a real open action and a per-row
 * remove action. The empty state distinguishes "never saved anything" from "no search match".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookmarksScreen(onBack: () -> Unit, onOpenUrl: (String) -> Unit) {
    val viewModel: BookmarksViewModel = hiltViewModel()
    val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }

    // Filter over the sanitized title and the redacted host label only. The normalized source
    // URL is deliberately excluded from matching so a token in a query string can never be
    // searched for or surfaced here.
    val visible = remember(bookmarks, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            bookmarks
        } else {
            bookmarks.filter {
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
                        text = stringResource(R.string.browserdata_bookmarks_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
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
                placeholder = { Text(stringResource(R.string.browserdata_search_bookmarks)) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        val clearLabel = stringResource(R.string.browserdata_clear_search)
                        IconButton(
                            onClick = { query = "" },
                            modifier = Modifier.semantics { contentDescription = clearLabel },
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
                        text = if (bookmarks.isEmpty()) {
                            stringResource(R.string.browserdata_no_bookmarks)
                        } else {
                            stringResource(R.string.browserdata_no_bookmark_matches, query)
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
                    items(items = visible, key = { it.id }, contentType = { "bookmark" }) { bookmark ->
                        BookmarkRow(
                            bookmark = bookmark,
                            untitled = untitled,
                            onOpen = { onOpenUrl(bookmark.sourceUrl) },
                            onRemove = { viewModel.remove(bookmark) },
                        )
                    }
                }
            }
        }
    }
}

/** One 64dp bookmark card: redacted host, title, save time, and two 48dp actions. */
@Composable
private fun BookmarkRow(
    bookmark: Bookmark,
    untitled: String,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
) {
    val title = bookmark.title.ifBlank { untitled }
    val savedAt = stringResource(R.string.browserdata_saved_at, formatTimestamp(bookmark.savedAtEpochMs))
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
                Icons.Filled.Bookmark,
                contentDescription = null,
                tint = colors.primary,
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
                    text = bookmark.urlLabel,
                    style = MaterialTheme.typography.data,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = savedAt,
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
                        stateDescription = savedAt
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
                        stateDescription = savedAt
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
