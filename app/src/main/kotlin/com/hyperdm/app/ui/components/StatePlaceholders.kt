package com.hyperdm.app.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hyperdm.app.ui.rememberReducedMotion

/**
 * Shared loading / empty / error placeholders.
 *
 * Every screen that can be empty, loading or failed uses these so the states look the same
 * everywhere and so the skeleton pulse honours the system "remove animations" preference.
 */

/** Alpha the skeleton rests at when motion is reduced: visible, but not animated. */
private const val SkeletonStaticAlpha = 0.6f

/** Alpha range for the gentle pulse used when motion is allowed. */
private const val SkeletonMinAlpha = 0.35f
private const val SkeletonMaxAlpha = 0.75f

/** One full pulse cycle, slow enough to read as "loading" rather than "flicker". */
private const val SkeletonPulseMillis = 900

/** Minimum touch target for the placeholder actions, per the Material accessibility guidance. */
private val MinTouchTarget = 48.dp

/**
 * A column of rounded placeholder cards, each with two text-shaped bars.
 *
 * The pulse is a single shared alpha animation for the whole list, so a long list costs one
 * animation rather than one per row. With reduced motion the bars render at a fixed alpha.
 */
@Composable
fun HyperSkeletonList(
    count: Int = 5,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = rememberReducedMotion()
    val alpha = skeletonPulseAlpha(reducedMotion)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        repeat(count) {
            SkeletonCard(alpha = alpha)
        }
    }
}

/**
 * Loading state for a screen or section: skeleton rows by default, or a spinner when the shape of
 * the incoming content is unknown. The message is optional and announced as plain text.
 */
@Composable
fun HyperLoadingState(
    message: String? = null,
    showSkeleton: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (showSkeleton) {
            HyperSkeletonList(modifier = Modifier.fillMaxWidth())
        } else {
            CircularProgressIndicator()
        }
        if (message != null) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * Empty state: an icon badge, a title, optional supporting text and an optional primary action.
 * The action is only rendered when both a label and a handler are supplied.
 */
@Composable
fun HyperEmptyState(
    icon: ImageVector,
    title: String,
    body: String? = null,
    primaryActionLabel: String? = null,
    onPrimaryAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IconBadge(
            icon = icon,
            tint = MaterialTheme.colorScheme.onPrimaryContainer,
            container = MaterialTheme.colorScheme.primaryContainer,
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        if (body != null) {
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (primaryActionLabel != null && onPrimaryAction != null) {
            Spacer(Modifier.height(4.dp))
            FilledTonalButton(
                onClick = onPrimaryAction,
                modifier = Modifier.heightIn(min = MinTouchTarget),
            ) {
                Text(primaryActionLabel)
            }
        }
    }
}

/**
 * Error state: an error badge, a title, the failure message and an optional retry action. The
 * message is shown verbatim so callers can pass a user-facing, already-localised string.
 */
@Composable
fun HyperErrorState(
    title: String,
    message: String,
    retryLabel: String? = null,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IconBadge(
            icon = Icons.Filled.Warning,
            tint = MaterialTheme.colorScheme.onErrorContainer,
            container = MaterialTheme.colorScheme.errorContainer,
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (retryLabel != null && onRetry != null) {
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = onRetry,
                modifier = Modifier.heightIn(min = MinTouchTarget),
            ) {
                Text(retryLabel)
            }
        }
    }
}

/**
 * Current skeleton alpha. With reduced motion this is a constant, so no infinite animation is
 * created at all; otherwise a slow, reversing pulse.
 */
@Composable
private fun skeletonPulseAlpha(reducedMotion: Boolean): Float {
    if (reducedMotion) return SkeletonStaticAlpha
    val transition = rememberInfiniteTransition(label = "skeleton")
    val alpha by transition.animateFloat(
        initialValue = SkeletonMinAlpha,
        targetValue = SkeletonMaxAlpha,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = SkeletonPulseMillis),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "skeletonAlpha",
    )
    return alpha
}

/** One placeholder card: a rounded surface with two bars standing in for a title and a subtitle. */
@Composable
private fun SkeletonCard(alpha: Float) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = alpha))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SkeletonBar(widthFraction = 0.6f, height = 14.dp, alpha = alpha)
        SkeletonBar(widthFraction = 0.9f, height = 10.dp, alpha = alpha)
    }
}

/** A single rounded bar; the corner radius follows the bar height so it always reads as a pill. */
@Composable
private fun SkeletonBar(widthFraction: Float, height: Dp, alpha: Float) {
    Box(
        modifier = Modifier
            .fillMaxWidth(widthFraction)
            .height(height)
            .clip(RoundedCornerShape(height / 2))
            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha * 0.5f)),
    )
}

/** Circular icon badge shared by the empty and error states. */
@Composable
private fun IconBadge(icon: ImageVector, tint: Color, container: Color) {
    Box(
        modifier = Modifier
            .size(64.dp)
            .clip(CircleShape)
            .background(container),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(32.dp),
        )
    }
}
