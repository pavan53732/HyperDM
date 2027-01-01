package com.hyperdm.app.ui.theme

import androidx.annotation.StringRes
import com.hyperdm.app.R
import com.hyperdm.app.settings.SafeJson
import com.hyperdm.core.preferences.ThemeMode
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.pow

/**
 * Custom theme colour tokens (2.21.3). Values are packed `0xAARRGGBB` `Long`s so the model,
 * share codec and accessibility checks stay pure JVM and unit-testable without Compose.
 *
 * Foreground colours that sit on a token (for example toolbar text) are derived from
 * [bestTextOn] so any user-picked background keeps WCAG AA contrast.
 */
data class CustomThemeTokens(
    val toolbar: Long = DEFAULT_TOOLBAR,
    val statusBar: Long = DEFAULT_STATUS_BAR,
    val navigationBar: Long = DEFAULT_NAVIGATION_BAR,
    val progressBackground: Long = DEFAULT_PROGRESS_BACKGROUND,
    val progressFinished: Long = DEFAULT_PROGRESS_FINISHED,
    val progressPaused: Long = DEFAULT_PROGRESS_PAUSED,
    val progressStopped: Long = DEFAULT_PROGRESS_STOPPED,
    val fab: Long = DEFAULT_FAB,
    val dialogBackground: Long = DEFAULT_DIALOG_BACKGROUND,
    val addressBarFocusOverlay: Long = DEFAULT_ADDRESS_BAR_FOCUS_OVERLAY,
    val addressBarInnerBackground: Long = DEFAULT_ADDRESS_BAR_INNER,
    val addressBarProgress: Long = DEFAULT_ADDRESS_BAR_PROGRESS,
    val currentTabSelection: Long = DEFAULT_CURRENT_TAB_SELECTION,
    val popupWindow: Long = DEFAULT_POPUP_WINDOW,
    val customIconColor: Long = DEFAULT_CUSTOM_ICON_COLOR,
) {
    /** Accessible foreground for [toolbar]. */
    val onToolbar: Long get() = bestTextOn(toolbar)

    /** Accessible foreground for [dialogBackground]. */
    val onDialogBackground: Long get() = bestTextOn(dialogBackground)

    /** Canonical, URL-safe payload: `v1:HEX-HEX-...` in [TokenSpec] order (ARGB). */
    fun toCanonical(): String = "v1:" + TokenSpec.entries.joinToString("-") {
        String.format(Locale.ROOT, "%08X", it.get(this) and 0xFFFFFFFFL)
    }

    /** App-local share URL (2.21.4, 2.21.17); contains only colour hex, never URLs or secrets. */
    fun toShareUrl(): String = "$THEME_SCHEME://$THEME_HOST?${QUERY_PARAM}=${toCanonical()}"

    companion object {
        const val THEME_SCHEME = "hyperdm"
        const val THEME_HOST = "theme"
        const val QUERY_PARAM = "tokens"

        const val DEFAULT_TOOLBAR = 0xFF5E35B1L
        const val DEFAULT_STATUS_BAR = 0xFF5E35B1L
        const val DEFAULT_NAVIGATION_BAR = 0xFFF8F8F8L
        const val DEFAULT_PROGRESS_BACKGROUND = 0xFFE0E0E0L
        const val DEFAULT_PROGRESS_FINISHED = 0xFF2E7D32L
        const val DEFAULT_PROGRESS_PAUSED = 0xFFFFA900L
        const val DEFAULT_PROGRESS_STOPPED = 0xFFD50000L
        const val DEFAULT_FAB = 0xFF5E35B1L
        const val DEFAULT_DIALOG_BACKGROUND = 0xFFFFFFFFL
        const val DEFAULT_ADDRESS_BAR_FOCUS_OVERLAY = 0x335E35B1L
        const val DEFAULT_ADDRESS_BAR_INNER = 0xFFF8F8F8L
        const val DEFAULT_ADDRESS_BAR_PROGRESS = 0xFF5E35B1L
        const val DEFAULT_CURRENT_TAB_SELECTION = 0xFFFFD54FL
        const val DEFAULT_POPUP_WINDOW = 0xFFFFFFFFL
        const val DEFAULT_CUSTOM_ICON_COLOR = 0xFF5E35B1L

        val DEFAULT_LIGHT = CustomThemeTokens()
        /** AMOLED Midnight: #080910 canvas, #171526 cards, #9B5CFF / #36C9FF accents. */
        val DEFAULT_DARK = CustomThemeTokens(
            toolbar = 0xFF171526L,
            statusBar = 0xFF080910L,
            navigationBar = 0xFF080910L,
            progressBackground = 0xFF211E36L,
            progressFinished = 0xFF36C9FFL,
            progressPaused = DEFAULT_PROGRESS_PAUSED,
            progressStopped = 0xFFFF6B6BL,
            fab = 0xFF9B5CFFL,
            dialogBackground = 0xFF171526L,
            addressBarFocusOverlay = 0x339B5CFFL,
            addressBarInnerBackground = 0xFF211E36L,
            addressBarProgress = 0xFF36C9FFL,
            currentTabSelection = 0xFF9B5CFFL,
            popupWindow = 0xFF171526L,
            customIconColor = 0xFF9B5CFFL,
        )

        fun defaultFor(dark: Boolean): CustomThemeTokens = if (dark) DEFAULT_DARK else DEFAULT_LIGHT

        fun forMode(mode: ThemeMode, systemDark: Boolean): CustomThemeTokens =
            defaultFor(
                when (mode) {
                    ThemeMode.SYSTEM -> systemDark
                    ThemeMode.LIGHT -> false
                    ThemeMode.DARK -> true
                },
            )
    }
}

