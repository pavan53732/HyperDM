package com.hyperdm.app.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Web
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
import com.hyperdm.app.ui.UiText
import com.hyperdm.app.ui.resolve
import com.hyperdm.app.ui.theme.HyperDMSemanticColors

/** Stable row ids; navigation wiring keys off these instead of display titles. */
object SettingsItemIds {
    const val AI_RANKING = "ai-ranking"
    const val SEARCH_ENGINE = "search-engine"
    const val BROWSER_SETTINGS = "browser-settings"
    const val MEDIA_DETECTION = "media-detection"
    const val SITE_PROTECTION = "site-protection"
    const val PRIVACY = "privacy"
    const val FILTERS = "filters"
    const val SAVE_LOCATION = "save-location"
    const val TRANSFERS = "transfers"
    const val VERSION = "version"
    const val OPEN_SOURCE = "open-source"
}

/** Section headings, in display order. */
object SettingsGroups {
    val BROWSING = UiText.of(R.string.settings_group_browsing)
    val DOWNLOADS = UiText.of(R.string.settings_group_downloads)
    val ABOUT = UiText.of(R.string.settings_group_about)
}

/**
 * One row in the settings hub. Pure data so grouping and ordering are unit-testable
 * without Compose; the strings stay resource-backed ([UiText]) for localization.
 */
data class SettingsItem(
    val id: String,
    val title: UiText,
    val subtitle: UiText,
    val group: UiText,
)

/**
 * The hub's rows in display order. [versionLabel] is a full label such as
 * "HyperDM 1.2" supplied by the caller (BuildConfig is not read here).
 */
fun settingsItems(versionLabel: String = "HyperDM"): List<SettingsItem> = listOf(
    SettingsItem(
        id = SettingsItemIds.AI_RANKING,
        title = UiText.of(R.string.settings_ai_title),
        subtitle = UiText.of(R.string.settings_ai_subtitle),
        group = SettingsGroups.BROWSING,
    ),
    SettingsItem(
        id = SettingsItemIds.SITE_PROTECTION,
        title = UiText.of(R.string.settings_site_title),
        subtitle = UiText.of(R.string.settings_site_subtitle),
        group = SettingsGroups.BROWSING,
    ),
    SettingsItem(
        id = SettingsItemIds.SEARCH_ENGINE,
        title = UiText.of(R.string.settings_search_engine_title),
        subtitle = UiText.of(R.string.settings_search_engine_subtitle),
        group = SettingsGroups.BROWSING,
    ),
    SettingsItem(
        id = SettingsItemIds.BROWSER_SETTINGS,
        title = UiText.of(R.string.settings_browser_title),
        subtitle = UiText.of(R.string.settings_browser_subtitle),
        group = SettingsGroups.BROWSING,
    ),
    SettingsItem(
        id = SettingsItemIds.MEDIA_DETECTION,
        title = UiText.of(R.string.settings_media_detection_title),
        subtitle = UiText.of(R.string.settings_media_detection_subtitle),
        group = SettingsGroups.BROWSING,
    ),
    SettingsItem(
        id = SettingsItemIds.PRIVACY,
        title = UiText.of(R.string.privacy_title),
        subtitle = UiText.of(R.string.privacy_save_data_description),
        group = SettingsGroups.BROWSING,
    ),
    SettingsItem(
        id = SettingsItemIds.FILTERS,
        title = UiText.of(R.string.filter_manage),
        subtitle = UiText.of(R.string.filter_supported_syntax),
        group = SettingsGroups.BROWSING,
    ),
    SettingsItem(
        id = SettingsItemIds.SAVE_LOCATION,
        title = UiText.of(R.string.settings_save_location_title),
        subtitle = UiText.of(R.string.settings_save_location_subtitle),
        group = SettingsGroups.DOWNLOADS,
    ),
    SettingsItem(
        id = SettingsItemIds.TRANSFERS,
        title = UiText.of(R.string.settings_transfers_title),
        subtitle = UiText.of(R.string.settings_transfers_subtitle),
        group = SettingsGroups.DOWNLOADS,
    ),
    SettingsItem(
        id = SettingsItemIds.VERSION,
        title = UiText.of(R.string.settings_version_title),
        subtitle = UiText.of(R.string.settings_version_subtitle, versionLabel),
        group = SettingsGroups.ABOUT,
    ),
    SettingsItem(
        id = SettingsItemIds.OPEN_SOURCE,
        title = UiText.of(R.string.settings_licenses_title),
        subtitle = UiText.of(R.string.settings_licenses_subtitle),
        group = SettingsGroups.ABOUT,
    ),
)

/**
 * Groups rows by [SettingsItem.group]. A [LinkedHashMap] preserves the first-seen
 * group order, and each list keeps the input order.
 */
fun groupItems(items: List<SettingsItem>): Map<UiText, List<SettingsItem>> {
    val grouped = LinkedHashMap<UiText, MutableList<SettingsItem>>()
    for (item in items) {
        grouped.getOrPut(item.group) { mutableListOf() }.add(item)
    }
    return grouped
}

