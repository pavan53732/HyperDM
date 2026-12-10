package com.hyperdm.downloads

/** Transfer scheduling preferences owned by `:downloads`. */
data class TransferPreferencesModel(
    val maxConcurrent: Int = 1,
    val wifiOnly: Boolean = false,
    /**
     * Number of byte-range parts a single-file transfer may be split into when the server
     * supports ranges. `1` (the default) keeps the single-stream [DirectTransfer] path.
     */
    val segments: Int = 1,
)

interface TransferPreferencesProvider {
    fun current(): TransferPreferencesModel
}