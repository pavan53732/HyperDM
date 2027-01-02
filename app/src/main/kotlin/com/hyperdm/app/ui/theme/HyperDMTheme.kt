package com.hyperdm.app.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.core.preferences.ThemeMode

/**
 * Whether the *effective* scheme is dark, after Follow System / explicit Light / explicit Dark
 * and custom-theme resolution. Semantic colours read this instead of [isSystemInDarkTheme] so an
 * explicit override never leaves status accents on the wrong palette.
 */
val LocalIsDarkTheme = staticCompositionLocalOf { false }

/**
 * HyperDM's Material 3 theme, realised from [docs/UI_BRAND_1DM.md].
 *
 * The identity is 1DM's visual language: a solid brand-purple toolbar in both light and dark,
 * white content surfaces, a quiet grey ladder for everything raised, and an amber underline as
 * the one warm accent. Language sits in the platform sans; machine facts - sizes, percentages,
 * speeds, ETAs, counts - in the platform monospace through [data] and [dataLabel], whose digits
 * are tabular so columns line up.
 *
 * The palette is fixed: the app keeps its own purple identity instead of taking the wallpaper's
 * tint, so there is no dynamic-color path to keep in sync with the brand.
 */
private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF6E38E0),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE7DDFF),
    onPrimaryContainer = Color(0xFF21005D),
    inversePrimary = Color(0xFF9B5CFF),
    secondary = Color(0xFF0088CC),
    onSecondary = Color(0xFF00131F),
    secondaryContainer = Color(0xFFD6EEFF),
    onSecondaryContainer = Color(0xFF00131F),
    tertiary = Color(0xFF0088CC),
    onTertiary = Color(0xFF00131F),
    tertiaryContainer = Color(0xFFD6EEFF),
    onTertiaryContainer = Color(0xFF00131F),
    error = Color(0xFFD50000),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF0B0A12),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0B0A12),
    surfaceVariant = Color(0xFFF4F2FA),
    onSurfaceVariant = Color(0xFF4A4560),
    surfaceTint = Color(0xFF6E38E0),
    inverseSurface = Color(0xFF171526),
    inverseOnSurface = Color(0xFFF4F3FA),
    outline = Color(0xFFC9C4DA),
    outlineVariant = Color(0xFFE2DEF0),
    scrim = Color(0xFF000000),
    surfaceDim = Color(0xFFE2DEF0),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFAF9FE),
    surfaceContainer = Color(0xFFF4F2FA),
    surfaceContainerHigh = Color(0xFFEFEDF7),
    surfaceContainerHighest = Color(0xFFE9E6F3),
)

private val DarkColorScheme = darkColorScheme(
    // AMOLED-first Midnight: the canvas is near-black, cards lift to a violet-tinted surface.
    primary = Color(0xFF9B5CFF),
    onPrimary = Color(0xFF080910),
    primaryContainer = Color(0xFF2A1B4D),
    onPrimaryContainer = Color(0xFFEADDFF),
    inversePrimary = Color(0xFF6E38E0),
    secondary = Color(0xFF36C9FF),
    onSecondary = Color(0xFF080910),
    secondaryContainer = Color(0xFF0E2A3A),
    onSecondaryContainer = Color(0xFFB8E9FF),
    tertiary = Color(0xFF36C9FF),
    onTertiary = Color(0xFF080910),
    tertiaryContainer = Color(0xFF0E2A3A),
    onTertiaryContainer = Color(0xFFB8E9FF),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF410002),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF080910),
    onBackground = Color(0xFFF4F3FA),
    surface = Color(0xFF171526),
    onSurface = Color(0xFFF4F3FA),
    surfaceVariant = Color(0xFF211E36),
    onSurfaceVariant = Color(0xFFA9A4C2),
    surfaceTint = Color(0xFF9B5CFF),
    inverseSurface = Color(0xFFF4F3FA),
    inverseOnSurface = Color(0xFF171526),
    outline = Color(0xFF3A3552),
    outlineVariant = Color(0xFF2A2640),
    scrim = Color(0xFF000000),
    surfaceDim = Color(0xFF080910),
    surfaceBright = Color(0xFF2A2640),
    surfaceContainerLowest = Color(0xFF080910),
    surfaceContainerLow = Color(0xFF12101F),
    surfaceContainer = Color(0xFF171526),
    surfaceContainerHigh = Color(0xFF1F1C33),
    surfaceContainerHighest = Color(0xFF262240),
)

/**
 * 1DM's shape rhythm: near-square controls and cards, a slightly softer large surface, and the
 * Material 3 sheet at 28dp.
 */
