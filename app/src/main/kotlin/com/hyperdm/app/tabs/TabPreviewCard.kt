package com.hyperdm.app.tabs

import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperdm.app.ui.MotionDecelerateEasing
import com.hyperdm.app.ui.MotionShortDurationMillis
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.app.ui.theme.LocalIsDarkTheme
import com.hyperdm.browser.tabs.TabEntry
import com.hyperdm.browser.tabs.TabLoadState

/** Corner radius shared by the card, its border and the swipe background. */
private val CardShape = RoundedCornerShape(20.dp)

/** Corner radius of the inner preview surface. */
private val PreviewShape = RoundedCornerShape(14.dp)

/** Height of the visual preview surface. */
private val PreviewHeight = 150.dp

/**
 * Base of the preview gradient. Fixed rather than theme-derived: the preview stands in for a
 * page screenshot, so it stays dark in light mode too and the white domain typography always
 * reads against it.
 */
private val PreviewBase = Color(0xFF0B0A14)

/**
 * Rich visual preview of one tab.
 *
 * Everything here is derived from [TabEntry] metadata: the accent colour is a hash of the host
 * and the "screenshot" is a gradient, so a long strip of previews costs no bitmaps and no
 * favicon fetches. Swiping the card end-to-start asks for [onClose]; the list owns removal, so
 * the dismiss state is never left settled.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TabPreviewCard(
    tab: TabEntry,
    selected: Boolean,
    mediaCount: Int,
    onClick: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value == SwipeToDismissBoxValue.EndToStart) onClose()
            // Never settle: the caller removes the entry, and a settled state would leave the
            // card parked off-screen if the removal is refused.
            false
        },
    )

    SwipeToDismissBox(
        state = dismissState,
        modifier = modifier,
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = true,
        backgroundContent = { SwipeCloseBackground() },
    ) {
        TabPreviewCardSurface(
            tab = tab,
            selected = selected,
            mediaCount = mediaCount,
            onClick = onClick,
            onClose = onClose,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun TabPreviewCardSurface(
    tab: TabEntry,
    selected: Boolean,
    mediaCount: Int,
    onClick: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dark = LocalIsDarkTheme.current
    val reducedMotion = rememberReducedMotion()
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed && !reducedMotion) 0.97f else 1f,
        animationSpec = tween(
            durationMillis = MotionShortDurationMillis,
            easing = MotionDecelerateEasing,
        ),
        label = "tabPreviewPressScale",
    )

    val host = remember(tab.url) { hostOf(tab.url) }
    val accent = remember(host) { accentFor(host) }
    val borderBrush = if (selected) {
        Brush.linearGradient(
            listOf(
                HyperDMSemanticColors.hyperPurple,
                HyperDMSemanticColors.electricBlue,
            ),
        )
    } else {
        Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = if (dark) 0.10f else 0.55f),
                HyperDMSemanticColors.hyperPurple.copy(alpha = if (dark) 0.16f else 0.10f),
            ),
        )
    }

    Column(
        modifier = modifier
            .scale(pressScale)
            .clip(CardShape)
            .background(HyperDMSemanticColors.surfaceCard, CardShape)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                brush = borderBrush,
                shape = CardShape,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClickLabel = "Open tab",
                onClick = onClick,
            ),
    ) {
        ChromeStrip(
            tab = tab,
            host = host,
            accent = accent,
            mediaCount = mediaCount,
            onClose = onClose,
        )
        PreviewSurface(
            tab = tab,
            host = host,
            accent = accent,
            mediaCount = mediaCount,
        )
    }
}

/** Top strip: monogram badge, title and host, media pill, close button. */
@Composable
private fun ChromeStrip(
    tab: TabEntry,
    host: String,
    accent: Color,
    mediaCount: Int,
    onClose: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MonogramBadge(host = host, accent = accent)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = tab.title.ifBlank { host },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = host,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (mediaCount > 0) {
            Spacer(Modifier.width(8.dp))
            MediaCountPill(mediaCount)
        }
        IconButton(
            onClick = onClose,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "Close tab",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** Circular stand-in for a favicon: the host's first letter on the host accent. */
@Composable
private fun MonogramBadge(host: String, accent: Color) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(
                Brush.linearGradient(
                    listOf(accent, accent.copy(alpha = 0.55f)),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = monogramOf(host),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = Color.White,
        )
    }
}

/** Electric Blue pill counting the tab's ready media elements. */
@Composable
private fun MediaCountPill(count: Int) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(HyperDMSemanticColors.electricBlue.copy(alpha = 0.16f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.PlayArrow,
            contentDescription = null,
            tint = HyperDMSemanticColors.electricBlue,
            modifier = Modifier.size(12.dp),
        )
        Spacer(Modifier.width(2.dp))
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = HyperDMSemanticColors.electricBlue,
        )
    }
}

