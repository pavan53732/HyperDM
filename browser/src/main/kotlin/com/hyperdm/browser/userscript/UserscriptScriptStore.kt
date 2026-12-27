package com.hyperdm.browser.userscript

import com.hyperdm.core.userscript.UserscriptLimits
import com.hyperdm.core.userscript.UserscriptManifest
import com.hyperdm.core.userscript.UserscriptRunAt

/**
 * Page-load phase at which the injector may run a userscript.
 *
 * The phases are ordered (`document-start` < `document-body` < `document-end` < `document-idle`)
 * so a session can advance monotonically and a late resume can tell whether a script's
 * configured phase has already been reached in the current document.
 */
enum class UserscriptDocumentPhase(val wireName: String, val order: Int) {
    DOCUMENT_START("document-start", 0),
    DOCUMENT_BODY("document-body", 1),
    DOCUMENT_END("document-end", 2),
    DOCUMENT_IDLE("document-idle", 3),
    ;

    companion object {
        /** Maps a parsed W14-01 `@run-at` value to its injection phase. */
        fun fromRunAt(runAt: UserscriptRunAt): UserscriptDocumentPhase = when (runAt) {
            UserscriptRunAt.DOCUMENT_START -> DOCUMENT_START
            UserscriptRunAt.DOCUMENT_BODY -> DOCUMENT_BODY
            UserscriptRunAt.DOCUMENT_END -> DOCUMENT_END
            UserscriptRunAt.DOCUMENT_IDLE -> DOCUMENT_IDLE
        }

        /** Parses the wire spelling of a phase, or `null` when unknown. */
        fun fromWireName(raw: String?): UserscriptDocumentPhase? {
            val value = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wireName == value }
        }
    }
}

/**
 * Hard runtime bounds. Everything that crosses the WebExtension bridge or is stored in memory
 * by [UserscriptEngine] is capped here so a hostile script cannot exhaust the browser process.
 */
object UserscriptRuntimeLimits {
    /** Maximum number of simultaneously installed scripts in one runtime. */
    const val MAX_SCRIPTS: Int = 256

    /** Maximum script source size, aligned with [UserscriptLimits.MAX_SCRIPT_BYTES]. */
    const val MAX_SCRIPT_BYTES: Long = UserscriptLimits.MAX_SCRIPT_BYTES

    /** Maximum number of `@require` source bodies kept by the runtime. */
    const val MAX_REQUIRE_SOURCES: Int = UserscriptLimits.MAX_REQUIRES

    /** Maximum length of one downloaded `@require` body, in UTF-16 code units. */
    const val MAX_REQUIRE_SOURCE_CHARS: Int = 1024 * 1024

    /** Maximum number of `@resource` names a script may declare. */
    const val MAX_RESOURCES: Int = UserscriptLimits.MAX_RESOURCES

    /** Maximum length of one `@resource` body, in UTF-16 code units. */
    const val MAX_RESOURCE_CHARS: Int = 512 * 1024

    /** Maximum length of a `GM_addStyle` CSS string accepted for one call. */
    const val MAX_STYLE_CHARS: Int = 256 * 1024

    /** Maximum length of one `GM_log` message (before log-buffer redaction/truncation). */
    const val MAX_LOG_MESSAGE_CHARS: Int = 4096

    /** Maximum length of a registered menu command caption. */
    const val MAX_MENU_CAPTION_CHARS: Int = 128

    /** Maximum length of the optional menu access key (a single character). */
    const val MAX_MENU_ACCESS_KEY_CHARS: Int = 1

    /** Maximum number of menu commands one script may register at a time. */
    const val MAX_MENU_COMMANDS_PER_SCRIPT: Int = 32

    /** Maximum length of a page URL passed to the matcher/session. */
    const val MAX_PAGE_URL_CHARS: Int = 8192

    /** Maximum length of a `@require`/`@resource`/target URL, aligned with [UserscriptLimits.MAX_URL_LENGTH]. */
    const val MAX_URL_CHARS: Int = UserscriptLimits.MAX_URL_LENGTH

    /** Valid script, tab, frame and call id shape. */
    val SCRIPT_ID_REGEX: Regex = Regex("^[A-Za-z0-9._-]{1,64}$")

