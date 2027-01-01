package com.hyperdm.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback

/**
 * A tiny, named vocabulary for the app's haptic feedback.
 *
 * Call sites say what the interaction *means* rather than which platform constant to use, so the
 * feel stays consistent across the browser chrome and can be retuned in one place. Every method
 * is a no-op on devices without a vibrator, because [HapticFeedback] already degrades silently.
 */
class HyperHaptics(private val feedback: HapticFeedback) {

    /** A light tick for a discrete, reversible change such as a tab swipe or a pull gesture. */
    fun tick() {
        feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    /** A firmer pulse for a committed action such as a long-press menu or a new capture. */
    fun confirm() {
        feedback.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    /** The quietest acknowledgement, for incidental state changes. */
    fun subtle() {
        feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
}

/**
 * Remembers a [HyperHaptics] bound to the current [LocalHapticFeedback].
 *
 * The instance is keyed on the platform feedback object so a configuration change that swaps the
 * host view produces a fresh wrapper instead of holding a stale one.
 */
@Composable
fun rememberHyperHaptics(): HyperHaptics {
    val feedback = LocalHapticFeedback.current
    return remember(feedback) { HyperHaptics(feedback) }
}
