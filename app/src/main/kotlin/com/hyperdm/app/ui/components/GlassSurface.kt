package com.hyperdm.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.hyperdm.app.ui.theme.LocalIsDarkTheme

/** AMOLED Midnight card fill - the same value as the dark `surface` role. */
private val MidnightCard = Color(0xFF171526)

/** Hyper Purple accent carried by the glass hairline. */
private val HyperPurple = Color(0xFF9B5CFF)

/**
 * Selective "glass" treatment for cards, sheets and floating panels.
 *
 * Deliberately cheap: a semi-translucent fill plus a 1dp gradient hairline. There is no
 * `RenderEffect` blur, so it stays smooth on low-end devices and inside scrolling lists.
 *
 * Dark mode fills with [MidnightCard] at 85% so the AMOLED canvas still reads through; light
 * mode fills with a crisp near-opaque white. The hairline runs from a faint white (dark) or
 * faint purple (light) into Hyper Purple, which brightens when [accentGlow] is set - use that
 * for the one focused or active card in a group, never for every card.
 */
@Composable
fun Modifier.hyperGlassCard(
    shape: Shape = RoundedCornerShape(20.dp),
    accentGlow: Boolean = false,
): Modifier {
    val dark = LocalIsDarkTheme.current
    val fill = if (dark) MidnightCard.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.92f)
    val hairline = Brush.linearGradient(
        listOf(
            if (dark) Color.White.copy(alpha = 0.14f) else HyperPurple.copy(alpha = 0.12f),
            HyperPurple.copy(alpha = if (accentGlow) 0.36f else 0.18f),
        ),
    )
    return this
        .clip(shape)
        .background(fill, shape)
        .border(1.dp, hairline, shape)
}

/** Convenience wrapper: a [Box] that already carries [hyperGlassCard]. */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(20.dp),
    accentGlow: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier.hyperGlassCard(shape = shape, accentGlow = accentGlow),
        content = content,
    )
}
