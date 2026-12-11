package com.hyperdm.app.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/**
 * Shared motion tokens for HyperDM's Compose screens.
 *
 * Every spec here is a plain Compose [androidx.compose.animation.core.AnimationSpec], so Compose
 * scales its duration by the system animator duration scale automatically: with system animations
 * disabled (or "Remove animations" enabled) the transitions snap instead of running. Nothing in
 * this file starts an animation on its own or ignores that scale.
 */

/** Shortest motion, used for content that is leaving the screen. */
val MotionShortDurationMillis = 120

/** Default duration for content entering or being replaced. */
val MotionMediumDurationMillis = 200

/** Longer duration for larger surfaces, such as a bottom sheet sliding in. */
val MotionLongDurationMillis = 300

/**
 * Easing for elements entering: starts immediately and settles gently, so new content feels
 * responsive rather than delayed.
 */
val MotionDecelerateEasing = CubicBezierEasing(0f, 0f, 0.2f, 1f)

/**
 * Easing for elements leaving: starts gently and accelerates away, so dismissal feels quick
 * without being abrupt.
 */
val MotionAccelerateEasing = CubicBezierEasing(0.4f, 0f, 1f, 1f)

/** Symmetric easing for one view being replaced by another, such as a crossfade. */
val MotionStandardEasing = FastOutSlowInEasing

/**
 * Fade-in for a list row that appears (new tab, or a row un-hidden by a search change). Short and
 * decelerating; the placement spring below carries the spatial part of the motion.
 */
val ListItemFadeInSpec: FiniteAnimationSpec<Float> =
    tween(durationMillis = MotionMediumDurationMillis, easing = LinearOutSlowInEasing)

/**
 * Fade-out for a list row that is removed (tab closed). Faster than the fade-in so the list
 * settles quickly after a close action.
 */
val ListItemFadeOutSpec: FiniteAnimationSpec<Float> =
    tween(durationMillis = MotionShortDurationMillis, easing = FastOutLinearInEasing)

/**
 * Placement spring for list rows that move because a sibling was inserted or removed. Slightly
 * under-damped so the rows settle with a small, readable follow-through instead of snapping.
 */
val ListItemPlacementSpec: FiniteAnimationSpec<IntOffset> =
    spring(
        dampingRatio = 0.9f,
        stiffness = Spring.StiffnessMediumLow,
        visibilityThreshold = IntOffset.VisibilityThreshold,
    )

/**
 * Size spring for compact text containers whose content grows or shrinks (for example the tab
 * summary counts). Critically damped, so a digit change never overshoots the text bounds.
 */
val SummaryResizeSpec: FiniteAnimationSpec<IntSize> =
    spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
        visibilityThreshold = IntSize.VisibilityThreshold,
    )

/** Enter spec for a sheet or dialog surface appearing: decelerating over the long duration. */
val SheetEnterSpec: FiniteAnimationSpec<Float> =
    tween(durationMillis = MotionLongDurationMillis, easing = MotionDecelerateEasing)

/** Exit spec for a sheet or dialog surface disappearing: faster and accelerating away. */
val SheetExitSpec: FiniteAnimationSpec<Float> =
    tween(durationMillis = MotionMediumDurationMillis, easing = MotionAccelerateEasing)

/** Crossfade spec for swapping one piece of content for another in place. */
val CrossfadeSpec: FiniteAnimationSpec<Float> =
    tween(durationMillis = MotionMediumDurationMillis, easing = MotionStandardEasing)
