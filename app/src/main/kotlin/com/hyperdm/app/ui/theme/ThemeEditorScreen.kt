package com.hyperdm.app.ui.theme

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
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
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.R
import com.hyperdm.app.settings.integration.ShareHelper
import com.hyperdm.app.ui.components.ManualEntrySlider
import com.hyperdm.core.preferences.ThemeMode
import java.util.Locale

private val PRESET_COLORS = listOf(
    0xFF5E35B1L, 0xFF1E88E5L, 0xFF00696DL, 0xFF2E7D32L,
    0xFFF4511EL, 0xFFD81B60L, 0xFF424242L, 0xFFF5F5F5L,
)

/**
 * Custom theme and launcher icon editor (2.21.1–2.21.6, 2.21.11, 2.21.17).
 *
 * Works both as a NavHost destination and inside the Settings Hub's full-screen detail dialog
 * without requiring any `MainActivity` navigation changes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemeEditorScreen(
    onBack: (() -> Unit)? = null,
    versionLabel: String = "",
) {
    val context = LocalContext.current
    val store = remember(context) { ThemeSettingsStore.of(context) }
    val state by store.state.collectAsStateWithLifecycle()
    var draftCanonical by rememberSaveable { mutableStateOf(state.tokens.toCanonical()) }
    val draft = remember(draftCanonical) { CustomThemeCodec.decode(draftCanonical) ?: state.tokens }
    val dirty = draft != state.tokens

    var importText by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf<String?>(null) }
    var feedbackIsError by remember { mutableStateOf(false) }
    var showIntroTip by remember {
        mutableStateOf(
            !com.hyperdm.app.settings.HiddenMessagesStore.isDismissed(
                context,
                com.hyperdm.app.settings.HiddenMessagesStore.TIP_THEME_EDITOR_INTRO,
            ),
        )
    }

    fun showFeedback(text: String, isError: Boolean = false) {
        feedback = text
        feedbackIsError = isError
    }

    val exportFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val ok = runCatching {
            context.contentResolver.openOutputStream(uri, "wt")?.use { stream ->
                stream.write(CustomThemeCodec.exportJson(draft).toByteArray(Charsets.UTF_8))
            } ?: error("No stream")
        }.isSuccess
        showFeedback(context.getString(if (ok) R.string.w10_export_file_done else R.string.w10_export_file_failed), !ok)
    }

    val importFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                readBoundedUtf8(stream, 65_536)
            }
        }.getOrNull()
        val decoded = text?.let { CustomThemeCodec.decode(it) }
        if (decoded != null) {
            draftCanonical = decoded.toCanonical()
            store.setTokens(decoded)
            store.setCustomThemeEnabled(true)
            showFeedback(context.getString(R.string.w10_import_done))
        } else {
            showFeedback(context.getString(R.string.w10_import_failed), true)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.w10_themes_title)) },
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
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.w10_back),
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
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (showIntroTip) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.w10_tip_theme_intro),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        OutlinedButton(
                            onClick = {
                                com.hyperdm.app.settings.HiddenMessagesStore.markDismissed(
                                    context,
                                    com.hyperdm.app.settings.HiddenMessagesStore.TIP_THEME_EDITOR_INTRO,
                                )
                                showIntroTip = false
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.w10_tip_dismiss))
                        }
                    }
                }
            }

            // Mode selection (2.21.1)
            SectionCard(title = stringResource(R.string.w10_theme_mode_heading)) {
                val modes = listOf(
                    ThemeMode.SYSTEM to R.string.w10_mode_system,
                    ThemeMode.LIGHT to R.string.w10_mode_light,
                    ThemeMode.DARK to R.string.w10_mode_dark,
                )
                for ((mode, labelRes) in modes) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .clickable(
                                role = Role.RadioButton,
                                onClick = { store.setMode(mode) },
                            )
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RadioButton(selected = state.mode == mode, onClick = null)
                        Text(stringResource(labelRes), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }

            // Custom theme toggle + save controls
            SectionCard(title = stringResource(R.string.w10_custom_theme_heading)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .clickable(
                            role = Role.Switch,
                            onClick = {
                                if (!state.customThemeEnabled) {
                                    store.setTokens(draft)
                                }
                                store.setCustomThemeEnabled(!state.customThemeEnabled)
                            },
                        )
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.w10_enable_custom), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stringResource(R.string.w10_enable_custom_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = state.customThemeEnabled,
                        onCheckedChange = null,
                    )
                }

                Button(
                    onClick = {
                        store.setTokens(draft)
                        store.setCustomThemeEnabled(true)
                        showFeedback(context.getString(R.string.w10_save_all_done))
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(20.dp))
                    Text(stringResource(if (dirty) R.string.w10_save_all_dirty else R.string.w10_save_all))
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            draftCanonical = CustomThemeTokens.defaultFor(false).toCanonical()
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.w10_reset_light), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = {
                            draftCanonical = CustomThemeTokens.defaultFor(true).toCanonical()
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.w10_reset_dark), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (!versionLabel.isBlank()) {
                    Text(
                        stringResource(R.string.w10_theme_apply_note, versionLabel),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        stringResource(R.string.w10_theme_apply_instant),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Live preview
            SectionCard(title = stringResource(R.string.w10_preview_heading)) {
                ThemeTokenPreview(draft)
            }

            // Token editor (2.21.3)
            SectionCard(title = stringResource(R.string.w10_tokens_heading)) {
                Text(
                    stringResource(R.string.w10_tokens_hex_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                for ((index, spec) in TokenSpec.entries.withIndex()) {
                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    TokenEditorItem(
                        spec = spec,
                        value = spec.get(draft),
                        onValueChange = { newValue -> draftCanonical = spec.set(draft, newValue).toCanonical() },
                    )
                }
            }

            // Export / import / share URL (2.21.4)
            SectionCard(title = stringResource(R.string.w10_export_heading)) {
                val clipboard = LocalClipboardManager.current
                Text(stringResource(R.string.w10_share_url_label), style = MaterialTheme.typography.titleSmall)
                SelectionContainer {
                    Text(
                        draft.toShareUrl(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Button(
                    onClick = {
                        clipboard.setText(AnnotatedString(draft.toShareUrl()))
                        showFeedback(context.getString(R.string.w10_copied_link))
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.w10_copy_share_url)) }

                OutlinedButton(
                    onClick = {
                        ShareHelper.shareText(
                            context,
                            draft.toShareUrl(),
                            context.getString(R.string.w10_share_via),
                        )
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.w10_share_via)) }

                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(CustomThemeCodec.exportJson(draft)))
                        showFeedback(context.getString(R.string.w10_copied_json))
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.w10_copy_json)) }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { exportFileLauncher.launch("hyperdm-theme.json") },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.w10_export_file)) }
                    OutlinedButton(
                        onClick = {
                            importFileLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.w10_import_file)) }
                }

                OutlinedTextField(
                    value = importText,
                    onValueChange = { importText = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    label = { Text(stringResource(R.string.w10_import_paste_label)) },
                    placeholder = { Text(stringResource(R.string.w10_import_paste_placeholder)) },
                    minLines = 2,
                    maxLines = 4,
                )
                Button(
                    onClick = {
                        val decoded = CustomThemeCodec.decode(importText)
                        if (decoded != null) {
                            draftCanonical = decoded.toCanonical()
                            store.setTokens(decoded)
                            store.setCustomThemeEnabled(true)
                            importText = ""
                            showFeedback(context.getString(R.string.w10_import_done))
                        } else {
                            showFeedback(context.getString(R.string.w10_import_failed), true)
                        }
                    },
                    enabled = importText.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.w10_import_action)) }

                feedback?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (feedbackIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.semantics { heading() },
                    )
                }
            }

            // Launcher icons (2.21.6)
            SectionCard(title = stringResource(R.string.w10_icons_heading)) {
                Text(
                    stringResource(R.string.w10_icons_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                for (option in LauncherIconOption.entries) {
                    val selected = state.appIconId == option.id
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .background(
                                if (selected) MaterialTheme.colorScheme.secondaryContainer
                                else Color.Transparent,
                            )
                            .clickable(
                                role = Role.RadioButton,
                                onClick = {
                                    val ok = LauncherIconManager.apply(context, option.id)
                                    showFeedback(
                                        context.getString(
                                            if (ok) R.string.w10_icon_applied else R.string.w10_icon_switch_failed,
                                        ),
                                        !ok,
                                    )
                                },
                            )
                            .heightIn(min = 56.dp)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(option.previewColor)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                painter = painterResource(R.drawable.ic_launcher_foreground),
                                contentDescription = null,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Text(
                            stringResource(option.labelRes),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f),
                        )
                        RadioButton(selected = selected, onClick = null)
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { heading() },
            )
            content()
        }
    }
}

@Composable
private fun ThemeTokenPreview(tokens: CustomThemeTokens) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.medium)
                .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.medium)
                .background(Color(tokens.toolbar)),
        ) {
            Text(
                stringResource(R.string.w10_preview_toolbar_sample),
                color = Color(tokens.onToolbar),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(10.dp),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(Color(tokens.addressBarInnerBackground)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(32.dp)
                        .background(Color(tokens.addressBarFocusOverlay)),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        "https://example.com",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(ThemeContrast.bestTextOn(tokens.addressBarInnerBackground)),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .size(36.dp, 32.dp)
                        .background(Color(tokens.fab)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.Download,
                        contentDescription = null,
                        tint = Color(ThemeContrast.bestTextOn(tokens.fab)),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp)
                    .height(4.dp)
                    .background(Color(tokens.progressBackground)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.6f)
                        .height(4.dp)
                        .background(Color(tokens.addressBarProgress)),
                )
            }
            Row(
                modifier = Modifier.padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TabChip(label = stringResource(R.string.w10_preview_tab_active), bg = tokens.currentTabSelection)
                TabChip(label = stringResource(R.string.w10_preview_tab_other), bg = tokens.dialogBackground)
            }
        }

        val statuses = listOf(
            stringResource(R.string.w10_preview_status_finished) to tokens.progressFinished,
            stringResource(R.string.w10_preview_status_paused) to tokens.progressPaused,
            stringResource(R.string.w10_preview_status_stopped) to tokens.progressStopped,
        )
        for ((label, color) in statuses) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .width(40.dp)
                        .height(10.dp)
                        .background(Color(color), MaterialTheme.shapes.extraSmall),
                )
                Text(label, style = MaterialTheme.typography.bodySmall)
            }
        }
        Text(
            stringResource(
                R.string.w10_preview_contrast,
                String.format(Locale.ROOT, "%.1f", ThemeContrast.contrastRatio(tokens.onToolbar, tokens.toolbar)),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun TabChip(label: String, bg: Long) {
    Box(
        modifier = Modifier
            .clip(MaterialTheme.shapes.small)
            .background(Color(bg))
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = Color(ThemeContrast.bestTextOn(bg)))
    }
}

@Composable
private fun TokenEditorItem(spec: TokenSpec, value: Long, onValueChange: (Long) -> Unit) {
    var text by remember(value, spec) { mutableStateOf(TokenColorInput.format(value)) }
    val label = stringResource(spec.labelRes)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(value))
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp)),
            )
            OutlinedTextField(
                value = text,
                onValueChange = { candidate ->
                    text = candidate
                    TokenColorInput.parse(candidate)?.let(onValueChange)
                },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                singleLine = true,
                isError = TokenColorInput.parse(text) == null,
            )
        }
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (preset in PRESET_COLORS) {
                val presetWithAlpha = TokenColorInput.withAlpha(preset, TokenColorInput.alphaOf(value))
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .semantics {
                            contentDescription = TokenColorInput.format(presetWithAlpha)
                        }
                        .clickable(
                            role = Role.Button,
                            onClickLabel = label,
                        ) { onValueChange(presetWithAlpha) },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(preset))
                            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp)),
                    )
                }
            }
        }
        ManualEntrySlider(
            value = TokenColorInput.alphaOf(value),
            valueRange = 0..255,
            onValueChange = { alpha -> onValueChange(TokenColorInput.withAlpha(value, alpha)) },
            label = stringResource(R.string.w10_alpha_label),
        )
    }
}

private fun readBoundedUtf8(stream: java.io.InputStream, maxBytes: Int): String {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    var total = 0
    while (true) {
        val read = stream.read(buffer)
        if (read == -1) break
        total += read
        if (total > maxBytes) error("File too large")
        out.write(buffer, 0, read)
    }
    return out.toString(Charsets.UTF_8.name())
}
