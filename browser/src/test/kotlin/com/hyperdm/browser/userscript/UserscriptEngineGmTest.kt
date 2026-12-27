package com.hyperdm.browser.userscript

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Grouped GM command tests: every GM API call the host forwards is decoded, authorised by
 * [GmPermissionGate] before any state effect, and answered with a typed result.
 */
class UserscriptEngineGmTest {
    private fun engine(quota: GmStorageQuota = GmStorageQuota()): UserscriptEngine =
        UserscriptEngine(gate = UserscriptTestFixtures.gate(quota))

    /** Installs a script without opening a session. */
    private fun install(
        engine: UserscriptEngine,
        scriptId: String,
        name: String,
        grants: List<String>,
        extra: List<String> = emptyList(),
    ) {
        val lines = ArrayList<String>()
        lines.add("@name $name")
        lines.add("@namespace hyperdm-test")
        lines.add("@version 1.0.0")
        lines.add("@match *://*/*")
        for (grant in grants) lines.add("@grant $grant")
        lines.addAll(extra)
        UserscriptTestFixtures.install(engine, scriptId, UserscriptTestFixtures.source(*lines.toTypedArray()))
    }

    /** Opens a session and advances it to the userscript default phase (`document-idle`). */
    private fun open(
        engine: UserscriptEngine,
        sessionId: String = "tab-1",
        pageUrl: String = "https://example.com/page",
    ): UserscriptSession {
        val session = engine.openSession(sessionId, pageUrl)
        session.enterPhase(UserscriptDocumentPhase.DOCUMENT_IDLE)
        return session
    }

    private fun call(
        session: UserscriptSession,
        scriptId: String,
        callId: String,
        api: String,
        args: UserscriptGmArgs = UserscriptGmArgs(),
    ): List<UserscriptHostCommand> = session.onHostMessage(
        UserscriptRuntimeProtocol.encodeHostMessage(
            UserscriptGmCallMessage(scriptId, callId, api, args),
        ),
    )

    private fun result(commands: List<UserscriptHostCommand>): UserscriptHostCommand.GmResult =
        commands.single() as UserscriptHostCommand.GmResult

    private fun denied(commands: List<UserscriptHostCommand>): UserscriptGmFailure {
        val gm = result(commands)
        assertFalse("expected denial but call succeeded", gm.ok)
        return gm.failure ?: throw AssertionError("missing failure")
    }

    private fun assertDeniedReason(commands: List<UserscriptHostCommand>, reason: GmDenialReason): UserscriptGmFailure {
        val failure = denied(commands)
        assertEquals(UserscriptGmFailureCode.DENIED, failure.code)
        assertTrue(
            "expected $reason in ${failure.detail}",
            failure.detail.startsWith("${reason.name}: "),
        )
        return failure
    }

    private fun text(commands: List<UserscriptHostCommand>): String {
        val gm = result(commands)
        assertTrue("expected success but got ${gm.failure}", gm.ok)
        return when (val value = gm.value) {
            is UserscriptWireValue.Text -> value.value
            else -> throw AssertionError("expected text value, got $value")
        }
    }

