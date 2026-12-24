package com.hyperdm.storage.preferences

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.hyperdm.media.detection.DetectionPreferencesEditor
import com.hyperdm.media.detection.DetectionPreferencesProvider
import com.hyperdm.media.detection.DetectionSettings
import com.hyperdm.media.detection.canonicalSkipContentTypes
import com.hyperdm.media.detection.canonicalSkipExtensions
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** DataStore-backed media-detection preferences: sniffer skips and the page-title toggle. */
class DataStoreDetectionPreferences(private val context: Context) :
    DetectionPreferencesProvider, DetectionPreferencesEditor {

    private val cacheLock = Mutex()

    @Volatile
    private var cached: DetectionSettings = DetectionSettings()

    val flow: Flow<DetectionSettings> = context.dataStore.data.map(::read)

    override val changes: Flow<DetectionSettings> get() = flow

    override fun current(): DetectionSettings = cached

    override suspend fun setSkipExtensions(entries: Set<String>) {
        update { it.copy(skipExtensions = entries.canonicalSkipExtensions()) }
    }

    override suspend fun setSkipContentTypes(entries: Set<String>) {
        update { it.copy(skipContentTypes = entries.canonicalSkipContentTypes()) }
    }

    override suspend fun setShowPageTitle(enabled: Boolean) {
        update { it.copy(showPageTitle = enabled) }
    }

    override suspend fun resetToDefaults() {
        cacheLock.withLock {
            context.dataStore.edit { prefs ->
                prefs.remove(skipExtensionsKey)
                prefs.remove(skipContentTypesKey)
                prefs.remove(showPageTitleKey)
            }
            cached = DetectionSettings()
        }
    }

    /** Hydrates the synchronous cache from disk. Call once at startup from a background scope. */
    suspend fun load() {
        cacheLock.withLock {
            cached = flow.first().canonicalized()
        }
    }

    private suspend fun update(transform: (DetectionSettings) -> DetectionSettings) {
        cacheLock.withLock {
            val latest = runCatching { flow.first() }.getOrElse { cached }
            val updated = transform(latest).canonicalized()
            context.dataStore.edit { prefs ->
                write(prefs, updated)
            }
            cached = updated
        }
    }

    private fun read(prefs: Preferences): DetectionSettings = DetectionSettings(
        skipExtensions = prefs[skipExtensionsKey]?.let(::splitStored) ?: DetectionSettings.DEFAULT_SKIP_EXTENSIONS,
        skipContentTypes = prefs[skipContentTypesKey]?.let(::splitStored) ?: DetectionSettings.DEFAULT_SKIP_CONTENT_TYPES,
        showPageTitle = prefs[showPageTitleKey] ?: true,
    ).canonicalized()

    private fun write(prefs: MutablePreferences, settings: DetectionSettings) {
        prefs[skipExtensionsKey] = settings.skipExtensions.sorted().joinToString(",")
        prefs[skipContentTypesKey] = settings.skipContentTypes.sorted().joinToString(",")
        prefs[showPageTitleKey] = settings.showPageTitle
    }

    private fun splitStored(value: String): Set<String> =
        value.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    private companion object {
        val skipExtensionsKey = stringPreferencesKey("detection_skip_extensions")
        val skipContentTypesKey = stringPreferencesKey("detection_skip_content_types")
        val showPageTitleKey = booleanPreferencesKey("detection_show_page_title")
    }
}