/** The large "screenshot" area: host-accented gradient, domain type, status and media chips. */
@Composable
private fun PreviewSurface(
    tab: TabEntry,
    host: String,
    accent: Color,
    mediaCount: Int,
) {
    val status = remember(tab.state, tab.isPrivate, tab.live) { statusOf(tab) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(PreviewHeight)
            .padding(start = 8.dp, end = 8.dp, bottom = 8.dp)
            .clip(PreviewShape)
            .background(
                Brush.linearGradient(
                    listOf(
                        accent.copy(alpha = 0.55f),
                        accent.copy(alpha = 0.18f),
                        PreviewBase,
                    ),
                ),
            ),
    ) {
        Text(
            text = host,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = Color.White.copy(alpha = 0.22f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 16.dp),
        )
        StatusChip(
            status = status,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(10.dp),
        )
        if (mediaCount > 0) {
            VideoReadyBadge(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(10.dp),
            )
        }
    }
}

/** Small status pill over the preview: live, loading, suspended, failed, private or ready. */
@Composable
private fun StatusChip(status: PreviewStatus, modifier: Modifier = Modifier) {
    val color = when (status) {
        PreviewStatus.LIVE -> HyperDMSemanticColors.success
        PreviewStatus.LOADING -> HyperDMSemanticColors.electricBlue
        PreviewStatus.SUSPENDED -> HyperDMSemanticColors.warning
        PreviewStatus.FAILED -> HyperDMSemanticColors.failure
        PreviewStatus.PRIVATE -> HyperDMSemanticColors.hyperPurple
        PreviewStatus.READY -> Color.White.copy(alpha = 0.72f)
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(Color.Black.copy(alpha = 0.45f))
            .border(1.dp, color.copy(alpha = 0.55f), RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(color),
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = status.label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.6.sp,
            color = Color.White,
        )
    }
}

/** Bottom-right marker that the tab has playable media. */
@Composable
private fun VideoReadyBadge(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(Color.Black.copy(alpha = 0.45f))
            .border(
                1.dp,
                HyperDMSemanticColors.electricBlue.copy(alpha = 0.55f),
                RoundedCornerShape(50),
            )
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.PlayArrow,
            contentDescription = null,
            tint = HyperDMSemanticColors.electricBlue,
            modifier = Modifier.size(12.dp),
        )
        Spacer(Modifier.width(3.dp))
        Text(
            text = "VIDEO",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.6.sp,
            color = HyperDMSemanticColors.electricBlue,
        )
    }
}

/** Revealed behind the card while it is swiped away. */
@Composable
private fun SwipeCloseBackground() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(CardShape)
            .background(HyperDMSemanticColors.failure.copy(alpha = 0.18f))
            .padding(end = 20.dp),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Icon(
            imageVector = Icons.Filled.Close,
            contentDescription = null,
            tint = HyperDMSemanticColors.failure,
            modifier = Modifier.size(22.dp),
        )
    }
}

/** Status shown on the preview chip, in precedence order. */
private enum class PreviewStatus(val label: String) {
    FAILED("FAILED"),
    PRIVATE("PRIVATE"),
    LOADING("LOADING"),
    SUSPENDED("SUSPENDED"),
    LIVE("LIVE"),
    READY("READY"),
}

private fun statusOf(tab: TabEntry): PreviewStatus = when {
    tab.state == TabLoadState.FAILED -> PreviewStatus.FAILED
    tab.isPrivate -> PreviewStatus.PRIVATE
    tab.state == TabLoadState.LOADING || tab.state == TabLoadState.QUEUED -> PreviewStatus.LOADING
    tab.state == TabLoadState.SUSPENDED -> PreviewStatus.SUSPENDED
    tab.live -> PreviewStatus.LIVE
    else -> PreviewStatus.READY
}

/** Host of [url] for display, falling back to the raw string for non-URL entries. */
private fun hostOf(url: String): String {
    val host = runCatching { Uri.parse(url).host }.getOrNull()
        ?: url.substringAfter("://", url).substringBefore('/')
    return host.removePrefix("www.").ifBlank { "new tab" }
}

/** First letter or digit of [host], used as the favicon stand-in. */
private fun monogramOf(host: String): String {
    val first = host.firstOrNull { it.isLetterOrDigit() } ?: return "\u2022"
    return first.uppercaseChar().toString()
}

/**
 * Deterministic accent for a host: the same site always gets the same hue, so a preview is
 * recognisable at a glance without storing or decoding a favicon bitmap.
 */
private fun accentFor(host: String): Color {
    var hash = 0
    for (ch in host) hash = hash * 31 + ch.code
    val hue = ((hash.toLong() and 0x7FFFFFFFL) % 360L).toFloat()
    return Color.hsv(hue = hue, saturation = 0.62f, value = 0.92f)
}

/**
 * True when the system asks for reduced motion (animator duration scale is 0).
 *
 * Compose already scales every [androidx.compose.animation.core.AnimationSpec] duration by that
 * scale, so this only suppresses the press-scale feedback, which would otherwise snap between
 * two sizes instead of easing.
 */
@Composable
private fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) == 0f
    }
}