    @Test
    fun `value store round trip is isolated per script and survives a new session`() {
        val engine = engine()
        install(
            engine, "s-1", "One", listOf("GM_getValue", "GM_setValue", "GM_deleteValue", "GM_listValues"),
        )
        install(engine, "s-2", "Two", listOf("GM_getValue", "GM_setValue", "GM_listValues"))
        val session = open(engine)

        assertTrue(result(call(session, "s-1", "c1", "GM_setValue", UserscriptGmArgs(key = "greeting", value = "hello"))).ok)
        assertEquals("hello", text(call(session, "s-1", "c2", "GM_getValue", UserscriptGmArgs(key = "greeting"))))
        // Default is returned when the key is absent; without a default the value is null.
        assertEquals(
            "fallback",
            text(call(session, "s-1", "c3", "GM_getValue", UserscriptGmArgs(key = "missing", defaultValue = "fallback"))),
        )
        assertEquals(
            UserscriptWireValue.Null,
            result(call(session, "s-1", "c4", "GM_getValue", UserscriptGmArgs(key = "missing"))).value,
        )
        // Second script cannot see the first script's values.
        assertEquals(
            listOf<String>(),
            (result(call(session, "s-2", "c5", "GM_listValues")).value as UserscriptWireValue.TextList).values,
        )
        assertEquals(
            "none",
            text(call(session, "s-2", "c6", "GM_getValue", UserscriptGmArgs(key = "greeting", defaultValue = "none"))),
        )

        val listed = result(call(session, "s-1", "c7", "GM_listValues")).value as UserscriptWireValue.TextList
        assertEquals(listOf("greeting"), listed.values)
        assertTrue(result(call(session, "s-1", "c8", "GM_deleteValue", UserscriptGmArgs(key = "greeting"))).ok)
        assertEquals(
            listOf<String>(),
            (result(call(session, "s-1", "c9", "GM_listValues")).value as UserscriptWireValue.TextList).values,
        )

        // Value survives a new document session in another tab.
        assertTrue(result(call(session, "s-1", "c10", "GM_setValue", UserscriptGmArgs(key = "persisted", value = "yes"))).ok)
        val nextSession = open(engine, sessionId = "tab-2", pageUrl = "https://example.com/again")
        assertEquals("yes", text(call(nextSession, "s-1", "c11", "GM_getValue", UserscriptGmArgs(key = "persisted"))))
    }

    @Test
    fun `setValue enforces per value quota and total quota`() {
        val quota = GmStorageQuota(maxValueUtf8Bytes = 64, maxTotalUtf8Bytes = 120, maxKeys = 8, maxKeyLength = 64)
        val engine = engine(quota)
        install(engine, "s-1", "One", listOf("GM_setValue"))
        val session = open(engine)

        val tooBig = assertDeniedReason(
            call(session, "s-1", "c1", "GM_setValue", UserscriptGmArgs(key = "big", value = "x".repeat(65))),
            GmDenialReason.QUOTA_EXCEEDED,
        )
        assertTrue(tooBig.detail.contains("64"))
        assertNull(engine.storedValue("s-1", "big"))

        // 52 bytes each (2-byte key + 50-byte value): two fit in 120 bytes, a third does not.
        assertTrue(result(call(session, "s-1", "c2", "GM_setValue", UserscriptGmArgs(key = "k1", value = "a".repeat(50)))).ok)
        assertTrue(result(call(session, "s-1", "c3", "GM_setValue", UserscriptGmArgs(key = "k2", value = "b".repeat(50)))).ok)
        assertEquals(104L, engine.storedBytes("s-1"))
        assertDeniedReason(
            call(session, "s-1", "c4", "GM_setValue", UserscriptGmArgs(key = "k3", value = "c".repeat(50))),
            GmDenialReason.QUOTA_EXCEEDED,
        )
        assertNull(engine.storedValue("s-1", "k3"))

        // Overwriting an existing key is allowed and does not double count it.
        assertTrue(result(call(session, "s-1", "c5", "GM_setValue", UserscriptGmArgs(key = "k1", value = "d".repeat(50)))).ok)
        assertEquals("d".repeat(50), engine.storedValue("s-1", "k1"))
        assertEquals(listOf("k1", "k2"), engine.storedKeys("s-1"))
    }

    @Test
    fun `setValue enforces the maximum key count`() {
        val quota = GmStorageQuota(maxValueUtf8Bytes = 64, maxTotalUtf8Bytes = 4096, maxKeys = 2, maxKeyLength = 64)
        val engine = engine(quota)
        install(engine, "s-1", "One", listOf("GM_setValue"))
        val session = open(engine)
        assertTrue(result(call(session, "s-1", "c1", "GM_setValue", UserscriptGmArgs(key = "a", value = "1"))).ok)
        assertTrue(result(call(session, "s-1", "c2", "GM_setValue", UserscriptGmArgs(key = "b", value = "2"))).ok)
        val failure = assertDeniedReason(
            call(session, "s-1", "c3", "GM_setValue", UserscriptGmArgs(key = "c", value = "3")),
            GmDenialReason.QUOTA_EXCEEDED,
        )
        assertTrue(failure.detail.contains("2"))
        assertEquals(listOf("a", "b"), engine.storedKeys("s-1"))
    }

