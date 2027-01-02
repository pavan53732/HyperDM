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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Policy
import androidx.compose.material.icons.filled.ReportProblem
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.BuildConfig
import com.hyperdm.app.R
import com.hyperdm.app.diagnostics.CrashReportStore
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.app.ui.theme.ThemeSettingsStore
import com.hyperdm.core.preferences.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Local-storage summary. Each line mirrors the durable-record table in
 * docs/ARCHITECTURE.md and the persistence findings in docs/PRIVACY_AUDIT.md:
 * ordinary tab metadata is durable while private metadata stays in memory, download
 * jobs keep their source URLs so transfers can resume, bookmarks/history live in the
 * Room database, and the AI key is Keystore-encrypted under noBackupFilesDir.
 */
private val PrivacyLines = listOf(
    R.string.about_privacy_line_1,
    R.string.about_privacy_line_2,
    R.string.about_privacy_line_3,
    R.string.about_privacy_line_4,
)

/**
 * About screen: app identity, build facts, licenses entry and a factual local-storage
 * summary.
 *
 * @param onOpenLicenses opens the open-source license list.
 * @param onBack when non-null, shows a back arrow in the top app bar.
 * @param versionLabel full version label; blank falls back to the app name.
 * @param packageName application package shown in the facts card.
 * @param buildTypeLabel build type label; blank falls back to `BuildConfig.DEBUG`.
 * @param engineLabel browser engine label; defaults to [GeckoViewEngineLabel].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    onOpenLicenses: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    versionLabel: String = "",
    packageName: String = "com.hyperdm.app",
    buildTypeLabel: String = "",
    engineLabel: String = GeckoViewEngineLabel,
    onOpenFilters: (() -> Unit)? = null,
    onOpenPrivacySettings: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var activeInfoPage by remember { mutableStateOf<AboutInfoPage?>(null) }
    var copiedAbout by remember { mutableStateOf(false) }
    val themeStore = remember(context) { ThemeSettingsStore.of(context) }
    val themeState by themeStore.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    val resolvedVersion = versionLabel.ifBlank { stringResource(R.string.app_name) }
    val resolvedBuildType = buildTypeLabel.ifBlank {
        stringResource(
            if (com.hyperdm.app.BuildConfig.DEBUG) R.string.about_build_debug
            else R.string.about_build_release,
        )
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.about_title)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = HyperDMSemanticColors.toolbar,
                    titleContentColor = HyperDMSemanticColors.onToolbar,
                    navigationIconContentColor = HyperDMSemanticColors.onToolbar,
                    actionIconContentColor = HyperDMSemanticColors.onToolbar,
                ),
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.about_back),
                            )
                        }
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
                .padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            AppHeader(versionLabel = resolvedVersion)

            FactsCard(
                packageName = packageName,
                buildTypeLabel = resolvedBuildType,
                engineLabel = engineLabel,
            )

            DiagnosticsCard(snackbarHostState = snackbarHostState)

            LinksCard(
                onOpenLicenses = {
                    if (onOpenLicenses != null) onOpenLicenses() else activeInfoPage = AboutInfoPage.LICENSES
                },
            )

            InfoDirectoryCard(onSelect = { activeInfoPage = it })

            ThemeDetailsCard(
                modeLabel = when (themeState.mode) {
                    ThemeMode.SYSTEM -> stringResource(R.string.w10_mode_system)
                    ThemeMode.LIGHT -> stringResource(R.string.w10_mode_light)
                    ThemeMode.DARK -> stringResource(R.string.w10_mode_dark)
                },
                customEnabled = themeState.customThemeEnabled,
            )

            val packageLabel = stringResource(R.string.about_package)
            val buildLabel = stringResource(R.string.about_build_type)
            val engineLabelText = stringResource(R.string.about_browser_engine)
            Button(
                onClick = {
                    val info = listOf(
                        "HyperDM $resolvedVersion",
                        "$packageLabel: $packageName",
                        "$buildLabel: $resolvedBuildType",
                        "$engineLabelText: $engineLabel",
                        "Version code: ${BuildConfig.VERSION_CODE}",
                        "Android SDK: ${android.os.Build.VERSION.SDK_INT}",
                        "Theme mode: ${themeState.mode.name}",
                        "Custom theme: ${themeState.customThemeEnabled}",
                    ).joinToString("\n")
                    clipboard.setText(androidx.compose.ui.text.AnnotatedString(info))
                    copiedAbout = true
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(top = 4.dp),
            ) {
                Text(stringResource(if (copiedAbout) R.string.w10_about_copied else R.string.w10_copy_about_info))
            }

            Text(
                text = stringResource(R.string.about_built_with),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            )
        }
    }

    activeInfoPage?.let { page ->
        AboutInfoDialog(
            page = page,
            onDismiss = { activeInfoPage = null },
            onOpenFilters = onOpenFilters?.let { action ->
                {
                    activeInfoPage = null
                    action()
                }
            },
            onOpenPrivacySettings = onOpenPrivacySettings?.let { action ->
                {
                    activeInfoPage = null
                    action()
                }
            },
        )
    }
}

@Composable
private fun InfoDirectoryCard(onSelect: (AboutInfoPage) -> Unit) {
    val rows = listOf(
        Triple(AboutInfoPage.CHANGELOG, R.string.w10_changelog_title, Icons.Filled.List),
        Triple(AboutInfoPage.PRIVACY_POLICY, R.string.w10_privacy_policy_title, Icons.Filled.Policy),
        Triple(AboutInfoPage.LINK_DIRECTORY, R.string.w10_link_directory_title, Icons.Filled.Description),
        Triple(AboutInfoPage.LIMITATIONS, R.string.w10_limitations_title, Icons.Filled.ReportProblem),
    )
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column {
            rows.forEachIndexed { index, (page, titleRes, icon) ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                InfoNavRow(
                    icon = icon,
                    title = stringResource(titleRes),
                    onClick = { onSelect(page) },
                )
            }
        }
    }
}

@Composable
private fun ThemeDetailsCard(modeLabel: String, customEnabled: Boolean) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.w10_about_theme_details_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            FactRow(label = stringResource(R.string.w10_about_theme_mode), value = modeLabel)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            FactRow(
                label = stringResource(R.string.w10_enable_custom),
                value = stringResource(if (customEnabled) R.string.w10_on_label else R.string.w10_off_label),
            )
        }
    }
}

@Composable
private fun InfoNavRow(icon: ImageVector, title: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Text(text = title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Icon(
            imageVector = Icons.Filled.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Default engine label; callers can pass an exact engine version instead. */
