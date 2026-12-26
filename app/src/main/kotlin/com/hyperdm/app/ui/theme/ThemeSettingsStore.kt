package com.hyperdm.app.ui.theme

import android.content.Context
import com.hyperdm.core.preferences.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Durable theme, custom-token and launcher-icon selection (2.21.1–2.21.6). */
data class ThemeSettingsState(
    val mode: ThemeMode = ThemeMode.SYSTEM,
    val customThemeEnabled: Boolean = false,
    val tokens: CustomThemeTokens = CustomThemeTokens.DEFAULT_LIGHT,
    val appIconId: String = "default",
)

/**
 * Small SharedPreferences-backed store for theme and icon settings. A process-wide singleton
 * lets [HyperDMTheme] observe changes without editing `MainActivity`, and keeps the pure
 * token model in [CustomThemeTokens] free of Android dependencies.
 */
object ThemeSettingsStore {
    internal const val FILE_NAME = "hyperdm_theme_settings"
    private const val KEY_MODE = "theme_mode"
    private const val KEY_CUSTOM_ENABLED = "custom_theme_enabled"
    private const val KEY_TOKENS = "custom_theme_tokens"
    private const val KEY_APP_ICON = "app_icon_id"

    private var instance: ThemeSettingsStoreImpl? = null

    /** Returns the process-wide store, initializing it with [context]'s application context. */
    fun of(context: Context): ThemeSettingsStoreImpl {
        synchronized(this) {
            val existing = instance
            if (existing != null) return existing
            val created = ThemeSettingsStoreImpl(context.applicationContext)
            instance = created
            return created
        }
    }

    fun current(context: Context): ThemeSettingsState = of(context).state.value

    internal object Keys {
        const val MODE = KEY_MODE
        const val CUSTOM_ENABLED = KEY_CUSTOM_ENABLED
        const val TOKENS = KEY_TOKENS
        const val APP_ICON = KEY_APP_ICON
    }
}

class ThemeSettingsStoreImpl internal constructor(context: Context) {
    private val prefs = context.getSharedPreferences(ThemeSettingsStore.FILE_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(load())
    val state: StateFlow<ThemeSettingsState> = _state.asStateFlow()

    fun current(): ThemeSettingsState = _state.value

    fun setMode(mode: ThemeMode) {
        prefs.edit().putString(ThemeSettingsStore.Keys.MODE, mode.name).apply()
        update(_state.value.copy(mode = mode))
    }

    fun setCustomThemeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(ThemeSettingsStore.Keys.CUSTOM_ENABLED, enabled).apply()
        update(_state.value.copy(customThemeEnabled = enabled))
    }

    fun setTokens(tokens: CustomThemeTokens) {
        prefs.edit().putString(ThemeSettingsStore.Keys.TOKENS, tokens.toCanonical()).apply()
        update(_state.value.copy(tokens = tokens))
    }

    /** Imports a share URL, canonical payload or JSON export; returns false for malformed input. */
    fun importTokens(input: String): Boolean {
        val decoded = CustomThemeCodec.decode(input) ?: return false
        setTokens(decoded)
        setCustomThemeEnabled(true)
        return true
    }

    fun setAppIconId(iconId: String) {
        prefs.edit().putString(ThemeSettingsStore.Keys.APP_ICON, iconId).apply()
        update(_state.value.copy(appIconId = LauncherIconOption.fromId(iconId).id))
    }

    private fun load(): ThemeSettingsState {
        val mode = runCatching {
            ThemeMode.valueOf(
                prefs.getString(ThemeSettingsStore.Keys.MODE, ThemeMode.SYSTEM.name)
                    ?: ThemeMode.SYSTEM.name,
            )
        }.getOrDefault(ThemeMode.SYSTEM)
        val tokens = CustomThemeCodec.decode(prefs.getString(ThemeSettingsStore.Keys.TOKENS, "").orEmpty())
            ?: CustomThemeTokens.DEFAULT_LIGHT
        return ThemeSettingsState(
            mode = mode,
            customThemeEnabled = prefs.getBoolean(ThemeSettingsStore.Keys.CUSTOM_ENABLED, false),
            tokens = tokens,
            appIconId = LauncherIconOption.fromId(
                prefs.getString(ThemeSettingsStore.Keys.APP_ICON, "default"),
            ).id,
        )
    }

    private fun update(next: ThemeSettingsState) {
        _state.value = next
    }
}