/** Ordered token metadata shared by the editor and the share codec. */
enum class TokenSpec(
    @StringRes val labelRes: Int,
    val jsonKey: String,
    val get: (CustomThemeTokens) -> Long,
    val set: (CustomThemeTokens, Long) -> CustomThemeTokens,
) {
    TOOLBAR(R.string.w10_token_toolbar, "toolbar", { it.toolbar }, { t, v -> t.copy(toolbar = v) }),
    STATUS_BAR(R.string.w10_token_status_bar, "statusBar", { it.statusBar }, { t, v -> t.copy(statusBar = v) }),
    NAVIGATION_BAR(R.string.w10_token_nav_bar, "navigationBar", { it.navigationBar }, { t, v -> t.copy(navigationBar = v) }),
    PROGRESS_BACKGROUND(R.string.w10_token_progress_background, "progressBackground", { it.progressBackground }, { t, v -> t.copy(progressBackground = v) }),
    PROGRESS_FINISHED(R.string.w10_token_progress_finished, "progressFinished", { it.progressFinished }, { t, v -> t.copy(progressFinished = v) }),
    PROGRESS_PAUSED(R.string.w10_token_progress_paused, "progressPaused", { it.progressPaused }, { t, v -> t.copy(progressPaused = v) }),
    PROGRESS_STOPPED(R.string.w10_token_progress_stopped, "progressStopped", { it.progressStopped }, { t, v -> t.copy(progressStopped = v) }),
    FAB(R.string.w10_token_fab, "fab", { it.fab }, { t, v -> t.copy(fab = v) }),
    DIALOG_BACKGROUND(R.string.w10_token_dialog_background, "dialogBackground", { it.dialogBackground }, { t, v -> t.copy(dialogBackground = v) }),
    ADDRESS_BAR_FOCUS_OVERLAY(
        R.string.w10_token_address_focus,
        "addressBarFocusOverlay",
        { it.addressBarFocusOverlay },
        { t, v -> t.copy(addressBarFocusOverlay = v) },
    ),
    ADDRESS_BAR_INNER_BACKGROUND(
        R.string.w10_token_address_inner,
        "addressBarInnerBackground",
        { it.addressBarInnerBackground },
        { t, v -> t.copy(addressBarInnerBackground = v) },
    ),
    ADDRESS_BAR_PROGRESS(
        R.string.w10_token_address_progress,
        "addressBarProgress",
        { it.addressBarProgress },
        { t, v -> t.copy(addressBarProgress = v) },
    ),
    CURRENT_TAB_SELECTION(
        R.string.w10_token_tab_selection,
        "currentTabSelection",
        { it.currentTabSelection },
        { t, v -> t.copy(currentTabSelection = v) },
    ),
    POPUP_WINDOW(R.string.w10_token_popup_window, "popupWindow", { it.popupWindow }, { t, v -> t.copy(popupWindow = v) }),
    CUSTOM_ICON_COLOR(R.string.w10_token_icon_color, "customIconColor", { it.customIconColor }, { t, v -> t.copy(customIconColor = v) }),
}

/** Encodes and decodes custom-theme share URLs, canonical payloads and JSON exports. */
object CustomThemeCodec {
    private val HEX = Regex("^[0-9A-Fa-f]{8}$")
    private val HEX6 = Regex("^[0-9A-Fa-f]{6}$")
    private const val VERSION = "v1"
    private const val FORMAT = "hyperdm-theme"
    private const val MAX_INPUT_LENGTH = 65_536

    fun encode(tokens: CustomThemeTokens): String = tokens.toCanonical()

    fun shareUrl(tokens: CustomThemeTokens): String = tokens.toShareUrl()

    /** Named JSON export for human-readable backup files (2.21.4). */
    fun exportJson(tokens: CustomThemeTokens): String = buildString {
        append("{\n  \"format\": \"$FORMAT\",\n  \"version\": 1")
        for (spec in TokenSpec.entries) {
            append(",\n  \"")
            append(spec.jsonKey)
            append("\": \"")
            append(String.format(Locale.ROOT, "%08X", spec.get(tokens) and 0xFFFFFFFFL))
            append('"')
        }
        append("\n}\n")
    }

    /** Accepts a `hyperdm://theme?tokens=...` URL, a bare canonical payload, or a JSON export. */
    fun decode(input: String): CustomThemeTokens? {
        val trimmed = input.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_INPUT_LENGTH) return null
        if (trimmed.startsWith("{")) return decodeJson(trimmed)