    @Test
    fun `long key is rejected by the quota and never stored`() {
        val quota = GmStorageQuota(maxValueUtf8Bytes = 64, maxTotalUtf8Bytes = 4096, maxKeys = 10, maxKeyLength = 8)
        val engine = engine(quota)
        install(engine, "s-1", "One", listOf("GM_setValue"))
        val session = open(engine)
        assertDeniedReason(
            call(session, "s-1", "c1", "GM_setValue", UserscriptGmArgs(key = "waytoolongkey", value = "v")),
            GmDenialReason.QUOTA_EXCEEDED,
        )
        assertTrue(engine.storedKeys("s-1").isEmpty())
    }

    @Test
    fun `api outside the allowlist is denied`() {
        val engine = engine()
        install(
            engine, "s-1", "One",
            listOf("GM_getValue", "GM_download", "GM_notification"),
        )
        val session = open(engine)
        for ((index, api) in listOf("GM_download", "GM_notification", "GM_openInTab", "GM_doesNotExist").withIndex()) {
            val failure = assertDeniedReason(
                call(session, "s-1", "c$index", api, UserscriptGmArgs(key = "k", value = "v")),
                GmDenialReason.NOT_ON_ALLOWLIST,
            )
            assertFalse(failure.detail.contains(api))
            assertFalse(failure.detail.contains("k"))
        }
        assertNull(engine.storedValue("s-1", "k"))
    }

    @Test
    fun `grant none and missing grant expose nothing`() {
        val engine = engine()
        install(engine, "s-none", "None", listOf("none"))
        val noneSession = open(engine)
        assertDeniedReason(
            call(noneSession, "s-none", "c1", "GM_getValue", UserscriptGmArgs(key = "k")),
            GmDenialReason.GRANT_NONE,
        )

        UserscriptTestFixtures.install(
            engine, "s-unspecified",
            UserscriptTestFixtures.source("@name Unspecified", "@match *://*/*"),
        )
        val unspecifiedSession = open(engine, sessionId = "tab-2")
        assertDeniedReason(
            call(unspecifiedSession, "s-unspecified", "c1", "GM_setValue", UserscriptGmArgs(key = "k", value = "v")),
            GmDenialReason.GRANT_UNSPECIFIED,
        )
        assertNull(engine.storedValue("s-unspecified", "k"))
    }

    @Test
    fun `undeclared grant is denied`() {
        val engine = engine()
        install(engine, "s-1", "One", listOf("GM_getValue"))
        val session = open(engine)
        val failure = assertDeniedReason(
            call(session, "s-1", "c1", "GM_setValue", UserscriptGmArgs(key = "k", value = "v")),
            GmDenialReason.GRANT_UNDECLARED,
        )
        assertFalse(failure.detail.contains("k"))
        assertNull(engine.storedValue("s-1", "k"))
    }

    @Test
    fun `missing required arguments fail with invalid args after the grant check`() {
        val engine = engine()
        install(engine, "s-1", "One", listOf("GM_getValue", "GM_setValue", "GM_addStyle"))
        val session = open(engine)
        val noKey = denied(call(session, "s-1", "c1", "GM_setValue", UserscriptGmArgs(value = "v")))
        assertEquals(UserscriptGmFailureCode.INVALID_ARGS, noKey.code)
        val noValue = denied(call(session, "s-1", "c2", "GM_setValue", UserscriptGmArgs(key = "k")))
        assertEquals(UserscriptGmFailureCode.INVALID_ARGS, noValue.code)
        val noCss = denied(call(session, "s-1", "c3", "GM_addStyle"))
        assertEquals(UserscriptGmFailureCode.INVALID_ARGS, noCss.code)
        // A script without the grant gets the grant denial even when arguments are missing.
        assertDeniedReason(
            call(session, "s-1", "c4", "GM_deleteValue", UserscriptGmArgs()),
            GmDenialReason.GRANT_UNDECLARED,
        )
        assertTrue(engine.storedKeys("s-1").isEmpty())
    }

