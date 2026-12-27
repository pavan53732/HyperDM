package com.hyperdm.app.features.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperdm.app.R
import com.hyperdm.browser.reader.ReaderDocument
import com.hyperdm.browser.reader.ReaderFailure
import com.hyperdm.browser.reader.ReaderFindState

/** Callbacks the Reader screen raises; defaults are no-ops so previews/tests can omit them. */
class ReaderScreenCallbacks(
    val onClose: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onToggleSearch: () -> Unit = {},
    val onSearchQueryChange: (String) -> Unit = {},
    val onSearchNext: () -> Unit = {},
    val onSearchPrevious: () -> Unit = {},
    val onFontIncrease: () -> Unit = {},
    val onFontDecrease: () -> Unit = {},
    val onThemeChange: (ReaderTheme) -> Unit = {},
    val onTextAlignChange: (ReaderTextAlign) -> Unit = {},
    val onLineSpacingIncrease: () -> Unit = {},
    val onLineSpacingDecrease: () -> Unit = {},
    val onReadAloud: () -> Unit = {},
    val onPauseReadAloud: () -> Unit = {},
    val onResumeReadAloud: () -> Unit = {},
    val onStopReadAloud: () -> Unit = {},
    val onSave: () -> Unit = {},
)

private data class ReaderPalette(
    val background: Color,
    val foreground: Color,
    val muted: Color,
    val highlight: Color,
)

private fun paletteFor(theme: ReaderTheme): ReaderPalette = when (theme) {
    ReaderTheme.LIGHT -> ReaderPalette(
        background = Color(0xFFFFFFFF),
        foreground = Color(0xFF1A1A1A),
        muted = Color(0xFF5F6368),
        highlight = Color(0x33FFB300),
    )
    ReaderTheme.SEPIA -> ReaderPalette(
        background = Color(0xFFF4ECD8),
        foreground = Color(0xFF3E2F1C),
        muted = Color(0xFF6B5A3E),
        highlight = Color(0x33C98A2E),
    )
    ReaderTheme.DARK -> ReaderPalette(
        background = Color(0xFF121212),
        foreground = Color(0xFFE6E1DC),
        muted = Color(0xFF9E9A95),
        highlight = Color(0x33FFC857),
    )
}

