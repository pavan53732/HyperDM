package com.hyperdm.browser.userscript

/**
 * Per-document runtime session for one tab document.
 *
 * The session records how far the document has progressed ([phase], monotonic), which scripts
 * have been injected ([injectedScriptIds]) and which scripts have reported runtime state. It
 * holds the injected scripts only for the lifetime of the document: [closeSession] clears the
 * state while stored values and logs persist in [UserscriptEngine].
 *
 * All mutation goes through [UserscriptEngine] so a single code path computes the host
 * commands; the session-level helpers filter those commands to this session.
 */
class UserscriptSession internal constructor(
    internal val engine: UserscriptEngine,
    val sessionId: String,
    /** The document URL as far as the engine needs it for matching; never logged or echoed. */
    val pageUrl: String,
    /** True when this session is the top-level document; gates `@noframes` scripts. */
    val topFrame: Boolean,
) {
    private var currentPhase: UserscriptDocumentPhase? = null
    private val injected = LinkedHashSet<String>()
    private val runtimeScriptIds = LinkedHashSet<String>()
    private val startedScriptIds = LinkedHashSet<String>()

    /** The furthest document phase entered so far, or `null` before document-start. */
    val phase: UserscriptDocumentPhase?
        get() = currentPhase

    /** Script ids injected in this document, in injection order. */
    val injectedScriptIds: List<String>
        get() = injected.toList()

    /** True when [scriptId] has been injected into this document. */
    fun isInjected(scriptId: String): Boolean = scriptId in injected

    /**
     * Advances the document to [phase] and returns the inject commands due now, in
     * deterministic install order. Re-entering the current or an earlier phase returns nothing.
     */
    fun enterPhase(phase: UserscriptDocumentPhase): List<UserscriptHostCommand> =
        engine.enterPhase(this, phase)

    /** Pauses [scriptId] and returns this session's tear-down command, if it was running. */
    fun pause(scriptId: String): List<UserscriptHostCommand> =
        engine.pauseScript(scriptId).filter { it.sessionId == sessionId }

    /**
     * Resumes [scriptId] and returns this session's re-injection command when the document has
     * already reached the script's phase.
     */
    fun resume(scriptId: String): List<UserscriptHostCommand> =
        engine.resumeScript(scriptId).filter { it.sessionId == sessionId }

    /** Uninstalls [scriptId] and returns this session's tear-down command, if it was running. */
    fun uninstall(scriptId: String, clearValues: Boolean = false): List<UserscriptHostCommand> =
        when (val result = engine.uninstallScript(scriptId, clearValues)) {
            is UserscriptRemovalResult.Removed -> result.commands.filter { it.sessionId == sessionId }
            is UserscriptRemovalResult.NotFound -> emptyList()
        }

    /** Delivers one host runtime message for this session and returns the reply commands. */
    fun onHostMessage(raw: String): List<UserscriptHostCommand> =
        engine.onHostMessage(sessionId, raw).commands

    /** Invokes a registered menu command in this session, or `null` when it is not available. */
    fun invokeMenuCommand(scriptId: String, commandId: String): UserscriptHostCommand.MenuInvoke? =
        engine.invokeMenuCommand(sessionId, scriptId, commandId)

    internal fun setPhase(phase: UserscriptDocumentPhase) {
        currentPhase = phase
    }

    internal fun rememberInjected(scriptId: String) {
        injected.add(scriptId)
        runtimeScriptIds.add(scriptId)
    }

    internal fun forgetInjected(scriptId: String) {
        injected.remove(scriptId)
        runtimeScriptIds.remove(scriptId)
        startedScriptIds.remove(scriptId)
    }

    internal fun markStarted(scriptId: String) {
        startedScriptIds.add(scriptId)
        runtimeScriptIds.add(scriptId)
    }

    internal fun isStarted(scriptId: String): Boolean = scriptId in startedScriptIds

    internal fun hasRuntimeState(scriptId: String): Boolean = scriptId in runtimeScriptIds

    internal fun forgetRuntimeState(scriptId: String) {
        injected.remove(scriptId)
        runtimeScriptIds.remove(scriptId)
        startedScriptIds.remove(scriptId)
    }

    internal fun clearRuntimeState() {
        injected.clear()
        runtimeScriptIds.clear()
        startedScriptIds.clear()
    }
}
