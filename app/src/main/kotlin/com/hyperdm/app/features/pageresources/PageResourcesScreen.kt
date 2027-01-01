package com.hyperdm.app.features.pageresources

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
import com.hyperdm.app.ui.components.hyperGlassCard
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.app.ui.theme.data

/**
 * One display-ready row of the page-resources sheet.
 *
 * [value] is already-redacted display text supplied by the caller — a host, a TLS state, or a
 * short request description. This class holds strings only: it never parses or logs a URL, so
 * credential material never reaches this screen unless the caller puts it there. The caller
 * should reduce every destination to its host (the same guarantee `ProtectionPanel` and
 * `UrlRedaction.hostLabel` provide) before building a row.
 *
 * `Kind` is a nested enum; the file-level alias [Kind] lets callers write either
 * `PageResourceRow.Kind.ALLOWED` or a bare `Kind.ALLOWED`.
 */
data class PageResourceRow(
    val label: String,
    val value: String,
    val kind: Kind,
) {
    enum class Kind { INFO, ALLOWED, BLOCKED, REDIRECTED }
}

/** Convenience alias so the enum can be imported directly as [Kind]. */
typealias Kind = PageResourceRow.Kind

/**
 * The chip strip buckets. [ALL], [BLOCKED], [ALLOWED] and [INFO] map straight onto
 * [PageResourceRow.Kind]; [SCRIPT], [MEDIA] and [IMAGE] are content categories inferred from the
 * row's already-redacted label/value text, because [Kind] carries no resource type.
 */
private enum class ResourceFilter(val label: String) {
    ALL("All"),
    BLOCKED("Blocked"),
    ALLOWED("Allowed"),
    SCRIPT("Script"),
    MEDIA("Media"),
    IMAGE("Image"),
    INFO("Info"),
}

private val ScriptTokens = listOf("script", "javascript", "worker", "wasm")
private val MediaTokens = listOf("media", "video", "audio", "stream", "hls", "dash", "m3u8", "mp4")
private val ImageTokens = listOf("image", "img", "png", "jpg", "jpeg", "webp", "gif", "svg", "avif")

/** Case-insensitive match of [query] against the row's label or value. */
private fun PageResourceRow.matchesQuery(query: String): Boolean {
    val needle = query.trim()
    if (needle.isEmpty()) return true
    return label.contains(needle, ignoreCase = true) || value.contains(needle, ignoreCase = true)
}

/** True when this row belongs in the [filter] bucket. */
private fun PageResourceRow.matchesFilter(filter: ResourceFilter): Boolean = when (filter) {
    ResourceFilter.ALL -> true
    ResourceFilter.BLOCKED -> kind == PageResourceRow.Kind.BLOCKED
    ResourceFilter.ALLOWED -> kind == PageResourceRow.Kind.ALLOWED
    ResourceFilter.INFO -> kind == PageResourceRow.Kind.INFO
    ResourceFilter.SCRIPT -> hasAnyToken(ScriptTokens)
    ResourceFilter.MEDIA -> hasAnyToken(MediaTokens)
    ResourceFilter.IMAGE -> hasAnyToken(ImageTokens)
}

private fun PageResourceRow.hasAnyToken(tokens: List<String>): Boolean {
    val haystack = "$label $value".lowercase()
    return tokens.any { haystack.contains(it) }
}

