package com.hyperdm.storage.preferences

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.hyperdm.downloads.transport.DomainPartDefaults
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Observable screen contract. This file has no dependency on app navigation or shared settings. */
interface DomainPartPreferences {
    val defaults: Flow<DomainPartDefaults>
    suspend fun setDefault(parts: Int)
    suspend fun saveParts(domain: String, parts: Int)
    suspend fun remove(domain: String)
    suspend fun save(default: DomainPartDefaults)
}

/** DataStore adapter; domain names are values, never DataStore keys, logs, or request properties. */
class DataStoreDomainPartPreferences(
    private val context: Context,
) : DomainPartPreferences {
    private val writeLock = Mutex()
    override val defaults: Flow<DomainPartDefaults> = context.dataStore.data.map(::decode)

    override suspend fun save(default: DomainPartDefaults) = writeLock.withLock { persist(default) }

    override suspend fun setDefault(parts: Int) = update { it.withDefault(parts) }

    override suspend fun saveParts(domain: String, parts: Int) = update { it.withDomain(domain, parts) }

    override suspend fun remove(domain: String) = update { it.withoutDomain(domain) }

    private suspend fun update(change: (DomainPartDefaults) -> DomainPartDefaults) {
        writeLock.withLock { persist(change(defaults.first())) }
    }

    private suspend fun persist(default: DomainPartDefaults) {
        context.dataStore.edit { prefs ->
            prefs.toMutablePreferences().let { mutable ->
                val oldKeys = prefs.asMap().keys.filter { it.name.startsWith(PREFIX) }
                oldKeys.forEach { mutable.remove(it) }
                mutable[DEFAULT_PARTS] = default.defaultParts
                mutable[COUNT] = default.overrides.size
                default.overrides.entries.sortedBy { it.key }.forEachIndexed { index, (domain, parts) ->
                    mutable[stringPreferencesKey("$PREFIX${index}_domain")] = domain
                    mutable[intPreferencesKey("${PREFIX}${index}_parts")] = parts
                }
            }
        }
    }

    private fun decode(prefs: Preferences): DomainPartDefaults {
        val default = (prefs[DEFAULT_PARTS] ?: DomainPartDefaults.DEFAULT_PARTS)
            .takeIf { it in 1..32 } ?: DomainPartDefaults.DEFAULT_PARTS
        val entries = buildMap {
            repeat((prefs[COUNT] ?: 0).coerceIn(0, DomainPartDefaults.MAX_SAVED_DOMAINS)) { index ->
                val domain = prefs[stringPreferencesKey("$PREFIX${index}_domain")]
                val parts = prefs[intPreferencesKey("${PREFIX}${index}_parts")]
                val valid = domain?.let(DomainPartDefaults::parseDomain)
                if (valid != null && valid == domain && parts != null && parts in DomainPartDefaults.MIN_PARTS..DomainPartDefaults.MAX_PARTS) {
                    put(valid, parts)
                }
            }
        }
        return DomainPartDefaults(default, entries)
    }

    companion object {
        private const val PREFIX = "wave5_domain_part_"
        private const val BASE = "wave5_domain_parts"
        private val DEFAULT_PARTS = intPreferencesKey("${BASE}_default")
        private val COUNT = intPreferencesKey("${BASE}_count")
    }
}
