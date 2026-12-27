package com.hyperdm.browser.userscript

import com.hyperdm.core.userscript.UserscriptRunAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Protocol codec tests: deterministic encoding, strict decoding and malformed-message
 * rejection. The JS host writes and reads the same JSON shapes; the encoder here is the
 * normative description of those shapes.
 */
class UserscriptRuntimeProtocolTest {
    private fun injection(
        scriptId: String = "script-1",
        order: Int = 7,
        allowedApiNames: List<String> = listOf("GM_getValue", "GM_setValue", "GM_log"),
        resourceNames: List<String> = listOf("logo"),
        requires: List<UserscriptProvidedRequire> = listOf(
            UserscriptProvidedRequire("https://cdn.example.com/lib.js", null, "window.__lib = 1;"),
        ),
        lateAttach: Boolean = true,
    ): UserscriptInjection = UserscriptInjection(
        scriptId = scriptId,
        order = order,
        runAt = UserscriptRunAt.DOCUMENT_START,
        phase = UserscriptDocumentPhase.DOCUMENT_START,
        code = "console.log('hi');\n",
        requires = requires,
        resourceNames = resourceNames,
        allowedApiNames = allowedApiNames,
        lateAttach = lateAttach,
    )

    @Test
    fun `inject command round trips through the codec`() {
        val command = UserscriptHostCommand.Inject(
            sessionId = "tab-1",
            injection = injection(),
            options = UserscriptHostOptions(callTimeoutMs = 2500, networkTimeoutMs = 30_000, maxInFlightCalls = 8),
        )
        val encoded = UserscriptRuntimeProtocol.encodeCommand(command)
        val decoded = UserscriptRuntimeProtocol.decodeCommand(encoded)
        assertEquals(command, decoded)
        val inject = decoded as UserscriptHostCommand.Inject
        assertEquals("script-1", inject.injection.scriptId)
        assertEquals(listOf("GM_getValue", "GM_setValue", "GM_log"), inject.injection.allowedApiNames)
        assertEquals("window.__lib = 1;", inject.injection.requires.single().code)
        assertEquals(8, inject.options.maxInFlightCalls)
        assertTrue(encoded.contains("\"v\":1"))
    }

    @Test
    fun `encoding is deterministic for the same command`() {
        val command = UserscriptHostCommand.Inject("tab-1", injection())
        val first = UserscriptRuntimeProtocol.encodeCommand(command)
        val second = UserscriptRuntimeProtocol.encodeCommand(command)
        assertEquals(first, second)
    }

    @Test
    fun `remove menu invoke clear and ping commands round trip`() {
        val commands = listOf(
            UserscriptHostCommand.Remove("tab-1", "script-1", UserscriptHostRemovalReason.PAUSED),
            UserscriptHostCommand.Remove("tab-1", "script-1", UserscriptHostRemovalReason.CLEARED_WITH_DATA),
            UserscriptHostCommand.MenuInvoke("tab-1", "script-1", "cmd3"),
            UserscriptHostCommand.Clear("tab-1"),
            UserscriptHostCommand.Ping("tab-1", "req-9"),
        )
        for (command in commands) {
            val decoded = UserscriptRuntimeProtocol.decodeCommand(UserscriptRuntimeProtocol.encodeCommand(command))
            assertEquals(command, decoded)
        }
    }

    @Test
    fun `gm result commands round trip for every wire value shape`() {
        val values = listOf(
            UserscriptWireValue.Null,
            UserscriptWireValue.Text("a value"),
            UserscriptWireValue.NumberValue(42.0),
            UserscriptWireValue.Bool(true),
            UserscriptWireValue.TextList(listOf("k1", "k2")),
            UserscriptWireValue.Fields(mapOf("name" to "Demo", "version" to "1.0.0")),
        )
        for (value in values) {
            val command = UserscriptHostCommand.GmResult("tab-1", "script-1", "call-1", ok = true, value = value)
            val decoded = UserscriptRuntimeProtocol.decodeCommand(UserscriptRuntimeProtocol.encodeCommand(command))
            assertEquals(command, decoded)
        }
        val failed = UserscriptHostCommand.GmResult(
            "tab-1", "script-1", "call-2", ok = false,
            failure = UserscriptGmFailure(UserscriptGmFailureCode.DENIED, "GRANT_NONE: denied"),
        )
        assertEquals(failed, UserscriptRuntimeProtocol.decodeCommand(UserscriptRuntimeProtocol.encodeCommand(failed)))
    }