    @Test
    fun `network requests are denied unless declared connect hosts allow the target`() {
        val engine = engine()
        install(engine, "s-none", "NoConnect", listOf("GM_xmlhttpRequest"))
        val noConnect = open(engine)
        assertDeniedReason(
            call(noConnect, "s-none", "c1", "GM_xmlhttpRequest", UserscriptGmArgs(url = "https://api.example.com/data")),
            GmDenialReason.CONNECT_NOT_DECLARED,
        )
        assertTrue(engine.pendingNetworkRequests().isEmpty())

        install(
            engine, "s-other", "OtherHost", listOf("GM_xmlhttpRequest"),
            extra = listOf("@connect allowed.example.com"),
        )
        val otherHost = open(engine, sessionId = "tab-2")
        val deniedTarget = assertDeniedReason(
            call(
                otherHost, "s-other", "c2", "GM_xmlhttpRequest",
                UserscriptGmArgs(url = "https://evil.example.net/?token=SECRET123"),
            ),
            GmDenialReason.CONNECT_HOST_NOT_ALLOWED,
        )
        assertFalse(deniedTarget.detail.contains("evil.example.net"))
        assertFalse(deniedTarget.detail.contains("SECRET123"))
        assertFalse(deniedTarget.detail.contains("token"))
        assertTrue(engine.pendingNetworkRequests().isEmpty())

        install(
            engine, "s-wild", "Wildcard", listOf("GM_xmlhttpRequest"),
            extra = listOf("@connect *"),
        )
        val wildcard = open(engine, sessionId = "tab-3")
        assertDeniedReason(
            call(wildcard, "s-wild", "c3", "GM_xmlhttpRequest", UserscriptGmArgs(url = "https://anywhere.example.org/")),
            GmDenialReason.CONNECT_WILDCARD_NOT_PERMITTED,
        )
        assertTrue(engine.pendingNetworkRequests().isEmpty())

        val allowedCommands = call(
            otherHost, "s-other", "c4", "GM_xmlhttpRequest",
            UserscriptGmArgs(url = "https://allowed.example.com/v1/data?x=1", method = "post"),
        )
        assertTrue("allowed network call returns no gm.result yet", allowedCommands.isEmpty())
        val request = engine.pendingNetworkRequests().single()
        assertEquals("s-other", request.scriptId)
        assertEquals("c4", request.callId)
        assertEquals("tab-2", request.sessionId)
        assertEquals("POST", request.method)
        assertEquals("https://allowed.example.com/v1/data?x=1", request.targetUrl)
        assertEquals(GmConnectRule.Host("allowed.example.com"), request.rule)
        assertEquals(request, engine.takeNetworkRequest(request.requestId))
        assertNull(engine.takeNetworkRequest(request.requestId))
    }

    @Test
    fun `connect self is verified against the page origin`() {
        val engine = engine()
        install(engine, "s-self", "Self", listOf("GM_xmlhttpRequest"), extra = listOf("@connect self"))
        val session = open(engine)

        // Same origin as the page URL is allowed.
        assertTrue(
            call(session, "s-self", "c1", "GM_xmlhttpRequest", UserscriptGmArgs(url = "https://example.com/api")).isEmpty(),
        )
        assertEquals(GmConnectRule.SelfOrigin, engine.pendingNetworkRequests().single().rule)
        // Another origin is denied.
        assertDeniedReason(
            call(session, "s-self", "c2", "GM_xmlhttpRequest", UserscriptGmArgs(url = "https://other.example.org/api")),
            GmDenialReason.CONNECT_HOST_NOT_ALLOWED,
        )
        assertEquals(1, engine.pendingNetworkRequests().size)
    }

