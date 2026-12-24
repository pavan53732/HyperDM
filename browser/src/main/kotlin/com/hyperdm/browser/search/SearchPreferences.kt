package com.hyperdm.browser.search

import kotlinx.coroutines.flow.Flow

enum class SearchProfile { NORMAL, INCOGNITO }

/**
 * Search engine and suggestion-source settings for one browsing profile. Normal and incognito
 * keep separate values so private tabs can opt out of remote suggestions or local history
 * without changing normal browsing.
 */
data class SearchProfileSettings(
    val engineId: String = SearchEngineCatalog.DEFAULT_ENGINE_ID,
    val autoSuggest: Boolean = true,
    val includeHistory: Boolean = true,
    val includeBookmarks: Boolean = true,
) {
    fun canonicalized(): SearchProfileSettings =
        copy(engineId = SearchEngineCatalog.canonicalId(engineId))
}

data class SearchPreferences(
    val normal: SearchProfileSettings = SearchProfileSettings(),
    val incognito: SearchProfileSettings = SearchProfileSettings(
        autoSuggest = false,
        includeHistory = false,
        includeBookmarks = true,
    ),
) {
    fun forProfile(profile: SearchProfile): SearchProfileSettings =
        if (profile == SearchProfile.INCOGNITO) incognito else normal

    fun canonicalized(): SearchPreferences = copy(
        normal = normal.canonicalized(),
        incognito = incognito.canonicalized(),
    )
}

/** Read side of browser search preferences; backed by DataStore in `:storage`. */
interface SearchPreferencesProvider {
    val changes: Flow<SearchPreferences>
    fun current(): SearchPreferences
}

/** Write side of browser search preferences. */
interface SearchPreferencesEditor {
    suspend fun setEngine(profile: SearchProfile, engineId: String)
    suspend fun setAutoSuggest(profile: SearchProfile, enabled: Boolean)
    suspend fun setIncludeHistory(profile: SearchProfile, enabled: Boolean)
    suspend fun setIncludeBookmarks(profile: SearchProfile, enabled: Boolean)
}
