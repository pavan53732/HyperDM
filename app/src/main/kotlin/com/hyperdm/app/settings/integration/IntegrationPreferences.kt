package com.hyperdm.app.settings.integration

import android.content.Context

/** Durable toggles for Android launcher integration owned by Wave 10. */
object IntegrationPreferences {
    private const val PREFS = "hyperdm_integration_prefs"
    private const val KEY_SHORTCUTS_ENABLED = "launcher_shortcuts_enabled"

    fun shortcutsEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_SHORTCUTS_ENABLED, true)

    fun setShortcutsEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SHORTCUTS_ENABLED, enabled).apply()
        LauncherShortcutSync.sync(context)
    }
}
