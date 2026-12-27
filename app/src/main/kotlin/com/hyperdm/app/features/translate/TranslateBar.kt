package com.hyperdm.app.features.translate

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.R
import com.hyperdm.browser.translate.TranslationFailureKind
import com.hyperdm.browser.translate.TranslationLanguages
import kotlinx.coroutines.delay

/** Minimum touch target for every interactive control in the bar (48 dp). */
private val TouchTarget = 48.dp

/** Poll interval while the engine reports a translation or restore in flight. */
private const val IN_FLIGHT_REFRESH_MS = 200L

/** How long a transient notice stays visible before it clears itself. */
private const val NOTICE_DISPLAY_MS = 4_000L

/**
 * Stateful translate bar: collects [TranslateViewModel.ui], wires its actions and refreshes the
 * engine snapshot only while a translation or restore is in flight. Host it above the browser
 * content in the browser screen.
 */
@Composable
fun TranslateBarHost(
    viewModel: TranslateViewModel,
    onOpenExternalUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    val inFlight = state.phase == TranslateBarPhase.TRANSLATING || state.restorePending
    LaunchedEffect(viewModel, inFlight) {
        if (!inFlight) return@LaunchedEffect
        while (true) {
            delay(IN_FLIGHT_REFRESH_MS)
            viewModel.refresh()
        }
    }
    LaunchedEffect(viewModel, state.notice) {
        if (state.notice == null) return@LaunchedEffect
        delay(NOTICE_DISPLAY_MS)
        viewModel.consumeNotice()
    }
    TranslateBar(
        state = state,
        onTargetLanguageSelected = viewModel::selectTargetLanguage,
        onTranslate = viewModel::translate,
        onRetry = viewModel::retry,
        onShowOriginal = viewModel::showOriginal,
        onCancel = viewModel::cancel,
        onToggleAutoTranslate = viewModel::setAutoTranslate,
        onDismiss = viewModel::dismiss,
        onDismissPrompt = viewModel::dismissPrompt,
        onOpenHandoffUrl = onOpenExternalUrl,
        modifier = modifier,
    )
}

/**
 * Stateless compact translate bar rendering every [TranslateBarPhase]: loading (spinner and
 * cancel), empty, disabled, translated ("Show original" without reload), typed error (retry,
 * restore and explicit handoff) and the auto-translate prompt.
 */
