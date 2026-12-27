package com.hyperdm.storage.cloud

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.hyperdm.downloads.cloud.CloudProvider
import com.hyperdm.storage.preferences.dataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Preferences DataStore implementation of [CloudTokenPersistence] for [CloudTokenStore].
 *
 * Only ciphertext produced by `SecretCipher` is stored, one preference per provider under the key
 * namespace `cloud_token_<provider>` (for example `cloud_token_google_drive`). No token value or
 * plaintext record ever reaches DataStore. Each write or removal is one atomic DataStore edit, and
 * [clearAll] removes only the cloud token keys (unrelated preferences are preserved).
 *
 * The production constructor reuses the app's single `hyperdm_prefs` DataStore; the public
 * [DataStore] constructor lets JVM tests back the same adapter with a Preferences DataStore over a
 * temporary file without an Android context.
 */
class DataStoreCloudTokenPersistence(
    private val dataStore: DataStore<Preferences>,
) : CloudTokenPersistence {

    /** Uses the app's shared `hyperdm_prefs` DataStore. */
    constructor(context: Context) : this(context.dataStore)

    override suspend fun readAll(): Map<CloudProvider, String> =
        toCiphertextMap(dataStore.data.first())

    override suspend fun write(provider: CloudProvider, ciphertext: String) {
        require(ciphertext.isNotEmpty()) { "Cloud token ciphertext must not be empty" }
        dataStore.edit { preferences ->
            preferences[preferenceKey(provider)] = ciphertext
        }
    }

    override suspend fun remove(provider: CloudProvider) {
        dataStore.edit { preferences ->
            preferences.remove(preferenceKey(provider))
        }
    }

    override suspend fun clearAll() {
        dataStore.edit { preferences ->
            CloudProvider.entries.forEach { provider -> preferences.remove(preferenceKey(provider)) }
        }
    }

    override fun observe(): Flow<Map<CloudProvider, String>> =
        dataStore.data.map { preferences -> toCiphertextMap(preferences) }

    private fun toCiphertextMap(preferences: Preferences): Map<CloudProvider, String> {
        val result = LinkedHashMap<CloudProvider, String>(CloudProvider.entries.size)
        for (provider in CloudProvider.entries) {
            preferences[preferenceKey(provider)]?.let { ciphertext -> result[provider] = ciphertext }
        }
        return result
    }

    companion object {
        /** Preference key namespace for a provider's ciphertext: `cloud_token_<provider>`. */
        fun preferenceKey(provider: CloudProvider): Preferences.Key<String> =
            stringPreferencesKey("cloud_token_${provider.name.lowercase()}")
    }
}
