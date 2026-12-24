package com.hyperdm.storage.preferences

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.hyperdm.browser.search.SearchEngineCatalog
import com.hyperdm.browser.search.SearchPreferences
import com.hyperdm.browser.search.SearchPreferencesEditor
import com.hyperdm.browser.search.SearchPreferencesProvider
import com.hyperdm.browser.search.SearchProfile
import com.hyperdm.browser.search.SearchProfileSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** DataStore-backed search engine and suggestion settings for normal and incognito browsing. */
class DataStoreSearchPreferences(private val context: Context) :
    SearchPreferencesProvider, SearchPreferencesEditor {

    private val cacheLock = Mutex()

    @Volatile
    private var cached: SearchPreferences = SearchPreferences()

    val flow: Flow<SearchPreferences> = context.dataStore.data.map(::read)

    override val changes: Flow<SearchPreferences> get() = flow

    override fun current(): SearchPreferences = cached

    override suspend fun setEngine(profile: SearchProfile, engineId: String) {
        val canonical = SearchEngineCatalog.canonicalId(engineId)
        updateProfile(profile) { it.copy(engineId = canonical) }
    }

    override suspend fun setAutoSuggest(profile: SearchProfile, enabled: Boolean) {
        updateProfile(profile) { it.copy(autoSuggest = enabled) }
    }

    override suspend fun setIncludeHistory(profile: SearchProfile, enabled: Boolean) {
        updateProfile(profile) { it.copy(includeHistory = enabled) }
    }

    override suspend fun setIncludeBookmarks(profile: SearchProfile, enabled: Boolean) {
        updateProfile(profile) { it.copy(includeBookmarks = enabled) }
    }

    /** Hydrates the synchronous cache from disk. Call once at startup from a background scope. */
    suspend fun load() {
        cacheLock.withLock {
            cached = flow.first().canonicalized()
        }
    }

    private suspend fun updateProfile(
        profile: SearchProfile,
        transform: (SearchProfileSettings) -> SearchProfileSettings,
    ) {
        cacheLock.withLock {
            val latest = runCatching { flow.first() }.getOrElse { cached }
            val updated = transform(latest.forProfile(profile)).canonicalized()
            val next = when (profile) {
                SearchProfile.NORMAL -> latest.copy(normal = updated)
                SearchProfile.INCOGNITO -> latest.copy(incognito = updated)
            }.canonicalized()
            context.dataStore.edit { prefs ->
                writeProfile(prefs, profile, updated)
            }
            cached = next
        }
    }

    private fun read(prefs: Preferences): SearchPreferences = SearchPreferences(
        normal = readProfile(prefs, SearchProfile.NORMAL, DEFAULT_NORMAL),
        incognito = readProfile(prefs, SearchProfile.INCOGNITO, DEFAULT_INCOGNITO),
    ).canonicalized()

    private fun readProfile(
        prefs: Preferences,
        profile: SearchProfile,
        defaults: SearchProfileSettings,
    ): SearchProfileSettings = SearchProfileSettings(
        engineId = SearchEngineCatalog.canonicalId(
            prefs[engineKey(profile)] ?: defaults.engineId,
        ),
        autoSuggest = prefs[autoSuggestKey(profile)] ?: defaults.autoSuggest,
        includeHistory = prefs[historyKey(profile)] ?: defaults.includeHistory,
        includeBookmarks = prefs[bookmarksKey(profile)] ?: defaults.includeBookmarks,
    )

    private fun writeProfile(
        prefs: MutablePreferences,
        profile: SearchProfile,
        settings: SearchProfileSettings,
    ) {
        prefs[engineKey(profile)] = settings.engineId
        prefs[autoSuggestKey(profile)] = settings.autoSuggest
        prefs[historyKey(profile)] = settings.includeHistory
        prefs[bookmarksKey(profile)] = settings.includeBookmarks
    }

    private fun engineKey(profile: SearchProfile) =
        stringPreferencesKey("search_engine_${profile.key()}")

    private fun autoSuggestKey(profile: SearchProfile) =
        booleanPreferencesKey("search_autosuggest_${profile.key()}")

    private fun historyKey(profile: SearchProfile) =
        booleanPreferencesKey("search_history_${profile.key()}")

    private fun bookmarksKey(profile: SearchProfile) =
        booleanPreferencesKey("search_bookmarks_${profile.key()}")

    private fun SearchProfile.key(): String = when (this) {
        SearchProfile.NORMAL -> "normal"
        SearchProfile.INCOGNITO -> "incognito"
    }

    private companion object {
        val DEFAULT_NORMAL = SearchProfileSettings()
        val DEFAULT_INCOGNITO = SearchPreferences().incognito
    }
}
