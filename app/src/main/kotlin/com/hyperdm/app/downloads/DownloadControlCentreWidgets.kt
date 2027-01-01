package com.hyperdm.app.downloads

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperdm.app.R
import com.hyperdm.app.ui.MotionMediumDurationMillis
import com.hyperdm.app.ui.MotionShortDurationMillis
import com.hyperdm.app.ui.MotionStandardEasing
import com.hyperdm.app.ui.components.hyperGlassCard
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import java.util.Locale

/** Electric Blue: the "live data" end of every download gradient. */
private val ElectricBlue = Color(0xFF36C9FF)

/** Hyper Purple: the "primary emphasis" end of every download gradient. */
private val HyperPurple = Color(0xFF9B5CFF)

/** Visual state a download row or ring is currently in. */
internal enum class DownloadVisualState { ACTIVE, PAUSED, COMPLETED, FAILED }

/**
 * The control-centre hero: aggregate speed, combined ETA, a live speed waveform and the queue
 * breakdown.
 *
 * Uses the selective glass treatment with [accentGlow] only while something is actually
 * transferring, so the card reads as "live" without every card in the list glowing.
 */
@Composable
internal fun DownloadSpeedHeroCard(
    speedBytesPerSecond: Long,
    etaSeconds: Long?,
    samples: List<Float>,
    activeCount: Int,
    queuedCount: Int,
    completedCount: Int,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .fillMaxWidth()
            .hyperGlassCard(accentGlow = activeCount > 0)
            .padding(horizontal = 20.dp, vertical = 18.dp),
    ) {
        Text(
            text = "DOWNLOAD SPEED",
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = formatSpeed(speedBytesPerSecond),
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontFeatureSettings = "tnum",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 30.sp,
                    letterSpacing = (-0.5).sp,
                ),
                color = scheme.onSurface,
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = "ETA ${formatEta(etaSeconds)}",
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontFeatureSettings = "tnum",
                    fontSize = 13.sp,
                ),
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 5.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        SpeedWaveform(
            samples = samples,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
        )
        Spacer(Modifier.height(16.dp))
        QueueVisualizationStrip(
            activeCount = activeCount,
            queuedCount = queuedCount,
            completedCount = completedCount,
        )
    }
}

/**
 * Sparkline of recent aggregate speed samples: an Electric Blue stroke over a vertical
 * Electric Blue -> Hyper Purple fill. Draws nothing until there are at least two samples, so a
 * freshly opened screen does not flash a flat line.
 */
