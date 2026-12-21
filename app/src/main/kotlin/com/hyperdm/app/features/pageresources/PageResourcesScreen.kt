package com.hyperdm.app.features.pageresources

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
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
 * Page resources: what HyperDM actually knows about the current tab, shown as label/value rows.
 *
 * This is a pure composable. **The lead wires it up.** Collect
 * `BrowserViewModel.protectionState` — a public `StateFlow<TabProtectionState?>` that exposes
 * `recentBlocks`, `pendingApprovals`, `relaxation`, and `level` — then map the tab URL's host,
 * TLS state, and the recent allowed/blocked/redirected requests into [rows]. No navigation route
 * is declared here; [onBack] is supplied by the caller.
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
    Scaffold(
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
            if (rows.isEmpty()) {
                item(key = "resources-empty") {
                    Text(
                        text = stringResource(R.string.resources_page_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                    )
                }
            } else {
                items(rows) { row -> ResourceRow(row) }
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
