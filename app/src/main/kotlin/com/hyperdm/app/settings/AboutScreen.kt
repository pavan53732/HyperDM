package com.hyperdm.app.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** Short product description shown under the app name. */
private const val AboutDescription =
    "Private browser and download manager with on-device media detection."

/** Attribution line for the main libraries the app is assembled from. */
private const val BuiltWith =
    "Built with Kotlin, Jetpack Compose, GeckoView, Media3, Room"

/**
 * Local-storage summary. Each line mirrors the durable-record table in
 * docs/ARCHITECTURE.md and the persistence findings in docs/PRIVACY_AUDIT.md:
 * ordinary tab metadata is durable while private metadata stays in memory, download
 * jobs keep their source URLs so transfers can resume, bookmarks/history live in the
 * Room database, and the AI key is Keystore-encrypted under noBackupFilesDir.
 */
private val PrivacyLines = listOf(
    "Ordinary tab metadata (address and title) is saved so tabs can be restored. " +
        "Private-tab metadata stays in memory.",
    "Download jobs and their source addresses are kept in the downloads database so " +
        "transfers can resume.",
    "Bookmarks and the history of ordinary visits are kept in the local database. " +
        "Private browsing records no history.",
    "AI ranking settings (Base URL, Model ID, enable flag) are stored in app preferences. " +
        "The API key is encrypted with an Android Keystore key and kept in no-backup storage.",
)

private const val PrivacyRankingNote =
    "When AI ranking is enabled, requests contain candidate IDs and fixed media metadata " +
        "only - never addresses, page text, cookies or headers."

/**
 * About screen: app identity, build facts, licenses entry and a factual local-storage
 * summary.
 *
 * @param onOpenLicenses opens the open-source license list.
 * @param onBack when non-null, shows a back arrow in the top app bar.
 * @param versionLabel full version label supplied by the caller (BuildConfig is not read here).
 * @param packageName application package shown in the facts card.
 * @param buildTypeLabel build type placeholder supplied by the caller, e.g. "Debug".
 * @param engineLabel browser engine label; defaults to [GeckoViewEngineLabel].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    onOpenLicenses: () -> Unit = {},
    onBack: (() -> Unit)? = null,
    versionLabel: String = "HyperDM",
    packageName: String = "com.hyperdm.app",
    buildTypeLabel: String = "Debug",
    engineLabel: String = GeckoViewEngineLabel,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("About") },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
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
                .padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AppHeader(versionLabel = versionLabel)

            FactsCard(
                packageName = packageName,
                buildTypeLabel = buildTypeLabel,
                engineLabel = engineLabel,
            )

            LinksCard(onOpenLicenses = onOpenLicenses)

            Text(
                text = BuiltWith,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            )
        }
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
            text = "HyperDM",
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            text = versionLabel,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Text(
            text = AboutDescription,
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
                text = "App information",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            FactRow(label = "Package", value = packageName)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            FactRow(label = "Build type", value = buildTypeLabel)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            FactRow(label = "Browser engine", value = engineLabel)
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
private fun LinksCard(onOpenLicenses: () -> Unit) {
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
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "Open open-source licenses",
                        onClick = onOpenLicenses,
                    )
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Open-source licenses",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        text = "Libraries and licenses used by HyperDM.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = Icons.Filled.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Privacy summary",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                PrivacyLines.forEach { line ->
                    Text(
                        text = "• $line",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = PrivacyRankingNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}
