package com.hyperdm.core.preferences

/** Global, non-secret app preferences owned by `:core`. */
data class AppPreferences(
    val theme: ThemeMode = ThemeMode.SYSTEM,
)

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}