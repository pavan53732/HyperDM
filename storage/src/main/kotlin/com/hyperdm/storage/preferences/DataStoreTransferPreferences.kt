package com.hyperdm.storage.preferences

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import com.hyperdm.downloads.TransferPreferencesModel.Companion.MAX_CONCURRENT
import com.hyperdm.downloads.TransferPreferencesModel.Companion.MIN_CONCURRENT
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
    private val skipWebsiteKey = booleanPreferencesKey("skip_editor_website")
    private val skipImageKey = booleanPreferencesKey("skip_editor_image")
    private val skipCapturedKey = booleanPreferencesKey("skip_editor_captured")
    private val skipSilentKey = booleanPreferencesKey("skip_editor_silent")
    private val lockScreenKey = booleanPreferencesKey("show_on_lock_screen")
    private val perJobActionsKey = booleanPreferencesKey("per_job_actions")
    private val partialMergeKey = booleanPreferencesKey("allow_partial_merge")

    /** Serializes [load] and [update] so a stale disk read cannot overwrite a fresh write. */
    private val cacheLock = Mutex()

    @Volatile
    private var cached: TransferPreferencesModel = TransferPreferencesModel()

    val flow: Flow<TransferPreferencesModel> = context.dataStore.data.map { prefs ->
        TransferPreferencesModel(
            maxConcurrent = (prefs[maxConcurrentKey] ?: 1).coerceIn(MIN_CONCURRENT, MAX_CONCURRENT),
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
            skipEditorWebsite = prefs[skipWebsiteKey] ?: false,
            skipEditorImage = prefs[skipImageKey] ?: false,
            skipEditorCaptured = prefs[skipCapturedKey] ?: false,
            skipEditorSilent = prefs[skipSilentKey] ?: false,
            showOnLockScreen = prefs[lockScreenKey] ?: false,
            perJobActions = prefs[perJobActionsKey] ?: true,
            allowPartialMerge = prefs[partialMergeKey] ?: false,
        )
    }

    override val changes: Flow<TransferPreferencesModel> get() = flow

    override fun current(): TransferPreferencesModel = cached

    /** Updates only the scheduling fields and keeps every add-link option as saved. */
    override suspend fun update(maxConcurrent: Int, wifiOnly: Boolean, segments: Int) {
        save(
            current().copy(
                maxConcurrent = maxConcurrent.coerceIn(MIN_CONCURRENT, MAX_CONCURRENT),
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
            maxConcurrent = model.maxConcurrent.coerceIn(MIN_CONCURRENT, MAX_CONCURRENT),
            segments = model.segments.coerceIn(
                TransferPreferencesModel.MIN_SEGMENTS,
                TransferPreferencesModel.MAX_SEGMENTS,
            ),
            downloadLimitKbps = model.downloadLimitKbps.coerceAtLeast(0),
            uploadLimitKbps = model.uploadLimitKbps.coerceAtLeast(0),
            allowPartialMerge = model.allowPartialMerge,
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
                prefs[skipWebsiteKey] = clamped.skipEditorWebsite
                prefs[skipImageKey] = clamped.skipEditorImage
                prefs[skipCapturedKey] = clamped.skipEditorCaptured
                prefs[skipSilentKey] = clamped.skipEditorSilent
                prefs[lockScreenKey] = clamped.showOnLockScreen
                prefs[perJobActionsKey] = clamped.perJobActions
                prefs[partialMergeKey] = clamped.allowPartialMerge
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
