package com.hyperdm.app.settings.media

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.R
import com.hyperdm.app.ui.theme.HyperDMSemanticColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaDetectionSettingsScreen(
    onBack: () -> Unit,
    viewModel: MediaDetectionSettingsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    var extensionsText by rememberSaveable { mutableStateOf(settings.skipExtensions.sorted().joinToString(", ")) }
    var contentTypesText by rememberSaveable { mutableStateOf(settings.skipContentTypes.sorted().joinToString(", ")) }
    var justSaved by remember { mutableStateOf(false) }

    // Stored settings change after save/reset; typing never changes them, so in-progress edits stay.
    LaunchedEffect(settings.skipExtensions, settings.skipContentTypes) {
        extensionsText = settings.skipExtensions.sorted().joinToString(", ")
        contentTypesText = settings.skipContentTypes.sorted().joinToString(", ")
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.detection_settings_title)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = HyperDMSemanticColors.toolbar,
                    titleContentColor = HyperDMSemanticColors.onToolbar,
                    navigationIconContentColor = HyperDMSemanticColors.onToolbar,
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.detection_settings_back),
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
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionHeader(stringResource(R.string.settings_media_detection_title))
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Switch) { viewModel.setShowPageTitle(!settings.showPageTitle) }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.detection_settings_page_title),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.detection_settings_page_title_summary),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = settings.showPageTitle,
                        onCheckedChange = { viewModel.setShowPageTitle(it) },
                    )
                }
            }

            SectionHeader(stringResource(R.string.detection_settings_skip_section))
            Text(
                text = stringResource(R.string.detection_settings_skip_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            OutlinedTextField(
                value = extensionsText,
                onValueChange = {
                    extensionsText = it
                    justSaved = false
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.detection_settings_skip_extensions)) },
                placeholder = { Text(stringResource(R.string.detection_settings_skip_extensions_hint)) },
                minLines = 2,
                maxLines = 4,
            )
            OutlinedTextField(
                value = contentTypesText,
                onValueChange = {
                    contentTypesText = it
                    justSaved = false
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.detection_settings_skip_content_types)) },
                placeholder = { Text(stringResource(R.string.detection_settings_skip_content_types_hint)) },
                minLines = 2,
                maxLines = 4,
            )
            Button(
                onClick = {
                    viewModel.saveSkipLists(extensionsText, contentTypesText)
                    justSaved = true
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.detection_settings_save))
            }
            if (justSaved) {
                Text(
                    text = stringResource(R.string.detection_settings_saved),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            OutlinedButton(
                onClick = {
                    viewModel.resetToDefaults()
                    justSaved = false
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.detection_settings_reset))
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(start = 4.dp, top = 6.dp)
            .semantics { heading() },
    )
}