/**
 * Reader mode screen (2.1.16) with typography controls, in-article search, save and read-aloud
 * controls (2.1.17). Renders only the sanitized [ReaderDocument] from the W14-08 controller;
 * never page HTML or URLs. Every icon control has a string contentDescription and a 48 dp target.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    state: ReaderViewState,
    callbacks: ReaderScreenCallbacks = ReaderScreenCallbacks(),
    modifier: Modifier = Modifier,
) {
    val palette = paletteFor(state.preferences.theme)
    val display = state.display
    val title = when (display) {
        is ReaderDisplayState.Content -> display.document.title
        else -> stringResource(R.string.w14_reader_title)
    }
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = title,
                        color = palette.foreground,
                        maxLines = 1,
                        modifier = Modifier.semantics { heading() },
                    )
                },
                navigationIcon = {
                    IconButton(onClick = callbacks.onClose, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.w14_reader_close),
                            tint = palette.foreground,
                        )
                    }
                },
                actions = {
                    if (display is ReaderDisplayState.Content) {
                        IconButton(
                            onClick = callbacks.onToggleSearch,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = stringResource(R.string.w14_reader_search_hint),
                                tint = palette.foreground,
                            )
                        }
                        IconButton(
                            onClick = callbacks.onSave,
                            enabled = !state.reader.savedToLibrary &&
                                state.saveStateForUi != ReaderSaveState.SAVING,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Bookmark,
                                contentDescription = stringResource(
                                    if (state.reader.savedToLibrary) R.string.w14_reader_saved
                                    else R.string.w14_reader_save,
                                ),
                                tint = if (state.reader.savedToLibrary) palette.highlight else palette.foreground,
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
                .padding(padding),
        ) {
            if (state.searchOpen && display is ReaderDisplayState.Content) {
                ReaderSearchBar(state.reader.find, palette, callbacks)
            }
            when (display) {
                ReaderDisplayState.Closed, ReaderDisplayState.Empty -> ReaderEmptyState(palette, callbacks)
                ReaderDisplayState.Loading -> ReaderLoadingState(palette)
                is ReaderDisplayState.Error -> ReaderErrorState(display.failure, palette, callbacks)
                is ReaderDisplayState.Content -> ReaderContent(
                    state = state,
                    document = display.document,
                    paragraphs = display.paragraphs,
                    palette = palette,
                    callbacks = callbacks,
                )
            }
        }
    }
}

@Composable
private fun ReaderLoadingState(palette: ReaderPalette) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator()
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.w14_reader_loading),
            color = palette.foreground,
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}

@Composable
private fun ReaderEmptyState(palette: ReaderPalette, callbacks: ReaderScreenCallbacks) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = stringResource(R.string.reader_empty_title),
            color = palette.foreground,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.reader_empty_body),
            color = palette.muted,
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(16.dp))
        OutlinedButton(onClick = callbacks.onClose) {
            Text(stringResource(R.string.reader_back_to_page))
        }
    }
}

@Composable
private fun ReaderErrorState(
    failure: ReaderFailure,
    palette: ReaderPalette,
    callbacks: ReaderScreenCallbacks,
) {
    val message = stringResource(
        when (failure) {
            ReaderFailure.EMPTY_INPUT -> R.string.w14_reader_error_empty
            ReaderFailure.TOO_LARGE -> R.string.w14_reader_error_too_large
            ReaderFailure.NO_CONTENT -> R.string.w14_reader_error_no_content
            ReaderFailure.MALFORMED -> R.string.w14_reader_error_malformed
        },
    )
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = message,
            color = palette.foreground,
            style = MaterialTheme.typography.bodyLarge,
        )
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = callbacks.onRetry) {
                Text(stringResource(R.string.reader_retry))
            }
            OutlinedButton(onClick = callbacks.onClose) {
                Text(stringResource(R.string.reader_back_to_page))
            }
        }
    }
}

@Composable
private fun ReaderSearchBar(
    find: ReaderFindState,
    palette: ReaderPalette,
    callbacks: ReaderScreenCallbacks,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = find.query,
            onValueChange = callbacks.onSearchQueryChange,
            singleLine = true,
            label = { Text(stringResource(R.string.w14_reader_search_hint)) },
            modifier = Modifier.weight(1f),
        )
        IconButton(
            onClick = callbacks.onSearchPrevious,
            enabled = find.matchCount > 0,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Default.ArrowUpward,
                contentDescription = stringResource(R.string.reader_search_previous),
                tint = palette.foreground,
            )
        }
        IconButton(
            onClick = callbacks.onSearchNext,
            enabled = find.matchCount > 0,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Default.ArrowDownward,
                contentDescription = stringResource(R.string.reader_search_next),
                tint = palette.foreground,
            )
        }
        IconButton(
            onClick = callbacks.onToggleSearch,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Default.ClearAll,
                contentDescription = stringResource(R.string.reader_search_close),
                tint = palette.foreground,
            )
        }
    }
    Text(
        text = if (find.matchCount == 0) {
            stringResource(R.string.w14_reader_search_no_matches)
        } else {
            stringResource(
                R.string.w14_reader_search_count,
                (find.currentIndex.coerceAtLeast(0) + 1).coerceAtMost(find.matchCount),
                find.matchCount,
            )
        },
        color = palette.muted,
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
    if (find.matchCount > 0) {
        find.current?.let { match ->
            Text(
                text = match.snippet,
                color = palette.muted,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun ReaderContent(
    state: ReaderViewState,
    document: ReaderDocument,
    paragraphs: List<String>,
    palette: ReaderPalette,
    callbacks: ReaderScreenCallbacks,
) {
    val preferences = state.preferences
    Column(modifier = Modifier.fillMaxSize()) {
        ReaderHeader(document, palette)
        ReaderReadAloudRow(state, palette, callbacks)
        ReaderTypographyControls(preferences, palette, callbacks)
        if (state.saveStateForUi == ReaderSaveState.FAILED) {
            Text(
                text = stringResource(R.string.w14_reader_save_failed),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        val activeParagraph = state.activeParagraphIndex
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .weight(1f),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            itemsIndexed(paragraphs) { index, paragraph ->
                val highlighted = index == activeParagraph
                Text(
                    text = paragraph,
                    color = palette.foreground,
                    fontSize = preferences.fontSizeSp.sp,
                    lineHeight = (preferences.fontSizeSp * preferences.lineSpacing).sp,
                    textAlign = when (preferences.textAlign) {
                        ReaderTextAlign.START -> TextAlign.Start
                        ReaderTextAlign.JUSTIFIED -> TextAlign.Justify
                        ReaderTextAlign.CENTER -> TextAlign.Center
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (highlighted) Modifier.background(palette.highlight) else Modifier,
                        )
                        .padding(2.dp),
                )
            }
        }
    }
}

@Composable
private fun ReaderHeader(document: ReaderDocument, palette: ReaderPalette) {
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            text = document.title,
            color = palette.foreground,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() },
        )
        val meta = buildList {
            document.byline?.takeIf { it.isNotBlank() }?.let { add(it) }
            document.siteName?.takeIf { it.isNotBlank() }?.let { add(it) }
            add(stringResource(R.string.w14_reader_reading_time, document.readingTimeMinutes))
            add(stringResource(R.string.w14_reader_word_count, document.wordCount))
        }.joinToString(" \u00B7 ")
        Text(
            text = meta,
            color = palette.muted,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun ReaderTypographyControls(
    preferences: ReaderPreferences,
    palette: ReaderPalette,
    callbacks: ReaderScreenCallbacks,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        IconButton(
            onClick = callbacks.onFontDecrease,
            enabled = preferences.fontSizeSp > ReaderPreferences.MIN_FONT_SIZE_SP,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Remove,
                contentDescription = stringResource(R.string.reader_font_decrease),
                tint = palette.foreground,
            )
        }
        IconButton(
            onClick = callbacks.onFontIncrease,
            enabled = preferences.fontSizeSp < ReaderPreferences.MAX_FONT_SIZE_SP,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Add,
                contentDescription = stringResource(R.string.reader_font_increase),
                tint = palette.foreground,
            )
        }
        ReaderTheme.entries.forEach { theme ->
            val selected = theme == preferences.theme
            val label = stringResource(
                when (theme) {
                    ReaderTheme.LIGHT -> R.string.reader_theme_light
                    ReaderTheme.SEPIA -> R.string.reader_theme_sepia
                    ReaderTheme.DARK -> R.string.reader_theme_dark
                },
            )
            if (selected) {
                Button(onClick = { callbacks.onThemeChange(theme) }) { Text(label) }
            } else {
                OutlinedButton(onClick = { callbacks.onThemeChange(theme) }) { Text(label) }
            }
        }
        ReaderTextAlign.entries.forEach { align ->
            val selected = align == preferences.textAlign
            val label = stringResource(
                when (align) {
                    ReaderTextAlign.START -> R.string.reader_align_start
                    ReaderTextAlign.JUSTIFIED -> R.string.reader_align_justified
                    ReaderTextAlign.CENTER -> R.string.reader_align_center
                },
            )
            TextButton(onClick = { callbacks.onTextAlignChange(align) }) {
                Text(
                    text = label,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    textDecoration = if (selected) TextDecoration.Underline else TextDecoration.None,
                )
            }
        }
        IconButton(
            onClick = callbacks.onLineSpacingDecrease,
            enabled = preferences.lineSpacing > ReaderPreferences.MIN_LINE_SPACING,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Default.ArrowDownward,
                contentDescription = stringResource(R.string.reader_line_spacing_decrease),
                tint = palette.foreground,
            )
        }
        IconButton(
            onClick = callbacks.onLineSpacingIncrease,
            enabled = preferences.lineSpacing < ReaderPreferences.MAX_LINE_SPACING,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Default.ArrowUpward,
                contentDescription = stringResource(R.string.reader_line_spacing_increase),
                tint = palette.foreground,
            )
        }
    }
}

@Composable
private fun ReaderReadAloudRow(
    state: ReaderViewState,
    palette: ReaderPalette,
    callbacks: ReaderScreenCallbacks,
) {
    val tts = state.tts
    val available = state.readAloudAvailable && state.hasArticle
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        when (tts.status) {
            TtsStatus.SPEAKING -> {
                IconButton(onClick = callbacks.onPauseReadAloud, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Default.Pause,
                        contentDescription = stringResource(R.string.w14_tts_pause),
                        tint = palette.foreground,
                    )
                }
                IconButton(onClick = callbacks.onStopReadAloud, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Default.ClearAll,
                        contentDescription = stringResource(R.string.w14_tts_stop),
                        tint = palette.foreground,
                    )
                }
            }
            TtsStatus.PAUSED -> {
                IconButton(onClick = callbacks.onResumeReadAloud, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = stringResource(R.string.w14_tts_resume),
                        tint = palette.foreground,
                    )
                }
                IconButton(onClick = callbacks.onStopReadAloud, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Default.ClearAll,
                        contentDescription = stringResource(R.string.w14_tts_stop),
                        tint = palette.foreground,
                    )
                }
            }
            TtsStatus.PREPARING -> {
                IconButton(onClick = callbacks.onStopReadAloud, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Default.ClearAll,
                        contentDescription = stringResource(R.string.w14_tts_stop),
                        tint = palette.foreground,
                    )
                }
            }
            else -> {
                IconButton(
                    onClick = callbacks.onReadAloud,
                    enabled = available,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = stringResource(R.string.w14_tts_play),
                        tint = if (available) palette.foreground else palette.muted,
                    )
                }
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            if (tts.chunkCount > 0 && (tts.status == TtsStatus.SPEAKING || tts.status == TtsStatus.PAUSED)) {
                Text(
                    text = stringResource(
                        R.string.w14_tts_speaking_progress,
                        (tts.chunkIndex.coerceAtLeast(0) + 1).coerceAtMost(tts.chunkCount),
                        tts.chunkCount,
                    ),
                    color = palette.muted,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            val errorText = ttsErrorMessage(tts)
            if (errorText != null) {
                Text(
                    text = errorText,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

@Composable
private fun ttsErrorMessage(tts: TtsState): String? = when (tts.status) {
    TtsStatus.UNAVAILABLE -> stringResource(R.string.w14_tts_error_language_unavailable)
    TtsStatus.ERROR -> when (tts.error) {
        TtsErrorKind.ENGINE_UNAVAILABLE -> stringResource(R.string.w14_tts_error_unavailable)
        TtsErrorKind.LANGUAGE_UNAVAILABLE -> stringResource(R.string.w14_tts_error_language_unavailable)
        TtsErrorKind.SYNTHESIS_FAILED -> stringResource(R.string.w14_tts_error_synthesis)
        TtsErrorKind.NETWORK_REQUIRED -> stringResource(R.string.w14_tts_error_network)
        TtsErrorKind.INVALID_REQUEST -> stringResource(R.string.w14_tts_error_invalid)
        TtsErrorKind.UNKNOWN, null -> stringResource(R.string.w14_tts_error_unknown)
    }
    else -> null
}
