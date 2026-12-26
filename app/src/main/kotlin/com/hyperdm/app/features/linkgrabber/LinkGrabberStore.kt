package com.hyperdm.app.features.linkgrabber

import android.content.Context

/** Persists Link Grabber scan/save preferences in a private SharedPreferences file. */
class LinkGrabberStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadConfig(): LinkGrabberConfig = LinkGrabberConfig(
        maxDepth = prefs.getInt(KEY_DEPTH, 0).coerceIn(0, LinkGrabberConfig.MAX_DEPTH),
        threadCount = prefs.getInt(KEY_THREADS, 4).coerceIn(1, LinkGrabberConfig.MAX_THREADS),
        includeRulesText = prefs.getString(KEY_INCLUDE, "").orEmpty(),
        skipUrlRulesText = prefs.getString(KEY_SKIP_URL, "").orEmpty(),
        skipIfFileExists = prefs.getBoolean(KEY_SKIP_EXISTS, false),
        extensionRulesText = prefs.getString(KEY_EXT_RULES, "").orEmpty(),
        followWebPages = prefs.getBoolean(KEY_FOLLOW_PAGES, true),
        probeRemoteFiles = prefs.getBoolean(KEY_PROBE_FILES, true),
    )

    fun saveConfig(config: LinkGrabberConfig) {
        prefs.edit()
            .putInt(KEY_DEPTH, config.sanitizedDepth)
            .putInt(KEY_THREADS, config.sanitizedThreadCount)
            .putString(KEY_INCLUDE, config.includeRulesText)
            .putString(KEY_SKIP_URL, config.skipUrlRulesText)
            .putBoolean(KEY_SKIP_EXISTS, config.skipIfFileExists)
            .putString(KEY_EXT_RULES, config.extensionRulesText)
            .putBoolean(KEY_FOLLOW_PAGES, config.followWebPages)
            .putBoolean(KEY_PROBE_FILES, config.probeRemoteFiles)
            .apply()
    }

    fun loadSaveOptions(): GrabberSaveOptions = GrabberSaveOptions(
        openEditor = prefs.getBoolean(KEY_SAVE_EDITOR, false),
        fileNamePrefix = prefs.getString(KEY_PREFIX, "").orEmpty(),
        fileNameSuffix = prefs.getString(KEY_SUFFIX, "").orEmpty(),
        skipExistingFileNames = prefs.getBoolean(KEY_SKIP_DUP, true),
    )

    fun saveOptions(options: GrabberSaveOptions) {
        prefs.edit()
            .putBoolean(KEY_SAVE_EDITOR, options.openEditor)
            .putString(KEY_PREFIX, options.fileNamePrefix)
            .putString(KEY_SUFFIX, options.fileNameSuffix)
            .putBoolean(KEY_SKIP_DUP, options.skipExistingFileNames)
            .apply()
    }

    fun showFullFileName(): Boolean = prefs.getBoolean(KEY_FULL_NAME, true)
    fun setShowFullFileName(value: Boolean) { prefs.edit().putBoolean(KEY_FULL_NAME, value).apply() }

    private companion object {
        const val PREFS_NAME = "wave9_link_grabber"
        const val KEY_DEPTH = "depth"
        const val KEY_THREADS = "threads"
        const val KEY_INCLUDE = "include_rules"
        const val KEY_SKIP_URL = "skip_url_rules"
        const val KEY_SKIP_EXISTS = "skip_if_exists"
        const val KEY_EXT_RULES = "ext_rules"
        const val KEY_FOLLOW_PAGES = "follow_pages"
        const val KEY_PROBE_FILES = "probe_files"
        const val KEY_SAVE_EDITOR = "save_open_editor"
        const val KEY_PREFIX = "save_prefix"
        const val KEY_SUFFIX = "save_suffix"
        const val KEY_SKIP_DUP = "save_skip_existing"
        const val KEY_FULL_NAME = "show_full_filename"
    }
}
