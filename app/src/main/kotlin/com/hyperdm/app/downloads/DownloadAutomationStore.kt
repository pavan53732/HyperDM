package com.hyperdm.app.downloads

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Post-completion automation settings (2.19.5, 2.19.6). */
data class DownloadAutomationSettings(
    /** Move completed files to [moveTreeUri] when it is set. */
    val moveEnabled: Boolean = false,
    /** SAF tree URI of the automation folder, or null. */
    val moveTreeUri: String? = null,
    /** Prefix added to the file name after completion; blank keeps the name. */
    val renamePrefix: String = "",
    /** Custom extension mapping; blank keeps the extension. */
    val extension: String = "",
    /** Remove the finished download from the list after automation. */
    val removeLink: Boolean = false,
) {
    /** True when the global automation does anything after completion. */
    val active: Boolean
        get() = moveEnabled || renamePrefix.isNotBlank() || extension.isNotBlank()
}

/**
 * Persists the global post-completion automation and the per-download "move after completion"
 * choice from the download editor. Backed by SharedPreferences so the queue's completion hook
 * reads it synchronously.
 */
@Singleton
class DownloadAutomationStore @Inject constructor(@ApplicationContext context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<DownloadAutomationSettings> = _settings.asStateFlow()

    private fun read() = DownloadAutomationSettings(
        moveEnabled = prefs.getBoolean(KEY_MOVE_ENABLED, false),
        moveTreeUri = prefs.getString(KEY_TREE_URI, null),
        renamePrefix = prefs.getString(KEY_RENAME_PREFIX, "").orEmpty(),
        extension = prefs.getString(KEY_EXTENSION, "").orEmpty(),
        removeLink = prefs.getBoolean(KEY_REMOVE_LINK, false),
    )

    private fun write(next: DownloadAutomationSettings) {
        prefs.edit()
            .putBoolean(KEY_MOVE_ENABLED, next.moveEnabled)
            .putString(KEY_TREE_URI, next.moveTreeUri)
            .putString(KEY_RENAME_PREFIX, next.renamePrefix)
            .putString(KEY_EXTENSION, next.extension)
            .putBoolean(KEY_REMOVE_LINK, next.removeLink)
            .apply()
        _settings.value = next
    }

    fun update(transform: (DownloadAutomationSettings) -> DownloadAutomationSettings) {
        write(transform(_settings.value))
    }

    /** Marks one job id to move after completion (per-download editor chip, 2.19.6). */
    fun markJobForMove(jobId: String) {
        val ids = prefs.getStringSet(KEY_JOB_IDS, emptySet()).orEmpty() + jobId
        prefs.edit().putStringSet(KEY_JOB_IDS, ids.toSet()).apply()
    }

    /** True and clears the flag when [jobId] was marked in the editor. */
    fun consumeJobForMove(jobId: String): Boolean {
        val ids = prefs.getStringSet(KEY_JOB_IDS, emptySet()).orEmpty()
        if (jobId !in ids) return false
        prefs.edit().putStringSet(KEY_JOB_IDS, (ids - jobId).toSet()).apply()
        return true
    }

    private companion object {
        const val PREFS_NAME = "download_automation"
        const val KEY_MOVE_ENABLED = "move_enabled"
        const val KEY_TREE_URI = "move_tree_uri"
        const val KEY_RENAME_PREFIX = "rename_prefix"
        const val KEY_EXTENSION = "extension"
        const val KEY_REMOVE_LINK = "remove_link"
        const val KEY_JOB_IDS = "job_move_ids"
    }
}