        val payload = extractPayload(trimmed) ?: return null
        return decodeCanonical(payload)
    }

    private fun extractPayload(trimmed: String): String? {
        if (!trimmed.startsWith("${CustomThemeTokens.THEME_SCHEME}://", ignoreCase = true)) {
            return trimmed
        }
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        if (!uri.scheme.equals(CustomThemeTokens.THEME_SCHEME, ignoreCase = true)) return null
        if (!uri.host.equals(CustomThemeTokens.THEME_HOST, ignoreCase = true)) return null
        val query = uri.rawQuery ?: return null
        for (segment in query.split('&')) {
            if (!segment.startsWith("${CustomThemeTokens.QUERY_PARAM}=")) continue
            val raw = segment.substringAfter('=')
            val decoded = if ('%' in raw) {
                runCatching { URLDecoder.decode(raw, StandardCharsets.UTF_8) }.getOrNull() ?: raw
            } else {
                raw
            }
            return decoded
        }
        return null
    }

    private fun decodeCanonical(payload: String): CustomThemeTokens? {
        if (!payload.startsWith("$VERSION:")) return null
        val parts = payload.removePrefix("$VERSION:").split('-')
        if (parts.size != TokenSpec.entries.size) return null
        val values = LongArray(parts.size)
        for (index in parts.indices) {
            val part = parts[index]
            if (!HEX.matches(part)) return null
            values[index] = part.toLong(16)
        }
        var tokens = CustomThemeTokens()
        TokenSpec.entries.forEachIndexed { index, spec ->
            tokens = spec.set(tokens, values[index])
        }
        return tokens
    }

    private fun decodeJson(text: String): CustomThemeTokens? {
        val map = SafeJson.parse(text, maxDepth = 8, maxNodes = 128) as? Map<*, *> ?: return null
        val version = map["version"]
        if (version != null && (version as? Number)?.toLong() != 1L) return null
        if (map.containsKey("format") && map["format"] != FORMAT) return null
        var tokens = CustomThemeTokens()
        for (spec in TokenSpec.entries) {
            val raw = map[spec.jsonKey] as? String ?: return null
            val hex = raw.removePrefix("#").trim()
            val argb = when {
                HEX.matches(hex) -> hex.toLong(16)
                HEX6.matches(hex) -> 0xFF000000L or hex.toLong(16)
                else -> return null
            }
            tokens = spec.set(tokens, argb)
        }
        return tokens
    }

    /** Extracts the canonical payload from a share URL, or returns the canonical form if decodable. */
    fun payloadOf(input: String): String? = decode(input)?.toCanonical()
}

/** Pure conversion between editor hex strings (`#AARRGGBB` or `RRGGBB`) and packed ARGB Longs. */
object TokenColorInput {
    private val HEX8 = Regex("^[0-9A-Fa-f]{8}$")
    private val HEX6 = Regex("^[0-9A-Fa-f]{6}$")

    fun format(argb: Long): String =
        String.format(Locale.ROOT, "#%08X", argb and 0xFFFFFFFFL)

    fun parse(text: String): Long? {
        val hex = text.trim().removePrefix("#")
        return when {
            HEX8.matches(hex) -> hex.toLong(16) and 0xFFFFFFFFL
            HEX6.matches(hex) -> (0xFF000000L or hex.toLong(16)) and 0xFFFFFFFFL
            else -> null
        }
    }

    /** Replaces only the alpha byte (0..255), keeping RGB channels unchanged. */
    fun withAlpha(argb: Long, alpha: Int): Long =
        ((alpha.coerceIn(0, 255).toLong() shl 24) or (argb and 0x00FFFFFFL))

    fun alphaOf(argb: Long): Int = ((argb ushr 24) and 0xFF).toInt()
}

/** WCAG 2.1 relative luminance and contrast for custom-theme accessibility checks (2.21.11). */
object ThemeContrast {
    private const val WHITE = 0xFFFFFFFFL
    private const val BLACK = 0xFF000000L
    const val AA_TEXT_RATIO = 4.5

    fun relativeLuminance(argb: Long): Double {
        val r = channel((argb shr 16) and 0xFF)
        val g = channel((argb shr 8) and 0xFF)
        val b = channel(argb and 0xFF)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    fun contrastRatio(a: Long, b: Long): Double {
        val l1 = relativeLuminance(a)
        val l2 = relativeLuminance(b)
        val light = maxOf(l1, l2)
        val dark = minOf(l1, l2)
        return (light + 0.05) / (dark + 0.05)
    }

    /** Picks pure white or black, whichever has the higher contrast on [background]. */
    fun bestTextOn(background: Long): Long =
        if (contrastRatio(WHITE, background) >= contrastRatio(BLACK, background)) WHITE else BLACK

    fun meetsAaText(foreground: Long, background: Long): Boolean =
        contrastRatio(foreground, background) >= AA_TEXT_RATIO

    /** True when dark system-bar icons should be drawn on [background]. */
    fun prefersDarkSystemIcons(background: Long): Boolean = bestTextOn(background) == BLACK

    private fun channel(byte: Long): Double {
        val s = byte / 255.0
        return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }
}

internal fun bestTextOn(background: Long): Long = ThemeContrast.bestTextOn(background)
