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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Web
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.hyperdm.app.R
import com.hyperdm.app.settings.integration.IntegrationPreferences
import com.hyperdm.app.settings.integration.LauncherShortcutSync
import com.hyperdm.app.ui.UiText
import com.hyperdm.app.ui.resolve
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.app.ui.theme.ThemeEditorScreen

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

    // Wave 10 additions (2.21, 2.22, 2.23).
    const val THEMES = "themes-icons"
    const val HIDDEN_MESSAGES = "hidden-messages"
    const val ANDROID_INTEGRATION = "android-integration"
    const val CUSTOM_INTENT_HELP = "custom-intent-help"
    const val CHANGELOG = "changelog"
    const val PRIVACY_POLICY = "privacy-policy"
    const val LINK_DIRECTORY = "link-directory"
    const val LIMITATIONS = "limitations"

    // Wave 8 / 9 navigation entries.
    const val LINK_GRABBER = "link-grabber"
    const val HOMEPAGE = "homepage"
    const val SAVED_PAGES = "saved-pages"
    const val BACKUP = "backup"
    const val TORRENTS = "torrents"
    const val USERSCRIPTS = "userscripts"
    const val VAULT = "vault"
}

/** Section headings, in display order. */
object SettingsGroups {
    val BROWSING = UiText.of(R.string.settings_group_browsing)
    val DOWNLOADS = UiText.of(R.string.settings_group_downloads)
    val GENERAL = UiText.of(R.string.w10_group_general)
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
    val keywords: List<UiText> = emptyList(),
)

