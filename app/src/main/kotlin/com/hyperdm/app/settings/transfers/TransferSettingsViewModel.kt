package com.hyperdm.app.settings.transfers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
import javax.inject.Inject

/** State adapter for the transfer settings screen over the shared preference store. */
@HiltViewModel
class TransferSettingsViewModel @Inject constructor(
    private val preferences: TransferPreferencesProvider,
    private val editor: TransferPreferencesEditor,
    private val queue: DownloadQueue,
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

    private fun save(
        wifiOnly: Boolean? = null,
        maxConcurrent: Int? = null,
        segments: Int? = null,
    ) {
        // Merge into the latest saved values so changing one control never overwrites another
        // with a pre-hydration default.
        val base = preferences.current()
        val next = base.copy(
            wifiOnly = wifiOnly ?: base.wifiOnly,
            maxConcurrent = (maxConcurrent ?: base.maxConcurrent)
                .coerceIn(MIN_CONCURRENT, MAX_CONCURRENT),
            segments = (segments ?: base.segments).coerceIn(MIN_SEGMENTS, MAX_SEGMENTS),
            // Keep the extended add-link options intact when a scheduling field changes.
            retryOnFailure = base.retryOnFailure,
            useProxy = base.useProxy,
            hiddenFile = base.hiddenFile,
            advancedMethod = base.advancedMethod,
            downloadLimitKbps = base.downloadLimitKbps,
            uploadLimitKbps = base.uploadLimitKbps,
        )
        _ui.value = next
        viewModelScope.launch {
            try {
                editor.update(next.maxConcurrent, next.wifiOnly, next.segments)
                // Applying at once: parked Wi-Fi-only jobs start if the choice now allows them,
                // and the concurrency gate reads the new limit on its next acquisition.
                queue.reloadPreferences()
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
