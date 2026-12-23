package com.hyperdm.app.settings.transfers

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.app.downloads.NotificationChannels
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.TransferPreferencesEditor
import com.hyperdm.downloads.TransferPreferencesModel
import com.hyperdm.downloads.TransferPreferencesProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** State adapter for the transfer settings screen over the shared preference store. */
@HiltViewModel
class TransferSettingsViewModel @Inject constructor(
    private val preferences: TransferPreferencesProvider,
    private val editor: TransferPreferencesEditor,
    private val queue: DownloadQueue,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    private val _ui = MutableStateFlow(preferences.current())
    val ui: StateFlow<TransferPreferencesModel> = _ui.asStateFlow()

    init {
        // Follow the persisted value: startup hydration and any other writer update the screen.
        viewModelScope.launch {
            preferences.changes.collect { _ui.value = it }
        }
    }

    fun setWifiOnly(enabled: Boolean) = save(wifiOnly = enabled)

    fun setMaxConcurrent(value: Int) = save(maxConcurrent = value)

    // Relative steps read the current state, so a fast double tap is not lost to a stale value.
    fun increaseConcurrency() = save(maxConcurrent = _ui.value.maxConcurrent + 1)

    fun decreaseConcurrency() = save(maxConcurrent = _ui.value.maxConcurrent - 1)

    fun setSegments(value: Int) = save(segments = value)

    fun increaseSegments() = save(segments = _ui.value.segments + 1)

    fun decreaseSegments() = save(segments = _ui.value.segments - 1)

    // Skip-editor options (2.9.8) and notification options (2.20.3, 2.20.7).
    fun setSkipEditorWebsite(enabled: Boolean) = update { it.copy(skipEditorWebsite = enabled) }

    fun setSkipEditorImage(enabled: Boolean) = update { it.copy(skipEditorImage = enabled) }

    fun setSkipEditorCaptured(enabled: Boolean) = update { it.copy(skipEditorCaptured = enabled) }

    fun setSkipEditorSilent(enabled: Boolean) = update { it.copy(skipEditorSilent = enabled) }

    fun setShowOnLockScreen(enabled: Boolean) = update { it.copy(showOnLockScreen = enabled) }

    fun setPerJobActions(enabled: Boolean) = update { it.copy(perJobActions = enabled) }

    private fun save(
        wifiOnly: Boolean? = null,
        maxConcurrent: Int? = null,
        segments: Int? = null,
    ) = update { base ->
        base.copy(
            wifiOnly = wifiOnly ?: base.wifiOnly,
            maxConcurrent = (maxConcurrent ?: base.maxConcurrent)
                .coerceIn(MIN_CONCURRENT, MAX_CONCURRENT),
            segments = (segments ?: base.segments).coerceIn(MIN_SEGMENTS, MAX_SEGMENTS),
        )
    }

    private fun update(transform: (TransferPreferencesModel) -> TransferPreferencesModel) {
        // Merge into the latest saved values so changing one control never overwrites another
        // with a pre-hydration default.
        val next = transform(preferences.current())
        _ui.value = next
        viewModelScope.launch {
            try {
                editor.save(next)
                // Applying at once: parked Wi-Fi-only jobs start if the choice now allows them,
                // and the concurrency gate reads the new limit on its next acquisition.
                queue.reloadPreferences()
                NotificationChannels.syncLockScreenVisibility(context, next.showOnLockScreen)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The write failed, so show what is actually saved instead of a lie.
                _ui.value = preferences.current()
            }
        }
    }

    companion object {
        const val MIN_CONCURRENT = 1
        const val MAX_CONCURRENT = 5
        const val MIN_SEGMENTS = TransferPreferencesModel.MIN_SEGMENTS
        const val MAX_SEGMENTS = TransferPreferencesModel.MAX_SEGMENTS
    }
}