@Composable
private fun SpeedWaveform(samples: List<Float>, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        if (samples.size < 2) return@Canvas

        val peak = (samples.maxOrNull() ?: 0f).coerceAtLeast(1f)
        val stepX = size.width / (samples.size - 1)
        val stroke = Path()
        val fill = Path()

        samples.forEachIndexed { index, sample ->
            val x = index * stepX
            val normalized = (sample / peak).coerceIn(0f, 1f)
            val y = size.height - normalized * size.height
            if (index == 0) {
                stroke.moveTo(x, y)
                fill.moveTo(x, size.height)
                fill.lineTo(x, y)
            } else {
                stroke.lineTo(x, y)
                fill.lineTo(x, y)
            }
        }
        fill.lineTo(size.width, size.height)
        fill.close()

        drawPath(
            path = fill,
            brush = Brush.verticalGradient(
                colors = listOf(
                    ElectricBlue.copy(alpha = 0.34f),
                    HyperPurple.copy(alpha = 0.02f),
                ),
            ),
        )
        // Soft halo under the stroke keeps the line readable on the glass fill.
        drawPath(
            path = stroke,
            color = ElectricBlue.copy(alpha = 0.18f),
            style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        drawPath(
            path = stroke,
            color = ElectricBlue,
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/** Active / Queued / Completed pills with live counts. */
@Composable
private fun QueueVisualizationStrip(
    activeCount: Int,
    queuedCount: Int,
    completedCount: Int,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        QueuePill(
            label = "Active",
            count = activeCount,
            color = ElectricBlue,
            modifier = Modifier.weight(1f),
        )
        QueuePill(
            label = "Queued",
            count = queuedCount,
            color = HyperPurple,
            modifier = Modifier.weight(1f),
        )
        QueuePill(
            label = "Done",
            count = completedCount,
            color = HyperDMSemanticColors.success,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun QueuePill(
    label: String,
    count: Int,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(percent = 50)
    Row(
        modifier = modifier
            .animateContentSize()
            .clip(shape)
            .background(color.copy(alpha = 0.12f), shape)
            .border(1.dp, color.copy(alpha = 0.28f), shape)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(color),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = count.toString(),
            style = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontFeatureSettings = "tnum",
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.sp,
            ),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

/**
 * Circular progress ring for a single download.
 *
 * Active downloads sweep an Electric Blue -> Hyper Purple gradient; paused turns amber; a
 * completed download snaps to a full green ring and springs a checkmark in; a failed download
 * shows a red ring with a cross. Progress changes are animated, and the checkmark uses a spring
 * so it settles with a small, readable overshoot.
 */
@Composable
internal fun AnimatedDownloadRing(
    progress: Float,
    state: DownloadVisualState,
    modifier: Modifier = Modifier,
    diameter: Dp = 56.dp,
    strokeWidth: Dp = 5.dp,
) {
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(
            durationMillis = MotionMediumDurationMillis,
            easing = MotionStandardEasing,
        ),
        label = "downloadRingProgress",
    )
    val checkScale by animateFloatAsState(
        targetValue = if (state == DownloadVisualState.COMPLETED) 1f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow,
        ),
        label = "downloadRingCheck",
    )

    val trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
    val pausedColor = HyperDMSemanticColors.warning
    val completedColor = HyperDMSemanticColors.success
    val failedColor = HyperDMSemanticColors.failure

    Canvas(modifier.size(diameter)) {
        val stroke = strokeWidth.toPx()
        val arcSize = Size(size.width - stroke, size.height - stroke)
        val topLeft = Offset(stroke / 2f, stroke / 2f)

        drawArc(
            color = trackColor,
            startAngle = -90f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )

        when (state) {
            DownloadVisualState.ACTIVE -> drawArc(
                brush = Brush.sweepGradient(
                    colors = listOf(ElectricBlue, HyperPurple, ElectricBlue),
                    center = center,
                ),
                startAngle = -90f,
                sweepAngle = 360f * animatedProgress,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )

            DownloadVisualState.PAUSED -> drawArc(
                color = pausedColor,
                startAngle = -90f,
                sweepAngle = 360f * animatedProgress,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )

            DownloadVisualState.COMPLETED -> drawArc(
                color = completedColor,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )

            DownloadVisualState.FAILED -> drawArc(
                color = failedColor,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }

        if (state == DownloadVisualState.COMPLETED && checkScale > 0f) {
            val check = Path().apply {
                moveTo(size.width * 0.32f, size.height * 0.52f)
                lineTo(size.width * 0.45f, size.height * 0.66f)
                lineTo(size.width * 0.70f, size.height * 0.36f)
            }
            withTransform({ scale(checkScale, checkScale, center) }) {
                drawPath(
                    path = check,
                    color = completedColor,
                    style = Stroke(
                        width = stroke * 0.7f,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )
            }
        }

        if (state == DownloadVisualState.FAILED) {
            val inset = size.width * 0.34f
            val markStroke = stroke * 0.7f
            drawLine(
                color = failedColor,
                start = Offset(inset, inset),
                end = Offset(size.width - inset, size.height - inset),
                strokeWidth = markStroke,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = failedColor,
                start = Offset(size.width - inset, inset),
                end = Offset(inset, size.height - inset),
                strokeWidth = markStroke,
                cap = StrokeCap.Round,
            )
        }
    }
}

/**
 * Multi-connection segment map: one tile per connection slot.
 *
 * Completed tiles carry the Electric Blue -> Hyper Purple gradient, the tile at the progress
 * frontier is solid Electric Blue while the transfer is live (amber when it is not), and the
 * remaining tiles stay a faint track colour. It is a 4dp accent, never a surface tint.
 */
@Composable
internal fun SegmentMapBar(
    progress: Float,
    active: Boolean,
    modifier: Modifier = Modifier,
    segments: Int = 8,
) {
    // A single connection has no meaningful segment map; drawing one tile would just be a
    // 4dp bar that reads as a progress indicator with no information.
    if (segments <= 1) return
    val count = segments
    val clamped = progress.coerceIn(0f, 1f)
    val completed = (clamped * count).toInt().coerceIn(0, count)
    val frontier = if (completed < count) completed else -1
    val trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val frontierColor = if (active) ElectricBlue else HyperDMSemanticColors.warning
    val shape = RoundedCornerShape(2.dp)
    val segmentMapDescription = stringResource(R.string.downloads_segment_map_cd, completed, count)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(4.dp)
            .semantics {
                contentDescription = segmentMapDescription
            },
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        repeat(count) { index ->
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxSize()
                    .clip(shape)
                    .then(
                        if (index < completed) {
                            Modifier.background(
                                Brush.horizontalGradient(listOf(HyperPurple, ElectricBlue)),
                                shape,
                            )
                        } else {
                            Modifier.background(
                                if (index == frontier) frontierColor else trackColor,
                                shape,
                            )
                        },
                    ),
            )
        }
    }
}

/** File families that get a distinct fallback tile when no thumbnail is available. */
internal enum class DownloadFileKind(val label: String, val color: Color) {
    VIDEO("MP4", Color(0xFF36C9FF)),
    AUDIO("AUD", Color(0xFF9B5CFF)),
    ARCHIVE("ZIP", Color(0xFFFFA900)),
    APK("APK", Color(0xFF8CA638)),
    PDF("PDF", Color(0xFFF46C36)),
    IMAGE("IMG", Color(0xFF66BB6A)),
    DOCUMENT("DOC", Color(0xFF3F51B5)),
    OTHER("FILE", Color(0xFF888888)),
    ;

    companion object {
        /** Classifies [fileName] by extension; unknown or extension-less names map to [OTHER]. */
        fun fromFileName(fileName: String): DownloadFileKind {
            val name = fileName.substringBefore('?').substringBefore('#').substringAfterLast('/')
            val dot = name.lastIndexOf('.')
            if (dot <= 0 || dot == name.lastIndex) return OTHER
            return when (name.substring(dot + 1).lowercase()) {
                "mp4", "m4v", "mkv", "webm", "mov", "avi", "3gp", "ts", "flv", "wmv", "mpeg", "mpg" -> VIDEO
                "mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "wma", "amr" -> AUDIO
                "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "iso" -> ARCHIVE
                "apk", "apks", "xapk", "aab" -> APK
                "pdf" -> PDF
                "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif" -> IMAGE
                "doc", "docx", "txt", "rtf", "odt", "xls", "xlsx", "csv", "ppt", "pptx", "epub" -> DOCUMENT
                else -> OTHER
            }
        }
    }
}

/**
 * Square thumbnail for a download row.
 *
 * Renders the cached [thumbnail] when one was decoded, otherwise a colour-coded tile carrying
 * the file family's short label so rows stay distinguishable at a glance.
 */
@Composable
internal fun FileThumbnailTile(
    thumbnail: Bitmap?,
    fileName: String,
    modifier: Modifier = Modifier,
    tileSize: Dp = 48.dp,
    cornerRadius: Dp = 12.dp,
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .size(tileSize)
            .clip(shape)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f), shape),
        contentAlignment = Alignment.Center,
    ) {
        if (thumbnail != null) {
            Image(
                bitmap = thumbnail.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            val kind = DownloadFileKind.fromFileName(fileName)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.linearGradient(
                            listOf(kind.color.copy(alpha = 0.92f), kind.color.copy(alpha = 0.55f)),
                        ),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = kind.label,
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        letterSpacing = 0.5.sp,
                    ),
                    color = Color.White,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * 48.dp circular pill action for a download row.
 *
 * The icon crossfades between Pause, Resume and Retry as [state] changes, so the control never
 * jumps between two different glyphs. The whole 48.dp disc is the touch target.
 */
@Composable
internal fun DownloadPillActionButton(
    state: DownloadVisualState,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val accent = when (state) {
        DownloadVisualState.ACTIVE -> ElectricBlue
        DownloadVisualState.PAUSED -> HyperDMSemanticColors.warning
        DownloadVisualState.COMPLETED -> HyperDMSemanticColors.success
        DownloadVisualState.FAILED -> HyperDMSemanticColors.failure
    }
    val description = when (state) {
        DownloadVisualState.ACTIVE -> "Pause download"
        DownloadVisualState.PAUSED -> "Resume download"
        DownloadVisualState.COMPLETED -> "Download again"
        DownloadVisualState.FAILED -> "Retry download"
    }
    val onClick = when (state) {
        DownloadVisualState.ACTIVE -> onPause
        DownloadVisualState.PAUSED -> onResume
        DownloadVisualState.COMPLETED -> onRetry
        DownloadVisualState.FAILED -> onRetry
    }

    Box(
        modifier = modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(accent.copy(alpha = 0.14f), CircleShape)
            .border(1.dp, accent.copy(alpha = 0.32f), CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = state,
            transitionSpec = {
                fadeIn(tween(durationMillis = MotionShortDurationMillis)) togetherWith
                    fadeOut(tween(durationMillis = MotionShortDurationMillis))
            },
            label = "downloadPillActionIcon",
        ) { target ->
            Icon(
                imageVector = when (target) {
                    DownloadVisualState.ACTIVE -> Icons.Filled.Pause
                    DownloadVisualState.PAUSED -> Icons.Filled.PlayArrow
                    DownloadVisualState.COMPLETED -> Icons.Filled.Refresh
                    DownloadVisualState.FAILED -> Icons.Filled.Refresh
                },
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/** Aggregate speed as a compact, monospace-friendly string. */
private fun formatSpeed(bytesPerSecond: Long): String {
    if (bytesPerSecond <= 0L) return "0 B/s"
    val units = arrayOf("B/s", "KB/s", "MB/s", "GB/s")
    var value = bytesPerSecond.toDouble()
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    return if (unit == 0) {
        "${value.toLong()} ${units[unit]}"
    } else {
        String.format(Locale.US, "%.1f %s", value, units[unit])
    }
}

/** Combined ETA as "1h 04m" / "3m 12s" / "45s", or an em dash when unknown. */
private fun formatEta(seconds: Long?): String {
    if (seconds == null || seconds <= 0L) return "—"
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val secs = seconds % 60
    return when {
        hours > 0 -> String.format(Locale.US, "%dh %02dm", hours, minutes)
        minutes > 0 -> String.format(Locale.US, "%dm %02ds", minutes, secs)
        else -> String.format(Locale.US, "%ds", secs)
    }
}
