package com.hyperdm.app.settings.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Pending
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.R
import com.hyperdm.app.ui.resolve
import com.hyperdm.app.ui.theme.HyperDMSemanticColors

/** Minimum touch target for interactive controls. */
private val TouchTarget = 48.dp

/** Browser settings → AI ranking screen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiRankingScreen(viewModel: AiRankingViewModel = hiltViewModel()) {
    val state by viewModel.ui.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.ai_title)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = HyperDMSemanticColors.toolbar,
                    titleContentColor = HyperDMSemanticColors.onToolbar,
                    actionIconContentColor = HyperDMSemanticColors.onToolbar,
                ),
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
            SettingsSection(
                title = stringResource(R.string.ai_section_ranking),
                icon = Icons.Filled.AutoAwesome,
            ) {
                EnableRow(enabled = state.enabled, onEnabledChange = viewModel::onEnabledChange)
            }

            SettingsSection(
                title = stringResource(R.string.ai_section_endpoint),
                icon = Icons.Filled.Cloud,
            ) {
                OutlinedTextField(
                    value = state.baseUrl,
                    onValueChange = viewModel::onBaseUrlChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.ai_base_url)) },
                    placeholder = { Text(stringResource(R.string.ai_base_url_placeholder)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )

                OutlinedTextField(
                    value = state.modelId,
                    onValueChange = viewModel::onModelIdChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.ai_model_id)) },
                    placeholder = { Text(stringResource(R.string.ai_model_placeholder)) },
                    singleLine = true,
                )

                ApiKeySection(
                    credentialDraft = state.credentialDraft,
                    onTyped = viewModel::onApiKeyTyped,
                    onRemove = viewModel::removeApiKey,
                    onReplace = viewModel::replaceApiKey,
                )
            }

            SettingsSection(
                title = stringResource(R.string.ai_section_connection),
                icon = Icons.Filled.NetworkCheck,
            ) {
                TestStatusCard(status = state.testStatus, isTesting = state.isTesting)

                TestAndSaveActions(
                    actionsEnabled = !state.isTesting && !state.isSaving,
                    onTest = viewModel::testConnection,
                    onSave = viewModel::save,
                )
            }

            PrivacyNote()
        }
    }
}

/**
 * One titled settings card. The title is marked as a heading so TalkBack users can jump
 * between the Ranking, Endpoint and Connection groups.
 */
@Composable
private fun SettingsSection(
    title: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.semantics { heading() },
                )
            }
            content()
        }
    }
}

@Composable
private fun EnableRow(enabled: Boolean, onEnabledChange: (Boolean) -> Unit) {
    val enableLabel = stringResource(R.string.ai_enable)
    val stateLabel = stringResource(
        if (enabled) R.string.ai_enabled_state else R.string.ai_disabled_state,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(enableLabel, style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(R.string.ai_enable_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = enabled,
            onCheckedChange = onEnabledChange,
            modifier = Modifier
                .heightIn(min = TouchTarget)
                .semantics {
                    contentDescription = enableLabel
                    stateDescription = stateLabel
                },
        )
    }
}

@Composable
private fun ApiKeySection(
    credentialDraft: ApiKeyDraft,
    onTyped: (String) -> Unit,
    onRemove: () -> Unit,
    onReplace: () -> Unit,
) {
    val savedKeyDescription = stringResource(R.string.ai_saved_key_hidden)
    val replaceAction = stringResource(R.string.ai_replace_action)
    val removeAction = stringResource(R.string.ai_remove_action)
    when (credentialDraft) {
        ApiKeyDraft.Saved -> Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(R.string.ai_api_key), style = MaterialTheme.typography.bodyLarge)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "••••••••••••••••",
                    // Decorative bullets: announce that a key is stored without reading punctuation.
                    modifier = Modifier
                        .weight(1f)
                        .clearAndSetSemantics {
                            contentDescription = savedKeyDescription
                        },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = onReplace,
                    modifier = Modifier
                        .heightIn(min = TouchTarget)
                        .semantics { onClick(label = replaceAction, action = null) },
                ) { Text(stringResource(R.string.ai_replace)) }
                TextButton(
                    onClick = onRemove,
                    modifier = Modifier
                        .heightIn(min = TouchTarget)
                        .semantics { onClick(label = removeAction, action = null) },
                ) { Text(stringResource(R.string.ai_remove)) }
            }
        }

        ApiKeyDraft.None -> Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(R.string.ai_api_key), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(R.string.ai_no_key),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        is ApiKeyDraft.Typed -> {
            var showKey by remember { mutableStateOf(false) }
            OutlinedTextField(
                value = credentialDraft.value,
                onValueChange = onTyped,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.ai_api_key)) },
                singleLine = true,
                // PasswordVisualTransformation also marks the field as a password for
                // TalkBack; switching to Visible removes that semantics while revealed.
                visualTransformation = if (showKey) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    IconButton(onClick = { showKey = !showKey }) {
                        Icon(
                            imageVector = if (showKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = stringResource(
                                if (showKey) R.string.ai_hide_key else R.string.ai_show_key,
                            ),
                        )
                    }
                },
            )
        }
    }
}