@Composable
fun TranslateBar(
    state: TranslateBarUiState,
    onTargetLanguageSelected: (String) -> Unit,
    onTranslate: () -> Unit,
    onRetry: () -> Unit,
    onShowOriginal: () -> Unit,
    onCancel: () -> Unit,
    onToggleAutoTranslate: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    onDismissPrompt: () -> Unit,
    onOpenHandoffUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!state.visible) return
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (state.phase == TranslateBarPhase.TRANSLATING) {
                    val loadingDescription = stringResource(R.string.translate_loading_cd)
                    CircularProgressIndicator(
                        modifier = Modifier
                            .size(20.dp)
                            .semantics { contentDescription = loadingDescription },
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    text = statusText(state),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
                PrimaryAction(
                    state = state,
                    onTranslate = onTranslate,
                    onRetry = onRetry,
                    onShowOriginal = onShowOriginal,
                    onCancel = onCancel,
                )
                val dismissDescription = stringResource(R.string.translate_dismiss_cd)
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(TouchTarget)
                        .semantics { contentDescription = dismissDescription },
                ) {
                    Icon(imageVector = Icons.Filled.Close, contentDescription = null)
                }
            }
            if (state.optionsVisible) {
                OptionsRow(
                    state = state,
                    onTargetLanguageSelected = onTargetLanguageSelected,
                    onToggleAutoTranslate = onToggleAutoTranslate,
                )
            }
            SecondaryActions(
                state = state,
                onShowOriginal = onShowOriginal,
                onDismissPrompt = onDismissPrompt,
                onOpenHandoffUrl = onOpenHandoffUrl,
            )
            state.notice?.let { notice ->
                Text(
                    text = noticeText(notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

@Composable
private fun PrimaryAction(
    state: TranslateBarUiState,
    onTranslate: () -> Unit,
    onRetry: () -> Unit,
    onShowOriginal: () -> Unit,
    onCancel: () -> Unit,
) {
    val targetName = languageName(state.targetLanguage)
    when (state.phase) {
        TranslateBarPhase.READY, TranslateBarPhase.PROMPT -> {
            val description = stringResource(R.string.translate_action_cd, targetName)
            Button(
                onClick = onTranslate,
                modifier = Modifier
                    .heightIn(min = TouchTarget)
                    .semantics { contentDescription = description },
            ) {
                Text(stringResource(R.string.translate_action), maxLines = 1)
            }
        }
        TranslateBarPhase.TRANSLATED -> {
            val description = stringResource(R.string.translate_show_original_cd)
            Button(
                onClick = onShowOriginal,
                enabled = !state.restorePending,
                modifier = Modifier
                    .heightIn(min = TouchTarget)
                    .semantics { contentDescription = description },
            ) {
                Text(stringResource(R.string.translate_show_original), maxLines = 1)
            }
        }
        TranslateBarPhase.TRANSLATING -> {
            val description = stringResource(R.string.translate_cancel_cd)
            TextButton(
                onClick = onCancel,
                modifier = Modifier
                    .heightIn(min = TouchTarget)
                    .semantics { contentDescription = description },
            ) {
                Text(stringResource(R.string.translate_cancel), maxLines = 1)
            }
        }
        TranslateBarPhase.ERROR -> {
            if (state.retryable) {
                val description = stringResource(R.string.translate_retry_cd, targetName)
                Button(
                    onClick = onRetry,
                    modifier = Modifier
                        .heightIn(min = TouchTarget)
                        .semantics { contentDescription = description },
                ) {
                    Text(stringResource(R.string.translate_retry), maxLines = 1)
                }
            }
        }
        TranslateBarPhase.HIDDEN,
        TranslateBarPhase.DISABLED,
        TranslateBarPhase.EMPTY,
        -> Unit
    }
}

@Composable
private fun OptionsRow(
    state: TranslateBarUiState,
    onTargetLanguageSelected: (String) -> Unit,
    onToggleAutoTranslate: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TargetLanguageButton(
            targetLanguage = state.targetLanguage,
            onTargetLanguageSelected = onTargetLanguageSelected,
        )
        Spacer(Modifier.width(4.dp))
        AutoTranslateToggle(
            autoTranslate = state.autoTranslate,
            onToggleAutoTranslate = onToggleAutoTranslate,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun TargetLanguageButton(
    targetLanguage: String,
    onTargetLanguageSelected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val currentName = languageName(targetLanguage)
    val description = stringResource(R.string.translate_target_language_cd, currentName)
    Box(modifier = modifier) {
        TextButton(
            onClick = { expanded = true },
            modifier = Modifier
                .heightIn(min = TouchTarget)
                .semantics { contentDescription = description },
        ) {
            Text(currentName, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(imageVector = Icons.Filled.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (code in TranslationLanguages.ON_DEVICE) {
                DropdownMenuItem(
                    text = { Text(languageName(code)) },
                    onClick = {
                        expanded = false
                        onTargetLanguageSelected(code)
                    },
                )
            }
        }
    }
}

@Composable
private fun AutoTranslateToggle(
    autoTranslate: Boolean,
    onToggleAutoTranslate: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(R.string.translate_auto_translate_cd)
    Row(
        modifier = modifier
            .heightIn(min = TouchTarget)
            .clip(RoundedCornerShape(24.dp))
            .toggleable(
                value = autoTranslate,
                role = Role.Switch,
                onValueChange = onToggleAutoTranslate,
            )
            .semantics(mergeDescendants = true) { contentDescription = description }
            .padding(start = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.translate_auto_translate),
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = autoTranslate, onCheckedChange = null)
    }
}

@Composable
private fun SecondaryActions(
    state: TranslateBarUiState,
    onShowOriginal: () -> Unit,
    onDismissPrompt: () -> Unit,
    onOpenHandoffUrl: (String) -> Unit,
) {
    val showPromptDecline = state.phase == TranslateBarPhase.PROMPT
    val showRestore = state.restoreOffered &&
        (state.phase == TranslateBarPhase.ERROR || state.phase == TranslateBarPhase.EMPTY)
    val handoffUrl = state.handoffUrl
    val showHandoff = state.phase == TranslateBarPhase.ERROR && handoffUrl != null
    if (!showPromptDecline && !showRestore && !showHandoff) return
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.Center,
    ) {
        if (showPromptDecline) {
            val description = stringResource(R.string.translate_not_now_cd)
            TextButton(
                onClick = onDismissPrompt,
                modifier = Modifier
                    .heightIn(min = TouchTarget)
                    .semantics { contentDescription = description },
            ) {
                Text(stringResource(R.string.translate_not_now), maxLines = 1)
            }
        }
        if (showRestore) {
            val description = stringResource(R.string.translate_show_original_cd)
            TextButton(
                onClick = onShowOriginal,
                enabled = !state.restorePending,
                modifier = Modifier
                    .heightIn(min = TouchTarget)
                    .semantics { contentDescription = description },
            ) {
                Text(stringResource(R.string.translate_show_original), maxLines = 1)
            }
        }
        if (showHandoff) {
            val description = stringResource(R.string.translate_open_handoff_cd)
            TextButton(
                onClick = { onOpenHandoffUrl(handoffUrl) },
                modifier = Modifier
                    .heightIn(min = TouchTarget)
                    .semantics { contentDescription = description },
            ) {
                Text(stringResource(R.string.translate_open_handoff), maxLines = 1)
            }
        }
    }
}

@Composable
private fun statusText(state: TranslateBarUiState): String = when (state.phase) {
    TranslateBarPhase.HIDDEN -> ""
    TranslateBarPhase.DISABLED -> stringResource(R.string.translate_status_disabled)
    TranslateBarPhase.READY -> if (state.showingOriginal) {
        stringResource(R.string.translate_status_ready_restored)
    } else {
        stringResource(R.string.translate_status_ready)
    }
    TranslateBarPhase.PROMPT -> stringResource(
        R.string.translate_status_prompt,
        languageName(state.targetLanguage),
    )
    TranslateBarPhase.TRANSLATING -> stringResource(R.string.translate_status_translating)
    TranslateBarPhase.TRANSLATED -> stringResource(
        R.string.translate_status_translated,
        languageName(state.targetLanguage),
    )
    TranslateBarPhase.EMPTY -> stringResource(R.string.translate_status_empty)
    TranslateBarPhase.ERROR -> stringResource(failureMessageRes(state.failureKind))
}

@Composable
private fun noticeText(notice: TranslateNotice): String = when (notice) {
    TranslateNotice.PREFERENCE_NOT_SAVED -> stringResource(R.string.translate_notice_preference_not_saved)
}

@Composable
private fun languageName(code: String): String = stringResource(languageLabelRes(code))

@StringRes
private fun failureMessageRes(kind: TranslationFailureKind?): Int = when (kind) {
    TranslationFailureKind.INVALID_REQUEST -> R.string.translate_error_invalid_request
    TranslationFailureKind.UNSUPPORTED_LANGUAGE -> R.string.translate_error_unsupported_language
    TranslationFailureKind.SOURCE_LANGUAGE_REQUIRED -> R.string.translate_error_source_required
    TranslationFailureKind.ENGINE_UNAVAILABLE -> R.string.translate_error_engine_unavailable
    TranslationFailureKind.MODEL_DOWNLOAD_REQUIRED -> R.string.translate_error_model_download_required
    TranslationFailureKind.MODEL_DOWNLOAD_FAILED -> R.string.translate_error_model_download_failed
    TranslationFailureKind.PROVIDER_TIMEOUT -> R.string.translate_error_provider_timeout
    TranslationFailureKind.PROVIDER_FAILED,
    null,
    -> R.string.translate_error_provider_failed
    TranslationFailureKind.NO_PROVIDER_AVAILABLE -> R.string.translate_error_no_provider
    TranslationFailureKind.PAGE_UNAVAILABLE -> R.string.translate_error_page_unavailable
    TranslationFailureKind.HANDOFF_NOT_SUPPORTED -> R.string.translate_error_handoff_not_supported
    TranslationFailureKind.HANDOFF_ONLY -> R.string.translate_error_handoff_only
    TranslationFailureKind.PAGE_SCRIPT_ERROR -> R.string.translate_error_page_script_error
    TranslationFailureKind.EMPTY_PAGE -> R.string.translate_status_empty
}

@StringRes
private fun languageLabelRes(code: String): Int = when (code) {
    "af" -> R.string.translate_lang_af
    "ar" -> R.string.translate_lang_ar
    "be" -> R.string.translate_lang_be
    "bg" -> R.string.translate_lang_bg
    "bn" -> R.string.translate_lang_bn
    "ca" -> R.string.translate_lang_ca
    "cs" -> R.string.translate_lang_cs
    "cy" -> R.string.translate_lang_cy
    "da" -> R.string.translate_lang_da
    "de" -> R.string.translate_lang_de
    "el" -> R.string.translate_lang_el
    "en" -> R.string.translate_lang_en
    "eo" -> R.string.translate_lang_eo
    "es" -> R.string.translate_lang_es
    "et" -> R.string.translate_lang_et
    "fa" -> R.string.translate_lang_fa
    "fi" -> R.string.translate_lang_fi
    "fr" -> R.string.translate_lang_fr
    "ga" -> R.string.translate_lang_ga
    "gl" -> R.string.translate_lang_gl
    "gu" -> R.string.translate_lang_gu
    "hi" -> R.string.translate_lang_hi
    "hr" -> R.string.translate_lang_hr
    "ht" -> R.string.translate_lang_ht
    "hu" -> R.string.translate_lang_hu
    "id" -> R.string.translate_lang_id
    "is" -> R.string.translate_lang_is
    "it" -> R.string.translate_lang_it
    "iw" -> R.string.translate_lang_iw
    "ja" -> R.string.translate_lang_ja
    "ka" -> R.string.translate_lang_ka
    "kn" -> R.string.translate_lang_kn
    "ko" -> R.string.translate_lang_ko
    "lt" -> R.string.translate_lang_lt
    "lv" -> R.string.translate_lang_lv
    "mk" -> R.string.translate_lang_mk
    "mr" -> R.string.translate_lang_mr
    "ms" -> R.string.translate_lang_ms
    "mt" -> R.string.translate_lang_mt
    "nl" -> R.string.translate_lang_nl
    "no" -> R.string.translate_lang_no
    "pl" -> R.string.translate_lang_pl
    "pt" -> R.string.translate_lang_pt
    "ro" -> R.string.translate_lang_ro
    "ru" -> R.string.translate_lang_ru
    "sk" -> R.string.translate_lang_sk
    "sl" -> R.string.translate_lang_sl
    "sq" -> R.string.translate_lang_sq
    "sv" -> R.string.translate_lang_sv
    "sw" -> R.string.translate_lang_sw
    "ta" -> R.string.translate_lang_ta
    "te" -> R.string.translate_lang_te
    "th" -> R.string.translate_lang_th
    "tl" -> R.string.translate_lang_tl
    "tr" -> R.string.translate_lang_tr
    "uk" -> R.string.translate_lang_uk
    "ur" -> R.string.translate_lang_ur
    "vi" -> R.string.translate_lang_vi
    "zh" -> R.string.translate_lang_zh
    else -> R.string.translate_lang_unknown
}