    /** Valid `@resource` name shape (same alphabet as the W14-01 parser accepts). */
    val RESOURCE_NAME_REGEX: Regex = Regex("^[A-Za-z0-9_.-]{1,128}$")

    /** True when [value] is a well-formed runtime id. */
    fun isValidId(value: String?): Boolean = value != null && SCRIPT_ID_REGEX.matches(value)
}

/**
 * An installed userscript held in memory by [UserscriptScriptStore].
 *
 * [source] is the full script source including its metadata header. [order] is the monotonic
 * install order used for deterministic injection planning. [paused] suspends the add-on
 * without discarding its stored values, logs or menu commands.
 */
data class UserscriptScriptRecord(
    val scriptId: String,
    val source: String,
    val manifest: UserscriptManifest,
    val order: Int,
    val paused: Boolean = false,
)

/** Safe, source-free view of an installed script for UI and logging. */
data class UserscriptScriptSummary(
    val scriptId: String,
    val order: Int,
    val name: String,
    val namespace: String?,
    val version: String?,
    val runAt: UserscriptRunAt,
    val paused: Boolean,
    val allowedApiNames: List<String>,
)

/** Why an install or update request was rejected. */
enum class UserscriptInstallError {
    INVALID_SCRIPT_ID,
    EMPTY_SOURCE,
    SCRIPT_TOO_LARGE,
    DUPLICATE_SCRIPT_ID,
    UNKNOWN_SCRIPT,
    TOO_MANY_SCRIPTS,
}

/** Outcome of [UserscriptScriptStore.install] / [UserscriptScriptStore.update]. */
sealed interface UserscriptInstallResult {
    val installed: Boolean

    data class Success(val summary: UserscriptScriptSummary) : UserscriptInstallResult {
        override val installed: Boolean get() = true
    }

    data class Rejected(val error: UserscriptInstallError) : UserscriptInstallResult {
        override val installed: Boolean get() = false
    }
}

/**
 * In-memory typed store of installed userscripts.
 *
 * The store owns installation order, the pause flag and source/size validation. It performs no
 * matching, gating, injection or logging; [UserscriptEngine] layers those on top. Values are
 * keyed by script id and iterated in deterministic install order.
 */
class UserscriptScriptStore(private val maxScripts: Int = UserscriptRuntimeLimits.MAX_SCRIPTS) {
    private val records = LinkedHashMap<String, UserscriptScriptRecord>()
    private var nextOrder = 1

    /** Number of installed scripts. */
    val size: Int
        @Synchronized get() = records.size

    /**
     * Installs a new script. The id must be unique and well-formed, the source non-empty and
     * within [UserscriptRuntimeLimits.MAX_SCRIPT_BYTES].
     */
    @Synchronized
    fun install(scriptId: String, source: String, manifest: UserscriptManifest): UserscriptInstallResult {
        validate(scriptId, source)?.let { return UserscriptInstallResult.Rejected(it) }
        if (records.containsKey(scriptId)) {
            return UserscriptInstallResult.Rejected(UserscriptInstallError.DUPLICATE_SCRIPT_ID)
        }
        if (records.size >= maxScripts) {
            return UserscriptInstallResult.Rejected(UserscriptInstallError.TOO_MANY_SCRIPTS)
        }
        val record = UserscriptScriptRecord(scriptId, source, manifest, nextOrder++, paused = false)
        records[scriptId] = record
        return UserscriptInstallResult.Success(summaryOf(record))
    }

    /**
     * Replaces the source and manifest of an installed script while preserving its install
     * order and pause flag. Used by the update flow; value data lives outside the store.
     */
    @Synchronized
    fun update(scriptId: String, source: String, manifest: UserscriptManifest): UserscriptInstallResult {
        if (!UserscriptRuntimeLimits.isValidId(scriptId)) {
            return UserscriptInstallResult.Rejected(UserscriptInstallError.INVALID_SCRIPT_ID)
        }
        val existing = records[scriptId]
            ?: return UserscriptInstallResult.Rejected(UserscriptInstallError.UNKNOWN_SCRIPT)
        validate(scriptId, source)?.let { return UserscriptInstallResult.Rejected(it) }
        val updated = existing.copy(source = source, manifest = manifest)
        records[scriptId] = updated
        return UserscriptInstallResult.Success(summaryOf(updated))
    }

