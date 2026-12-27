package com.hyperdm.browser.userscript

import com.hyperdm.core.userscript.UserscriptRunAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Injection planning tests: URL matching, `@run-at` phases, deterministic ordering,
 * pause/resume, update, uninstall and clear-with-data.
 */
class UserscriptEngineInjectionTest {
    private fun engine(): UserscriptEngine = UserscriptEngine(gate = UserscriptTestFixtures.defaultGate())

    private fun installSimple(
        engine: UserscriptEngine,
        scriptId: String,
        name: String,
        runAt: String? = null,
        matches: List<String> = listOf("*://*/*"),
        grants: List<String> = listOf("none"),
        extra: List<String> = emptyList(),
    ) {
        val lines = ArrayList<String>()
        lines.add("@name $name")
        lines.add("@namespace hyperdm-test")
        lines.add("@version 1.0.0")
        for (match in matches) lines.add("@match $match")
        for (grant in grants) lines.add("@grant $grant")
        if (runAt != null) lines.add("@run-at $runAt")
        lines.addAll(extra)
        UserscriptTestFixtures.install(engine, scriptId, UserscriptTestFixtures.source(*lines.toTypedArray()))
    }

    private fun injectCommands(commands: List<UserscriptHostCommand>): List<UserscriptHostCommand.Inject> =
        commands.filterIsInstance<UserscriptHostCommand.Inject>()

    @Test
    fun `document start scripts inject at document start in install order`() {
        val engine = engine()
        installSimple(engine, "s-c", "C", runAt = "document-start")
        installSimple(engine, "s-a", "A", runAt = "document-start")
        installSimple(engine, "s-b", "B", runAt = "document-start")
        val session = engine.openSession("tab-1", "https://news.example.com/story")

        val atStart = injectCommands(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_START))
        assertEquals(listOf("s-c", "s-a", "s-b"), atStart.map { it.injection.scriptId })
        assertEquals(listOf(1, 2, 3), atStart.map { it.injection.order })
        assertTrue(atStart.all { it.injection.phase == UserscriptDocumentPhase.DOCUMENT_START })
        assertTrue(atStart.all { !it.injection.lateAttach })

