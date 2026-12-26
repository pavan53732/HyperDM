package com.hyperdm.app.settings

import android.content.Context
import java.util.Locale

/**
 * Registry and storage for dismissible messages, tips and banners (2.22.4).
 *
 * Keeping dismissed flags in a dedicated preference file — never mixed with user settings —
 * makes "Hidden messages and tips" reset safe and complete: resetting restores messages
 * without altering download, browser or privacy preferences.
 */
object HiddenMessagesStore {
    private const val PREFS_FILE = "hyperdm_dismissed_messages"

    /** Built-in tips surfaced by HyperDM screens. */
    const val TIP_THEME_EDITOR_INTRO = "tip_theme_editor_intro"
    const val TIP_THEME_SHARE_LINK = "tip_theme_share_link"
    const val TIP_CUSTOM_INTENT_HELP = "tip_custom_intent_help"

    val builtInTipIds: List<String> = listOf(
        TIP_THEME_EDITOR_INTRO,
        TIP_THEME_SHARE_LINK,
        TIP_CUSTOM_INTENT_HELP,
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)

    fun isDismissed(context: Context, tipId: String): Boolean =
        prefs(context).getBoolean(safeKey(tipId), false)

    fun markDismissed(context: Context, tipId: String) {
        prefs(context).edit().putBoolean(safeKey(tipId), true).apply()
    }

    fun markVisible(context: Context, tipId: String) {
        prefs(context).edit().remove(safeKey(tipId)).apply()
    }

    /** Number of currently hidden (dismissed) messages/tips. */
    fun hiddenCount(context: Context): Int = prefs(context).all.count { it.value == true }

    /** Restores every dismissed message/tip; returns how many were hidden. */
    fun resetAll(context: Context): Int {
        val count = hiddenCount(context)
        prefs(context).edit().clear().apply()
        return count
    }

    private fun safeKey(tipId: String): String = tipId.trim().lowercase(Locale.ROOT).take(80)
}