/**
 * Page resources: what HyperDM actually knows about the current tab, shown as label/value rows.
 *
 * This is a pure composable. **The lead wires it up.** Collect
 * `BrowserViewModel.protectionState` — a public `StateFlow<TabProtectionState?>` that exposes
 * `recentBlocks`, `pendingApprovals`, `relaxation`, and `level` — then map the tab URL's host,
 * TLS state, and the recent allowed/blocked/redirected requests into [rows]. No navigation route
 * is declared here; [onBack] is supplied by the caller.
 *
 * The screen is a read-only dashboard: a summary card with live Allowed/Blocked/Total counts, a
 * compact search field and a filter-chip strip, then the rows themselves. Search and filter state
 * is local and saveable; [rows] stays the single source of truth.
 *
 * @param title screen title supplied by the caller (e.g. `resources_page_title`).
 * @param rows redacted display rows; an empty list renders the one-line empty state.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageResourcesScreen(
    title: String,
    rows: List<PageResourceRow>,
    onBack: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(ResourceFilter.ALL) }

    val allowedCount = remember(rows) { rows.count { it.kind == PageResourceRow.Kind.ALLOWED } }
    val blockedCount = remember(rows) { rows.count { it.kind == PageResourceRow.Kind.BLOCKED } }
    val visibleRows = remember(rows, query, filter) {
        rows.filter { it.matchesQuery(query) && it.matchesFilter(filter) }
    }

    Scaffold(
        containerColor = HyperDMSemanticColors.midnightCanvas,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = HyperDMSemanticColors.toolbar,
                    titleContentColor = HyperDMSemanticColors.onToolbar,
                    navigationIconContentColor = HyperDMSemanticColors.onToolbar,
                    actionIconContentColor = HyperDMSemanticColors.onToolbar,
                ),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.resources_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(
                start = 10.dp,
                end = 10.dp,
                top = 5.dp,
                bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            item(key = "resources-summary") {
                SummaryCard(
                    allowed = allowedCount,
                    blocked = blockedCount,
                    total = rows.size,
                )
            }
            item(key = "resources-search") {
                ResourceSearchField(query = query, onQueryChange = { query = it })
            }
            item(key = "resources-filters") {
                ResourceFilterStrip(selected = filter, onSelect = { filter = it })
            }
            if (visibleRows.isEmpty()) {
                item(key = "resources-empty") {
                    Text(
                        text = if (rows.isEmpty()) {
                            stringResource(R.string.resources_page_empty)
                        } else {
                            "No resources match your search"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                    )
                }
            } else {
                items(visibleRows) { row -> ResourceRow(row) }
            }
        }
    }
}

/** One semantic-colored label/value row, merged into a single accessibility item. */
@Composable
private fun ResourceRow(row: PageResourceRow) {
    val accent = when (row.kind) {
        PageResourceRow.Kind.ALLOWED -> HyperDMSemanticColors.allowed
        PageResourceRow.Kind.BLOCKED -> HyperDMSemanticColors.blocked
        PageResourceRow.Kind.REDIRECTED -> HyperDMSemanticColors.redirected
        PageResourceRow.Kind.INFO -> HyperDMSemanticColors.info
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = "${row.label}, ${row.value}"
            }
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(accent),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = row.label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = row.value,
                style = MaterialTheme.typography.data,
                color = accent,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Glass summary card: live Allowed / Blocked / Total counts for the current tab.
 *
 * The hairline brightens ([accentGlow]) only when something was actually blocked, so the card
 * draws the eye exactly when the page needs attention.
 */
@Composable
private fun SummaryCard(allowed: Int, blocked: Int, total: Int) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .hyperGlassCard(shape = RoundedCornerShape(20.dp), accentGlow = blocked > 0)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(
            text = "Privacy & page resources",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = "What this tab loaded, at a glance",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SummaryStat(
                label = "Allowed",
                count = allowed,
                accent = HyperDMSemanticColors.allowed,
                modifier = Modifier.weight(1f),
            )
            SummaryStat(
                label = "Blocked",
                count = blocked,
                accent = HyperDMSemanticColors.blocked,
                modifier = Modifier.weight(1f),
            )
            SummaryStat(
                label = "Total",
                count = total,
                accent = HyperDMSemanticColors.hyperPurple,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** One count tile inside [SummaryCard]; merged into a single accessibility item. */
@Composable
private fun SummaryStat(
    label: String,
    count: Int,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(accent.copy(alpha = 0.12f))
            .semantics(mergeDescendants = true) {
                contentDescription = "$label: $count"
            }
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.titleLarge,
            color = accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Compact pill search field filtering [PageResourceRow.label] and `.value`. */
@Composable
private fun ResourceSearchField(query: String, onQueryChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        shape = RoundedCornerShape(50),
        textStyle = MaterialTheme.typography.bodyMedium,
        placeholder = {
            Text(
                text = "Search resources",
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        leadingIcon = {
            Icon(
                imageVector = Icons.Filled.Search,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
        },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }, modifier = Modifier.size(40.dp)) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Clear search",
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        },
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = HyperDMSemanticColors.surfaceCard,
            unfocusedContainerColor = HyperDMSemanticColors.surfaceCard,
            focusedTextColor = MaterialTheme.colorScheme.onSurface,
            unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
            focusedBorderColor = HyperDMSemanticColors.hyperPurple,
            unfocusedBorderColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f),
            cursorColor = HyperDMSemanticColors.hyperPurple,
        ),
    )
}

/** Horizontally scrolling chip strip; one chip per [ResourceFilter]. */
@Composable
private fun ResourceFilterStrip(
    selected: ResourceFilter,
    onSelect: (ResourceFilter) -> Unit,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 2.dp),
    ) {
        items(ResourceFilter.entries) { entry ->
            val isSelected = entry == selected
            FilterChip(
                selected = isSelected,
                onClick = { onSelect(entry) },
                shape = RoundedCornerShape(50),
                label = {
                    Text(
                        text = entry.label,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                    )
                },
                border = BorderStroke(
                    width = 1.dp,
                    color = if (isSelected) {
                        HyperDMSemanticColors.hyperPurple.copy(alpha = 0.6f)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.2f)
                    },
                ),
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = HyperDMSemanticColors.surfaceCard,
                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    selectedContainerColor = HyperDMSemanticColors.hyperPurple.copy(alpha = 0.22f),
                    selectedLabelColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        }
    }
}