/**
 * Test / Save actions.
 *
 * On a 360 dp screen (or at a large font scale) two side-by-side weighted buttons squeeze
 * their labels, so the actions stack full-width instead.
 */
@Composable
private fun TestAndSaveActions(
    actionsEnabled: Boolean,
    onTest: () -> Unit,
    onSave: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stackVertically = maxWidth < 400.dp || LocalDensity.current.fontScale > 1.15f
        if (stackVertically) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TestConnectionButton(actionsEnabled, onTest, Modifier.fillMaxWidth())
                SaveButton(actionsEnabled, onSave, Modifier.fillMaxWidth())
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TestConnectionButton(actionsEnabled, onTest, Modifier.weight(1f))
                SaveButton(actionsEnabled, onSave, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun TestConnectionButton(
    enabled: Boolean,
    onTest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val actionLabel = stringResource(R.string.ai_test_action)
    OutlinedButton(
        onClick = onTest,
        enabled = enabled,
        modifier = modifier
            .heightIn(min = TouchTarget)
            .semantics {
                // Only label the action when it can actually run, so disabled buttons are not
                // announced as clickable.
                if (enabled) onClick(label = actionLabel, action = null)
            },
    ) {
        Text(stringResource(R.string.ai_test_connection))
    }
}

@Composable
private fun SaveButton(
    enabled: Boolean,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val actionLabel = stringResource(R.string.ai_save_action)
    Button(
        onClick = onSave,
        enabled = enabled,
        modifier = modifier
            .heightIn(min = TouchTarget)
            .semantics {
                if (enabled) onClick(label = actionLabel, action = null)
            },
    ) {
        Text(stringResource(R.string.ai_save))
    }
}

/** Visual content for one status state: icon (or spinner), title, body and container colors. */
private data class StatusVisual(
    val title: String,
    val body: String,
    val container: Color,
    val content: Color,
    val icon: ImageVector?,
)

@Composable
private fun TestStatusCard(status: TestStatus, isTesting: Boolean) {
    val testingDescription = stringResource(R.string.ai_testing_description)
    val visual = when {
        isTesting -> StatusVisual(
            title = stringResource(R.string.ai_testing_title),
            body = stringResource(R.string.ai_testing_body),
            container = MaterialTheme.colorScheme.surfaceVariant,
            content = MaterialTheme.colorScheme.onSurfaceVariant,
            icon = null,
        )
        status is TestStatus.Verified -> StatusVisual(
            title = stringResource(R.string.ai_verified),
            body = stringResource(R.string.ai_verified_body),
            container = MaterialTheme.colorScheme.secondaryContainer,
            content = MaterialTheme.colorScheme.onSecondaryContainer,
            icon = Icons.Filled.CheckCircle,
        )
        status is TestStatus.Failed -> StatusVisual(
            title = stringResource(R.string.ai_test_failed),
            body = status.message.resolve(),
            container = MaterialTheme.colorScheme.errorContainer,
            content = MaterialTheme.colorScheme.onErrorContainer,
            icon = Icons.Filled.Error,
        )
        status is TestStatus.NotTested -> StatusVisual(
            title = stringResource(R.string.ai_not_tested),
            body = stringResource(R.string.ai_not_tested_body),
            container = MaterialTheme.colorScheme.surfaceVariant,
            content = MaterialTheme.colorScheme.onSurfaceVariant,
            icon = Icons.Filled.Pending,
        )
        else -> StatusVisual(
            title = stringResource(R.string.ai_not_checked),
            body = stringResource(R.string.ai_not_checked_body),
            container = MaterialTheme.colorScheme.surfaceVariant,
            content = MaterialTheme.colorScheme.onSurfaceVariant,
            icon = Icons.Filled.Info,
        )
    }

    Surface(
        color = visual.container,
        contentColor = visual.content,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            // Announce status changes (test started/finished) instead of staying silent.
            .semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
            },
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isTesting) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(20.dp)
                        .semantics { contentDescription = testingDescription },
                    strokeWidth = 2.dp,
                    color = visual.content,
                )
            } else if (visual.icon != null) {
                Icon(
                    imageVector = visual.icon,
                    contentDescription = null,
                    tint = visual.content,
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                // Every state carries a text label; the container tint is never the only signal.
                Text(visual.title, style = MaterialTheme.typography.titleSmall)
                Text(visual.body, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/**
 * Short privacy note for the endpoint section. Ranking requests are built from candidate IDs
 * and fixed metadata only, so nothing about the browsed page is sent.
 */
@Composable
private fun PrivacyNote() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Filled.Lock,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = stringResource(R.string.ai_privacy_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
