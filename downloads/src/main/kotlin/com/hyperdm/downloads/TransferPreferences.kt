package com.hyperdm.downloads

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** Transfer scheduling and default download options owned by `:downloads`. */
data class TransferPreferencesModel(
    val maxConcurrent: Int = 1,
    val wifiOnly: Boolean = false,
    /**
     * Number of byte-range parts a single-file transfer may be split into when the server
     * supports ranges. `1` (the default) keeps the single-stream [DirectTransfer] path.
     */
    val segments: Int = 1,
    /** Retry transient failures with bounded backoff. */
    val retryOnFailure: Boolean = true,
    /** Route transfers through the platform proxy configuration. */
    val useProxy: Boolean = false,
    /** Save new downloads as hidden files (leading dot on the file name). */
    val hiddenFile: Boolean = false,
    /** Use the advanced segmented method when the server supports byte ranges. */
    val advancedMethod: Boolean = false,
    /** Download rate limit in KiB/s; `0` means unlimited. */
    val downloadLimitKbps: Int = 0,
    /** Upload rate limit in KiB/s; `0` means unlimited. */
    val uploadLimitKbps: Int = 0,
) {
    companion object {
        const val MIN_SEGMENTS = 1
        const val MAX_SEGMENTS = 32
    }
}

interface TransferPreferencesProvider {
    fun current(): TransferPreferencesModel

    /** Live updates of the saved preferences; sources without one emit their value once. */
    val changes: Flow<TransferPreferencesModel> get() = flowOf(current())
}

/** Writes the user's transfer preferences from the settings and add-link screens. */
interface TransferPreferencesEditor {
    suspend fun update(maxConcurrent: Int, wifiOnly: Boolean, segments: Int)

    /**
     * Persists the full model. The default keeps older test implementations working by
     * delegating to the three-field update.
     */
    suspend fun save(model: TransferPreferencesModel) {
        update(model.maxConcurrent, model.wifiOnly, model.segments)
    }
}

/**
 * Network state consulted before a Wi-Fi-only transfer starts. Implementations live in the
 * Android layer; the default in tests and non-Android hosts always allows transfers.
 */
fun interface NetworkStatus {
    /** True when the active network is not metered (Wi-Fi, Ethernet, ...). */
    fun isUnmetered(): Boolean
}
