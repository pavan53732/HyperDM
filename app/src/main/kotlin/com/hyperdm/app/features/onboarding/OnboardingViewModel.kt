package com.hyperdm.app.features.onboarding

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.app.features.downloads.DownloadDestinationStore
import com.hyperdm.app.features.search.SearchPreferencesEditor
import com.hyperdm.app.features.search.SearchPreferencesProvider
import com.hyperdm.app.features.search.SearchProfile
import com.hyperdm.app.features.settings.ThemeMode
import com.hyperdm.app.settings.site.FilterManagementController
import com.hyperdm.app.ui.theme.ThemeSettingsStoreImpl
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val onboardingStore: OnboardingStore,
    private val destinationStore: DownloadDestinationStore,
    private val searchPreferencesProvider: SearchPreferencesProvider,
    private val searchPreferencesEditor: SearchPreferencesEditor,
    private val themeSettingsStore: ThemeSettingsStoreImpl,
    private val filterController: FilterManagementController,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    private val _state = MutableStateFlow(
        OnboardingUiState(
            destinationTreeUri = destinationStore.current(),
            themeMode = themeSettingsStore.current().mode,
            searchEngineId = searchPreferencesProvider.current().normal.engineId,
            strictProtection = onboardingStore.isStrictProtection(),
            isCompleted = onboardingStore.isCompleted(),
        ),
    )

    val state: StateFlow<OnboardingUiState> = _state.asStateFlow()

    fun nextStep() {
        _state.update { current ->
            val next = OnboardingStep.values().getOrNull(current.step.ordinal + 1) ?: current.step
            current.copy(step = next)
        }
    }

    fun previousStep() {
        _state.update { current ->
            val previous = OnboardingStep.values().getOrNull(current.step.ordinal - 1) ?: current.step
            current.copy(step = previous)
        }
    }

    fun selectCustomFolder(uri: String?) {
        destinationStore.setTreeUri(uri)
        _state.update { it.copy(destinationTreeUri = uri) }
    }

    fun onNotificationPermissionResult(granted: Boolean) {
        _state.update { it.copy(notificationGranted = granted) }
    }

    fun onBatteryStatusChanged(unrestricted: Boolean) {
        _state.update { it.copy(batteryUnrestricted = unrestricted) }
    }

    fun selectThemeMode(mode: ThemeMode) {
        themeSettingsStore.setMode(mode)
        _state.update { it.copy(themeMode = mode) }
    }

    fun selectSearchEngine(engineId: String) {
        _state.update { it.copy(searchEngineId = engineId) }
        viewModelScope.launch {
            try {
                searchPreferencesEditor.setEngine(SearchProfile.NORMAL, engineId)
            } catch (e: CancellationException) {
                throw e
            }
        }
    }

    fun setStrictProtection(strict: Boolean) {
        onboardingStore.setStrictProtection(strict)
        _state.update { it.copy(strictProtection = strict) }
    }

    fun completeOnboarding() {
        if (_state.value.strictProtection) {
            filterController.setAdblockEnabled(true)
        }
        finish()
    }

    fun skipOnboarding() = finish()

    private fun finish() {
        onboardingStore.markCompleted()
        _state.update { it.copy(isCompleted = true) }
    }
}
