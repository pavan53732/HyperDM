package com.hyperdm.browser.userscript

import com.hyperdm.core.userscript.UserscriptManifest
import com.hyperdm.core.userscript.UserscriptSiteMatcher
import java.security.MessageDigest

/** A menu command registered by a script through [GmApi.GM_REGISTER_MENU_COMMAND]. */
data class UserscriptMenuCommand(
    val scriptId: String,
    val commandId: String,
    val caption: String,
    val accessKey: String?,
)

/** One injected `GM_addStyle` sheet, tracked only by token and size (the CSS is not retained). */
data class UserscriptStyleToken(
    val scriptId: String,
    val token: String,
    val charCount: Int,
)

/**
 * An authorized `GM_xmlhttpRequest` target that the app's network layer may perform.
 *
 * The pure engine never performs network I/O: it records the request, validates the target
 * against `@connect` through the gate, and leaves transport to the host app. [targetUrl] is the
 * exact validated target and must not be logged or shown in diagnostics.
 */
data class UserscriptNetworkRequest(
    val requestId: String,
    val sessionId: String,
    val scriptId: String,
    val callId: String,
    val targetUrl: String,
    val method: String,
    val rule: GmConnectRule,
)

/** Typed result of a host runtime message batch handling. */
data class UserscriptInboundOutcome(
    val commands: List<UserscriptHostCommand>,
    val accepted: Boolean,
)

/** Result of [UserscriptEngine.uninstallScript]. */
sealed interface UserscriptRemovalResult {
    data class Removed(
        val scriptId: String,
        val commands: List<UserscriptHostCommand>,
        val clearedValueEntries: Int,
        val clearedLogEntries: Int,
        val removedMenuCommands: Int,
        val removedStyles: Int,
    ) : UserscriptRemovalResult

    data class NotFound(val scriptId: String) : UserscriptRemovalResult
}

/** Typed report of everything [UserscriptEngine.clearWithData] removed. */
data class UserscriptClearResult(
    val clearedScriptIds: List<String>,
    val clearedValueEntries: Int,
    val clearedLogEntries: Int,
    val removedMenuCommands: Int,
    val removedStyles: Int,
    val droppedNetworkRequests: Int,
    val commands: List<UserscriptHostCommand>,
)

/** Result of [UserscriptEngine.updateScript]: the store outcome plus host commands to apply. */
data class UserscriptUpdateResult(
    val install: UserscriptInstallResult,
    val commands: List<UserscriptHostCommand>,
)

/**
 * Pure-Kotlin userscript runtime core (catalog 2.14.1–2.14.10).
 *
 * Responsibilities:
 * - owns the installed script store, the per-script bounded value store, menu commands, style
 *   tokens and resource bodies;
 * - decides, for a document URL and phase, which scripts are injected and in which deterministic
 *   order (via W14-01 [UserscriptSiteMatcher] and `@run-at`), excluding paused scripts and
 *   `@noframes` scripts in sub-frames;
 * - authorizes every GM API call through W14-02 [GmPermissionGate] before any state effect, and
 *   returns typed results carrying only gate-safe detail strings;
 * - performs pause/resume and clear-with-data, producing the host commands to apply;
 * - buffers redacted, attributed logs ([UserscriptLogBuffer]).
 *
 * It is Android-free and clock-free: ordering is deterministic (install order, monotonic
 * sequence numbers) so JVM unit tests can assert exact results. It performs no JavaScript
 * execution, no DOM work and no network I/O.
 */