/**
 * Settings hub reached from the bottom navigation. Rows are grouped into cards; the toolbar
 * search action opens a bottom-sheet search over every settings row by its label (1DM's
 * bottom_sheet_settings_search pattern).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsHubScreen(
    onOpenAiRanking: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenSiteProtection: () -> Unit = {},
    onOpenPrivacy: () -> Unit = {},
    onManageFilters: () -> Unit = {},
    onOpenTransfers: () -> Unit = {},
    onOpenAbout: () -> Unit = {},
    onOpenSearchEngine: () -> Unit = {},
    onOpenBrowserSettings: () -> Unit = {},
    onOpenMediaDetection: () -> Unit = {},
    versionLabel: String = "HyperDM",
) {
    val actions = remember(
        onOpenAiRanking,
        onOpenDownloads,
        onOpenSiteProtection,
        onOpenPrivacy,
        onManageFilters,
        onOpenTransfers,
        onOpenAbout,
        onOpenSearchEngine,
        onOpenBrowserSettings,
        onOpenMediaDetection,
    ) {
        mapOf(
            SettingsItemIds.AI_RANKING to onOpenAiRanking,
            SettingsItemIds.SEARCH_ENGINE to onOpenSearchEngine,
            SettingsItemIds.BROWSER_SETTINGS to onOpenBrowserSettings,
            SettingsItemIds.MEDIA_DETECTION to onOpenMediaDetection,
            SettingsItemIds.SITE_PROTECTION to onOpenSiteProtection,
            SettingsItemIds.PRIVACY to onOpenPrivacy,
            SettingsItemIds.FILTERS to onManageFilters,
            SettingsItemIds.VERSION to onOpenAbout,
            SettingsItemIds.SAVE_LOCATION to onOpenDownloads,
            SettingsItemIds.TRANSFERS to onOpenTransfers,
        )
    }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    val allItems = remember(versionLabel) { settingsItems(versionLabel) }
    val groups = groupItems(allItems)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = HyperDMSemanticColors.toolbar,
                    titleContentColor = HyperDMSemanticColors.onToolbar,
                    actionIconContentColor = HyperDMSemanticColors.onToolbar,
                ),
                actions = {
                    IconButton(
                        onClick = { searchOpen = true },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            Icons.Filled.Search,
                            contentDescription = stringResource(R.string.settings_search),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            groups.forEach { (group, items) ->
                Text(
                    text = group.resolve(),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(start = 4.dp, top = 10.dp, bottom = 5.dp)
                        .semantics { heading() },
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
                                    modifier = Modifier.padding(start = 44.dp),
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

    if (searchOpen) {
        SettingsSearchSheet(
            items = allItems,
            actions = actions,
            onDismiss = { searchOpen = false },
        )
    }
}

/** Bottom-sheet search that filters every settings row by its label and subtitle. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSearchSheet(
    items: List<SettingsItem>,
    actions: Map<String, () -> Unit>,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val needle = query.trim()
    val visible = if (needle.isEmpty()) {
        items
    } else {
        items.filter { item ->
            item.title.resolve().contains(needle, ignoreCase = true) ||
                item.subtitle.resolve().contains(needle, ignoreCase = true)
        }
    }
    val searchLabel = stringResource(R.string.settings_search_title)

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 15.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                searchLabel,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .padding(start = 5.dp)
                    .semantics { heading() },
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = searchLabel },
                label = { Text(stringResource(R.string.settings_search)) },
                singleLine = true,
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(
                            onClick = { query = "" },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(R.string.settings_clear_search),
                            )
                        }
                    }
                },
            )
            if (visible.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.settings_no_match),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Text(
                    stringResource(R.string.settings_search_results, visible.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 5.dp),
                )
                LazyColumn(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    items(visible, key = { it.id }) { item ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                            ),
                        ) {
                            SettingsRow(
                                item = item,
                                onClick = actions[item.id]?.let { action ->
                                    {
                                        onDismiss()
                                        action()
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsRow(item: SettingsItem, onClick: (() -> Unit)?) {
    val title = item.title.resolve()
    val rowModifier = if (onClick != null) {
        Modifier
            .fillMaxWidth()
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.settings_open, title),
                onClick = onClick,
            )
    } else {
        Modifier.fillMaxWidth()
    }

    Row(
        modifier = rowModifier
            .heightIn(min = 56.dp)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = item.icon(),
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = item.subtitle.resolve(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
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
    SettingsItemIds.BROWSER_SETTINGS -> Icons.Filled.Web
    SettingsItemIds.SAVE_LOCATION -> Icons.Filled.Folder
    SettingsItemIds.TRANSFERS -> Icons.Filled.SwapVert
    SettingsItemIds.VERSION -> Icons.Filled.Info
    SettingsItemIds.OPEN_SOURCE -> Icons.Filled.Code
    else -> Icons.Filled.Settings
}
