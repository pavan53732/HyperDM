package com.hyperdm.storage.preferences

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import com.hyperdm.downloads.TransferPreferencesEditor
import com.hyperdm.downloads.TransferPreferencesModel
import com.hyperdm.downloads.TransferPreferencesProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** DataStore-backed transfer preferences with a synchronous cached view for the scheduler. */
class DataStoreTransferPreferences(private val context: Context) :
    TransferPreferencesProvider, TransferPreferencesEditor {

    private val maxConcurrentKey = intPreferencesKey("max_concurrent")
    private val wifiOnlyKey = booleanPreferencesKey("wifi_only")
    private val segmentsKey = intPreferencesKey("segments")
    private val retryKey = booleanPreferencesKey("retry_on_failure")
    private val proxyKey = booleanPreferencesKey("use_proxy")
    private val hiddenKey = booleanPreferencesKey("hidden_file")
    private val advancedKey = booleanPreferencesKey("advanced_method")
    private val downloadLimitKey = intPreferencesKey("download_limit_kbps")
    private val uploadLimitKey = intPreferencesKey("upload_limit_kbps")

    /** Serializes [load] and [update] so a stale disk read cannot overwrite a fresh write. */
    private val cacheLock = Mutex()

    @Volatile
    private var cached: TransferPreferencesModel = TransferPreferencesModel()

    val flow: Flow<TransferPreferencesModel> = context.dataStore.data.map { prefs ->
        TransferPreferencesModel(
            maxConcurrent = (prefs[maxConcurrentKey] ?: 1).coerceAtLeast(1),
            wifiOnly = prefs[wifiOnlyKey] ?: false,
            segments = (prefs[segmentsKey] ?: 1).coerceIn(
                TransferPreferencesModel.MIN_SEGMENTS,
                TransferPreferencesModel.MAX_SEGMENTS,
            ),
            retryOnFailure = prefs[retryKey] ?: true,
            useProxy = prefs[proxyKey] ?: false,
            hiddenFile = prefs[hiddenKey] ?: false,
            advancedMethod = prefs[advancedKey] ?: false,
            downloadLimitKbps = (prefs[downloadLimitKey] ?: 0).coerceAtLeast(0),
            uploadLimitKbps = (prefs[uploadLimitKey] ?: 0).coerceAtLeast(0),
        )
    }

    override val changes: Flow<TransferPreferencesModel> get() = flow

    override fun current(): TransferPreferencesModel = cached

    /** Updates only the scheduling fields and keeps every add-link option as saved. */
    override suspend fun update(maxConcurrent: Int, wifiOnly: Boolean, segments: Int) {
        save(
            current().copy(
                maxConcurrent = maxConcurrent.coerceAtLeast(1),
                wifiOnly = wifiOnly,
                segments = segments.coerceIn(
                    TransferPreferencesModel.MIN_SEGMENTS,
                    TransferPreferencesModel.MAX_SEGMENTS,
                ),
            ),
        )
    }

    override suspend fun save(model: TransferPreferencesModel) {
        val clamped = model.copy(
            maxConcurrent = model.maxConcurrent.coerceAtLeast(1),
            segments = model.segments.coerceIn(
                TransferPreferencesModel.MIN_SEGMENTS,
                TransferPreferencesModel.MAX_SEGMENTS,
            ),
            downloadLimitKbps = model.downloadLimitKbps.coerceAtLeast(0),
            uploadLimitKbps = model.uploadLimitKbps.coerceAtLeast(0),
        )
        cacheLock.withLock {
            context.dataStore.edit { prefs ->
                prefs[maxConcurrentKey] = clamped.maxConcurrent
                prefs[wifiOnlyKey] = clamped.wifiOnly
                prefs[segmentsKey] = clamped.segments
                prefs[retryKey] = clamped.retryOnFailure
                prefs[proxyKey] = clamped.useProxy
                prefs[hiddenKey] = clamped.hiddenFile
                prefs[advancedKey] = clamped.advancedMethod
                prefs[downloadLimitKey] = clamped.downloadLimitKbps
                prefs[uploadLimitKey] = clamped.uploadLimitKbps
            }
            cached = clamped
        }
    }

    /** Hydrates the synchronous cache from disk. Call once at startup from a background scope. */
    suspend fun load() {
        cacheLock.withLock {
            cached = flow.first()
        }
    }
}
