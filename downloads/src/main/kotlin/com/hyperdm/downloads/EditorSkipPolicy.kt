package com.hyperdm.downloads

/** Where a download was started from, for the skip-editor options (2.9.8). */
enum class EditorLaunch {
    /** A link on a web page (website-initiated download). */
    WEBSITE,

    /** The "Download image" action. */
    IMAGE,

    /** A row in the captured-links / detected-media list. */
    CAPTURED_LIST,
}

/**
 * Decides whether a download starts without showing the editor, from the saved preferences.
 * Pure and JVM-testable.
 */
object EditorSkipPolicy {

    fun shouldSkip(prefs: TransferPreferencesModel, launch: EditorLaunch): Boolean = when (launch) {
        EditorLaunch.WEBSITE -> prefs.skipEditorWebsite
        EditorLaunch.IMAGE -> prefs.skipEditorImage
        EditorLaunch.CAPTURED_LIST -> prefs.skipEditorCaptured
    }

    /**
     * True when skip-editor feedback must stay silent: no toast and no vibration (2.9.8).
     * Only applies when the launch is actually skipped.
     */
    fun isSilent(prefs: TransferPreferencesModel, launch: EditorLaunch): Boolean =
        prefs.skipEditorSilent && shouldSkip(prefs, launch)
}
