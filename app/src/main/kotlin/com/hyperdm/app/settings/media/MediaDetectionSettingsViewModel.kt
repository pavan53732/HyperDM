package com.hyperdm.app.settings.media

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.media.detection.DetectionPreferencesEditor
import com.hyperdm.media.detection.DetectionPreferencesProvider
import com.hyperdm.media.detection.DetectionSettings
import com.hyperdm.media.detection.parseSkipContentTypes
import com.hyperdm.media.detection.parseSkipExtensions
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class MediaDetectionSettingsViewModel @Inject constructor(
    provider: DetectionPreferencesProvider,
    private val editor: DetectionPreferencesEditor,
) : ViewModel() {

    val settings: StateFlow<DetectionSettings> = provider.changes
        .stateIn(viewModelScope, SharingStarted.Eagerly, provider.current())

    fun setShowPageTitle(enabled: Boolean) {
        viewModelScope.launch { editor.setShowPageTitle(enabled) }
    }

    fun saveSkipLists(extensionsInput: String, contentTypesInput: String) {
        viewModelScope.launch {
            editor.setSkipExtensions(parseSkipExtensions(extensionsInput))
            editor.setSkipContentTypes(parseSkipContentTypes(contentTypesInput))
        }
    }

    fun resetToDefaults() {
        viewModelScope.launch { editor.resetToDefaults() }
    }
}
