package com.hyperdm.app.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** A user-created start page shortcut; only a display label and a URL are persisted. */
data class StartShortcut(val label: String, val url: String)

/**
 * Persists the start page shortcut grid in a private [android.content.SharedPreferences] file as
 * a JSON array.
 *
 * Only the label and URL are stored: no timestamps, no usage counts, no favicons. Reads are
 * defensive — a corrupt or partially written array falls back to the caller's defaults instead of
 * throwing, so a bad write can never leave the start page empty. A saved empty array is honoured
 * as "the user deleted every tile" and does not resurrect the defaults.
 */
class StartPageShortcutsStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Stored shortcuts, or [defaults] when nothing has been saved yet or the data is unreadable. */
    fun load(defaults: List<StartShortcut>): List<StartShortcut> {
        val raw = prefs.getString(KEY_SHORTCUTS, null) ?: return defaults
        return runCatching { parse(raw) }.getOrElse { defaults }
    }

    /** Replaces the stored list; an empty list clears the grid rather than restoring defaults. */
    fun save(shortcuts: List<StartShortcut>) {
        val array = JSONArray()
        shortcuts.forEach { shortcut ->
            array.put(
                JSONObject()
                    .put(FIELD_LABEL, shortcut.label)
                    .put(FIELD_URL, shortcut.url),
            )
        }
        prefs.edit().putString(KEY_SHORTCUTS, array.toString()).apply()
    }

    private fun parse(raw: String): List<StartShortcut> {
        val array = JSONArray(raw)
        val result = ArrayList<StartShortcut>(array.length())
        for (index in 0 until array.length()) {
            val entry = array.optJSONObject(index) ?: continue
            val label = entry.optString(FIELD_LABEL).trim()
            val url = entry.optString(FIELD_URL).trim()
            if (label.isNotEmpty() && url.isNotEmpty()) {
                result += StartShortcut(label, url)
            }
        }
        return result
    }

    private companion object {
        const val PREFS_NAME = "hyperdm_start_shortcuts"
        const val KEY_SHORTCUTS = "shortcuts"
        const val FIELD_LABEL = "label"
        const val FIELD_URL = "url"
    }
}
