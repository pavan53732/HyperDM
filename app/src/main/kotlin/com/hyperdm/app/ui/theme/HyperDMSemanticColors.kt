package com.hyperdm.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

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
        @Composable get() = isSystemInDarkTheme()

    private val palette: SemanticPalette
        @Composable get() = if (dark) DarkSemantic else LightSemantic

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
        @Composable get() = palette.tabIndicator

    /** Address-field fill in the browser chrome. */
    val addressField: Color
        @Composable get() = palette.addressField

    /** Solid brand toolbar, the same in both schemes. */
    val toolbar: Color
        @Composable get() = palette.toolbar

    /** Content on [toolbar]. */
    val onToolbar: Color
        @Composable get() = palette.onToolbar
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