    @Test
    fun `unsupported network method and malformed target are rejected`() {
        val engine = engine()
        install(
            engine, "s-1", "One", listOf("GM_xmlhttpRequest"),
            extra = listOf("@connect allowed.example.com"),
        )
        val session = open(engine)
        val badTarget = assertDeniedReason(
            call(session, "s-1", "c1", "GM_xmlhttpRequest", UserscriptGmArgs(url = "javascript:alert(1)")),
            GmDenialReason.CONNECT_INVALID_TARGET,
        )
        assertFalse(badTarget.detail.contains("javascript"))
        assertDeniedReason(
            call(session, "s-1", "c2", "GM_xmlhttpRequest", UserscriptGmArgs(url = "https://user:pass@allowed.example.com/")),
            GmDenialReason.CONNECT_INVALID_TARGET,
        )
        val badMethod = denied(
            call(
                session, "s-1", "c3", "GM_xmlhttpRequest",
                UserscriptGmArgs(url = "https://allowed.example.com/", method = "TRACE"),
            ),
        )
        assertEquals(UserscriptGmFailureCode.INVALID_ARGS, badMethod.code)
        assertTrue(engine.pendingNetworkRequests().isEmpty())
    }

    @Test
    fun `resources are served only when declared and provided`() {
        val engine = engine()
        install(
            engine, "s-1", "One", listOf("GM_getResourceText", "GM_getResourceURL"),
            extra = listOf(
                "@resource logo https://cdn.example.com/logo.png",
                "@resource style https://cdn.example.com/style.css",
            ),
        )
        val session = open(engine)
        assertTrue(engine.provideResourceBody("s-1", "style", "body { color: blue }"))
        assertFalse(engine.provideResourceBody("s-1", "undeclared", "x"))
        assertFalse(engine.provideResourceBody("missing", "style", "x"))

        assertEquals(
            "body { color: blue }",
            text(call(session, "s-1", "c1", "GM_getResourceText", UserscriptGmArgs(resourceName = "style"))),
        )
        val unavailable = denied(call(session, "s-1", "c2", "GM_getResourceText", UserscriptGmArgs(resourceName = "logo")))
        assertEquals(UserscriptGmFailureCode.RESOURCE_UNAVAILABLE, unavailable.code)

        val undeclared = assertDeniedReason(
            call(session, "s-1", "c3", "GM_getResourceText", UserscriptGmArgs(resourceName = "secret-resource")),
            GmDenialReason.RESOURCE_NOT_DECLARED,
        )
        assertFalse(undeclared.detail.contains("secret-resource"))

        val urlToken = text(call(session, "s-1", "c4", "GM_getResourceURL", UserscriptGmArgs(resourceName = "logo")))
        assertEquals("hyperdm-resource:s-1/logo", urlToken)
        assertDeniedReason(
            call(session, "s-1", "c5", "GM_getResourceURL", UserscriptGmArgs(resourceName = "secret-resource")),
            GmDenialReason.RESOURCE_NOT_DECLARED,
        )
    }

    @Test
    fun `addStyle returns a bounded token and is tracked per script`() {
        val engine = engine()
        install(engine, "s-1", "One", listOf("GM_addStyle"))
        val session = open(engine)
        val first = text(call(session, "s-1", "c1", "GM_addStyle", UserscriptGmArgs(css = "body { color: red }")))
        val second = text(call(session, "s-1", "c2", "GM_addStyle", UserscriptGmArgs(css = ".x { display: none }")))
        assertEquals("hyperdm-style-s-1-1", first)
        assertEquals(19, first.length)
        assertEquals("hyperdm-style-s-1-2", second)
        assertEquals(2, engine.styleTokens("s-1").size)
        assertEquals("body { color: red }".length, engine.styleTokens("s-1").first().charCount)
        // Missing CSS is an invalid-args failure, not a denial.
        val missing = denied(call(session, "s-1", "c3", "GM_addStyle", UserscriptGmArgs()))
        assertEquals(UserscriptGmFailureCode.INVALID_ARGS, missing.code)
        // CSS beyond the runtime cap is rejected at the protocol boundary: the frame is dropped
        // before any state effect and the host gets no reply command.
        val tooBig = call(
            session, "s-1", "c4", "GM_addStyle",
            UserscriptGmArgs(css = "a".repeat(UserscriptRuntimeLimits.MAX_STYLE_CHARS + 1)),
        )
        assertTrue(tooBig.isEmpty())
        assertEquals(2, engine.styleTokens("s-1").size)
    }

