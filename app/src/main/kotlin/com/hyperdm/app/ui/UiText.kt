package com.hyperdm.app.ui

import androidx.annotation.AnyRes
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

/**
 * A string resource and its format arguments, resolved by the Compose layer.
 *
 * Pure formatting code (panel, banner, permission and site-control models) returns [UiText]
 * instead of literal English, so it stays JVM-testable without an Android runtime while every
 * user-visible string lives in `values/strings.xml` and can be translated.
 */
data class UiText(
    // A string resource, or a plurals resource when [quantity] is set.
    @AnyRes val res: Int,
    val args: List<Any> = emptyList(),
    /** When set, [res] is a plurals resource resolved for this quantity. */
    val quantity: Int? = null,
) {
    companion object {
        fun of(@StringRes res: Int, vararg args: Any): UiText = UiText(res, args.toList())

        fun plural(@PluralsRes res: Int, quantity: Int, vararg args: Any): UiText =
            UiText(res, args.toList(), quantity)
    }
}

/**
 * Resolves this text against the current configuration.
 *
 * Arguments that are themselves [UiText] (for example a localized "unknown site" placeholder
 * inside a longer message) are resolved first.
 */
@Composable
fun UiText.resolve(): String {
    val resolvedArgs = args.map { arg -> if (arg is UiText) arg.resolve() else arg }
    val quantity = quantity
    return if (quantity != null) {
        pluralStringResource(res, quantity, *resolvedArgs.toTypedArray())
    } else {
        stringResource(res, *resolvedArgs.toTypedArray())
    }
}
