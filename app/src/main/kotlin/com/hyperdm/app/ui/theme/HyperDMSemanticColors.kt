package com.hyperdm.app.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Active custom theme tokens when custom theming is enabled in [HyperDMTheme]; null otherwise.
 * Reading it in [HyperDMSemanticColors] lets existing toolbar, address-bar, tab-highlight and
 * progress call sites follow custom tokens without signature changes.
 */
val LocalCustomThemeTokens = staticCompositionLocalOf<CustomThemeTokens?> { null }

/**
 * The semantic palette from [docs/UI_BRAND_1DM.md] §1.3, plus the browser-chrome tokens from
 * §1.1 and §1.2 that do not map onto a Material role.
 *
 * These colours mark status in rows, badges and detail lists - they are accents, never a
 * whole-surface tint. Every property is a composable getter so a call site reads the same name
 * in light and dark; the palette resolves the active scheme for it.
 */
object HyperDMSemanticColors {

    private val dark: Boolean
        @Composable get() = LocalIsDarkTheme.current

    private val custom: CustomThemeTokens?
        @Composable get() = LocalCustomThemeTokens.current

    private val palette: SemanticPalette
        @Composable get() = if (dark) DarkSemantic else LightSemantic

    private val defaults: CustomThemeTokens
        @Composable get() = CustomThemeTokens.defaultFor(dark)

    /** Completed transfer, successful check. */
    val success: Color
        @Composable get() = palette.success

    /** Failed transfer or an action that needs attention. */
    val failure: Color
        @Composable get() = palette.failure

    /** Warning that is not yet an error. */
    val warning: Color
        @Composable get() = palette.warning

    /** Hard error. */
    val error: Color
        @Composable get() = palette.error

    /** Informational accent. */
    val info: Color
        @Composable get() = palette.info

    /** Electric Blue accent: links, live data, secondary emphasis. */
    val electricBlue: Color
        @Composable get() = palette.electricBlue

    /** Hyper Purple accent: primary emphasis, selection, focus. */
    val hyperPurple: Color
        @Composable get() = palette.hyperPurple

    /** The app canvas behind cards: AMOLED near-black in dark, white in light. */
    val midnightCanvas: Color
        @Composable get() = palette.midnightCanvas

    /** Raised card / sheet fill that sits on [midnightCanvas]. */
    val surfaceCard: Color
        @Composable get() = palette.surfaceCard

    /** Allowed request / resource. */
    val allowed: Color
        @Composable get() = palette.allowed

    /** Blocked request / resource. */
    val blocked: Color
        @Composable get() = palette.blocked

    /** Redirected request. */
    val redirected: Color
        @Composable get() = palette.redirected

    /** Valid TLS. */
    val tlsValid: Color
        @Composable get() = palette.tlsValid

    /** Invalid TLS. */
    val tlsInvalid: Color
        @Composable get() = palette.tlsInvalid

    /** No TLS or a broken certificate. */
    val tlsNone: Color
        @Composable get() = palette.tlsNone

    /** Thin underline of the active status tab. */
    val tabIndicator: Color
        @Composable get() = custom?.let { Color(it.currentTabSelection) } ?: palette.tabIndicator

    /** Address-field fill in the browser chrome. */
    val addressField: Color
        @Composable get() = custom?.let { Color(it.addressBarInnerBackground) } ?: palette.addressField

    /** Solid brand toolbar, or custom toolbar token when custom theme is enabled. */
    val toolbar: Color
        @Composable get() = custom?.let { Color(it.toolbar) } ?: palette.toolbar

    /** Content on [toolbar] (guaranteed high contrast for custom tokens). */
    val onToolbar: Color
        @Composable get() = custom?.let { Color(it.onToolbar) } ?: palette.onToolbar

    val statusBar: Color
        @Composable get() = Color((custom ?: defaults).statusBar or 0xFF000000L)

    val navigationBar: Color
        @Composable get() = Color((custom ?: defaults).navigationBar or 0xFF000000L)

    val progressBackground: Color
        @Composable get() = Color((custom ?: defaults).progressBackground)

    val progressFinished: Color
        @Composable get() = Color((custom ?: defaults).progressFinished)

    val progressPaused: Color
        @Composable get() = Color((custom ?: defaults).progressPaused)

    val progressStopped: Color
        @Composable get() = Color((custom ?: defaults).progressStopped)

    val fab: Color
        @Composable get() = Color((custom ?: defaults).fab)

    val dialogBackground: Color
        @Composable get() = Color((custom ?: defaults).dialogBackground)

    val addressBarFocusOverlay: Color
        @Composable get() = Color((custom ?: defaults).addressBarFocusOverlay)

    val addressBarProgress: Color
        @Composable get() = Color((custom ?: defaults).addressBarProgress)

    val popupWindow: Color
        @Composable get() = Color((custom ?: defaults).popupWindow)

    val customIconColor: Color
        @Composable get() = Color((custom ?: defaults).customIconColor)
}

/**
 * The resolved values for one scheme. The status colours come from §1.3, which defines a single
 * value per role - they are accents meant to read on either surface - so light and dark carry
 * the same value. Only the chrome tokens that sit on a surface change with the scheme.
 */
private class SemanticPalette(
    val success: Color,
    val failure: Color,
    val warning: Color,
    val error: Color,
    val info: Color,
    val electricBlue: Color,
    val hyperPurple: Color,
    val midnightCanvas: Color,
    val surfaceCard: Color,
    val allowed: Color,
    val blocked: Color,
    val redirected: Color,
    val tlsValid: Color,
    val tlsInvalid: Color,
    val tlsNone: Color,
    val tabIndicator: Color,
    val addressField: Color,
    val toolbar: Color,
    val onToolbar: Color,
)

private val LightSemantic = SemanticPalette(
    success = Color(0xFF8CA638),
    failure = Color(0xFFF46C36),
    warning = Color(0xFFFFA900),
    error = Color(0xFFD50000),
    info = Color(0xFF3F51B5),
    electricBlue = Color(0xFF0088CC),
    hyperPurple = Color(0xFF6E38E0),
    midnightCanvas = Color(0xFFFFFFFF),
    surfaceCard = Color(0xFFFFFFFF),
    allowed = Color(0xFF2E7D32),
    blocked = Color(0xFFE53935),
    redirected = Color(0xFF888888),
    tlsValid = Color(0xFF66BB6A),
    tlsInvalid = Color(0xFFFF9800),
    tlsNone = Color(0xFFEF5350),
    tabIndicator = Color(0xFFFFD54F),
    addressField = Color(0xFFF8F8F8),
    toolbar = Color(0xFF5E35B1),
    onToolbar = Color(0xFFFFFFFF),
)

private val DarkSemantic = SemanticPalette(
    success = Color(0xFF8CA638),
    failure = Color(0xFFF46C36),
    warning = Color(0xFFFFA900),
    error = Color(0xFFD50000),
    info = Color(0xFF3F51B5),
    electricBlue = Color(0xFF36C9FF),
    hyperPurple = Color(0xFF9B5CFF),
    midnightCanvas = Color(0xFF080910),
    surfaceCard = Color(0xFF171526),
    allowed = Color(0xFF2E7D32),
    blocked = Color(0xFFE53935),
    redirected = Color(0xFF888888),
    tlsValid = Color(0xFF66BB6A),
    tlsInvalid = Color(0xFFFF9800),
    tlsNone = Color(0xFFEF5350),
    tabIndicator = Color(0xFFFFD54F),
    addressField = Color(0xFF2E2E2E),
    toolbar = Color(0xFF5E35B1),
    onToolbar = Color(0xFFFFFFFF),
)
