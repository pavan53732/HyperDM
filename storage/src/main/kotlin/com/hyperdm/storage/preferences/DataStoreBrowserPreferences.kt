package com.hyperdm.storage.preferences

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.hyperdm.browser.chrome.AddressBarPosition
import com.hyperdm.browser.chrome.BrowserPreferences
import com.hyperdm.browser.chrome.BrowserPreferencesEditor
import com.hyperdm.browser.chrome.BrowserPreferencesProvider
import com.hyperdm.browser.chrome.OneHandMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** DataStore-backed browser shell preferences with a synchronous cached view. */
class DataStoreBrowserPreferences(private val context: Context) :
    BrowserPreferencesProvider, BrowserPreferencesEditor {

    private val addressBarKey = stringPreferencesKey("browser_address_bar_position")
    private val oneHandKey = stringPreferencesKey("browser_one_hand_mode")
    private val desktopDefaultKey = booleanPreferencesKey("browser_desktop_mode_default")
    private val hideMenuStripKey = booleanPreferencesKey("browser_hide_menu_strip_on_scroll")
    private val desktopOnSitesKey = stringSetPreferencesKey("browser_site_desktop_on")
    private val desktopOffSitesKey = stringSetPreferencesKey("browser_site_desktop_off")

    /** Serializes [load] and [update] so a stale disk read cannot overwrite a fresh write. */
    private val cacheLock = Mutex()

    @Volatile
    private var cached: BrowserPreferences = BrowserPreferences()

    val flow: Flow<BrowserPreferences> = context.dataStore.data.map(::read)

    override val changes: Flow<BrowserPreferences> get() = flow

    override fun current(): BrowserPreferences = cached

    override suspend fun setAddressBarPosition(position: AddressBarPosition) {
        update { it.copy(addressBarPosition = position) }
    }

    override suspend fun setOneHandMode(mode: OneHandMode) {
        update { it.copy(oneHandMode = mode) }
    }

    override suspend fun setDesktopModeDefault(enabled: Boolean) {
        update { it.copy(desktopModeDefault = enabled) }
    }

    override suspend fun setHideMenuStripOnScroll(enabled: Boolean) {
        update { it.copy(hideMenuStripOnScroll = enabled) }
    }

    override suspend fun setSiteDesktopMode(siteKey: String, desktop: Boolean?) {
        val key = siteKey.trim()
        if (key.isEmpty()) return
        update { prefs ->
            val next = prefs.siteDesktopOverrides.toMutableMap()
            if (desktop == null) next.remove(key) else next[key] = desktop
            prefs.copy(siteDesktopOverrides = next)
        }
    }

    /** Hydrates the synchronous cache from disk. Call once at startup from a background scope. */
    suspend fun load() {
        cacheLock.withLock {
            cached = flow.first()
        }
    }

    private suspend fun update(transform: (BrowserPreferences) -> BrowserPreferences) {
        cacheLock.withLock {
            val latest = runCatching { flow.first() }.getOrElse { cached }
            val updated = transform(latest)
            context.dataStore.edit { prefs ->
                prefs[addressBarKey] = updated.addressBarPosition.name
                prefs[oneHandKey] = updated.oneHandMode.name
                prefs[desktopDefaultKey] = updated.desktopModeDefault
                prefs[hideMenuStripKey] = updated.hideMenuStripOnScroll
                prefs[desktopOnSitesKey] = updated.siteDesktopOverrides
                    .filterValues { it }
                    .keys
                prefs[desktopOffSitesKey] = updated.siteDesktopOverrides
                    .filterValues { !it }
                    .keys
            }
            cached = updated
        }
    }

    private fun read(prefs: androidx.datastore.preferences.core.Preferences): BrowserPreferences {
        val overrides = LinkedHashMap<String, Boolean>()
        prefs[desktopOnSitesKey].orEmpty().forEach { overrides[it] = true }
        prefs[desktopOffSitesKey].orEmpty().forEach { overrides[it] = false }
        return BrowserPreferences(
            addressBarPosition = enumOrDefault(
                prefs[addressBarKey],
                AddressBarPosition.TOP,
            ),
            oneHandMode = enumOrDefault(prefs[oneHandKey], OneHandMode.OFF),
            desktopModeDefault = prefs[desktopDefaultKey] ?: false,
            hideMenuStripOnScroll = prefs[hideMenuStripKey] ?: true,
            siteDesktopOverrides = overrides,
        )
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(raw: String?, default: T): T =
        raw?.let { value -> enumValues<T>().firstOrNull { it.name == value } } ?: default
}
