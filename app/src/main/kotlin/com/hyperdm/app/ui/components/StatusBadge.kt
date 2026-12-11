package com.hyperdm.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Semantic tone of a status badge.
 *
 * Each tone maps to a Material 3 container/content color-role pair in
 * [StatusBadge]; none of them ever relies on color alone because the badge always
 * renders [StatusBadge]'s text label.
 */
enum class Tone {
    NEUTRAL,
    INFO,
    SUCCESS,
    WARNING,
    ERROR;

    companion object {
        /**
         * Derives a tone from a transfer or tab state name.
         *
         * Accepts plain strings so this component stays independent of `:downloads`
         * and `:browser`; pass `DownloadState.name` or `TabLoadState.name` (a
         * qualified spelling such as `"DownloadState.RUNNING"` also works).
         *
         * Unknown names fall back to [NEUTRAL] rather than guessing.
         */
        fun forStateName(stateName: String): Tone = when (
            stateName.trim().substringAfterLast('.').uppercase()
        ) {
            "COMPLETED", "LOADED" -> SUCCESS
            "FAILED" -> ERROR
            "ACTION_REQUIRED", "HELD", "RETRY_PENDING" -> WARNING
            "RUNNING", "FINALIZING", "LOADING", "QUEUED" -> INFO
            // PAUSED, SUSPENDED and CANCELLED are resting states, not problems.
            else -> NEUTRAL
        }
    }
}

/**
 * Small, non-interactive status pill: an optional leading icon plus a short text label.
 *
 * The text is always rendered, so the badge is understandable without color, and the
 * icon is decorative (`contentDescription = null`). Tones use the theme's
 * container/content pairs, keeping contrast correct in light and dark schemes and
 * under dynamic color. Long labels ellipsize instead of overflowing at 360 dp.
 *
 * @param text short status label, e.g. "Completed".
 * @param tone semantic tone selecting the color-role pair.
 * @param icon optional decorative leading glyph.
 * @param modifier layout modifier applied to the badge surface.
 */
@Composable
fun StatusBadge(
    text: String,
    tone: Tone,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier,
) {
    val (container, content) = tone.colors()
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = container,
        contentColor = content,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Convenience overload deriving the tone from a `DownloadState` or `TabLoadState`
 * name via [Tone.forStateName]; see that function for the accepted spellings.
 */
@Composable
fun StatusBadge(
    text: String,
    stateName: String,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier,
) {
    StatusBadge(
        text = text,
        tone = Tone.forStateName(stateName),
        icon = icon,
        modifier = modifier,
    )
}

/** Container/content color-role pair for a tone, resolved from the current theme. */
@Composable
private fun Tone.colors(): Pair<Color, Color> = when (this) {
    Tone.NEUTRAL ->
        MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
    Tone.INFO ->
        MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
    Tone.SUCCESS ->
        MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
    Tone.WARNING ->
        MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
    Tone.ERROR ->
        MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
}
