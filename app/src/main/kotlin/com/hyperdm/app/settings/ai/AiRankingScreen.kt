package com.hyperdm.app.settings.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.text.KeyboardOptions

/** Browser settings → AI ranking screen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiRankingScreen(viewModel: AiRankingViewModel = hiltViewModel()) {
    val state by viewModel.ui.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("AI ranking") })
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            EnableRow(enabled = state.enabled, onEnabledChange = viewModel::onEnabledChange)

            OutlinedTextField(
                value = state.baseUrl,
                onValueChange = viewModel::onBaseUrlChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Base URL") },
                placeholder = { Text("https://api.example.com/v1") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )

            OutlinedTextField(
                value = state.modelId,
                onValueChange = viewModel::onModelIdChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Model ID") },
                placeholder = { Text("e.g. gpt-4o-mini") },
                singleLine = true,
            )

            ApiKeySection(
                credentialDraft = state.credentialDraft,
                onTyped = viewModel::onApiKeyTyped,
                onRemove = viewModel::removeApiKey,
                onReplace = viewModel::replaceApiKey,
            )

            TestStatusCard(status = state.testStatus, isTesting = state.isTesting)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = viewModel::testConnection,
                    enabled = !state.isTesting && !state.isSaving,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Test Connection")
                }
                Button(
                    onClick = viewModel::save,
                    enabled = !state.isTesting && !state.isSaving,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Save")
                }
            }
        }
    }
}

@Composable
private fun EnableRow(enabled: Boolean, onEnabledChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Enable AI ranking", style = MaterialTheme.typography.bodyLarge)
            Text(
                "Ranking runs locally until this is enabled with a saved configuration.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = enabled, onCheckedChange = onEnabledChange)
    }
}

@Composable
private fun ApiKeySection(
    credentialDraft: ApiKeyDraft,
    onTyped: (String) -> Unit,
    onRemove: () -> Unit,
    onReplace: () -> Unit,
) {
    when (credentialDraft) {
        ApiKeyDraft.Saved -> Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("API key", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "••••••••••••••••",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = onReplace) { Text("Replace") }
            TextButton(onClick = onRemove) { Text("Remove") }
        }

        ApiKeyDraft.None -> Text(
            "No API key — endpoint requests will be unauthenticated.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        is ApiKeyDraft.Typed -> {
            var showKey by remember { mutableStateOf(false) }
            OutlinedTextField(
                value = credentialDraft.value,
                onValueChange = onTyped,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("API key") },
                singleLine = true,
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    IconButton(onClick = { showKey = !showKey }) {
                        Icon(
                            imageVector = if (showKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = if (showKey) "Hide API key" else "Show API key",
                        )
                    }
                },
            )
        }
    }
}

@Composable
private fun TestStatusCard(status: TestStatus, isTesting: Boolean) {
    Surface(
        color = when (status) {
            is TestStatus.Verified -> MaterialTheme.colorScheme.primaryContainer
            is TestStatus.Failed -> MaterialTheme.colorScheme.errorContainer
            else -> MaterialTheme.colorScheme.surfaceVariant
        },
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isTesting) {
                CircularProgressIndicator(modifier = Modifier.padding(end = 12.dp))
            }
            Column(Modifier.weight(1f)) {
                when {
                    isTesting -> Text("Testing connection…", style = MaterialTheme.typography.bodyMedium)
                    status is TestStatus.Verified -> {
                        Text("Verified", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "This exact combination passed a connection test.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    status is TestStatus.Failed -> {
                        Text("Test failed", style = MaterialTheme.typography.titleSmall)
                        Text(status.message, style = MaterialTheme.typography.bodySmall)
                    }
                    status is TestStatus.NotTested -> {
                        Text("Not tested", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Save works without a successful test. Run Test Connection to verify this combination.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    else -> {
                        Text(
                            "Edit the fields above, then run Test Connection to check your current draft.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}