private val HyperShapes = Shapes(
    extraSmall = RoundedCornerShape(2.dp),
    small = RoundedCornerShape(4.dp),
    medium = RoundedCornerShape(4.dp),
    large = RoundedCornerShape(8.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private val BaseTypography = Typography()

/**
 * One sans voice whose hierarchy comes from size and colour, not weight - 1DM's rule. The
 * scale is anchored on the sizes the reference actually uses: 18sp dialog titles, 16sp screen
 * and toolbar titles, 14sp rows and body, 11sp row meta, 12sp section headers.
 */
private val HyperTypography = Typography(
    headlineSmall = BaseTypography.headlineSmall.copy(
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Normal,
    ),
    titleLarge = BaseTypography.titleLarge.copy(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
    ),
    titleMedium = BaseTypography.titleMedium.copy(
        fontSize = 16.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Normal,
    ),
    titleSmall = BaseTypography.titleSmall.copy(
        fontSize = 14.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodyLarge = BaseTypography.bodyLarge.copy(fontSize = 14.sp, lineHeight = 20.sp),
    bodyMedium = BaseTypography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 19.sp),
    bodySmall = BaseTypography.bodySmall.copy(
        fontSize = 11.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.sp,
    ),
    labelLarge = BaseTypography.labelLarge.copy(
        fontSize = 14.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.sp,
    ),
    labelMedium = BaseTypography.labelMedium.copy(
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.2.sp,
    ),
    labelSmall = BaseTypography.labelSmall.copy(
        fontSize = 11.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.2.sp,
    ),
)

/**
 * Machine-readable data: sizes, percentages, speeds, ETAs, counts. The platform monospace keeps
 * digits tabular so values align down a column; language stays in the sans.
 */
val Typography.data: TextStyle
    get() = bodySmall.copy(
        fontFamily = FontFamily.Monospace,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum",
    )

/** Smaller machine tag for badges, counters and section metadata. */
val Typography.dataLabel: TextStyle
    get() = labelSmall.copy(
        fontFamily = FontFamily.Monospace,
        letterSpacing = 0.2.sp,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = "tnum",
    )

/**
 * The one big number on a screen - live speed, remaining time, a headline total. Monospace with
 * tabular digits so the value does not jitter as it ticks, and semibold so it reads as the hero.
 */
val Typography.speedHero: TextStyle
    get() = headlineSmall.copy(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum",
    )

/** A metric inside a card or row: size, percentage, peer count. Tabular so columns line up. */
val Typography.metricValue: TextStyle
    get() = titleMedium.copy(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.sp,
        fontFeatureSettings = "tnum",
    )

@Composable
fun HyperDMTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val themeStore = remember(context) { ThemeSettingsStore.of(context) }
    val themeState by themeStore.state.collectAsStateWithLifecycle()

    // Respect Follow System by default, while honoring an explicit Light/Dark setting from
    // Theme Settings (2.21.1) without requiring MainActivity changes.
    val effectiveDark = when (themeState.mode) {
        ThemeMode.SYSTEM -> darkTheme
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val customTokens = themeState.tokens.takeIf { themeState.customThemeEnabled }

    val baseScheme = if (effectiveDark) DarkColorScheme else LightColorScheme
    val colorScheme = if (customTokens != null) {
        baseScheme.copy(
            primary = Color(customTokens.fab),
            onPrimary = Color(customTokens.onFabOrWhite()),
            surfaceTint = Color(customTokens.fab),
        )
    } else {
        baseScheme
    }

    // Edge-to-edge is enabled in MainActivity, so system bar icon contrast must follow the
    // effective scheme (and custom status/navigation bar tokens when custom theming is on).
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                if (customTokens != null) {
                    @Suppress("DEPRECATION")
                    window.statusBarColor = (customTokens.statusBar or 0xFF000000L).toInt()
                    @Suppress("DEPRECATION")
                    window.navigationBarColor = (customTokens.navigationBar or 0xFF000000L).toInt()
                    isAppearanceLightStatusBars = ThemeContrast.prefersDarkSystemIcons(customTokens.statusBar)
                    isAppearanceLightNavigationBars = ThemeContrast.prefersDarkSystemIcons(customTokens.navigationBar)
                } else {
                    isAppearanceLightStatusBars = !effectiveDark
                    isAppearanceLightNavigationBars = !effectiveDark
                }
            }
        }
    }

    LaunchedEffect(themeState.appIconId) {
        LauncherIconManager.updateTaskDescription(context)
    }

    // Publish dynamic launcher shortcuts on app start and honor the user's disable toggle.
    LaunchedEffect(Unit) {
        runCatching { com.hyperdm.app.settings.integration.LauncherShortcutSync.sync(context) }
    }

    CompositionLocalProvider(
        LocalCustomThemeTokens provides customTokens,
        LocalIsDarkTheme provides effectiveDark,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = HyperTypography,
            shapes = HyperShapes,
            content = content,
        )
    }
}

private fun CustomThemeTokens.onFabOrWhite(): Long = ThemeContrast.bestTextOn(fab)

/** Unwraps the hosting [Activity] from a Compose view context, or null outside one (e.g., tests). */
private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