/**
 * The hub's rows in display order. [versionLabel] is a full label such as
 * "HyperDM 1.2" supplied by the caller.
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
        keywords = listOf(UiText.of(R.string.w10_keyword_adblock)),
    ),
    SettingsItem(
        id = SettingsItemIds.USERSCRIPTS,
        title = UiText.of(R.string.usr_title),
        subtitle = UiText.of(R.string.usr_shortcut_long_label),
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
        keywords = listOf(UiText.of(R.string.w10_keyword_segments)),
    ),
    SettingsItem(
        id = SettingsItemIds.TORRENTS,
        title = UiText.of(R.string.w11_title),
        subtitle = UiText.of(R.string.settings_torrents_subtitle),
        group = SettingsGroups.DOWNLOADS,
    ),
    SettingsItem(
        id = SettingsItemIds.THEMES,
        title = UiText.of(R.string.w10_item_themes_title),
        subtitle = UiText.of(R.string.w10_item_themes_subtitle),
        group = SettingsGroups.GENERAL,
        keywords = listOf(
            UiText.of(R.string.w10_keyword_theme),
            UiText.of(R.string.w10_keyword_icon),
            UiText.of(R.string.w10_keyword_color),
        ),
    ),
    SettingsItem(
        id = SettingsItemIds.HIDDEN_MESSAGES,
        title = UiText.of(R.string.w10_item_hidden_title),
        subtitle = UiText.of(R.string.w10_item_hidden_subtitle),
        group = SettingsGroups.GENERAL,
        keywords = listOf(UiText.of(R.string.w10_keyword_tips)),
    ),
    SettingsItem(
        id = SettingsItemIds.ANDROID_INTEGRATION,
        title = UiText.of(R.string.w10_item_integration_title),
        subtitle = UiText.of(R.string.w10_item_integration_subtitle),
        group = SettingsGroups.GENERAL,
        keywords = listOf(
            UiText.of(R.string.w10_keyword_shortcuts),
            UiText.of(R.string.w10_keyword_tiles),
        ),
    ),
    SettingsItem(
        id = SettingsItemIds.CUSTOM_INTENT_HELP,
        title = UiText.of(R.string.w10_item_intent_help_title),
        subtitle = UiText.of(R.string.w10_item_intent_help_subtitle),
        group = SettingsGroups.GENERAL,
        keywords = listOf(
            UiText.of(R.string.w10_keyword_intent),
            UiText.of(R.string.w10_keyword_headers),
        ),
    ),
    SettingsItem(
        id = SettingsItemIds.LINK_GRABBER,
        title = UiText.of(R.string.wave9_grabber_title),
        subtitle = UiText.of(R.string.wave9_settings_link_grabber_subtitle),
        group = SettingsGroups.GENERAL,
    ),
    SettingsItem(
        id = SettingsItemIds.HOMEPAGE,
        title = UiText.of(R.string.wave9_homepage_title),
        subtitle = UiText.of(R.string.wave9_settings_homepage_subtitle),
        group = SettingsGroups.GENERAL,
    ),
    SettingsItem(
        id = SettingsItemIds.SAVED_PAGES,
        title = UiText.of(R.string.wave8_sp_title),
        subtitle = UiText.of(R.string.wave8_sp_settings_subtitle),
        group = SettingsGroups.GENERAL,
    ),
    SettingsItem(
        id = SettingsItemIds.BACKUP,
        title = UiText.of(R.string.wave8_bk_title),
        subtitle = UiText.of(R.string.wave8_bk_settings_subtitle),
        group = SettingsGroups.GENERAL,
    ),
    SettingsItem(
        id = SettingsItemIds.VAULT,
        title = UiText.of(R.string.vault_title),
        subtitle = UiText.of(R.string.vault_settings_subtitle),
        group = SettingsGroups.GENERAL,
        keywords = listOf(UiText.of(R.string.vault_settings_keyword)),
    ),
    SettingsItem(
        id = SettingsItemIds.VERSION,
        title = UiText.of(R.string.settings_version_title),
        subtitle = UiText.of(R.string.settings_version_subtitle, versionLabel),
        group = SettingsGroups.ABOUT,
    ),
    SettingsItem(
        id = SettingsItemIds.CHANGELOG,
        title = UiText.of(R.string.w10_changelog_title),
        subtitle = UiText.of(R.string.w10_item_changelog_subtitle),
        group = SettingsGroups.ABOUT,
    ),
    SettingsItem(
        id = SettingsItemIds.PRIVACY_POLICY,
        title = UiText.of(R.string.w10_privacy_policy_title),
        subtitle = UiText.of(R.string.w10_item_privacy_policy_subtitle),
        group = SettingsGroups.ABOUT,
    ),
    SettingsItem(
        id = SettingsItemIds.LINK_DIRECTORY,
        title = UiText.of(R.string.w10_link_directory_title),
        subtitle = UiText.of(R.string.w10_item_link_dir_subtitle),
        group = SettingsGroups.ABOUT,
    ),
    SettingsItem(
        id = SettingsItemIds.LIMITATIONS,
        title = UiText.of(R.string.w10_limitations_title),
        subtitle = UiText.of(R.string.w10_item_limitations_subtitle),
        group = SettingsGroups.ABOUT,
        keywords = listOf(UiText.of(R.string.w10_keyword_youtube)),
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
 * Settings hub reached from the bottom navigation. Rows are grouped into cards; search covers
 * every settings row across all categories by title, subtitle, group and keywords (2.22.1).
 *
 * Source-compatible with existing `MainActivity` callers; optional callbacks can later route
 * to NavHost destinations, otherwise detail pages open as full-screen dialogs in place.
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
    onOpenThemes: (() -> Unit)? = null,
    onOpenLinkGrabber: () -> Unit = {},
    onOpenHomepage: () -> Unit = {},
    onOpenSavedPages: () -> Unit = {},
    onOpenBackup: () -> Unit = {},
    onOpenTorrents: () -> Unit = {},
    onOpenUserscripts: () -> Unit = {},
    onOpenVault: () -> Unit = {},
) {
    val context = LocalContext.current
    var detail by rememberSaveable { mutableStateOf<String?>(null) }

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
        onOpenThemes,
        onOpenLinkGrabber,
        onOpenHomepage,
        onOpenSavedPages,
        onOpenBackup,
        onOpenTorrents,
        onOpenUserscripts,
        onOpenVault,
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
            SettingsItemIds.LINK_GRABBER to onOpenLinkGrabber,
            SettingsItemIds.HOMEPAGE to onOpenHomepage,
            SettingsItemIds.SAVED_PAGES to onOpenSavedPages,
            SettingsItemIds.BACKUP to onOpenBackup,
            SettingsItemIds.TORRENTS to onOpenTorrents,
            SettingsItemIds.USERSCRIPTS to onOpenUserscripts,
            SettingsItemIds.VAULT to onOpenVault,
        )
    }

    fun handleItemClick(itemId: String) {
        when (itemId) {
            SettingsItemIds.THEMES -> {
                if (onOpenThemes != null) onOpenThemes() else detail = itemId
            }
            SettingsItemIds.HIDDEN_MESSAGES,
            SettingsItemIds.ANDROID_INTEGRATION,
            SettingsItemIds.CUSTOM_INTENT_HELP,
            SettingsItemIds.CHANGELOG,
            SettingsItemIds.PRIVACY_POLICY,
            SettingsItemIds.LINK_DIRECTORY,
            SettingsItemIds.LIMITATIONS,
            SettingsItemIds.OPEN_SOURCE,
            -> detail = itemId
            else -> actions[itemId]?.invoke()
        }
    }

    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val allItems = remember(versionLabel) { settingsItems(versionLabel) }
    val trimmedQuery = query.trim()
    val visibleItems = if (trimmedQuery.isEmpty()) {
        allItems
    } else {
        allItems.filter { item ->
            item.title.resolve().contains(trimmedQuery, ignoreCase = true) ||
                item.subtitle.resolve().contains(trimmedQuery, ignoreCase = true)
        }
    }
    val groups = groupItems(visibleItems)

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
            SettingsSearchBar(
                query = query,
                onQueryChange = { query = it },
            )
            if (visibleItems.isEmpty()) {
                SettingsSearchEmptyState()
            }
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
                            SettingsRow(item = item, onClick = { handleItemClick(item.id) })
                        }
                    }
                }
            }
        }
    }

    if (searchOpen) {
        SettingsSearchSheet(
            items = allItems,
            onItemClick = { itemId ->
                searchOpen = false
                handleItemClick(itemId)
            },
            onDismiss = { searchOpen = false },
        )
    }

    detail?.let { activeDetail ->
        when (activeDetail) {
            SettingsItemIds.THEMES -> FullScreenDetailDialog(onDismiss = { detail = null }) {
                ThemeEditorScreen(onBack = { detail = null }, versionLabel = versionLabel)
            }

            SettingsItemIds.HIDDEN_MESSAGES -> HiddenMessagesDialog(
                onDismiss = { detail = null },
            )

            SettingsItemIds.ANDROID_INTEGRATION -> AndroidIntegrationDialog(
                onDismiss = { detail = null },
                onOpenThemes = { detail = SettingsItemIds.THEMES },
            )

            else -> {
                val page = when (activeDetail) {
                    SettingsItemIds.CUSTOM_INTENT_HELP -> AboutInfoPage.CUSTOM_INTENT_HELP
                    SettingsItemIds.CHANGELOG -> AboutInfoPage.CHANGELOG
                    SettingsItemIds.PRIVACY_POLICY -> AboutInfoPage.PRIVACY_POLICY
                    SettingsItemIds.LINK_DIRECTORY -> AboutInfoPage.LINK_DIRECTORY
                    SettingsItemIds.LIMITATIONS -> AboutInfoPage.LIMITATIONS
                    else -> AboutInfoPage.LICENSES
                }
                AboutInfoDialog(
                    page = page,
                    onDismiss = { detail = null },
                    onOpenFilters = {
                        detail = null
                        onManageFilters()
                    },
                    onOpenPrivacySettings = {
                        detail = null
                        onOpenPrivacy()
                    },
                )
            }
        }
    }
}

/**
 * Compact inline search field pinned above the settings groups. Filters the visible rows by
 * title or subtitle; the top-bar search sheet still covers keywords and group names.
 */
