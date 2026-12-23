package com.hyperdm.app.settings.browser

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.browser.chrome.AddressBarPosition
import com.hyperdm.browser.chrome.BrowserPreferences
import com.hyperdm.browser.chrome.BrowserPreferencesEditor
import com.hyperdm.browser.chrome.BrowserPreferencesProvider
import com.hyperdm.browser.chrome.OneHandMode
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class BrowserSettingsViewModel @Inject constructor(
    provider: BrowserPreferencesProvider,
    private val editor: BrowserPreferencesEditor,
) : ViewModel() {

    val preferences: StateFlow<BrowserPreferences> = provider.changes
        .stateIn(viewModelScope, SharingStarted.Eagerly, provider.current())

    fun setAddressBarPosition(position: AddressBarPosition) {
        viewModelScope.launch { editor.setAddressBarPosition(position) }
    }

    fun setOneHandMode(mode: OneHandMode) {
        viewModelScope.launch { editor.setOneHandMode(mode) }
    }

    fun setDesktopModeDefault(enabled: Boolean) {
        viewModelScope.launch { editor.setDesktopModeDefault(enabled) }
    }

    fun setHideMenuStripOnScroll(enabled: Boolean) {
        viewModelScope.launch { editor.setHideMenuStripOnScroll(enabled) }
    }

    fun setSiteDesktopMode(siteKey: String, desktop: Boolean?) {
        viewModelScope.launch { editor.setSiteDesktopMode(siteKey, desktop) }
    }
}