    @Test
    fun `GM_info returns static metadata only when granted`() {
        val engine = engine()
        install(engine, "s-1", "Info Script", listOf("GM_info"), extra = listOf("@author Tester"))
        val session = open(engine)
        val fields = (result(call(session, "s-1", "c1", "GM_info")).value as UserscriptWireValue.Fields).fields
        assertEquals("Info Script", fields["name"])
        assertEquals("hyperdm-test", fields["namespace"])
        assertEquals("1.0.0", fields["version"])
        assertEquals("Tester", fields["author"])
        assertEquals("document-idle", fields["runAt"])
        assertEquals("GM_info", fields["grants"])
        assertFalse(fields.containsKey("match"))
        assertFalse(fields.containsKey("url"))

        install(engine, "s-2", "NoInfo", listOf("none"))
        val deniedSession = open(engine, sessionId = "tab-2")
        assertDeniedReason(call(deniedSession, "s-2", "c1", "GM_info"), GmDenialReason.GRANT_NONE)
    }

    @Test
    fun `GM_log appends redacted lines to the buffer only when granted`() {
        val engine = engine()
        install(engine, "s-1", "One", listOf("GM_log"))
        val session = open(engine)
        assertTrue(
            result(
                call(
                    session, "s-1", "c1", "GM_log",
                    UserscriptGmArgs(value = "loaded https://example.com/p?token=SECRET123"),
                ),
            ).ok,
        )
        val entry = engine.logBuffer.entries().single()
        assertEquals("s-1", entry.scriptId)
        assertEquals(UserscriptLogLevel.LOG, entry.level)
        assertFalse(entry.message.contains("SECRET123"))
        assertFalse(entry.message.contains("token="))
        assertTrue(entry.message.contains("https://example.com/p?"))

        install(engine, "s-2", "Two", listOf("none"))
        val deniedSession = open(engine, sessionId = "tab-2")
        assertDeniedReason(
            call(deniedSession, "s-2", "c1", "GM_log", UserscriptGmArgs(value = "nope")),
            GmDenialReason.GRANT_NONE,
        )
        assertEquals(1, engine.logBuffer.size)
    }

    @Test
    fun `menu commands register invoke unregister and are capped`() {
        val engine = engine()
        install(
            engine, "s-1", "One",
            listOf("GM_registerMenuCommand", "GM_unregisterMenuCommand"),
        )
        val session = open(engine)
        val commandId = text(
            call(session, "s-1", "c1", "GM_registerMenuCommand", UserscriptGmArgs(caption = "Run helper", accessKey = "r")),
        )
        assertEquals("cmd1", commandId)
        val registered = engine.menuCommands("s-1").single()
        assertEquals("Run helper", registered.caption)
        assertEquals("r", registered.accessKey)

        val invoke = engine.invokeMenuCommand("tab-1", "s-1", commandId)
        assertNotNull(invoke)
        assertEquals(commandId, invoke!!.commandId)
        assertEquals("tab-1", invoke.sessionId)
        assertNull(engine.invokeMenuCommand("tab-1", "s-1", "cmd999"))
        assertNull(engine.invokeMenuCommand("missing-tab", "s-1", commandId))

        assertTrue(
            result(
                call(session, "s-1", "c2", "GM_unregisterMenuCommand", UserscriptGmArgs(commandId = commandId)),
            ).ok,
        )
        assertTrue(engine.menuCommands("s-1").isEmpty())
        assertNull(engine.invokeMenuCommand("tab-1", "s-1", commandId))
        val missing = denied(call(session, "s-1", "c3", "GM_unregisterMenuCommand", UserscriptGmArgs(commandId = "cmd1")))
        assertEquals(UserscriptGmFailureCode.NOT_FOUND, missing.code)

        // Blank captions are rejected; the registration limit is enforced.
        val blank = denied(call(session, "s-1", "c4", "GM_registerMenuCommand", UserscriptGmArgs(caption = "   ")))
        assertEquals(UserscriptGmFailureCode.INVALID_ARGS, blank.code)
        for (index in 0 until UserscriptRuntimeLimits.MAX_MENU_COMMANDS_PER_SCRIPT) {
            assertTrue(
                result(call(session, "s-1", "r$index", "GM_registerMenuCommand", UserscriptGmArgs(caption = "Item $index"))).ok,
            )
        }
        val overLimit = denied(call(session, "s-1", "r-over", "GM_registerMenuCommand", UserscriptGmArgs(caption = "Too many")))
        assertEquals(UserscriptGmFailureCode.INVALID_ARGS, overLimit.code)
        assertEquals(UserscriptRuntimeLimits.MAX_MENU_COMMANDS_PER_SCRIPT, engine.menuCommands("s-1").size)
    }