@Composable
private fun SettingsSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
) {
    val searchLabel = stringResource(R.string.settings_search)
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .semantics { contentDescription = searchLabel },
        placeholder = {
            Text(
                text = searchLabel,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        singleLine = true,
        shape = RoundedCornerShape(28.dp),
        textStyle = MaterialTheme.typography.bodyMedium,
        leadingIcon = {
            Icon(
                imageVector = Icons.Filled.Search,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
        },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.settings_clear_search),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        },
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = HyperDMSemanticColors.midnightCanvas,
            unfocusedContainerColor = HyperDMSemanticColors.midnightCanvas,
            focusedBorderColor = HyperDMSemanticColors.hyperPurple,
            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
            cursorColor = HyperDMSemanticColors.hyperPurple,
            focusedLeadingIconColor = HyperDMSemanticColors.hyperPurple,
            unfocusedLeadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            focusedTrailingIconColor = HyperDMSemanticColors.hyperPurple,
            unfocusedTrailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
    )
}

/** Shown when the inline query matches no settings row. */
@Composable
private fun SettingsSearchEmptyState() {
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
}

@Composable
private fun FullScreenDetailDialog(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = true),
    ) {
        content()
    }
}

/** Bottom-sheet search that filters every settings row across categories (2.22.1). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSearchSheet(
    items: List<SettingsItem>,
    onItemClick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val resolved = items.map { item ->
        SettingsSearchEntry(
            id = item.id,
            title = item.title.resolve(),
            subtitle = item.subtitle.resolve(),
            group = item.group.resolve(),
            keywords = item.keywords.map { it.resolve() },
        )
    }
    val ranked = searchSettings(query, resolved)
    val byId = items.associateBy { it.id }
    val visible = ranked.mapNotNull { entry -> byId[entry.id] }
    val groupById = resolved.associate { it.id to it.group }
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
                                groupLabel = groupById[item.id],
                                onClick = { onItemClick(item.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HiddenMessagesDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var hiddenCount by remember { mutableStateOf(HiddenMessagesStore.hiddenCount(context)) }
    var resetMessage by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Card {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    stringResource(R.string.w10_item_hidden_title),
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(
                    stringResource(R.string.w10_hidden_body, hiddenCount),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Button(
                    onClick = {
                        val restored = HiddenMessagesStore.resetAll(context)
                        hiddenCount = HiddenMessagesStore.hiddenCount(context)
                        resetMessage = context.getString(R.string.w10_hidden_reset_done, restored)
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.w10_hidden_reset_button))
                }
                resetMessage?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.w10_close))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AndroidIntegrationDialog(onDismiss: () -> Unit, onOpenThemes: () -> Unit) {
    val context = LocalContext.current
    var shortcutsEnabled by remember { mutableStateOf(IntegrationPreferences.shortcutsEnabled(context)) }
    var status by remember { mutableStateOf<String?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.w10_item_integration_title)) },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = HyperDMSemanticColors.toolbar,
                        titleContentColor = HyperDMSemanticColors.onToolbar,
                        navigationIconContentColor = HyperDMSemanticColors.onToolbar,
                    ),
                    navigationIcon = {
                        IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                            Text(stringResource(R.string.w10_close), color = HyperDMSemanticColors.onToolbar)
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
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Card {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            stringResource(R.string.w10_int_shortcuts_heading),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            stringResource(R.string.w10_int_shortcuts_body),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                stringResource(R.string.w10_int_enable_shortcuts),
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Switch(
                                checked = shortcutsEnabled,
                                onCheckedChange = { enabled ->
                                    IntegrationPreferences.setShortcutsEnabled(context, enabled)
                                    shortcutsEnabled = enabled
                                },
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                val ok = LauncherShortcutSync.requestPinNewDownload(context)
                                status = context.getString(
                                    if (ok) R.string.w10_int_pin_requested else R.string.w10_int_pin_unsupported,
                                )
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.w10_int_pin_button))
                        }
                    }
                }

                Card {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.w10_int_tiles_heading),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            stringResource(R.string.w10_int_tiles_body),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }

                Card {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.w10_int_share_heading),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            stringResource(R.string.w10_int_share_body),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }

                OutlinedButton(
                    onClick = onOpenThemes,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.w10_themes_title))
                }

                status?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                }

                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.w10_close))
                }
            }
        }
    }
}

@Composable
private fun SettingsRow(
    item: SettingsItem,
    onClick: (() -> Unit)?,
    groupLabel: String? = null,
) {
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
            if (groupLabel != null) {
                Text(
                    text = groupLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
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
    SettingsItemIds.THEMES -> Icons.Filled.Palette
    else -> Icons.Filled.Settings
}