class UserscriptEngine(
    val gate: GmPermissionGate = GmPermissionGate.DEFAULT,
    val store: UserscriptScriptStore = UserscriptScriptStore(),
    val logBuffer: UserscriptLogBuffer = UserscriptLogBuffer(),
) {
    private val sessions = LinkedHashMap<String, UserscriptSession>()
    private val values = LinkedHashMap<String, LinkedHashMap<String, String>>()
    private val menuCommands = LinkedHashMap<String, LinkedHashMap<String, UserscriptMenuCommand>>()
    private val styles = LinkedHashMap<String, MutableList<UserscriptStyleToken>>()
    private val resourceBodies = HashMap<String, String>()
    private val providedRequires = LinkedHashMap<String, String>()
    private val pendingNetwork = ArrayDeque<UserscriptNetworkRequest>()
    private var menuInvokeSucceeded = 0L
    private var networkSeq = 0L

    // -------------------------------------------------------------------------------------
    // Store and lifecycle
    // -------------------------------------------------------------------------------------

    /** Number of installed scripts. */
    val scriptCount: Int get() = store.size

    /** Installs a script. Runs in the next document; it is not injected into open sessions. */
    fun install(scriptId: String, source: String, manifest: UserscriptManifest): UserscriptInstallResult =
        store.install(scriptId, source, manifest)

    /**
     * Replaces an installed script's source and manifest. In every session where the script is
     * running it is torn down and, when it still matches and is not paused, re-injected as a
     * late attach.
     */
    fun updateScript(scriptId: String, source: String, manifest: UserscriptManifest): UserscriptUpdateResult {
        val result = store.update(scriptId, source, manifest)
        if (result !is UserscriptInstallResult.Success) return UserscriptUpdateResult(result, emptyList())
        val commands = ArrayList<UserscriptHostCommand>()
        val record = store.get(scriptId)
        for (session in sessions.values) {
            if (!session.isInjected(scriptId)) continue
            commands.add(UserscriptHostCommand.Remove(session.sessionId, scriptId, UserscriptHostRemovalReason.UPDATED))
            session.forgetInjected(scriptId)
            if (record != null && !record.paused) {
                val injection = buildInjection(session, record, lateAttach = true)
                if (injection != null) {
                    session.rememberInjected(scriptId)
                    commands.add(UserscriptHostCommand.Inject(session.sessionId, injection))
                }
            }
        }
        return UserscriptUpdateResult(result, commands)
    }

    /**
     * Pauses a script: it is never injected while paused, and every running instance is torn
     * down. Stored values, menu registrations and logs are preserved.
     */
    fun pauseScript(scriptId: String): List<UserscriptHostCommand> {
        if (!store.pause(scriptId)) return emptyList()
        val commands = ArrayList<UserscriptHostCommand>()
        for (session in sessions.values) {
            if (session.isInjected(scriptId)) {
                session.forgetInjected(scriptId)
                commands.add(UserscriptHostCommand.Remove(session.sessionId, scriptId, UserscriptHostRemovalReason.PAUSED))
            }
        }
        return commands
    }

    /**
     * Resumes a paused script. Sessions that already reached the script's phase re-inject it as
     * a late attach; earlier sessions pick it up when their phase is entered.
     */
    fun resumeScript(scriptId: String): List<UserscriptHostCommand> {
        if (!store.resume(scriptId)) return emptyList()
        val record = store.get(scriptId) ?: return emptyList()
        val commands = ArrayList<UserscriptHostCommand>()
        for (session in sessions.values) {
            if (session.isInjected(scriptId)) continue
            val current = session.phase ?: continue
            val required = UserscriptDocumentPhase.fromRunAt(record.manifest.runAt)
            if (required.order > current.order) continue
            val injection = buildInjection(session, record, lateAttach = true) ?: continue
            session.rememberInjected(scriptId)
            commands.add(UserscriptHostCommand.Inject(session.sessionId, injection))
        }
        return commands
    }

    /**
     * Uninstalls a script. With [clearValues] its stored values are removed too; logs and menu
     * commands attributed to it are always removed. Running instances are torn down.
     */
    fun uninstallScript(scriptId: String, clearValues: Boolean = false): UserscriptRemovalResult {
        val record = store.remove(scriptId) ?: return UserscriptRemovalResult.NotFound(scriptId)
        val commands = ArrayList<UserscriptHostCommand>()
        for (session in sessions.values) {
            if (session.isInjected(scriptId)) {
                session.forgetInjected(scriptId)
                commands.add(
                    UserscriptHostCommand.Remove(
                        session.sessionId, scriptId, UserscriptHostRemovalReason.USER_UNINSTALL,
                    ),
                )
            }
            // Menu commands registered in a session no longer exist for the host either.
            if (session.hasRuntimeState(scriptId)) {
                session.forgetRuntimeState(scriptId)
            }
        }
        val clearedValues = if (clearValues) removeValues(scriptId) else 0
        val clearedLogs = logBuffer.clearFor(scriptId)
        val removedMenus = removeMenuCommands(scriptId)
        val removedStyles = removeStyles(scriptId)
        removeResourceBodies(scriptId)
        dropNetworkRequestsFor(scriptId)
        return UserscriptRemovalResult.Removed(
            scriptId = scriptId,
            commands = commands,
            clearedValueEntries = clearedValues,
            clearedLogEntries = clearedLogs,
            removedMenuCommands = removedMenus,
            removedStyles = removedStyles,
        )
    }

    /**
     * Clear-with-data: removes every installed script together with all stored values, logs,
     * menu commands, style tokens and resource bodies, and returns a typed report plus the host
     * commands (`clear` per open session, or a `remove` list when requested).
     */
    fun clearWithData(): UserscriptClearResult {
        val removedScripts = store.clear()
        val clearedValues = values.values.sumOf { it.size }
        values.clear()
        val clearedLogs = logBuffer.clear()
        val removedMenus = menuCommands.values.sumOf { it.size }
        menuCommands.clear()
        val removedStyles = styles.values.sumOf { it.size }
        styles.clear()
        resourceBodies.clear()
        val droppedNetwork = pendingNetwork.size
        pendingNetwork.clear()
        val commands = ArrayList<UserscriptHostCommand>()
        for (session in sessions.values) {
            session.clearRuntimeState()
            commands.add(UserscriptHostCommand.Clear(session.sessionId))
        }
        return UserscriptClearResult(
            clearedScriptIds = removedScripts.map { it.scriptId },
            clearedValueEntries = clearedValues,
            clearedLogEntries = clearedLogs,
            removedMenuCommands = removedMenus,
            removedStyles = removedStyles,
            droppedNetworkRequests = droppedNetwork,
            commands = commands,
        )
    }

    // -------------------------------------------------------------------------------------
    // Sessions (one per tab document) and injection planning
    // -------------------------------------------------------------------------------------

    /** Opens a document session for [pageUrl]; [topFrame] gates `@noframes` scripts. */
    fun openSession(sessionId: String, pageUrl: String, topFrame: Boolean = true): UserscriptSession {
        require(UserscriptRuntimeLimits.isValidId(sessionId)) { "invalid session id" }
        require(pageUrl.length <= UserscriptRuntimeLimits.MAX_PAGE_URL_CHARS) { "page url too long" }
        require(!sessions.containsKey(sessionId)) { "duplicate session id" }
        val session = UserscriptSession(this, sessionId, pageUrl, topFrame)
        sessions[sessionId] = session
        return session
    }

    /** Returns an open session, or `null`. */
    fun session(sessionId: String): UserscriptSession? = sessions[sessionId]

    /**
     * Closes a session (the document is gone) and returns a `clear` command for its host
     * runtime. Stored values persist.
     */
    fun closeSession(sessionId: String): List<UserscriptHostCommand> {
        val session = sessions.remove(sessionId) ?: return emptyList()
        session.clearRuntimeState()
        return listOf(UserscriptHostCommand.Clear(sessionId))
    }

    /**
     * Advances [session] to [phase] and returns the inject commands due now. Phases are
     * monotonic: re-entering the current or an earlier phase returns nothing, and each script
     * is injected at most once per document.
     */
    internal fun enterPhase(session: UserscriptSession, phase: UserscriptDocumentPhase): List<UserscriptHostCommand> {
        val current = session.phase
        if (current != null && phase.order <= current.order) return emptyList()
        session.setPhase(phase)
        val commands = ArrayList<UserscriptHostCommand>()
        for (record in store.all()) {
            if (record.paused) continue
            if (session.isInjected(record.scriptId)) continue
            val required = UserscriptDocumentPhase.fromRunAt(record.manifest.runAt)
            if (required != phase) continue
            val injection = buildInjection(session, record, lateAttach = false) ?: continue
            session.rememberInjected(record.scriptId)
            commands.add(UserscriptHostCommand.Inject(session.sessionId, injection))
        }
        return commands
    }

    /**
     * Builds the injection for [record] in [session], or `null` when the script does not apply
     * (no positive target, excluded URL, `@noframes` in a sub-frame, oversized URL).
     */
    internal fun buildInjection(
        session: UserscriptSession,
        record: UserscriptScriptRecord,
        lateAttach: Boolean,
    ): UserscriptInjection? {
        val manifest = record.manifest
        if (manifest.noFrames && !session.topFrame) return null
        val url = session.pageUrl
        if (url.length > UserscriptRuntimeLimits.MAX_PAGE_URL_CHARS) return null
        if (!UserscriptSiteMatcher.from(manifest).matches(url)) return null
        val capabilities = gate.effectiveCapabilities(manifest, record.scriptId)
        return UserscriptInjection(
            scriptId = record.scriptId,
            order = record.order,
            runAt = manifest.runAt,
            phase = UserscriptDocumentPhase.fromRunAt(manifest.runAt),
            code = record.source,
            requires = resolveRequires(manifest),
            resourceNames = declaredResourceNames(manifest),
            allowedApiNames = capabilities.injectableApiNames,
            lateAttach = lateAttach,
        )
    }

    private fun resolveRequires(manifest: UserscriptManifest): List<UserscriptProvidedRequire> {
        val out = ArrayList<UserscriptProvidedRequire>()
        for (require in manifest.requires) {
            if (out.size >= UserscriptRuntimeLimits.MAX_REQUIRE_SOURCES) break
            val code = providedRequires[require.url] ?: continue
            if (code.isEmpty() || code.length > UserscriptRuntimeLimits.MAX_REQUIRE_SOURCE_CHARS) continue
            val expected = require.integritySha256
            if (expected != null && !sha256Hex(code).equals(expected, ignoreCase = true)) continue
            out.add(UserscriptProvidedRequire(require.url, expected, code))
        }
        return out
    }

    private fun declaredResourceNames(manifest: UserscriptManifest): List<String> =
        manifest.resources
            .asSequence()
            .map { it.name }
            .filter { UserscriptRuntimeLimits.RESOURCE_NAME_REGEX.matches(it) }
            .distinct()
            .take(UserscriptRuntimeLimits.MAX_RESOURCES)
            .toList()

    // -------------------------------------------------------------------------------------
    // App-provided @require and @resource bodies
    // -------------------------------------------------------------------------------------

    /**
     * Registers an app-fetched `@require` body for [url]. Only bodies registered here are ever
     * prepended to a script; the engine itself never fetches a URL. Returns `false` when the
     * input is out of bounds.
     */
    @Synchronized
    fun provideRequire(url: String, code: String): Boolean {
        if (url.isEmpty() || url.length > UserscriptRuntimeLimits.MAX_URL_CHARS) return false
        if (!url.startsWith("https://") && !url.startsWith("http://")) return false
        if (code.isEmpty() || code.length > UserscriptRuntimeLimits.MAX_REQUIRE_SOURCE_CHARS) return false
        if (!providedRequires.containsKey(url) && providedRequires.size >= MAX_PROVIDED_REQUIRES) return false
        providedRequires[url] = code
        return true
    }

    /** Drops the provided `@require` bodies (used by the app when it clears caches). */
    @Synchronized
    fun clearProvidedRequires(): Int {
        val count = providedRequires.size
        providedRequires.clear()
        return count
    }

    /**
     * Registers an app-fetched `@resource` body for a declared resource name of an installed
     * script. Returns `false` for an unknown script, an undeclared name or an oversized body.
     */
    @Synchronized
    fun provideResourceBody(scriptId: String, name: String, body: String): Boolean {
        val record = store.get(scriptId) ?: return false
        if (!UserscriptRuntimeLimits.RESOURCE_NAME_REGEX.matches(name)) return false
        if (record.manifest.resources.none { it.name == name }) return false
        if (body.length > UserscriptRuntimeLimits.MAX_RESOURCE_CHARS) return false
        resourceBodies[resourceKey(scriptId, name)] = body
        return true
    }

    private fun resourceKey(scriptId: String, name: String): String = "$scriptId\u0000$name"

    private fun removeResourceBodies(scriptId: String) {
        val prefix = "$scriptId\u0000"
        resourceBodies.keys.removeAll { it.startsWith(prefix) }
    }

    // -------------------------------------------------------------------------------------
    // Host → app messages: GM calls, logs, script lifecycle
    // -------------------------------------------------------------------------------------

    /**
     * Decodes and handles one host runtime message for [sessionId]. Returns the commands to
     * send back to the host (usually one `gm.result`). Malformed input is ignored and yields
     * an empty list with [UserscriptInboundOutcome.accepted] `false`.
     */
    fun onHostMessage(sessionId: String, raw: String): UserscriptInboundOutcome {
        val session = sessions[sessionId] ?: return UserscriptInboundOutcome(emptyList(), accepted = false)
        val message = UserscriptRuntimeProtocol.decodeHostMessage(raw)
            ?: return UserscriptInboundOutcome(emptyList(), accepted = false)
        return UserscriptInboundOutcome(handleMessage(session, message), accepted = true)
    }

    private fun handleMessage(
        session: UserscriptSession,
        message: UserscriptHostMessage,
    ): List<UserscriptHostCommand> = when (message) {
        is UserscriptHostReady -> emptyList()
        is UserscriptHostPong -> emptyList()
        is UserscriptScriptStarted -> {
            session.markStarted(message.scriptId)
            emptyList()
        }

        is UserscriptScriptStopped -> {
            session.forgetRuntimeState(message.scriptId)
            logBuffer.append(message.scriptId, UserscriptLogLevel.DEBUG, "script finished")
            emptyList()
        }

        is UserscriptScriptError -> {
            logBuffer.append(message.scriptId, UserscriptLogLevel.ERROR, message.message)
            emptyList()
        }

        is UserscriptLogMessage -> {
            logBuffer.append(message.scriptId, message.level, message.message)
            emptyList()
        }

        is UserscriptGmCallMessage -> handleGmCall(session, message)
    }

    private fun handleGmCall(
        session: UserscriptSession,
        message: UserscriptGmCallMessage,
    ): List<UserscriptHostCommand> {
        val record = store.get(message.scriptId)
        if (record == null || record.paused) {
            return listOf(
                gmFailure(
                    session, message, UserscriptGmFailure(
                        UserscriptGmFailureCode.SCRIPT_UNAVAILABLE,
                        "Script is not installed or is paused",
                    ),
                ),
            )
        }
        val manifest = record.manifest
        val args = message.args
        val result: GmCallOutcome = when (message.apiName) {
            GmApi.GM_GET_VALUE.canonicalName -> gmGetValue(manifest, record.scriptId, args)
            GmApi.GM_SET_VALUE.canonicalName -> gmSetValue(manifest, record.scriptId, args)
            GmApi.GM_DELETE_VALUE.canonicalName -> gmDeleteValue(manifest, record.scriptId, args)
            GmApi.GM_LIST_VALUES.canonicalName -> gmListValues(manifest, record.scriptId)
            GmApi.GM_ADD_STYLE.canonicalName -> gmAddStyle(manifest, record.scriptId, args)
            GmApi.GM_LOG.canonicalName -> gmLog(manifest, record.scriptId, args)
            GmApi.GM_INFO.canonicalName -> gmInfo(manifest, record.scriptId)
            GmApi.GM_REGISTER_MENU_COMMAND.canonicalName -> gmRegisterMenu(manifest, record.scriptId, args)
            GmApi.GM_UNREGISTER_MENU_COMMAND.canonicalName -> gmUnregisterMenu(manifest, record.scriptId, args)
            GmApi.GM_GET_RESOURCE_TEXT.canonicalName -> gmGetResourceText(manifest, record.scriptId, args)
            GmApi.GM_GET_RESOURCE_URL.canonicalName -> gmGetResourceUrl(manifest, record.scriptId, args)
            GmApi.GM_XMLHTTP_REQUEST.canonicalName -> gmXmlhttpRequest(session, manifest, record.scriptId, message.callId, args)
            else -> GmCallOutcome.Failed(
                UserscriptGmFailure.denied(
                    GmDenialReason.NOT_ON_ALLOWLIST,
                    "API is not part of HyperDM's GM API allowlist",
                ),
            )
        }
        return when (result) {
            is GmCallOutcome.Success -> listOf(
                UserscriptHostCommand.GmResult(
                    session.sessionId, message.scriptId, message.callId, ok = true, value = result.value,
                ),
            )

            is GmCallOutcome.Failed -> listOf(gmFailure(session, message, result.failure))
            is GmCallOutcome.NetworkQueued -> emptyList()
        }
    }

    private sealed interface GmCallOutcome {
        data class Success(val value: UserscriptWireValue) : GmCallOutcome
        data class Failed(val failure: UserscriptGmFailure) : GmCallOutcome
        data class NetworkQueued(val request: UserscriptNetworkRequest) : GmCallOutcome
    }

    private fun gmFailure(
        session: UserscriptSession,
        message: UserscriptGmCallMessage,
        failure: UserscriptGmFailure,
    ): UserscriptHostCommand = UserscriptHostCommand.GmResult(
        session.sessionId, message.scriptId, message.callId, ok = false, failure = failure,
    )

    private fun authorize(manifest: UserscriptManifest, scriptId: String, call: GmApiCall): GmAuthorizationResult =
        gate.authorize(manifest, scriptId, call)

    private fun deniedOutcome(denied: GmAuthorizationResult.Denied): GmCallOutcome.Failed = GmCallOutcome.Failed(
        UserscriptGmFailure.denied(denied.reason, denied.detail),
    )

    private fun invalidArgs(detail: String): GmCallOutcome.Failed = GmCallOutcome.Failed(
        UserscriptGmFailure(UserscriptGmFailureCode.INVALID_ARGS, detail),
    )

    private fun gmGetValue(manifest: UserscriptManifest, scriptId: String, args: UserscriptGmArgs): GmCallOutcome {
        val auth = authorize(manifest, scriptId, GmApiCall.forApi(GmApi.GM_GET_VALUE))
        if (auth is GmAuthorizationResult.Denied) return deniedOutcome(auth)
        val key = args.key ?: return invalidArgs("GM_getValue requires a key")
        if (key.length > MAX_VALUE_KEY_CHARS) return invalidArgs("GM_getValue key is too long")
        val stored = values[scriptId]?.get(key)
        return GmCallOutcome.Success(
            when {
                stored != null -> UserscriptWireValue.Text(stored)
                args.defaultValue != null -> UserscriptWireValue.Text(args.defaultValue)
                else -> UserscriptWireValue.Null
            },
        )
    }

    private fun gmSetValue(manifest: UserscriptManifest, scriptId: String, args: UserscriptGmArgs): GmCallOutcome {
        val key = args.key ?: return probeThenInvalid(manifest, scriptId, GmApi.GM_SET_VALUE, "GM_setValue requires a key")
        if (key.isEmpty()) return probeThenInvalid(manifest, scriptId, GmApi.GM_SET_VALUE, "GM_setValue requires a key")
        val value = args.value ?: return probeThenInvalid(
            manifest, scriptId, GmApi.GM_SET_VALUE, "GM_setValue requires a value string",
        )
        val map = values[scriptId]
        val existing = map?.get(key)
        val keyIsNew = existing == null
        val existingBytes = if (existing == null) 0L else utf8Bytes(key) + utf8Bytes(existing)
        val currentBytes = totalValueBytes(map) - existingBytes
        val currentKeys = map?.size ?: 0
        val auth = authorize(
            manifest, scriptId,
            GmApiCall.setValue(
                key = key,
                valueUtf8Bytes = utf8Bytes(value).toInt(),
                currentStorageBytes = currentBytes,
                currentKeyCount = currentKeys,
                keyIsNew = keyIsNew,
            ),
        )
        if (auth is GmAuthorizationResult.Denied) return deniedOutcome(auth)
        val target = values.getOrPut(scriptId) { LinkedHashMap() }
        target[key] = value
        return GmCallOutcome.Success(UserscriptWireValue.Null)
    }

    private fun probeThenInvalid(
        manifest: UserscriptManifest,
        scriptId: String,
        api: GmApi,
        detail: String,
    ): GmCallOutcome.Failed {
        val probe = authorize(manifest, scriptId, GmApiCall.forApi(api))
        if (probe is GmAuthorizationResult.Denied) return deniedOutcome(probe)
        return invalidArgs(detail)
    }

    private fun gmDeleteValue(manifest: UserscriptManifest, scriptId: String, args: UserscriptGmArgs): GmCallOutcome {
        val auth = authorize(manifest, scriptId, GmApiCall.forApi(GmApi.GM_DELETE_VALUE))
        if (auth is GmAuthorizationResult.Denied) return deniedOutcome(auth)
        val key = args.key ?: return invalidArgs("GM_deleteValue requires a key")
        if (key.length > MAX_VALUE_KEY_CHARS) return invalidArgs("GM_deleteValue key is too long")
        values[scriptId]?.remove(key)
        return GmCallOutcome.Success(UserscriptWireValue.Null)
    }

    private fun gmListValues(manifest: UserscriptManifest, scriptId: String): GmCallOutcome {
        val auth = authorize(manifest, scriptId, GmApiCall.forApi(GmApi.GM_LIST_VALUES))
        if (auth is GmAuthorizationResult.Denied) return deniedOutcome(auth)
        val keys = values[scriptId]?.keys?.toList() ?: emptyList()
        return GmCallOutcome.Success(UserscriptWireValue.TextList(keys))
    }

    private fun gmAddStyle(manifest: UserscriptManifest, scriptId: String, args: UserscriptGmArgs): GmCallOutcome {
        val auth = authorize(manifest, scriptId, GmApiCall.forApi(GmApi.GM_ADD_STYLE))
        if (auth is GmAuthorizationResult.Denied) return deniedOutcome(auth)
        val css = args.css
        if (css.isNullOrEmpty()) return invalidArgs("GM_addStyle requires CSS text")
        if (css.length > UserscriptRuntimeLimits.MAX_STYLE_CHARS) return invalidArgs("GM_addStyle CSS is too large")
        val list = styles.getOrPut(scriptId) { ArrayList() }
        if (list.size >= MAX_STYLE_SHEETS_PER_SCRIPT) return invalidArgs("GM_addStyle sheet limit reached")
        val token = "hyperdm-style-$scriptId-${list.size + 1}"
        list.add(UserscriptStyleToken(scriptId, token, css.length))
        return GmCallOutcome.Success(UserscriptWireValue.Text(token))
    }

    private fun gmLog(manifest: UserscriptManifest, scriptId: String, args: UserscriptGmArgs): GmCallOutcome {
        val auth = authorize(manifest, scriptId, GmApiCall.forApi(GmApi.GM_LOG))
        if (auth is GmAuthorizationResult.Denied) return deniedOutcome(auth)
        val text = args.value ?: return invalidArgs("GM_log requires a message")
        if (text.length > UserscriptRuntimeLimits.MAX_LOG_MESSAGE_CHARS) {
            return invalidArgs("GM_log message is too long")
        }
        logBuffer.append(scriptId, UserscriptLogLevel.LOG, text)
        return GmCallOutcome.Success(UserscriptWireValue.Null)
    }

    private fun gmInfo(manifest: UserscriptManifest, scriptId: String): GmCallOutcome {
        val auth = authorize(manifest, scriptId, GmApiCall.forApi(GmApi.GM_INFO))
        if (auth is GmAuthorizationResult.Denied) return deniedOutcome(auth)
        val info = UserscriptGmInfo.from(manifest)
        val fields = LinkedHashMap<String, String>()
        fields["name"] = info.name
        info.namespace?.let { fields["namespace"] = it }
        info.version?.let { fields["version"] = it }
        info.description?.let { fields["description"] = it }
        info.author?.let { fields["author"] = it }
        fields["runAt"] = info.runAt
        fields["grants"] = info.grants.joinToString(",")
        return GmCallOutcome.Success(UserscriptWireValue.Fields(fields))
    }

    private fun gmRegisterMenu(manifest: UserscriptManifest, scriptId: String, args: UserscriptGmArgs): GmCallOutcome {
        val auth = authorize(manifest, scriptId, GmApiCall.forApi(GmApi.GM_REGISTER_MENU_COMMAND))
        if (auth is GmAuthorizationResult.Denied) return deniedOutcome(auth)
        val rawCaption = args.caption ?: return invalidArgs("GM_registerMenuCommand requires a caption")
        val caption = rawCaption.trim()
        if (caption.isEmpty()) return invalidArgs("GM_registerMenuCommand caption is empty")
        if (caption.length > UserscriptRuntimeLimits.MAX_MENU_CAPTION_CHARS) {
            return invalidArgs("GM_registerMenuCommand caption is too long")
        }
        if (caption.any { it.isISOControl() }) return invalidArgs("GM_registerMenuCommand caption has control characters")
        val accessKey = args.accessKey?.takeIf { it.length == 1 && !it[0].isISOControl() }
        val map = menuCommands.getOrPut(scriptId) { LinkedHashMap() }
        if (map.size >= UserscriptRuntimeLimits.MAX_MENU_COMMANDS_PER_SCRIPT) {
            return invalidArgs("GM_registerMenuCommand limit reached")
        }
        menuInvokeSucceeded++
        val commandId = "cmd$menuInvokeSucceeded"
        map[commandId] = UserscriptMenuCommand(scriptId, commandId, caption, accessKey)
        return GmCallOutcome.Success(UserscriptWireValue.Text(commandId))
    }

    private fun gmUnregisterMenu(manifest: UserscriptManifest, scriptId: String, args: UserscriptGmArgs): GmCallOutcome {
        val auth = authorize(manifest, scriptId, GmApiCall.forApi(GmApi.GM_UNREGISTER_MENU_COMMAND))
        if (auth is GmAuthorizationResult.Denied) return deniedOutcome(auth)
        val commandId = args.commandId ?: return invalidArgs("GM_unregisterMenuCommand requires a command id")
        val removed = menuCommands[scriptId]?.remove(commandId) != null
        if (!removed) {
            return GmCallOutcome.Failed(
                UserscriptGmFailure(UserscriptGmFailureCode.NOT_FOUND, "Menu command is not registered"),
            )
        }
        return GmCallOutcome.Success(UserscriptWireValue.Null)
    }

    private fun gmGetResourceText(manifest: UserscriptManifest, scriptId: String, args: UserscriptGmArgs): GmCallOutcome {
        val name = args.resourceName
        if (name == null) {
            val probe = authorize(manifest, scriptId, GmApiCall.forApi(GmApi.GM_GET_RESOURCE_TEXT))
            if (probe is GmAuthorizationResult.Denied) return deniedOutcome(probe)
            return invalidArgs("GM_getResourceText requires a resource name")
        }
        val auth = authorize(manifest, scriptId, GmApiCall.resource(GmApi.GM_GET_RESOURCE_TEXT, name))
        if (auth is GmAuthorizationResult.Denied) return deniedOutcome(auth)
        val body = resourceBodies[resourceKey(scriptId, name)]
            ?: return GmCallOutcome.Failed(
                UserscriptGmFailure(
                    UserscriptGmFailureCode.RESOURCE_UNAVAILABLE,
                    "No body was provided for the declared @resource",
                ),
            )
        return GmCallOutcome.Success(UserscriptWireValue.Text(body))
    }

    private fun gmGetResourceUrl(manifest: UserscriptManifest, scriptId: String, args: UserscriptGmArgs): GmCallOutcome {
        val name = args.resourceName
        if (name == null) {
            val probe = authorize(manifest, scriptId, GmApiCall.forApi(GmApi.GM_GET_RESOURCE_URL))
            if (probe is GmAuthorizationResult.Denied) return deniedOutcome(probe)
            return invalidArgs("GM_getResourceURL requires a resource name")
        }
        val auth = authorize(manifest, scriptId, GmApiCall.resource(GmApi.GM_GET_RESOURCE_URL, name))
        if (auth is GmAuthorizationResult.Denied) return deniedOutcome(auth)
        return GmCallOutcome.Success(UserscriptWireValue.Text("hyperdm-resource:$scriptId/$name"))
    }

    private fun gmXmlhttpRequest(
        session: UserscriptSession,
        manifest: UserscriptManifest,
        scriptId: String,
        callId: String,
        args: UserscriptGmArgs,
    ): GmCallOutcome {
        val target = args.url
        if (target == null) {
            val probe = authorize(manifest, scriptId, GmApiCall.forApi(GmApi.GM_XMLHTTP_REQUEST))
            if (probe is GmAuthorizationResult.Denied) return deniedOutcome(probe)
            return invalidArgs("GM_xmlhttpRequest requires a target URL")
        }
        val auth = authorize(manifest, scriptId, GmApiCall.network(target, session.pageUrl))
        if (auth is GmAuthorizationResult.Denied) return deniedOutcome(auth)
        val allowed = auth as GmAuthorizationResult.Allowed
        val method = (args.method ?: "GET").uppercase()
        if (method !in ALLOWED_HTTP_METHODS) return invalidArgs("GM_xmlhttpRequest method is not supported")
        if (pendingNetwork.count { it.scriptId == scriptId } >= MAX_PENDING_NETWORK_PER_SCRIPT) {
            return GmCallOutcome.Failed(
                UserscriptGmFailure(UserscriptGmFailureCode.BUSY, "Too many pending network requests for this script"),
            )
        }
        networkSeq++
        val request = UserscriptNetworkRequest(
            requestId = "net$networkSeq",
            sessionId = session.sessionId,
            scriptId = scriptId,
            callId = callId,
            targetUrl = target,
            method = method,
            rule = allowed.networkRule ?: GmConnectRule.SelfOrigin,
        )
        pendingNetwork.addLast(request)
        return GmCallOutcome.NetworkQueued(request)
    }

    /** Pending authorized network requests for the app's network layer to perform. */
    fun pendingNetworkRequests(): List<UserscriptNetworkRequest> = pendingNetwork.toList()

    /** Removes the pending request with [requestId]. */
    fun takeNetworkRequest(requestId: String): UserscriptNetworkRequest? {
        val request = pendingNetwork.firstOrNull { it.requestId == requestId } ?: return null
        pendingNetwork.remove(request)
        return request
    }

    private fun dropNetworkRequestsFor(scriptId: String) {
        pendingNetwork.removeAll { it.scriptId == scriptId }
    }

    // -------------------------------------------------------------------------------------
    // Host-side menu invocation and state queries
    // -------------------------------------------------------------------------------------

    /**
     * Tells the host to run the menu command [commandId] of [scriptId] in [sessionId]. Returns
     * `null` when the command is not registered or the script is paused.
     */
    fun invokeMenuCommand(sessionId: String, scriptId: String, commandId: String): UserscriptHostCommand.MenuInvoke? {
        val session = sessions[sessionId] ?: return null
        if (!session.isInjected(scriptId)) return null
        val record = store.get(scriptId) ?: return null
        if (record.paused) return null
        val command = menuCommands[scriptId]?.get(commandId) ?: return null
        return UserscriptHostCommand.MenuInvoke(session.sessionId, command.scriptId, command.commandId)
    }

    /** Registered menu commands for one script, in registration order. */
    fun menuCommands(scriptId: String): List<UserscriptMenuCommand> =
        menuCommands[scriptId]?.values?.toList() ?: emptyList()

    /** Style tokens issued for one script, in issuance order. */
    fun styleTokens(scriptId: String): List<UserscriptStyleToken> = styles[scriptId]?.toList() ?: emptyList()

    /** Stored value for [key], or `null`. */
    fun storedValue(scriptId: String, key: String): String? = values[scriptId]?.get(key)

    /** Stored keys for one script, in insertion order. */
    fun storedKeys(scriptId: String): List<String> = values[scriptId]?.keys?.toList() ?: emptyList()

    /** Estimated stored bytes for one script (keys plus values, UTF-8). */
    fun storedBytes(scriptId: String): Long = totalValueBytes(values[scriptId])

    /** Effective capabilities for an installed script, or `null` when not installed. */
    fun capabilities(scriptId: String): GmEffectiveCapabilities? {
        val record = store.get(scriptId) ?: return null
        return gate.effectiveCapabilities(record.manifest, record.scriptId)
    }

    private fun removeValues(scriptId: String): Int {
        val map = values.remove(scriptId) ?: return 0
        return map.size
    }

    private fun removeMenuCommands(scriptId: String): Int {
        val map = menuCommands.remove(scriptId) ?: return 0
        return map.size
    }

    private fun removeStyles(scriptId: String): Int {
        val list = styles.remove(scriptId) ?: return 0
        return list.size
    }

    private fun totalValueBytes(map: Map<String, String>?): Long {
        if (map == null) return 0L
        var total = 0L
        for ((k, v) in map) total += utf8Bytes(k) + utf8Bytes(v)
        return total
    }

    private fun utf8Bytes(value: String): Long = value.toByteArray(Charsets.UTF_8).size.toLong()

    companion object {
        private const val MAX_VALUE_KEY_CHARS = 256
        private const val MAX_STYLE_SHEETS_PER_SCRIPT = 64
        private const val MAX_PENDING_NETWORK_PER_SCRIPT = 8
        private const val MAX_PROVIDED_REQUIRES = 256
        private val ALLOWED_HTTP_METHODS = setOf("GET", "POST", "PUT", "DELETE", "HEAD", "PATCH")

        /** Best-effort `GM_info` metadata for a manifest (static metadata only). */
        fun gmInfoFor(manifest: UserscriptManifest): UserscriptGmInfo = UserscriptGmInfo.from(manifest)

        /** Lowercase hex SHA-256 of [text] in UTF-8, used to check `@require` integrity. */
        fun sha256Hex(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            val out = StringBuilder(digest.size * 2)
            for (byte in digest) {
                out.append(((byte.toInt() and 0xFF) shr 4).toString(16))
                out.append((byte.toInt() and 0x0F).toString(16))
            }
            return out.toString()
        }
    }
}
