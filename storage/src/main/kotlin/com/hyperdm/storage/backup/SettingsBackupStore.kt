package com.hyperdm.storage.backup

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.hyperdm.storage.preferences.dataStore
import kotlinx.coroutines.flow.first

/**
 * Snapshot/restore of non-sensitive app preferences in DataStore for the SETTINGS backup
 * category. Secret material (API keys, tokens, passwords, credentials) is explicitly excluded
 * from backups. Keys are type-tagged (`b:`, `i:`, `l:`, `f:`, `s:`) so restore preserves types.
 */
class SettingsBackupStore(private val context: Context) {

    suspend fun snapshot(): Map<String, String> {
        val prefs = context.dataStore.data.first()
        val result = LinkedHashMap<String, String>()
        for ((key, value) in prefs.asMap()) {
            if (isSensitiveKey(key.name)) continue
            val encoded = encodeValue(value) ?: continue
            result["datastore:${key.name}"] = encoded
        }
        val wavePrefs = context.getSharedPreferences(WAVE8_PREFS_NAME, Context.MODE_PRIVATE).all
        for ((key, value) in wavePrefs) {
            if (isSensitiveKey(key)) continue
            val encoded = encodeValue(value) ?: continue
            result["wave8:$key"] = encoded
        }
        return result
    }

    /** Restores non-secret settings in place; DataStore flows emit to active collectors immediately. */
    suspend fun restore(snapshot: Map<String, String>): Int {
        val datastoreEntries = snapshot.filterKeys { it.startsWith("datastore:") }
        val waveEntries = snapshot.filterKeys { it.startsWith("wave8:") }

        if (datastoreEntries.isNotEmpty()) {
            context.dataStore.edit { prefs ->
                for ((prefixedKey, encoded) in datastoreEntries) {
                    val name = prefixedKey.removePrefix("datastore:")
                    val decoded = decodeValue(encoded) ?: continue
                    // Preferences.Key equality is by name, so this clears any prior type.
                    prefs.remove(stringPreferencesKey(name))
                    when (decoded) {
                        is Boolean -> prefs[androidx.datastore.preferences.core.booleanPreferencesKey(name)] = decoded
                        is Int -> prefs[androidx.datastore.preferences.core.intPreferencesKey(name)] = decoded
                        is Long -> prefs[androidx.datastore.preferences.core.longPreferencesKey(name)] = decoded
                        is Float -> prefs[androidx.datastore.preferences.core.floatPreferencesKey(name)] = decoded
                        is String -> prefs[stringPreferencesKey(name)] = decoded
                        else -> Unit
                    }
                }
            }
        }

        if (waveEntries.isNotEmpty()) {
            val editor = context.getSharedPreferences(WAVE8_PREFS_NAME, Context.MODE_PRIVATE).edit()
            for ((prefixedKey, encoded) in waveEntries) {
                val key = prefixedKey.removePrefix("wave8:")
                val decoded = decodeValue(encoded) ?: continue
                when (decoded) {
                    is Boolean -> editor.putBoolean(key, decoded)
                    is Int -> editor.putInt(key, decoded)
                    is Long -> editor.putLong(key, decoded)
                    is Float -> editor.putFloat(key, decoded)
                    is String -> editor.putString(key, decoded)
                    else -> Unit
                }
            }
            editor.apply()
        }
        return datastoreEntries.size + waveEntries.size
    }

    private fun encodeValue(value: Any?): String? = when (value) {
        is Boolean -> "b:${if (value) 1 else 0}"
        is Int -> "i:$value"
        is Long -> "l:$value"
        is Float -> "f:$value"
        is String -> "s:$value"
        is Set<*> -> null // string-set preferences are device-specific; skip
        else -> null
    }

    private fun decodeValue(encoded: String): Any? {
        val sep = encoded.indexOf(':')
        if (sep < 0) return null
        val tag = encoded.substring(0, sep)
        val body = encoded.substring(sep + 1)
        return when (tag) {
            "b" -> body == "1"
            "i" -> body.toIntOrNull()
            "l" -> body.toLongOrNull()
            "f" -> body.toFloatOrNull()
            "s" -> body
            else -> null
        }
    }

    private fun isSensitiveKey(name: String): Boolean {
        val lower = name.lowercase()
        return SENSITIVE_TOKENS.any { lower.contains(it) }
    }

    companion object {
        const val WAVE8_PREFS_NAME = "wave8_prefs"
        private val SENSITIVE_TOKENS = listOf("password", "token", "secret", "apikey", "api_key", "credential")
    }
}
