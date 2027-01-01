package com.hyperdm.app.browser

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
import com.hyperdm.browser.search.AddressSuggestion
import com.hyperdm.browser.search.SearchEngine
import com.hyperdm.browser.search.SearchEngineCatalog
import com.hyperdm.browser.search.SuggestionKind

/**
 * Drop-down list under the address bar: ranked URL/search/history/bookmark rows plus a
 * footer to switch the active profile's search engine.
 */
@Composable
fun AddressSuggestionsPanel(
    suggestions: List<AddressSuggestion>,
    engineId: String,
    onSuggestionClick: (AddressSuggestion) -> Unit,
    onEngineSelected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val engine = SearchEngineCatalog.find(engineId)
    val suggestionsLabel = stringResource(R.string.search_suggestions_label)
    Surface(
        modifier = modifier.fillMaxWidth().semantics { contentDescription = suggestionsLabel },
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp,
        shadowElevation = 2.dp,
    ) {
        Column(Modifier.fillMaxWidth()) {
            if (suggestions.isNotEmpty()) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    suggestions.forEachIndexed { index, suggestion ->
                        SuggestionRow(
                            suggestion = suggestion,
                            onClick = { onSuggestionClick(suggestion) },
                        )
                        if (index != suggestions.lastIndex) {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                            )
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            SearchEngineQuickChips(
                engineId = engine.id,
                onEngineSelected = onEngineSelected,
            )
            SearchEngineSelector(
                engine = engine,
                onEngineSelected = onEngineSelected,
            )
        }
    }
}

@Composable
private fun SuggestionRow(
    suggestion: AddressSuggestion,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = iconFor(suggestion.kind),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = suggestion.title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val secondary = secondaryText(suggestion)
            if (secondary.isNotBlank()) {
                Text(
                    text = secondary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun secondaryText(suggestion: AddressSuggestion): String = when (suggestion.kind) {
    SuggestionKind.SEARCH, SuggestionKind.REMOTE ->
        stringResource(R.string.search_with_engine, suggestion.displayUrl)
    SuggestionKind.OPEN_URL -> stringResource(R.string.search_open_link)
    SuggestionKind.HISTORY, SuggestionKind.BOOKMARK -> suggestion.displayUrl
}

private fun iconFor(kind: SuggestionKind) = when (kind) {
    SuggestionKind.SEARCH, SuggestionKind.REMOTE -> Icons.Filled.Search
    SuggestionKind.OPEN_URL -> Icons.Filled.Public
    SuggestionKind.HISTORY -> Icons.Filled.History
    SuggestionKind.BOOKMARK -> Icons.Filled.Bookmark
}

/**
 * One-tap engine switcher: a horizontally scrollable strip of chips, one per catalog engine.
 *
 * The drop-down below stays as the labelled, accessible fallback (and the only place the
 * current engine is named in full), while this strip makes the common switch a single tap.
 */
@Composable
private fun SearchEngineQuickChips(
    engineId: String,
    onEngineSelected: (String) -> Unit,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(SearchEngineCatalog.engines, key = { it.id }) { candidate ->
            val selected = candidate.id == engineId
            FilterChip(
                selected = selected,
                onClick = { onEngineSelected(candidate.id) },
                label = {
                    Text(
                        text = candidate.displayName,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = if (selected) {
                    {
                        Icon(
                            Icons.Filled.Check,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                } else {
                    null
                },
            )
        }
    }
}

@Composable
private fun SearchEngineSelector(
    engine: SearchEngine,
    onEngineSelected: (String) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = stringResource(R.string.search_engine_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box {
            TextButton(onClick = { menuOpen = true }) {
                Text(engine.displayName)
                Icon(
                    Icons.Filled.ArrowDropDown,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
            ) {
                SearchEngineCatalog.engines.forEach { candidate ->
                    val selected = candidate.id == engine.id
                    DropdownMenuItem(
                        text = { Text(candidate.displayName) },
                        trailingIcon = if (selected) {
                            {
                                Icon(
                                    Icons.Filled.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else {
                            null
                        },
                        onClick = {
                            menuOpen = false
                            onEngineSelected(candidate.id)
                        },
                    )
                }
            }
        }
    }
}
