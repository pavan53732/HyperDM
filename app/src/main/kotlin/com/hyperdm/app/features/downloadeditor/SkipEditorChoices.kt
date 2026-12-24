package com.hyperdm.app.features.downloadeditor

import android.content.Context

enum class DownloadEditorOrigin { MANUAL, BROWSER, IMAGE, CAPTURED }

data class EditorSkipChoices(val skippedOrigins: Set<DownloadEditorOrigin> = emptySet()) {
    fun shouldOpen(origin: DownloadEditorOrigin): Boolean =
        origin == DownloadEditorOrigin.MANUAL || origin !in skippedOrigins
}

/** Explicit shortcuts, default-off per origin. Link editor is never skipped by default. */
class EditorSkipChoicesStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        "download_editor_choices", Context.MODE_PRIVATE,
    )
    private val manualNext = mutableSetOf<DownloadEditorOrigin>()

    fun current() = EditorSkipChoices(
        DownloadEditorOrigin.entries.filterTo(mutableSetOf()) { prefs.getBoolean(it.name, false) },
    )

    fun set(origin: DownloadEditorOrigin, skip: Boolean) {
        if (origin != DownloadEditorOrigin.MANUAL) prefs.edit().putBoolean(origin.name, skip).apply()
    }

    fun setManualNext(origin: DownloadEditorOrigin) { manualNext += origin }

    fun shouldOpen(origin: DownloadEditorOrigin): Boolean =
        current().shouldOpen(origin) || manualNext.remove(origin)
}
