package com.hyperdm.app.features.homepage

import android.content.Context
import android.widget.Toast
import com.hyperdm.app.R
import com.hyperdm.app.features.linkgrabber.LinkUrlParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** SharedPreferences persistence for homepage shortcuts and simple-homepage setting. */
class HomepageStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadShortcuts(): List<HomepageShortcut> = readShortcuts(prefs.getString(KEY_SHORTCUTS, "[]"))

    fun saveShortcuts(items: List<HomepageShortcut>) {
        val clean = ShortcutListLogic.reorder(
            items.take(ShortcutListLogic.MAX_SHORTCUTS),
            items.take(ShortcutListLogic.MAX_SHORTCUTS).map { it.id },
        )
        prefs.edit().putString(KEY_SHORTCUTS, writeShortcuts(clean)).apply()
        _revision.value = _revision.value + 1
    }

    fun simpleHomepage(): Boolean = prefs.getBoolean(KEY_SIMPLE_HOMEPAGE, false)

    fun setSimpleHomepage(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SIMPLE_HOMEPAGE, enabled).apply()
    }

    private fun readShortcuts(json: String?): List<HomepageShortcut> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(json)
            var clean = emptyList<HomepageShortcut>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id").ifBlank { UUID.randomUUID().toString() }
                val kind = runCatching { ShortcutKind.valueOf(obj.optString("kind")) }
                    .getOrDefault(ShortcutKind.WEBSITE)
                val value = obj.optString("value")
                val title = obj.optString("title")
                val icon = obj.optString("customIconUrl").takeIf { it.isNotBlank() && it != "null" }
                val bookmarkId = obj.optString("bookmarkId").takeIf { it.isNotBlank() && it != "null" }
                clean = ShortcutListLogic.add(clean, HomepageShortcut(id, title, kind, value, icon, bookmarkId))
            }
            clean.take(ShortcutListLogic.MAX_SHORTCUTS)
        }.getOrDefault(emptyList())
    }

    private fun writeShortcuts(items: List<HomepageShortcut>): String {
        val array = JSONArray()
        items.forEach { item ->
            array.put(
                JSONObject()
                    .put("id", item.id)
                    .put("title", item.title)
                    .put("kind", item.kind.name)
                    .put("value", item.value)
                    .put("customIconUrl", item.customIconUrl ?: "")
                    .put("bookmarkId", item.bookmarkId ?: ""),
            )
        }
        return array.toString()
    }

    companion object {
        private const val PREFS_NAME = "wave9_homepage"
        private const val KEY_SHORTCUTS = "shortcuts_json"
        private const val KEY_SIMPLE_HOMEPAGE = "simple_homepage"

        private val _revision = MutableStateFlow(0L)
        val revision: StateFlow<Long> = _revision.asStateFlow()
    }
}

/** Result of "Add to Shortcuts" from the browser overflow menu (2.3.5). */
enum class AddToShortcutResult { ADDED, LIMIT_REACHED, INVALID_URL }

/**
 * Entry points used directly from browser menus without requiring a navigation hop.
 */
object BrowserShortcutActions {

    fun addToShortcuts(context: Context, title: String?, url: String?): AddToShortcutResult {
        val cleanUrl = LinkUrlParser.normalize(url.orEmpty()) ?: return AddToShortcutResult.INVALID_URL
        val store = HomepageStore(context.applicationContext)
        val current = store.loadShortcuts()
        val fallbackTitle = title?.trim()?.takeIf { it.isNotEmpty() }
            ?: runCatching { java.net.URI(cleanUrl).host }.getOrNull()
            ?: cleanUrl
        val candidate = HomepageShortcut(
            id = UUID.randomUUID().toString(),
            title = fallbackTitle.take(120),
            kind = ShortcutKind.WEBSITE,
            value = cleanUrl,
        )
        val next = ShortcutListLogic.add(current, candidate)
        if (next.size == current.size) return AddToShortcutResult.LIMIT_REACHED
        store.saveShortcuts(next)
        return AddToShortcutResult.ADDED
    }

    fun addToShortcutsWithFeedback(context: Context, title: String?, url: String?) {
        val result = addToShortcuts(context, title, url)
        val res = when (result) {
            AddToShortcutResult.ADDED -> R.string.wave9_shortcut_added
            AddToShortcutResult.LIMIT_REACHED -> R.string.wave9_shortcut_limit_reached
            AddToShortcutResult.INVALID_URL -> R.string.wave9_shortcut_invalid_url
        }
        Toast.makeText(context.applicationContext, res, Toast.LENGTH_SHORT).show()
    }
}
