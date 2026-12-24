package com.hyperdm.downloads

import com.hyperdm.downloads.TransferPreferencesModel.Companion.MAX_SEGMENTS
import com.hyperdm.downloads.TransferPreferencesModel.Companion.MIN_SEGMENTS
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** Transfer scheduling and durable defaults owned by `:downloads`. */
data class TransferPreferencesModel(
    val maxConcurrent: Int = 1,
    val wifiOnly: Boolean = false,
    val segments: Int = 1,
    val retryOnFailure: Boolean = true,
    val useProxy: Boolean = false,
    val hiddenFile: Boolean = false,
    val advancedMethod: Boolean = false,
    val downloadLimitKbps: Int = 0,
    val uploadLimitKbps: Int = 0,
    /** Download diagnostics logging (off by default). */
    val diagnosticsEnabled: Boolean = false,
    /** Start website-initiated downloads without showing the editor (2.9.8). */
    val skipEditorWebsite: Boolean = false,
    /** Start "Download image" actions without showing the editor (2.9.8). */
    val skipEditorImage: Boolean = false,
    /** Start captured-list downloads without showing the editor (2.9.8). */
    val skipEditorCaptured: Boolean = false,
    /** Skip-editor mode: no toast and no vibration feedback (2.9.8). */
    val skipEditorSilent: Boolean = false,
    /** Show download notifications on the lock screen (off by default, 2.20.7). */
    val showOnLockScreen: Boolean = false,
    /** Show Pause/Resume/Cancel buttons on per-job notifications (2.20.3). */
    val perJobActions: Boolean = true,
    /** Safe VOD partial merge: >95% complete and no more than 25 missing parts. */
    val allowPartialMerge: Boolean = false,
) {
    companion object {
        const val MIN_SEGMENTS = 1
        const val MAX_SEGMENTS = 32
        /** Minimum simultaneous downloads supported by the engine. */
        const val MIN_CONCURRENT = 1
        /** Maximum simultaneous downloads supported by the engine. */
        const val MAX_CONCURRENT = 10
    }
}

enum class DuplicateConflictAction { ASK, AUTO_RENAME, OVERWRITE }

/** Per-download overrides. Null values inherit the global choice at execution time. */
data class DownloadOptions(
    val parts: Int? = null,
    val downloadLimitKbps: Int? = null,
    val uploadLimitKbps: Int? = null,
    val useProxy: Boolean? = null,
    val retryOnFailure: Boolean? = null,
    val wifiOnly: Boolean? = null,
    val allowPartialMerge: Boolean? = null,
    val forceMerge: Boolean = false,
    val conflictAction: DuplicateConflictAction = DuplicateConflictAction.AUTO_RENAME,
)

data class SubtitleSource(
    val url: String,
    val fileName: String,
    val language: String? = null,
)

data class ResolvedTransferOptions(
    val maxConcurrent: Int,
    val segments: Int,
    val downloadLimitKbps: Int,
    val uploadLimitKbps: Int,
    val useProxy: Boolean,
    val retryOnFailure: Boolean,
    val wifiOnly: Boolean,
    val allowPartialMerge: Boolean,
    val forceMerge: Boolean,
)

object EffectiveTransferOptions {
    fun resolve(global: TransferPreferencesModel, job: DownloadOptions = DownloadOptions()): ResolvedTransferOptions =
        ResolvedTransferOptions(
            maxConcurrent = global.maxConcurrent.coerceIn(
                TransferPreferencesModel.MIN_CONCURRENT,
                TransferPreferencesModel.MAX_CONCURRENT,
            ),
            segments = (job.parts ?: global.segments).coerceIn(MIN_SEGMENTS, MAX_SEGMENTS),
            downloadLimitKbps = (job.downloadLimitKbps ?: global.downloadLimitKbps).coerceAtLeast(0),
            uploadLimitKbps = (job.uploadLimitKbps ?: global.uploadLimitKbps).coerceAtLeast(0),
            useProxy = job.useProxy ?: global.useProxy,
            retryOnFailure = job.retryOnFailure ?: global.retryOnFailure,
            wifiOnly = job.wifiOnly ?: global.wifiOnly,
            allowPartialMerge = job.allowPartialMerge ?: global.allowPartialMerge,
            forceMerge = job.forceMerge,
        )
}

fun TransferPreferencesProvider.effective(job: DownloadJob): ResolvedTransferOptions =
    EffectiveTransferOptions.resolve(current(), job.options)

interface TransferPreferencesProvider {
    fun current(): TransferPreferencesModel
    val changes: Flow<TransferPreferencesModel> get() = flowOf(current())
}

interface TransferPreferencesEditor {
    suspend fun update(maxConcurrent: Int, wifiOnly: Boolean, segments: Int)
    suspend fun save(model: TransferPreferencesModel) {
        update(model.maxConcurrent, model.wifiOnly, model.segments)
    }
}

fun interface NetworkStatus {
    fun isUnmetered(): Boolean
}