    /** Removes and returns a script, or `null` when it was not installed. */
    @Synchronized
    fun remove(scriptId: String): UserscriptScriptRecord? = records.remove(scriptId)

    /** Returns the record for [scriptId], or `null`. */
    @Synchronized
    fun get(scriptId: String): UserscriptScriptRecord? = records[scriptId]

    /** All records in deterministic install order. */
    @Synchronized
    fun all(): List<UserscriptScriptRecord> = records.values.toList()

    /** True when the script exists and is paused. */
    @Synchronized
    fun isPaused(scriptId: String): Boolean = records[scriptId]?.paused == true

    /** Pauses an installed script. Returns `true` only when the flag changed. */
    @Synchronized
    fun pause(scriptId: String): Boolean = setPaused(scriptId, true)

    /** Resumes a paused script. Returns `true` only when the flag changed. */
    @Synchronized
    fun resume(scriptId: String): Boolean = setPaused(scriptId, false)

    /** Sets the pause flag. Returns `true` only when the flag changed. */
    @Synchronized
    fun setPaused(scriptId: String, paused: Boolean): Boolean {
        val existing = records[scriptId] ?: return false
        if (existing.paused == paused) return false
        records[scriptId] = existing.copy(paused = paused)
        return true
    }

    /** Removes every script (clear-with-data) and returns them in install order. */
    @Synchronized
    fun clear(): List<UserscriptScriptRecord> {
        val removed = records.values.toList()
        records.clear()
        return removed
    }

    private fun validate(scriptId: String, source: String): UserscriptInstallError? {
        if (!UserscriptRuntimeLimits.isValidId(scriptId)) return UserscriptInstallError.INVALID_SCRIPT_ID
        if (source.isEmpty()) return UserscriptInstallError.EMPTY_SOURCE
        if (source.toByteArray(Charsets.UTF_8).size.toLong() > UserscriptRuntimeLimits.MAX_SCRIPT_BYTES) {
            return UserscriptInstallError.SCRIPT_TOO_LARGE
        }
        return null
    }

    private fun summaryOf(record: UserscriptScriptRecord): UserscriptScriptSummary = UserscriptScriptSummary(
        scriptId = record.scriptId,
        order = record.order,
        name = record.manifest.name,
        namespace = record.manifest.namespace,
        version = record.manifest.version,
        runAt = record.manifest.runAt,
        paused = record.paused,
        allowedApiNames = emptyList(),
    )
}

/**
 * Static `GM_info` metadata exposed to an authorized script. Only manifest metadata is copied:
 * no URLs, resources, require sources or page data.
 */
data class UserscriptGmInfo(
    val name: String,
    val namespace: String?,
    val version: String?,
    val description: String?,
    val author: String?,
    val runAt: String,
    val grants: List<String>,
) {
    companion object {
        fun from(manifest: UserscriptManifest): UserscriptGmInfo = UserscriptGmInfo(
            name = manifest.name,
            namespace = manifest.namespace,
            version = manifest.version,
            description = manifest.description,
            author = manifest.author,
            runAt = manifest.runAt.id,
            grants = manifest.grants.names,
        )
    }
}

/** A `@require` body provided by the app that is prepended to the script inside the wrapper. */
data class UserscriptProvidedRequire(
    val url: String,
    val integritySha256: String?,
    val code: String,
)

/**
 * Deterministic description of one script injection for one document phase.
 *
 * [requires] contains only declared `@require` bodies that the app supplied and whose declared
 * integrity hash, when present, matched the body; [resourceNames] lists only names declared
 * with `@resource`; [allowedApiNames] is exactly
 * [GmEffectiveCapabilities.injectableApiNames] (gate-derived). No metadata object, URL or
 * resource body is embedded in the injection: `GM_info` and resource reads go through the
 * authorization bridge at call time.
 */
data class UserscriptInjection(
    val scriptId: String,
    val order: Int,
    val runAt: UserscriptRunAt,
    val phase: UserscriptDocumentPhase,
    val code: String,
    val requires: List<UserscriptProvidedRequire>,
    val resourceNames: List<String>,
    val allowedApiNames: List<String>,
    val lateAttach: Boolean,
)
