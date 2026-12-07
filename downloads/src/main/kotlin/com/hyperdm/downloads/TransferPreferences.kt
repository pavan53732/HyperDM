package com.hyperdm.downloads

/** Transfer scheduling preferences owned by `:downloads`. */
data class TransferPreferencesModel(
    val maxConcurrent: Int = 1,
    val wifiOnly: Boolean = false,
)

interface TransferPreferencesProvider {
    fun current(): TransferPreferencesModel
}