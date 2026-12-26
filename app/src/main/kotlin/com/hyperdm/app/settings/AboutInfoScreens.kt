package com.hyperdm.app.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.annotation.StringRes
import com.hyperdm.app.R
import com.hyperdm.app.settings.integration.ShareHelper
import com.hyperdm.app.ui.theme.HyperDMSemanticColors

enum class AboutInfoPage {
    CHANGELOG,
    PRIVACY_POLICY,
    LINK_DIRECTORY,
    LIMITATIONS,
    LICENSES,
    CUSTOM_INTENT_HELP,
}

enum class LinkDirectoryCategory(@StringRes val labelRes: Int) {
    USERSCRIPTS(R.string.w10_dir_cat_userscripts),
    FILTERS(R.string.w10_dir_cat_filters),
    COMMUNITY(R.string.w10_dir_cat_community),
}

data class LinkDirectoryEntry(
    val id: String,
    @StringRes val titleRes: Int,
    @StringRes val descRes: Int,
    val url: String,
    val category: LinkDirectoryCategory,
)

/** Curated, well-known external resources (2.22.16). Pure JVM-verifiable URLs (http/https only). */
val LINK_DIRECTORY_ENTRIES: List<LinkDirectoryEntry> = listOf(
    LinkDirectoryEntry(
        id = "greasyfork",
        titleRes = R.string.w10_link_greasyfork_title,
        descRes = R.string.w10_link_greasyfork_desc,
        url = "https://greasyfork.org/",
        category = LinkDirectoryCategory.USERSCRIPTS,
    ),
    LinkDirectoryEntry(
        id = "openuserjs",
        titleRes = R.string.w10_link_openuserjs_title,
        descRes = R.string.w10_link_openuserjs_desc,
        url = "https://openuserjs.org/",
        category = LinkDirectoryCategory.USERSCRIPTS,
    ),
    LinkDirectoryEntry(
        id = "easylist",
        titleRes = R.string.w10_link_easylist_title,
        descRes = R.string.w10_link_easylist_desc,
        url = "https://easylist.to/",
        category = LinkDirectoryCategory.FILTERS,
    ),
    LinkDirectoryEntry(
        id = "ublock_assets",
        titleRes = R.string.w10_link_ublock_title,
        descRes = R.string.w10_link_ublock_desc,
        url = "https://github.com/uBlockOrigin/uAssets",
        category = LinkDirectoryCategory.FILTERS,
    ),
    LinkDirectoryEntry(
        id = "adguard_filters",
        titleRes = R.string.w10_link_adguard_title,
        descRes = R.string.w10_link_adguard_desc,
        url = "https://github.com/AdguardTeam/AdguardFilters",
        category = LinkDirectoryCategory.FILTERS,
    ),
    LinkDirectoryEntry(
        id = "peter_lowe",
        titleRes = R.string.w10_link_pgl_title,
        descRes = R.string.w10_link_pgl_desc,
        url = "https://pgl.yoyo.org/adservers/",
        category = LinkDirectoryCategory.FILTERS,
    ),
    LinkDirectoryEntry(
        id = "reference_faq",
        titleRes = R.string.w10_link_ref_faq_title,
        descRes = R.string.w10_link_ref_faq_desc,
        url = "https://www.apps2sd.info/idmp/faq",
        category = LinkDirectoryCategory.COMMUNITY,
    ),
    LinkDirectoryEntry(
        id = "reference_intent_faq",
        titleRes = R.string.w10_link_intent_faq_title,
        descRes = R.string.w10_link_intent_faq_desc,
        url = "https://www.apps2sd.info/idmp/faq?id=35",
        category = LinkDirectoryCategory.COMMUNITY,
    ),
)

data class ChangelogVersion(
    val versionLabel: String,
    @StringRes val summaryRes: Int,
    val itemResIds: List<Int>,
)

/** Local, versioned changelog (2.22.7, 2.24.6) rendered with dark-mode-safe Material colors. */
val CHANGELOG_ENTRIES: List<ChangelogVersion> = listOf(
    ChangelogVersion(
        versionLabel = "Wave 10 — Themes, integration and settings",
        summaryRes = R.string.w10_changelog_w10_summary,
        itemResIds = listOf(
            R.string.w10_changelog_w10_1,
            R.string.w10_changelog_w10_2,
            R.string.w10_changelog_w10_3,
            R.string.w10_changelog_w10_4,
            R.string.w10_changelog_w10_5,
            R.string.w10_changelog_w10_6,
        ),
    ),
    ChangelogVersion(
        versionLabel = "Baseline — Browser, downloads and privacy",
        summaryRes = R.string.w10_changelog_base_summary,
        itemResIds = listOf(
            R.string.w10_changelog_base_1,
            R.string.w10_changelog_base_2,
            R.string.w10_changelog_base_3,
            R.string.w10_changelog_base_4,
        ),
    ),
)

