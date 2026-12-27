package com.hyperdm.browser.userscript

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static contract checks for the userscript content-script host asset.
 *
 * These are asset-level source checks only: there is no JS runtime in the JVM test suite, so
 * they cannot prove GeckoView content-script injection, CSP compliance or JS execution on a
 * device. They guard the strict-CSP/zero-privilege contract against creep.
 */
class UserscriptHostScriptAssetTest {
    private fun asset(relative: String): String {
        var directory: Path? = Paths.get("").toAbsolutePath()
        while (directory != null) {
            val file = directory.resolve(relative)
            if (Files.isRegularFile(file)) return Files.readString(file)
            directory = directory.parent
        }
        error("Missing asset: $relative")
    }

    private fun source(): String = asset("browser/src/main/assets/extensions/hyperdm/userscript-host.js")

    /** Drops whole-line `//` comments so documentation prose is not confused with code. */
    private fun codeOnly(source: String): String = source.lineSequence()
        .filterNot { it.trimStart().startsWith("//") }
        .joinToString("\n")

    @Test
    fun `host script avoids dynamic code and HTML injection APIs`() {
        val code = codeOnly(source())
        val forbidden = listOf(
            "eval(",
            "new Function",
            "Function(",
            "innerHTML",
            "outerHTML",
            "insertAdjacentHTML",
            "insertAdjacentText",
            "document.write",
            "document.writeln",
            "srcdoc",
            "createContextualFragment",
            "javascript:",
            "setTimeout(\"",
            "setTimeout('",
            "setInterval(",
            "import(",
            "<script",
        )
        for (token in forbidden) {
            assertFalse("Forbidden token in userscript-host.js code: $token", code.contains(token))
        }
        assertFalse("Inline style assignment is not allowed", Regex("\\.style\\b").containsMatchIn(code))
        assertFalse("Inline event handler property is not allowed", Regex("\\.on[a-z]+\\s*=").containsMatchIn(code))
    }

    @Test
    fun `style injection is limited to one text-only style element`() {
        val code = codeOnly(source())
        val createMatches = Regex("document\\.createElement\\(([^)]*)\\)").findAll(code).toList()
        assertEquals("Only the GM_addStyle element may be created", 1, createMatches.size)
        assertEquals("'style'", createMatches.single().groupValues[1].trim())
        val attributeNames = Regex("setAttribute\\(([^,]+),").findAll(code).map { it.groupValues[1].trim() }.toList()
        assertTrue("Style element must be tagged", attributeNames.isNotEmpty())
        for (name in attributeNames) {
            assertTrue(
                "Only data-hyperdm-* attributes are set, found: $name",
                name.startsWith("'data-hyperdm-") && name.endsWith("'"),
            )
        }
        assertTrue("Style content must be assigned as text", code.contains(".textContent = css"))
    }

    @Test
    fun `host script never touches page-context or page-messaging primitives`() {
        val code = codeOnly(source())
        val forbidden = listOf(
            "unsafeWindow",
            "wrappedJSObject",
            "exportFunction",
            "cloneInto",
            "CustomEvent",
            "dispatchEvent(",
            "BroadcastChannel",
            "document.cookie",
            "localStorage",
            "sessionStorage",
            "indexedDB",
            "navigator.clipboard",
            "window.open(",
            "location.href",
            "browser.tabs.sendMessage",
            "browser.runtime.sendMessage",
        )
        for (token in forbidden) {
            assertFalse("Page-context or page-channel token in userscript-host.js: $token", code.contains(token))
        }
        // The only `postMessage` is the extension messaging port, never a page/window target.
        val postMessageTargets = Regex("([A-Za-z_$][A-Za-z0-9_$]*)\\.postMessage\\(")
            .findAll(code)
            .map { it.groupValues[1] }
            .toSet()
        assertEquals(setOf("port"), postMessageTargets)
    }

    @Test
    fun `host script performs no network access of its own`() {
        val code = codeOnly(source())
        val forbidden = listOf("fetch(", "XMLHttpRequest", "WebSocket", "EventSource", "sendBeacon")
        for (token in forbidden) {
            assertFalse("Network token in userscript-host.js: $token", code.contains(token))
        }
        // The only native channel is the dedicated userscript port.
        assertTrue(code.contains("browser.runtime.connectNative('hyperdm', { name: PORT_NAME })"))
        assertTrue(code.contains("var PORT_NAME = 'userscript'"))
        assertTrue(code.contains("var ENVELOPE_KIND = 'userscript'"))
        assertTrue(code.contains("'use strict'"))
    }

    @Test
    fun `host script mirrors the closed GM API allowlist and protocol version`() {
        val code = codeOnly(source())
        assertEquals(1, Regex("PROTOCOL_VERSION = 1").findAll(code).count())
        val allowedBlock = Regex("var ALLOWED_APIS = \\{([^}]*)\\}").find(code)
        assertTrue("ALLOWED_APIS block missing", allowedBlock != null)
        val names = Regex("([A-Za-z_][A-Za-z0-9_]*)\\s*:\\s*true")
            .findAll(allowedBlock!!.groupValues[1])
            .map { it.groupValues[1] }
            .toList()
        assertEquals(GmApi.entries.map { it.canonicalName }.sorted(), names.sorted())
        // Only names both allowlisted and listed in the inject command are bridged.
        assertTrue(code.contains("ALLOWED_APIS[name] !== true"))
        assertTrue(code.contains("buildApi(state, injection.allowedApiNames)"))
    }

    @Test
    fun `host script fails closed without an executor and never evaluates script source`() {
        val code = codeOnly(source())
        assertTrue(code.contains("globalThis.__hyperdmUserscriptExecutor"))
        assertTrue(code.contains("executor_unavailable"))
        // The source is handed to the executor; this file has no script-compilation call.
        assertTrue(code.contains("code: state.injection.code"))
        assertFalse(Regex("\\b(execScript|tabs\\.executeScript)\\b").containsMatchIn(code))
    }

    @Test
    fun `host script bounds in-flight calls and tears down cleanly`() {
        val code = codeOnly(source())
        assertTrue(code.contains("pendingCount(state) >= state.options.maxInFlightCalls"))
        assertTrue(code.contains("timeout: no response from the app"))
        assertTrue(code.contains("function teardown(scriptId, code)"))
        assertTrue(code.contains("failAllPending(state"))
        assertTrue(code.contains("state.stopped = true"))
        assertTrue(code.contains("scripts.delete(scriptId)"))
        assertTrue(code.contains("removeChild(element)"))
    }

    @Test
    fun `host script handles every app command type and answers ping`() {
        val code = codeOnly(source())
        for (type in listOf("'inject'", "'remove'", "'clear'", "'menu.invoke'", "'gm.result'", "'ping'")) {
            assertTrue("Command handler missing for $type", code.contains("case $type:"))
        }
        assertTrue(code.contains("type: 'host.ready'"))
        assertTrue(code.contains("type: 'host.pong'"))
        assertTrue(code.contains("type: 'script.started'"))
        assertTrue(code.contains("type: 'script.stopped'"))
        assertTrue(code.contains("type: 'script.error'"))
        assertTrue(code.contains("type: 'gm.call'"))
        assertTrue(code.contains("type: 'log'"))
    }
}