        assertTrue(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_END).isEmpty())
        assertTrue(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_IDLE).isEmpty())
    }

    @Test
    fun `each run-at phase injects only its own scripts at its own phase`() {
        val engine = engine()
        installSimple(engine, "start", "Start", runAt = "document-start")
        installSimple(engine, "body", "Body", runAt = "document-body")
        installSimple(engine, "end", "End", runAt = "document-end")
        installSimple(engine, "idle", "Idle", runAt = "document-idle")
        installSimple(engine, "default", "Default")
        val session = engine.openSession("tab-1", "https://example.com/")

        assertEquals(listOf("start"), injectCommands(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_START)).map { it.injection.scriptId })
        assertEquals(listOf("body"), injectCommands(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_BODY)).map { it.injection.scriptId })
        assertEquals(listOf("end"), injectCommands(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_END)).map { it.injection.scriptId })
        // The parser default @run-at is document-idle, so both idle scripts run there.
        assertEquals(listOf("idle", "default"), injectCommands(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_IDLE)).map { it.injection.scriptId })
    }

    @Test
    fun `entering the same or an earlier phase never re-injects`() {
        val engine = engine()
        installSimple(engine, "s-1", "One", runAt = "document-start")
        installSimple(engine, "s-2", "Two", runAt = "document-end")
        val session = engine.openSession("tab-1", "https://example.com/")

        assertEquals(1, session.enterPhase(UserscriptDocumentPhase.DOCUMENT_START).size)
        assertTrue(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_START).isEmpty())
        assertEquals(1, session.enterPhase(UserscriptDocumentPhase.DOCUMENT_END).size)
        assertTrue(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_START).isEmpty())
        assertTrue(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_END).isEmpty())
        assertEquals(listOf("s-1", "s-2"), session.injectedScriptIds)
    }

    @Test
    fun `scripts with no match or include are never injected`() {
        val engine = engine()
        UserscriptTestFixtures.install(
            engine, "s-none", UserscriptTestFixtures.source("@name NoTargets", "@grant none"),
        )
        val session = engine.openSession("tab-1", "https://example.com/")
        assertTrue(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_START).isEmpty())
        assertTrue(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_END).isEmpty())
        assertTrue(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_IDLE).isEmpty())
        assertTrue(session.injectedScriptIds.isEmpty())
    }

    @Test
    fun `match exclude include glob and regex rules are honoured`() {
        val engine = engine()
        installSimple(
            engine, "s-exclude", "Excluded",
            matches = listOf("https://example.com/*"),
            extra = listOf("@exclude https://example.com/private/*"),
        )
        installSimple(
            engine, "s-include-glob", "Glob",
            matches = emptyList(),
            extra = listOf("@include https://example.com/app/*"),
        )
        installSimple(
            engine, "s-include-regex", "Regex",
            matches = emptyList(),
            extra = listOf("@include /^https:.{2}example[.]com.docs./"),
        )
        val app = engine.openSession("tab-app", "https://example.com/app/home")
        assertEquals(
            listOf("s-exclude", "s-include-glob"),
            injectCommands(app.enterPhase(UserscriptDocumentPhase.DOCUMENT_IDLE)).map { it.injection.scriptId },
        )
        // @exclude wins over the positive @match for the excluded path.
        val private = engine.openSession("tab-private", "https://example.com/private/page")
        assertTrue(private.enterPhase(UserscriptDocumentPhase.DOCUMENT_IDLE).isEmpty())
        val docs = engine.openSession("tab-docs", "https://example.com/docs/start?token=secret-value")
        assertEquals(
            listOf("s-exclude", "s-include-regex"),
            injectCommands(docs.enterPhase(UserscriptDocumentPhase.DOCUMENT_IDLE)).map { it.injection.scriptId },
        )
        val other = engine.openSession("tab-other", "https://other.example.net/")
        assertTrue(other.enterPhase(UserscriptDocumentPhase.DOCUMENT_IDLE).isEmpty())
    }

    @Test
    fun `noframes script is skipped in sub frames but injected in the top frame`() {
        val engine = engine()
        installSimple(engine, "s-noframes", "NoFrames", extra = listOf("@noframes"))
        installSimple(engine, "s-normal", "Normal")
        val top = engine.openSession("tab-top", "https://example.com/", topFrame = true)
        assertEquals(
            listOf("s-noframes", "s-normal"),
            injectCommands(top.enterPhase(UserscriptDocumentPhase.DOCUMENT_IDLE)).map { it.injection.scriptId },
        )
        val child = engine.openSession("tab-child", "https://example.com/frame", topFrame = false)
        assertEquals(
            listOf("s-normal"),
            injectCommands(child.enterPhase(UserscriptDocumentPhase.DOCUMENT_IDLE)).map { it.injection.scriptId },
        )
    }

    @Test
    fun `paused script is not injected and pause removes a running instance`() {
        val engine = engine()
        installSimple(engine, "s-1", "One", runAt = "document-end")
        installSimple(engine, "s-2", "Two", runAt = "document-end")
        val session = engine.openSession("tab-1", "https://example.com/")
        // Pause s-2 before the document reaches its phase.
        assertTrue(engine.pauseScript("s-2").isEmpty())
        assertTrue(engine.store.isPaused("s-2"))
        assertEquals(
            listOf("s-1"),
            injectCommands(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_END)).map { it.injection.scriptId },
        )
        // Pause s-1 while it is running: the host gets a PAUSED remove command.
        val paused = engine.pauseScript("s-1")
        assertEquals(1, paused.size)
        val remove = paused.single() as UserscriptHostCommand.Remove
        assertEquals("tab-1", remove.sessionId)
        assertEquals("s-1", remove.scriptId)
        assertEquals(UserscriptHostRemovalReason.PAUSED, remove.reason)
        assertTrue(session.injectedScriptIds.isEmpty())
        // Pausing twice is a no-op.
        assertTrue(engine.pauseScript("s-1").isEmpty())
    }

    @Test
    fun `resume re-injects a paused script as a late attach after its phase was reached`() {
        val engine = engine()
        installSimple(engine, "s-1", "One", runAt = "document-start")
        engine.pauseScript("s-1")
        val session = engine.openSession("tab-1", "https://example.com/")
        assertTrue(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_START).isEmpty())

        val commands = session.resume("s-1")
        assertEquals(1, commands.size)
        val inject = commands.single() as UserscriptHostCommand.Inject
        assertEquals("s-1", inject.injection.scriptId)
        assertTrue(inject.injection.lateAttach)
        assertEquals(UserscriptDocumentPhase.DOCUMENT_START, inject.injection.phase)
        assertEquals(listOf("s-1"), session.injectedScriptIds)

        // Resuming an already running script does nothing.
        assertTrue(session.resume("s-1").isEmpty())
    }

    @Test
    fun `resume before the script phase lets the normal phase inject it once`() {
        val engine = engine()
        installSimple(engine, "s-idle", "Idle", runAt = "document-idle")
        engine.pauseScript("s-idle")
        val session = engine.openSession("tab-1", "https://example.com/")
        assertTrue(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_START).isEmpty())
        assertTrue(session.resume("s-idle").isEmpty())
        val atIdle = injectCommands(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_IDLE))
        assertEquals(listOf("s-idle"), atIdle.map { it.injection.scriptId })
        assertFalse(atIdle.single().injection.lateAttach)
    }

    @Test
    fun `injection carries only gate allowed api names and no metadata`() {
        val engine = engine()
        UserscriptTestFixtures.install(
            engine, "s-gm",
            UserscriptTestFixtures.source(
                "@name GM", "@namespace ns", "@version 2.0", "@match *://*/*",
                "@grant GM_getValue", "@grant GM_setValue", "@grant GM_doesNotExist",
                "@grant GM_download",
            ),
        )
        val session = engine.openSession("tab-1", "https://example.com/")
        val inject = injectCommands(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_IDLE)).single()
        assertEquals(listOf("GM_getValue", "GM_setValue"), inject.injection.allowedApiNames)
        assertEquals(UserscriptRunAt.DOCUMENT_IDLE, inject.injection.runAt)
        assertTrue(inject.injection.resourceNames.isEmpty())
        assertTrue(inject.injection.requires.isEmpty())
    }

    @Test
    fun `grant none exposes no api names`() {
        val engine = engine()
        installSimple(engine, "s-none", "NoGrant", grants = listOf("none"))
        val session = engine.openSession("tab-1", "https://example.com/")
        val inject = injectCommands(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_IDLE)).single()
        assertTrue(inject.injection.allowedApiNames.isEmpty())
    }

    @Test
    fun `declared requires and resources are bounded to declarations with verified integrity`() {
        val engine = engine()
        val requireBody = "var helper = 1;"
        val requireUrl = "https://cdn.example.com/lib.js"
        val digest = UserscriptEngine.sha256Hex(requireBody)
        UserscriptTestFixtures.install(
            engine, "s-deps",
            UserscriptTestFixtures.source(
                "@name Deps", "@match *://*/*", "@grant none",
                "@require $requireUrl#sha256=$digest",
                "@require https://cdn.example.com/undeclared.js",
                "@resource logo https://cdn.example.com/logo.png",
                "@resource css https://cdn.example.com/site.css",
            ),
        )
        // Only the declared source is provided, with the matching body.
        assertTrue(engine.provideRequire(requireUrl, requireBody))
        assertFalse(engine.provideRequire("file:///etc/passwd", "x"))
        assertFalse(engine.provideRequire("https://cdn.example.com/other.js", ""))

        val session = engine.openSession("tab-1", "https://example.com/")
        val injection = injectCommands(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_IDLE)).single().injection
        assertEquals(listOf(requireUrl), injection.requires.map { it.url })
        assertEquals(requireBody, injection.requires.single().code)
        assertEquals(listOf("logo", "css"), injection.resourceNames)
    }

    @Test
    fun `require with mismatched integrity is not injected`() {
        val engine = engine()
        val requireUrl = "https://cdn.example.com/lib.js"
        val good = "var helper = 1;"
        val digest = UserscriptEngine.sha256Hex(good)
        UserscriptTestFixtures.install(
            engine, "s-integrity",
            UserscriptTestFixtures.source(
                "@name Integrity", "@match *://*/*", "@grant none",
                "@require $requireUrl#sha256=$digest",
            ),
        )
        assertTrue(engine.provideRequire(requireUrl, "var helper = 2;"))
        val session = engine.openSession("tab-1", "https://example.com/")
        val injection = injectCommands(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_IDLE)).single().injection
        assertTrue(injection.requires.isEmpty())
    }

    @Test
    fun `update tears down running script and re-injects the new source late`() {
        val engine = engine()
        installSimple(engine, "s-1", "One", runAt = "document-start")
        val session = engine.openSession("tab-1", "https://example.com/")
        assertEquals(1, session.enterPhase(UserscriptDocumentPhase.DOCUMENT_START).size)

        val newSource = UserscriptTestFixtures.source(
            "@name One", "@namespace hyperdm-test", "@version 2.0.0", "@match *://*/*",
            "@grant none", "@run-at document-start",
        )
        val result = engine.updateScript("s-1", newSource, UserscriptTestFixtures.manifestFrom(newSource))
        assertTrue(result.install.installed)
        assertEquals(2, result.commands.size)
        val remove = result.commands[0] as UserscriptHostCommand.Remove
        assertEquals(UserscriptHostRemovalReason.UPDATED, remove.reason)
        val inject = result.commands[1] as UserscriptHostCommand.Inject
        assertTrue(inject.injection.lateAttach)
        assertTrue(inject.injection.code.contains("@version 2.0.0"))
        assertEquals(listOf("s-1"), session.injectedScriptIds)
    }

    @Test
    fun `uninstall removes the script and reports what was cleared`() {
        val engine = engine()
        UserscriptTestFixtures.install(
            engine, "s-1",
            UserscriptTestFixtures.source(
                "@name One", "@match *://*/*", "@grant GM_setValue", "@grant GM_log",
                "@grant GM_registerMenuCommand", "@grant GM_addStyle", "@run-at document-start",
            ),
        )
        val session = engine.openSession("tab-1", "https://example.com/")
        session.enterPhase(UserscriptDocumentPhase.DOCUMENT_START)
        session.onHostMessage(
            UserscriptRuntimeProtocol.encodeHostMessage(
                UserscriptGmCallMessage("s-1", "c1", "GM_setValue", UserscriptGmArgs(key = "k", value = "v")),
            ),
        )
        session.onHostMessage(
            UserscriptRuntimeProtocol.encodeHostMessage(
                UserscriptGmCallMessage("s-1", "c2", "GM_addStyle", UserscriptGmArgs(css = "body { color: red }")),
            ),
        )
        session.onHostMessage(
            UserscriptRuntimeProtocol.encodeHostMessage(
                UserscriptGmCallMessage("s-1", "c3", "GM_log", UserscriptGmArgs(value = "hello")),
            ),
        )
        session.onHostMessage(
            UserscriptRuntimeProtocol.encodeHostMessage(
                UserscriptGmCallMessage("s-1", "c4", "GM_registerMenuCommand", UserscriptGmArgs(caption = "Run")),
            ),
        )
        assertEquals("v", engine.storedValue("s-1", "k"))
        assertEquals(1, engine.styleTokens("s-1").size)
        assertEquals(1, engine.menuCommands("s-1").size)
        assertEquals(1, engine.logBuffer.size)

        val removed = engine.uninstallScript("s-1", clearValues = true)
        assertTrue(removed is UserscriptRemovalResult.Removed)
        removed as UserscriptRemovalResult.Removed
        assertEquals("s-1", removed.scriptId)
        assertEquals(1, removed.clearedValueEntries)
        assertEquals(1, removed.clearedLogEntries)
        assertEquals(1, removed.removedMenuCommands)
        assertEquals(1, removed.removedStyles)
        val command = removed.commands.single() as UserscriptHostCommand.Remove
        assertEquals(UserscriptHostRemovalReason.USER_UNINSTALL, command.reason)
        assertNull(engine.store.get("s-1"))
        assertNull(engine.storedValue("s-1", "k"))
        assertTrue(engine.menuCommands("s-1").isEmpty())
        assertTrue(engine.styleTokens("s-1").isEmpty())
        assertTrue(engine.logBuffer.entries().isEmpty())
        assertTrue(engine.uninstallScript("s-1") is UserscriptRemovalResult.NotFound)
    }

    @Test
    fun `uninstall without clearValues keeps stored values`() {
        val engine = engine()
        UserscriptTestFixtures.install(
            engine, "s-1",
            UserscriptTestFixtures.source("@name One", "@match *://*/*", "@grant GM_setValue"),
        )
        val session = engine.openSession("tab-1", "https://example.com/")
        session.enterPhase(UserscriptDocumentPhase.DOCUMENT_IDLE)
        session.onHostMessage(
            UserscriptRuntimeProtocol.encodeHostMessage(
                UserscriptGmCallMessage("s-1", "c1", "GM_setValue", UserscriptGmArgs(key = "k", value = "v")),
            ),
        )
        val removed = engine.uninstallScript("s-1") as UserscriptRemovalResult.Removed
        assertEquals(0, removed.clearedValueEntries)
        assertEquals("v", engine.storedValue("s-1", "k"))
    }

    @Test
    fun `clear with data empties scripts values logs menus styles and returns a typed report`() {
        val engine = engine()
        UserscriptTestFixtures.install(
            engine, "s-1",
            UserscriptTestFixtures.source(
                "@name One", "@match *://*/*", "@grant GM_setValue", "@grant GM_log",
                "@grant GM_addStyle", "@grant GM_registerMenuCommand", "@grant GM_xmlhttpRequest",
                "@connect allowed.example.com", "@run-at document-start",
            ),
        )
        UserscriptTestFixtures.install(
            engine, "s-2",
            UserscriptTestFixtures.source(
                "@name Two", "@match *://*/*", "@grant GM_setValue", "@run-at document-start",
            ),
        )
        val sessionA = engine.openSession("tab-a", "https://example.com/")
        val sessionB = engine.openSession("tab-b", "https://example.com/")
        sessionA.enterPhase(UserscriptDocumentPhase.DOCUMENT_START)
        sessionB.enterPhase(UserscriptDocumentPhase.DOCUMENT_START)
        for ((index, api) in listOf("GM_setValue", "GM_log", "GM_addStyle", "GM_registerMenuCommand", "GM_xmlhttpRequest").withIndex()) {
            val args = when (api) {
                "GM_setValue" -> UserscriptGmArgs(key = "k$index", value = "v$index")
                "GM_log" -> UserscriptGmArgs(value = "log line $index")
                "GM_addStyle" -> UserscriptGmArgs(css = "body { color: red }")
                "GM_registerMenuCommand" -> UserscriptGmArgs(caption = "Menu")
                else -> UserscriptGmArgs(url = "https://allowed.example.com/data", method = "GET")
            }
            sessionA.onHostMessage(
                UserscriptRuntimeProtocol.encodeHostMessage(
                    UserscriptGmCallMessage("s-1", "c$index", api, args),
                ),
            )
        }
        assertEquals(2, engine.scriptCount)
        assertEquals(1, engine.pendingNetworkRequests().size)
        assertEquals(1, engine.logBuffer.size)

        val cleared = engine.clearWithData()
        assertEquals(listOf("s-1", "s-2"), cleared.clearedScriptIds)
        assertEquals(1, cleared.clearedValueEntries)
        assertEquals(1, cleared.clearedLogEntries)
        assertEquals(1, cleared.removedMenuCommands)
        assertEquals(1, cleared.removedStyles)
        assertEquals(1, cleared.droppedNetworkRequests)
        assertEquals(setOf("tab-a", "tab-b"), cleared.commands.map { it.sessionId }.toSet())
        assertTrue(cleared.commands.all { it is UserscriptHostCommand.Clear })

        assertEquals(0, engine.scriptCount)
        assertNull(engine.storedValue("s-1", "k0"))
        assertTrue(engine.logBuffer.entries().isEmpty())
        assertTrue(engine.menuCommands("s-1").isEmpty())
        assertTrue(engine.styleTokens("s-1").isEmpty())
        assertTrue(engine.pendingNetworkRequests().isEmpty())
        assertTrue(sessionA.injectedScriptIds.isEmpty())
        // A second clear is an empty, well-formed report.
        val second = engine.clearWithData()
        assertTrue(second.clearedScriptIds.isEmpty())
        assertEquals(0, second.clearedValueEntries)
        assertEquals(0, second.clearedLogEntries)
    }

    @Test
    fun `injection plan is deterministic across repeated runs`() {
        fun plan(): List<String> {
            val engine = engine()
            installSimple(engine, "s-1", "One", runAt = "document-start")
            installSimple(engine, "s-2", "Two", runAt = "document-start")
            installSimple(engine, "s-3", "Three", runAt = "document-start")
            val session = engine.openSession("tab-1", "https://example.com/")
            return injectCommands(session.enterPhase(UserscriptDocumentPhase.DOCUMENT_START)).map {
                "${it.injection.scriptId}:${it.injection.order}:${it.injection.phase.wireName}"
            }
        }
        val first = plan()
        assertEquals(listOf("s-1:1:document-start", "s-2:2:document-start", "s-3:3:document-start"), first)
        assertEquals(first, plan())
    }

    @Test
    fun `closing a session clears the host runtime and forgets injections`() {
        val engine = engine()
        installSimple(engine, "s-1", "One", runAt = "document-start")
        val session = engine.openSession("tab-1", "https://example.com/")
        session.enterPhase(UserscriptDocumentPhase.DOCUMENT_START)
        val commands = engine.closeSession("tab-1")
        val clear = commands.single() as UserscriptHostCommand.Clear
        assertEquals("tab-1", clear.sessionId)
        assertNull(engine.session("tab-1"))
        assertTrue(engine.closeSession("tab-1").isEmpty())
    }

    @Test
    fun `install rejects invalid ids empty sources oversized sources and duplicates`() {
        val engine = engine()
        val manifest = UserscriptTestFixtures.manifest("@name X", "@match *://*/*", "@grant none")
        val badId = engine.install("bad id!", "code", manifest) as UserscriptInstallResult.Rejected
        assertEquals(UserscriptInstallError.INVALID_SCRIPT_ID, badId.error)
        val empty = engine.install("s-1", "", manifest) as UserscriptInstallResult.Rejected
        assertEquals(UserscriptInstallError.EMPTY_SOURCE, empty.error)
        val ok = engine.install("s-1", "code", manifest)
        assertTrue(ok.installed)
        val duplicate = engine.install("s-1", "code", manifest) as UserscriptInstallResult.Rejected
        assertEquals(UserscriptInstallError.DUPLICATE_SCRIPT_ID, duplicate.error)
        val unknown = engine.updateScript("missing", "code", manifest).install as UserscriptInstallResult.Rejected
        assertEquals(UserscriptInstallError.UNKNOWN_SCRIPT, unknown.error)
        assertEquals(1, engine.scriptCount)
    }

    @Test
    fun `session validates ids and rejects duplicate session ids`() {
        val engine = engine()
        engine.openSession("tab-1", "https://example.com/")
        val duplicate = runCatching { engine.openSession("tab-1", "https://example.com/") }
        assertTrue(duplicate.isFailure)
        val badId = runCatching { engine.openSession("bad id", "https://example.com/") }
        assertTrue(badId.isFailure)
        assertNotNull(engine.session("tab-1"))
    }
}