    @Test
    fun `host messages round trip through the codec`() {
        val messages = listOf(
            UserscriptHostReady(topFrame = true),
            UserscriptHostPong("req-1"),
            UserscriptScriptStarted("script-1"),
            UserscriptScriptStopped("script-1"),
            UserscriptScriptError("script-1", "TypeError: x is undefined"),
            UserscriptLogMessage("script-1", UserscriptLogLevel.WARN, "careful"),
            UserscriptGmCallMessage(
                "script-1", "call-7", "GM_setValue",
                UserscriptGmArgs(key = "k", value = "v"),
            ),
            UserscriptGmCallMessage(
                "script-1", "call-8", "GM_xmlhttpRequest",
                UserscriptGmArgs(url = "https://api.example.com/v1", method = "POST"),
            ),
        )
        for (message in messages) {
            val decoded = UserscriptRuntimeProtocol.decodeHostMessage(
                UserscriptRuntimeProtocol.encodeHostMessage(message),
            )
            assertEquals(message, decoded)
        }
    }

    @Test
    fun `host message decoding rejects malformed wrong version and unknown types`() {
        val rejected = listOf(
            "",
            "not json",
            "[]",
            "{}",
            "{\"type\":\"host.ready\"}",
            "{\"v\":2,\"type\":\"host.ready\"}",
            "{\"v\":\"1\",\"type\":\"host.ready\"}",
            "{\"v\":1,\"type\":\"host.unknown\"}",
            "{\"v\":1,\"type\":\"host.ready\"} trailing",
            "{\"v\":1,\"type\":\"script.started\"}",
            "{\"v\":1,\"type\":\"script.started\",\"scriptId\":\"bad id\"}",
            "{\"v\":1,\"type\":\"script.started\",\"scriptId\":\"\"}",
            "{\"v\":1,\"type\":\"host.pong\",\"requestId\":\"bad id\"}",
            "{\"v\":1,\"type\":\"log\",\"scriptId\":\"script-1\",\"level\":\"log\"}",
            "{\"v\":1,\"type\":\"log\",\"scriptId\":\"script-1\",\"message\":123}",
            "{\"v\":1,\"type\":\"gm.call\",\"scriptId\":\"script-1\",\"callId\":\"call 1\",\"api\":\"GM_log\",\"args\":{}}",
            "{\"v\":1,\"type\":\"gm.call\",\"scriptId\":\"script-1\",\"callId\":\"call-1\",\"api\":\"GM_log;drop\",\"args\":{}}",
            "{\"v\":1,\"type\":\"gm.call\",\"scriptId\":\"script-1\",\"callId\":\"call-1\",\"api\":\"GM_log\",\"args\":[]}",
            "{\"v\":1,\"type\":\"gm.call\",\"scriptId\":\"script-1\",\"callId\":\"call-1\",\"api\":\"GM_log\",\"args\":{\"key\":5}}",
            "{\"v\":1,\"type\":\"gm.call\",\"scriptId\":\"script-1\",\"callId\":\"call-1\",\"api\":\"GM_log\"}",
        )
        for (raw in rejected) {
            assertNull("Expected rejection for: $raw", UserscriptRuntimeProtocol.decodeHostMessage(raw))
        }
    }

    @Test
    fun `host message decoding enforces size caps`() {
        val hugeLog = "{\"v\":1,\"type\":\"log\",\"scriptId\":\"script-1\",\"level\":\"log\",\"message\":\"" +
            "x".repeat(UserscriptRuntimeProtocol.MAX_LOG_MESSAGE_CHARS + 1) + "\"}"
        assertNull(UserscriptRuntimeProtocol.decodeHostMessage(hugeLog))
        val hugeError = "{\"v\":1,\"type\":\"script.error\",\"scriptId\":\"script-1\",\"message\":\"" +
            "x".repeat(UserscriptRuntimeProtocol.MAX_ERROR_MESSAGE_CHARS + 1) + "\"}"
        assertNull(UserscriptRuntimeProtocol.decodeHostMessage(hugeError))
        val oversizedFrame = "{\"v\":1,\"type\":\"log\",\"scriptId\":\"script-1\",\"level\":\"log\",\"message\":\"" +
            "x".repeat(UserscriptRuntimeProtocol.MAX_HOST_MESSAGE_CHARS) + "\"}"
        assertNull(UserscriptRuntimeProtocol.decodeHostMessage(oversizedFrame))
    }