/**
 * Full-screen detail dialog for Changelog, Privacy Policy, Link Directory, Documented
 * Limitations, Open-source Licenses and custom download intent help (2.22.7, 2.22.16, 2.22.17).
 * Reachable from both the Settings Hub and AboutScreen without NavHost changes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutInfoDialog(
    page: AboutInfoPage,
    onDismiss: () -> Unit,
    onOpenFilters: (() -> Unit)? = null,
    onOpenPrivacySettings: (() -> Unit)? = null,
) {
    val titleRes = when (page) {
        AboutInfoPage.CHANGELOG -> R.string.w10_changelog_title
        AboutInfoPage.PRIVACY_POLICY -> R.string.w10_privacy_policy_title
        AboutInfoPage.LINK_DIRECTORY -> R.string.w10_link_directory_title
        AboutInfoPage.LIMITATIONS -> R.string.w10_limitations_title
        AboutInfoPage.LICENSES -> R.string.about_licenses_title
        AboutInfoPage.CUSTOM_INTENT_HELP -> R.string.w10_intent_help_title
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = true),
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(titleRes)) },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = HyperDMSemanticColors.toolbar,
                        titleContentColor = HyperDMSemanticColors.onToolbar,
                        navigationIconContentColor = HyperDMSemanticColors.onToolbar,
                    ),
                    navigationIcon = {
                        IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.w10_back),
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
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (page) {
                    AboutInfoPage.CHANGELOG -> ChangelogContent()
                    AboutInfoPage.PRIVACY_POLICY -> PrivacyPolicyContent(onOpenPrivacySettings)
                    AboutInfoPage.LINK_DIRECTORY -> LinkDirectoryContent(onOpenFilters)
                    AboutInfoPage.LIMITATIONS -> LimitationsContent()
                    AboutInfoPage.LICENSES -> LicensesContent()
                    AboutInfoPage.CUSTOM_INTENT_HELP -> CustomIntentHelpContent()
                }
            }
        }
    }
}

@Composable
private fun InfoCard(
    title: String? = null,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (title != null) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.semantics { heading() },
                )
            }
            content()
        }
    }
}

@Composable
private fun BulletList(ids: List<Int>) {
    for (res in ids) {
        Text(
            stringResource(R.string.w10_bullet_line, stringResource(res)),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun ChangelogContent() {
    for (version in CHANGELOG_ENTRIES) {
        InfoCard(title = version.versionLabel) {
            Text(stringResource(version.summaryRes), style = MaterialTheme.typography.bodyMedium)
            BulletList(version.itemResIds)
        }
    }
}

@Composable
private fun PrivacyPolicyContent(onOpenPrivacySettings: (() -> Unit)?) {
    val headings = listOf(
        R.string.w10_pp_h1, R.string.w10_pp_h2, R.string.w10_pp_h3, R.string.w10_pp_h4,
        R.string.w10_pp_h5, R.string.w10_pp_h6, R.string.w10_pp_h7, R.string.w10_pp_h8,
    )
    val bodies = listOf(
        R.string.w10_pp_b1, R.string.w10_pp_b2, R.string.w10_pp_b3, R.string.w10_pp_b4,
        R.string.w10_pp_b5, R.string.w10_pp_b6, R.string.w10_pp_b7, R.string.w10_pp_b8,
    )
    Text(stringResource(R.string.w10_pp_intro), style = MaterialTheme.typography.bodyMedium)
    for (i in headings.indices) {
        InfoCard(title = stringResource(headings[i])) {
            Text(stringResource(bodies[i]), style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (onOpenPrivacySettings != null) {
        OutlinedButton(
            onClick = onOpenPrivacySettings,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.w10_open_privacy_settings))
        }
    }
}

@Composable
private fun LinkDirectoryContent(onOpenFilters: (() -> Unit)?) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var openFailed by remember { mutableStateOf(false) }

    InfoCard(title = stringResource(R.string.w10_help_userscripts_title)) {
        Text(stringResource(R.string.w10_help_userscripts_body), style = MaterialTheme.typography.bodyMedium)
    }
    InfoCard(title = stringResource(R.string.w10_help_filters_title)) {
        Text(stringResource(R.string.w10_help_filters_body), style = MaterialTheme.typography.bodyMedium)
        if (onOpenFilters != null) {
            OutlinedButton(
                onClick = onOpenFilters,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.w10_open_filter_management))
            }
        }
    }
    if (openFailed) {
        Text(
            stringResource(R.string.w10_no_browser_app),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }

    for (category in LinkDirectoryCategory.entries) {
        InfoCard(title = stringResource(category.labelRes)) {
            val entries = LINK_DIRECTORY_ENTRIES.filter { it.category == category }
            entries.forEachIndexed { index, entry ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(entry.titleRes), style = MaterialTheme.typography.titleSmall)
                    Text(
                        stringResource(entry.descRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        entry.url,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = {
                                openFailed = !ShareHelper.openHttpLink(context, entry.url)
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(
                                Icons.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(stringResource(R.string.w10_open_link))
                        }
                        TextButton(
                            onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(entry.url)) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.w10_copy_link))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LimitationsContent() {
    val rows = listOf(
        R.string.w10_lim_title_1 to R.string.w10_lim_body_1,
        R.string.w10_lim_title_2 to R.string.w10_lim_body_2,
        R.string.w10_lim_title_3 to R.string.w10_lim_body_3,
        R.string.w10_lim_title_4 to R.string.w10_lim_body_4,
        R.string.w10_lim_title_5 to R.string.w10_lim_body_5,
        R.string.w10_lim_title_6 to R.string.w10_lim_body_6,
    )
    Text(stringResource(R.string.w10_lim_intro), style = MaterialTheme.typography.bodyMedium)
    for ((t, b) in rows) {
        InfoCard(title = stringResource(t)) {
            Text(stringResource(b), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun LicensesContent() {
    val entries = listOf(
        R.string.w10_lic_androidx to "Apache License 2.0",
        R.string.w10_lic_kotlin to "Apache License 2.0",
        R.string.w10_lic_gecko to "Mozilla Public License 2.0",
        R.string.w10_lic_okhttp to "Apache License 2.0",
        R.string.w10_lic_hilt to "Apache License 2.0",
        R.string.w10_lic_room to "Apache License 2.0",
        R.string.w10_lic_media3 to "Apache License 2.0",
    )
    Text(stringResource(R.string.w10_lic_intro), style = MaterialTheme.typography.bodyMedium)
    for ((nameRes, license) in entries) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(nameRes), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Text(license, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    Text(stringResource(R.string.w10_lic_mpl_note), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun CustomIntentHelpContent() {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    val exampleUrl = "1dmdownload:https://example.com/file.zip"
    val exampleJson = "{\"User-Agent\":\"MyScript/1.0\",\"Referer\":\"https://example.com/\"}"

    InfoCard(title = stringResource(R.string.w10_intent_help_web_title)) {
        Text(stringResource(R.string.w10_intent_help_web_body), style = MaterialTheme.typography.bodyMedium)
        Text(
            stringResource(R.string.w10_intent_help_web_example, "https://example.com/file.zip", "File%20name.zip"),
            style = MaterialTheme.typography.labelSmall,
        )
    }
    InfoCard(title = stringResource(R.string.w10_intent_help_native_title)) {
        Text(stringResource(R.string.w10_intent_help_native_body), style = MaterialTheme.typography.bodyMedium)
    }
    InfoCard(title = stringResource(R.string.w10_intent_help_headers_title)) {
        Text(stringResource(R.string.w10_intent_help_headers_body), style = MaterialTheme.typography.bodyMedium)
        Text(exampleJson, style = MaterialTheme.typography.labelSmall)
    }
    InfoCard(title = stringResource(R.string.w10_intent_help_lists_title)) {
        Text(stringResource(R.string.w10_intent_help_lists_body), style = MaterialTheme.typography.bodyMedium)
    }
    InfoCard(title = stringResource(R.string.w10_intent_help_flags_title)) {
        Text(stringResource(R.string.w10_intent_help_flags_body), style = MaterialTheme.typography.bodyMedium)
    }
    OutlinedButton(
        onClick = {
            clipboard.setText(androidx.compose.ui.text.AnnotatedString(exampleUrl))
            copied = true
        },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Text(stringResource(if (copied) R.string.w10_copied_example else R.string.w10_copy_example_url))
    }
}
