package com.hyperdm.app.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Stable row ids; navigation wiring keys off these instead of display titles. */
object SettingsItemIds {
    const val AI_RANKING = "ai-ranking"
    const val SITE_PROTECTION = "site-protection"
    const val SAVE_LOCATION = "save-location"
    const val VERSION = "version"
    const val OPEN_SOURCE = "open-source"
}

/** Section headings, in display order. */
object SettingsGroups {
    const val BROWSING = "Browsing"
    const val DOWNLOADS = "Downloads"
    const val ABOUT = "About"
}

/**
 * One row in the settings hub. Pure data so grouping and ordering are unit-testable
 * without Compose.
 */
data class SettingsItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val group: String,
)

/**
 * The hub's rows in display order. [versionLabel] is a full label such as
 * "HyperDM 1.2" supplied by the caller (BuildConfig is not read here).
 */
fun settingsItems(versionLabel: String = "HyperDM"): List<SettingsItem> = listOf(
    SettingsItem(
        id = SettingsItemIds.AI_RANKING,
        title = "AI ranking",
        subtitle = "Optional model ranking for detected media. Local ranking works without an account.",
        group = SettingsGroups.BROWSING,
    ),
    SettingsItem(
        id = SettingsItemIds.SITE_PROTECTION,
        title = "Site protection",
        subtitle = "How HyperDM handles popups, redirects, and unsafe navigation.",
        group = SettingsGroups.BROWSING,
    ),
    SettingsItem(
        id = SettingsItemIds.SAVE_LOCATION,
        title = "Save location",
        subtitle = "Choose the folder downloads are stored in.",
        group = SettingsGroups.DOWNLOADS,
    ),
    SettingsItem(
        id = SettingsItemIds.VERSION,
        title = "Version",
        subtitle = versionLabel,
        group = SettingsGroups.ABOUT,
    ),
    SettingsItem(
        id = SettingsItemIds.OPEN_SOURCE,
        title = "Open-source licenses",
        subtitle = "Libraries and licenses used by HyperDM.",
        group = SettingsGroups.ABOUT,
    ),
)

/**
 * Groups rows by [SettingsItem.group]. A [LinkedHashMap] preserves the first-seen
 * group order, and each list keeps the input order.
 */
fun groupItems(items: List<SettingsItem>): Map<String, List<SettingsItem>> {
    val grouped = LinkedHashMap<String, MutableList<SettingsItem>>()
    for (item in items) {
        grouped.getOrPut(item.group) { mutableListOf() }.add(item)
    }
    return grouped
}

/**
 * Case-insensitive title/subtitle search. A blank (or whitespace-only) query returns
 * [items] unchanged, so the unfiltered hub shows every row. Pure and unit-testable.
 */
fun filterSettingsItems(items: List<SettingsItem>, query: String): List<SettingsItem> {
    val needle = query.trim()
    if (needle.isEmpty()) return items
    return items.filter { item ->
        item.title.contains(needle, ignoreCase = true) ||
            item.subtitle.contains(needle, ignoreCase = true)
    }
}

/**
 * Settings hub reached from the bottom navigation. Rows are grouped into cards;
 * only rows with a destination are clickable and show a chevron.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsHubScreen(
    onOpenAiRanking: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenSiteProtection: () -> Unit = {},
    onOpenAbout: () -> Unit = {},
    versionLabel: String = "HyperDM",
) {
    val actions = remember(onOpenAiRanking, onOpenDownloads, onOpenSiteProtection, onOpenAbout) {
        mapOf(
            SettingsItemIds.AI_RANKING to onOpenAiRanking,
            SettingsItemIds.SITE_PROTECTION to onOpenSiteProtection,
            SettingsItemIds.VERSION to onOpenAbout,
            SettingsItemIds.SAVE_LOCATION to onOpenDownloads,
        )
    }
    var query by rememberSaveable { mutableStateOf("") }
    val allItems = remember(versionLabel) { settingsItems(versionLabel) }
    val groups = remember(allItems, query) { groupItems(filterSettingsItems(allItems, query)) }
    val isSearching = query.isNotBlank()

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Settings") })
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .semantics { contentDescription = "Search settings" },
                singleLine = true,
                placeholder = { Text("Search settings") },
                leadingIcon = {
                    Icon(Icons.Filled.Search, contentDescription = null)
                },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear search")
                        }
                    }
                },
            )
            if (groups.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "No settings match",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    groups.forEach { (group, items) ->
                        Text(
                            text = if (isSearching) "$group (${items.size})" else group,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 4.dp),
                        )
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            ),
                        ) {
                            Column {
                                items.forEachIndexed { index, item ->
                                    if (index > 0) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(start = 56.dp),
                                            color = MaterialTheme.colorScheme.outlineVariant,
                                        )
                                    }
                                    SettingsRow(item = item, onClick = actions[item.id])
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsRow(item: SettingsItem, onClick: (() -> Unit)?) {
    val rowModifier = if (onClick != null) {
        Modifier
            .fillMaxWidth()
            .clickable(
                role = Role.Button,
                onClickLabel = "Open ${item.title}",
                onClick = onClick,
            )
    } else {
        Modifier.fillMaxWidth()
    }

    Row(
        modifier = rowModifier.padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(
            imageVector = item.icon(),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
        )
        Column(Modifier.weight(1f)) {
            Text(item.title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = item.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (onClick != null) {
            Icon(
                imageVector = Icons.Filled.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun SettingsItem.icon(): ImageVector = when (id) {
    SettingsItemIds.AI_RANKING -> Icons.Filled.AutoAwesome
    SettingsItemIds.SITE_PROTECTION -> Icons.Filled.Shield
    SettingsItemIds.SAVE_LOCATION -> Icons.Filled.Folder
    SettingsItemIds.VERSION -> Icons.Filled.Info
    SettingsItemIds.OPEN_SOURCE -> Icons.Filled.Code
    else -> Icons.Filled.Settings
}