const val GeckoViewEngineLabel: String = "GeckoView"

@Composable
private fun AppHeader(versionLabel: String) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Decorative mark: the app name below carries the accessible identity.
        Surface(
            modifier = Modifier
                .size(72.dp)
                .clearAndSetSemantics {},
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "H",
                    style = MaterialTheme.typography.headlineLarge,
                )
            }
        }
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            text = versionLabel,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.about_description),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
    }
}

@Composable
private fun FactsCard(
    packageName: String,
    buildTypeLabel: String,
    engineLabel: String,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.about_app_information),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            FactRow(label = stringResource(R.string.about_package), value = packageName)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            FactRow(label = stringResource(R.string.about_build_type), value = buildTypeLabel)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            FactRow(label = stringResource(R.string.about_browser_engine), value = engineLabel)
        }
    }
}

/**
 * One label/value fact. The row merges its semantics so a screen reader announces the
 * pair as a single item, and both halves share the width so long values wrap at 360 dp
 * instead of being clipped.
 */
@Composable
private fun FactRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun LinksCard(onOpenLicenses: (() -> Unit)?) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        // No handler yet: show no button role or chevron rather than a dead tap.
                        if (onOpenLicenses != null) {
                            Modifier.clickable(
                                role = Role.Button,
                                onClickLabel = stringResource(R.string.about_open_licenses_action),
                                onClick = onOpenLicenses,
                            )
                        } else {
                            Modifier
                        },
                    )
                    .heightIn(min = 56.dp)
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Code,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.about_licenses_title),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = stringResource(R.string.about_licenses_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (onOpenLicenses != null) {
                    Icon(
                        imageVector = Icons.Filled.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.about_privacy_summary),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                PrivacyLines.forEach { line ->
                    Text(
                        text = stringResource(R.string.about_privacy_bullet, stringResource(line)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = stringResource(R.string.about_privacy_ranking_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

/**
 * Diagnostics card: reports whether a redacted crash report from a previous run is stored
 * locally and lets the user copy or clear it. The file is read off the main thread; nothing is
 * ever uploaded.
 */
@Composable
private fun DiagnosticsCard(snackbarHostState: SnackbarHostState) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var crashReport by remember(context) { mutableStateOf<String?>(null) }
    var loaded by remember(context) { mutableStateOf(false) }

    LaunchedEffect(context) {
        crashReport = withContext(Dispatchers.IO) { CrashReportStore.readLastCrash(context) }
        loaded = true
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.diagnostics_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            FactRow(
                label = stringResource(R.string.diagnostics_last_crash_title),
                value = when {
                    !loaded -> stringResource(R.string.diagnostics_loading)
                    crashReport == null -> stringResource(R.string.diagnostics_no_crash)
                    else -> stringResource(
                        R.string.diagnostics_crash_available,
                        crashReport.orEmpty().toByteArray(Charsets.UTF_8).size,
                    )
                },
            )
            Text(
                text = stringResource(R.string.diagnostics_local_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        val report = crashReport ?: return@Button
                        clipboard.setText(AnnotatedString(report))
                        scope.launch {
                            snackbarHostState.showSnackbar(
                                context.getString(R.string.diagnostics_crash_copied),
                            )
                        }
                    },
                    enabled = crashReport != null,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.diagnostics_copy_crash))
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { CrashReportStore.clearLastCrash(context) }
                            crashReport = null
                            snackbarHostState.showSnackbar(
                                context.getString(R.string.diagnostics_crash_cleared),
                            )
                        }
                    },
                    enabled = crashReport != null,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.diagnostics_clear_crash))
                }
            }
        }
    }
}
