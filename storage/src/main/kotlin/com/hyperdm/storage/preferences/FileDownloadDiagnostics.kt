package com.hyperdm.storage.preferences

import android.content.Context
import com.hyperdm.downloads.DiagnosticRedactor
import com.hyperdm.downloads.DownloadDiagnostics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** Opt-in local diagnostics. Disabled state records nothing and clears the previous local log. */
class FileDownloadDiagnostics(context: Context) : DownloadDiagnostics {
    private val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val file = File(context.filesDir, "download-diagnostics.log")
    private val lock = Any()
    private val _enabled = MutableStateFlow(preferences.getBoolean(KEY, false))
    override val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    init {
        if (!_enabled.value) file.delete()
    }

    override fun setEnabled(enabled: Boolean) {
        synchronized(lock) {
            preferences.edit().putBoolean(KEY, enabled).apply()
            _enabled.value = enabled
            if (enabled) {
                file.parentFile?.mkdirs()
                if (!file.exists()) file.createNewFile()
            } else {
                file.delete()
            }
        }
    }

    override fun record(category: String, message: String): Unit = synchronized(lock) {
        if (!_enabled.value) return@synchronized
        val safeCategory = category.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(32)
        val line = "${System.currentTimeMillis()} [${safeCategory.ifEmpty { "download" }}] " +
            DiagnosticRedactor.sanitize(message)
        file.appendText(line + "\n")
        if (file.length() > MAX_BYTES) {
            file.writeText(file.readLines().takeLast(MAX_LINES).joinToString("\n", postfix = "\n"))
        }
    }

    override fun shareText(): String = synchronized(lock) {
        if (!_enabled.value || !file.isFile) "" else DiagnosticRedactor.sanitize(file.readText())
    }

    private companion object {
        const val PREFS = "download_diagnostics"
        const val KEY = "enabled"
        const val MAX_BYTES = 512 * 1024
        const val MAX_LINES = 500
    }
}
