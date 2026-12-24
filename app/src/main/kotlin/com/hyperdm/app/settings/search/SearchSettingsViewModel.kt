package com.hyperdm.app.settings.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.browser.search.SearchPreferences
import com.hyperdm.browser.search.SearchPreferencesEditor
import com.hyperdm.browser.search.SearchPreferencesProvider
import com.hyperdm.browser.search.SearchProfile
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SearchSettingsViewModel @Inject constructor(
    provider: SearchPreferencesProvider,
    private val editor: SearchPreferencesEditor,
) : ViewModel() {

    val preferences: StateFlow<SearchPreferences> = provider.changes
        .stateIn(viewModelScope, SharingStarted.Eagerly, provider.current())

    fun setEngine(profile: SearchProfile, engineId: String) {
        viewModelScope.launch { editor.setEngine(profile, engineId) }
    }

    fun setAutoSuggest(profile: SearchProfile, enabled: Boolean) {
        viewModelScope.launch { editor.setAutoSuggest(profile, enabled) }
    }

    fun setIncludeHistory(profile: SearchProfile, enabled: Boolean) {
        viewModelScope.launch { editor.setIncludeHistory(profile, enabled) }
    }

    fun setIncludeBookmarks(profile: SearchProfile, enabled: Boolean) {
        viewModelScope.launch { editor.setIncludeBookmarks(profile, enabled) }
    }
}