    @Test
    fun `calls from a paused or unknown script are refused`() {
        val engine = engine()
        install(engine, "s-1", "One", listOf("GM_getValue"))
        val session = open(engine)
        engine.pauseScript("s-1")
        val paused = denied(call(session, "s-1", "c1", "GM_getValue", UserscriptGmArgs(key = "k")))
        assertEquals(UserscriptGmFailureCode.SCRIPT_UNAVAILABLE, paused.code)
        val unknown = denied(call(session, "s-missing", "c2", "GM_getValue", UserscriptGmArgs(key = "k")))
        assertEquals(UserscriptGmFailureCode.SCRIPT_UNAVAILABLE, unknown.code)
        assertNull(engine.invokeMenuCommand("tab-1", "s-1", "cmd1"))
    }

    @Test
    fun `malformed host messages are ignored`() {
        val engine = engine()
        install(engine, "s-1", "One", listOf("GM_getValue"))
        open(engine)
        val outcome = engine.onHostMessage("tab-1", "{\"v\":1,\"type\":\"gm.call\"")
        assertFalse(outcome.accepted)
        assertTrue(outcome.commands.isEmpty())
        assertFalse(engine.onHostMessage("missing-tab", "{}").accepted)
        val wrongVersion = engine.onHostMessage(
            "tab-1",
            "{\"v\":2,\"type\":\"gm.call\",\"scriptId\":\"s-1\",\"callId\":\"c1\",\"api\":\"GM_getValue\",\"args\":{\"key\":\"k\"}}",
        )
        assertFalse(wrongVersion.accepted)
        assertTrue(wrongVersion.commands.isEmpty())
    }

    @Test
    fun `log and lifecycle messages update the log buffer with attribution`() {
        val engine = engine()
        install(engine, "s-1", "One", listOf("none"))
        val session = open(engine)
        session.onHostMessage(
            UserscriptRuntimeProtocol.encodeHostMessage(UserscriptLogMessage("s-1", UserscriptLogLevel.WARN, "warn line")),
        )
        session.onHostMessage(
            UserscriptRuntimeProtocol.encodeHostMessage(UserscriptLogMessage("s-1", UserscriptLogLevel.INFO, "info line")),
        )
        session.onHostMessage(
            UserscriptRuntimeProtocol.encodeHostMessage(UserscriptScriptError("s-1", "TypeError: boom")),
        )
        session.onHostMessage(
            UserscriptRuntimeProtocol.encodeHostMessage(UserscriptScriptStarted("s-1")),
        )
        session.onHostMessage(
            UserscriptRuntimeProtocol.encodeHostMessage(UserscriptScriptStopped("s-1")),
        )
        val entries = engine.logBuffer.entries()
        assertEquals(listOf("warn line", "info line", "TypeError: boom", "script finished"), entries.map { it.message })
        assertEquals(
            listOf(UserscriptLogLevel.WARN, UserscriptLogLevel.INFO, UserscriptLogLevel.ERROR, UserscriptLogLevel.DEBUG),
            entries.map { it.level },
        )
        assertTrue(entries.all { it.scriptId == "s-1" })
    }
}