    @Test
    fun `unknown api names still decode so the permission gate is the single authority`() {
        val raw = "{\"v\":1,\"type\":\"gm.call\",\"scriptId\":\"script-1\",\"callId\":\"call-1\"," +
            "\"api\":\"GM_probeUnknown\",\"args\":{}}"
        val decoded = UserscriptRuntimeProtocol.decodeHostMessage(raw)
        assertNotNull(decoded)
        val call = decoded as UserscriptGmCallMessage
        assertEquals("GM_probeUnknown", call.apiName)
        assertEquals(UserscriptGmArgs(), call.args)
    }

    @Test
    fun `command decoding rejects malformed inject commands`() {
        val rejected = listOf(
            "",
            "nope",
            "{\"v\":1,\"type\":\"inject\"}",
            "{\"v\":1,\"type\":\"unknown\",\"sessionId\":\"tab-1\"}",
            "{\"v\":1,\"type\":\"clear\",\"sessionId\":\"bad id\"}",
            "{\"v\":1,\"type\":\"remove\",\"sessionId\":\"tab-1\",\"scriptId\":\"script-1\",\"reason\":\"nope\"}",
            "{\"v\":1,\"type\":\"ping\",\"sessionId\":\"tab-1\",\"requestId\":\"bad id\"}",
            "{\"v\":2,\"type\":\"clear\",\"sessionId\":\"tab-1\"}",
        )
        for (raw in rejected) {
            assertNull("Expected rejection for: $raw", UserscriptRuntimeProtocol.decodeCommand(raw))
        }
        val good = UserscriptRuntimeProtocol.encodeCommand(
            UserscriptHostCommand.Inject("tab-1", injection()),
        )
        // Wrong phase name.
        assertNull(UserscriptRuntimeProtocol.decodeCommand(good.replace("\"document-start\"", "\"document-sometime\"")))
        // Negative order.
        assertNull(UserscriptRuntimeProtocol.decodeCommand(good.replace("\"order\":7", "\"order\":-1")))
        // Empty code.
        assertNull(UserscriptRuntimeProtocol.decodeCommand(good.replace("\"code\":\"console.log('hi');\\n\"", "\"code\":\"\"")))
        // API name outside the allowlist enum.
        assertNull(UserscriptRuntimeProtocol.decodeCommand(good.replace("\"GM_log\"", "\"GM_not_allowed\"")))
        // Resource name with a path separator.
        assertNull(UserscriptRuntimeProtocol.decodeCommand(good.replace("\"logo\"", "\"../etc\"")))
        // Out-of-range options.
        assertNull(UserscriptRuntimeProtocol.decodeCommand(good.replace("\"maxInFlightCalls\":32", "\"maxInFlightCalls\":0")))
        // Sanity: the untouched command still decodes.
        assertNotNull(UserscriptRuntimeProtocol.decodeCommand(good))
    }

    @Test
    fun `envelope constants match the host asset contract`() {
        assertEquals(1, UserscriptRuntimeProtocol.VERSION)
        assertEquals("userscript", UserscriptRuntimeProtocol.PORT_NAME)
        assertEquals("userscript", UserscriptRuntimeProtocol.ENVELOPE_KIND)
        assertTrue(UserscriptRuntimeProtocol.MAX_COMMAND_CHARS >= UserscriptRuntimeLimits.MAX_SCRIPT_BYTES)
        assertFalse(UserscriptRuntimeProtocol.CALL_ID_REGEX.matches(""))
        assertTrue(UserscriptRuntimeProtocol.CALL_ID_REGEX.matches("call-1_2.3"))
    }
}
