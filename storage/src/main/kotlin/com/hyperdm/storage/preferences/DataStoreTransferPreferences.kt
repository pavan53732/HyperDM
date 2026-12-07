package com.hyperdm.storage.preferences

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.hyperdm.downloads.TransferPreferencesModel
import com.hyperdm.downloads.TransferPreferencesProvider
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "hyperdm_prefs")

/** DataStore-backed transfer preferences with a synchronous cached view for the scheduler. */
class DataStoreTransferPreferences(private val context: Context) : TransferPreferencesProvider {

    private val maxConcurrentKey = intPreferencesKey("max_concurrent")
    private val wifiOnlyKey = booleanPreferencesKey("wifi_only")

    @Volatile
    private var cached: TransferPreferencesModel = TransferPreferencesModel()

    val flow = context.dataStore.data.map { prefs ->
        TransferPreferencesModel(
            maxConcurrent = prefs[maxConcurrentKey] ?: 1,
            wifiOnly = prefs[wifiOnlyKey] ?: false,
        )
    }

    override fun current(): TransferPreferencesModel = cached

    suspend fun set(maxConcurrent: Int, wifiOnly: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[maxConcurrentKey] = maxConcurrent
            prefs[wifiOnlyKey] = wifiOnly
        }
        cached = TransferPreferencesModel(maxConcurrent, wifiOnly)
    }
}