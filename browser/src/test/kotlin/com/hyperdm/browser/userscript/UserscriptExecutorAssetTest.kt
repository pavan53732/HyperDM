package com.hyperdm.browser.userscript

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static contract checks for the userscript executor asset (`userscript-executor.js`).
 *
 * These are asset-level source checks only: there is no JS runtime in the JVM test suite, so
 * they cannot prove GeckoView content-script CSP compliance or JS execution on a device. They
 * guard the W14-03 execution contract (a request validated defensively, a function scope whose
 * only parameters are the authorized api names plus `console`, no page-principal access, no
 * network and no logging) against creep.
 */
class UserscriptExecutorAssetTest {
    private fun asset(relative: String): String {
        var directory: Path? = Paths.get("").toAbsolutePath()
        while (directory != null) {
            val file = directory.resolve(relative)
            if (Files.isRegularFile(file)) return Files.readString(file)
            directory = directory.parent
        }
        error("Missing asset: $relative")
    }

    private fun source(): String = asset("browser/src/main/assets/extensions/hyperdm/userscript-executor.js")

    private fun manifest(): String = asset("browser/src/main/assets/extensions/hyperdm/manifest.json")

    /** Drops whole-line `//` comments so documentation prose is not confused with code. */
    private fun codeOnly(source: String): String = source.lineSequence()
        .filterNot { it.trimStart().startsWith("//") }
        .joinToString("\n")

    @Test
    fun `executor asset follows the strict-CSP-free ES5 content-script conventions`() {
        val full = source()
        val code = codeOnly(full)
        assertTrue("Outer strict-mode IIFE expected", code.trimStart().startsWith("(function () {"))
        assertTrue("Outer 'use strict' directive expected", code.contains("'use strict';"))
        assertTrue("IIFE must close at end of file", code.trimEnd().endsWith("})();"))
        assertFalse("No let declarations in the ES5 content-script asset", Regex("\\blet\\s+[A-Za-z_$]").containsMatchIn(code))
        assertFalse("No const declarations in the ES5 content-script asset", Regex("\\bconst\\s+[A-Za-z_$]").containsMatchIn(code))
        assertFalse("No arrow functions in the ES5 content-script asset", code.contains("=>"))
        assertEquals("Braces must balance", code.count { it == '{' }, code.count { it == '}' })
        assertEquals("Parens must balance", code.count { it == '(' }, code.count { it == ')' })
        assertEquals("Brackets must balance", code.count { it == '[' }, code.count { it == ']' })
    }

    @Test
    fun `executor registers the host's hook idempotently`() {
        val code = codeOnly(source())
        assertTrue(code.contains("globalThis.__hyperdmUserscriptExecutor"))
        assertTrue(code.contains("typeof globalThis.__hyperdmUserscriptExecutor === 'function'"))
        assertTrue(code.contains("__hyperdmUserscriptExecutorLoaded"))
        assertTrue(code.contains("globalThis.__hyperdmUserscriptExecutor = function (request)"))
        assertEquals(
            "Only the hook definition may assign the executor global",
            1,
            Regex("globalThis\\.__hyperdmUserscriptExecutor\\s*=[^=]").findAll(code).count(),
        )
    }

    @Test
    fun `executor compiles the source in one function scope with only api and console`() {
        val code = codeOnly(source())
        // Exactly one dynamic compilation call, the Function constructor applied with a parameter
        // list built from the validated api names followed by 'console' and the prepared body.
        assertEquals(1, Regex("\\bFunction\\.apply\\(").findAll(code).count())
        assertTrue(code.contains("Function.apply(null, parameters.concat([body]))"))
        assertEquals(1, Regex("Function\\.apply\\(").findAll(code).count())
        assertTrue(code.contains("var parameters = apiNames.concat(['console']);"))
        assertTrue("api names come from the request's own keys", code.contains("var names = Object.keys(api);"))
        assertEquals(1, Regex("var parameters = apiNames\\.concat\\(\\['console'\\]\\);").findAll(code).count())
        assertTrue(
            "The compiled function is invoked with undefined this and only api values plus console",
            code.contains("return factory.apply(undefined, apiValues.concat([scopedConsole]));"),
        )
        assertFalse("No eval call", code.contains("eval("))
        assertFalse("No new Function", code.contains("new Function"))
        assertFalse("No indirect compilation", code.contains("import("))
    }

    @Test
    fun `executor prepends verified requires ahead of the script body`() {
        val code = codeOnly(source())
        assertTrue(code.contains("function validateRequires(requires)"))
        assertTrue(code.contains("Array.isArray(requires)"))
        assertTrue(code.contains("MAX_REQUIRE_ENTRIES"))
        assertTrue(code.contains("if (entry.code.length > MAX_REQUIRE_CHARS) fail('require_too_large');"))
        assertTrue(code.contains("requireBodies.concat([code]).join(REQUIRE_SEPARATOR)"))
        // Strict-mode directive is the first statement of the compiled body.
        assertTrue(code.contains("\"use strict\";\\n"))
        assertTrue(code.contains("var REQUIRE_SEPARATOR = '\\n;\\n';"))
    }

    @Test
    fun `executor validates the whole request shape defensively with fixed-token errors`() {
        val code = codeOnly(source())
        val requiredTokens = listOf(
            "SCRIPT_ID_PATTERN = /^[A-Za-z0-9._-]{1,64}$/",
            "API_NAME_PATTERN = /^[A-Za-z_$][A-Za-z0-9_$]{0,63}$/",
            "MAX_API_NAMES = 16",
            "MAX_CODE_CHARS = 5 * 1024 * 1024",
            "MAX_REQUIRE_CHARS = 1024 * 1024",
            "MAX_REQUIRE_ENTRIES = 64",
            "var CONSOLE_METHODS = ['log', 'info', 'warn', 'error', 'debug'];",
            "FORBIDDEN_API_NAMES",
            "if (!isPlainObject(request)) fail('invalid_request');",
            "fail('invalid_script_id')",
            "fail('invalid_code')",
            "fail('invalid_api')",
            "fail('invalid_api_name')",
            "fail('reserved_api_name')",
            "fail('invalid_api_function')",
            "fail('too_many_api_names')",
            "fail('invalid_requires')",
            "fail('invalid_require')",
            "fail('too_many_requires')",
            "fail('require_too_large')",
            "fail('invalid_console')",
            "fail('invalid_console_method')",
            "throw new Error('userscript_executor: ' + token);",
        )
        for (token in requiredTokens) {
            assertTrue("Missing defensive check in userscript-executor.js: $token", code.contains(token))
        }
        // Every fail() call passes a fixed literal token, never script source, URLs or data.
        val failCalls = Regex("\\bfail\\(([^)]*)\\)").findAll(code)
            .map { it.groupValues[1] }
            .filter { it != "token" }
            .toList()
        assertTrue("fail() calls expected: ${failCalls.size}", failCalls.size >= 15)
        for (argument in failCalls) {
            assertTrue(
                "fail() must receive only a single-quoted literal token, found: $argument",
                Regex("'[a-z_]+'").matches(argument),
            )
        }
        // Console is bridged through a wrapper: never hand the raw console object to user code.
        assertTrue(code.contains("function wrapConsoleMethod(consoleLike, method)"))
        assertTrue(code.contains("scoped[method] = wrapConsoleMethod(consoleLike, method);"))
    }

    @Test
    fun `executor has no page-principal access, page messaging or network of its own`() {
        val code = codeOnly(source())
        val forbidden = listOf(
            "unsafeWindow",
            "wrappedJSObject",
            "exportFunction",
            "cloneInto",
            "CustomEvent",
            "dispatchEvent",
            "BroadcastChannel",
            "postMessage",
            "browser.runtime",
            "browser.tabs",
            "browser.",
            "port.",
            "connectNative",
            "document.",
            "document[",
            ".document",
            "window.",
            ".window",
            "globalThis.window",
            "globalThis.document",
            "globalThis.location",
            "globalThis.self",
            "globalThis.top",
            "globalThis.parent",
            "globalThis.frames",
            "globalThis.browser",
            "document.cookie",
            "localStorage",
            "sessionStorage",
            "indexedDB",
            "navigator.",
            "XMLHttpRequest",
            "fetch(",
            "WebSocket",
            "EventSource",
            "sendBeacon",
            "innerHTML",
            "outerHTML",
            "insertAdjacentHTML",
            "document.write",
            "addEventListener",
            "setTimeout(",
            "setInterval(",
            "importScripts",
        )
        for (token in forbidden) {
            assertFalse("Forbidden page/network/messaging token in userscript-executor.js code: $token", code.contains(token))
        }
        assertFalse("No page-context object access via regex", Regex("(?<![A-Za-z0-9_$])document(?![A-Za-z0-9_$])\\s*[.\\[]").containsMatchIn(code))
        assertFalse("No page-context object access via regex", Regex("(?<![A-Za-z0-9_$])window(?![A-Za-z0-9_$])\\s*[.\\[]").containsMatchIn(code))
        assertFalse("The executor must not write logs of its own", Regex("console\\.(log|info|warn|error|debug)\\s*\\(").containsMatchIn(code))
        assertFalse("The executor must not report to the host through a console/global log helper", Regex("sendLog|sendError|send\\(").containsMatchIn(code))
    }

    @Test
    fun `documented manifest and CSP snippet keeps the executor in the host's content-script entry`() {
        // The exact snippet the Captain/Pavan apply to manifest.json: the executor is listed in the
        // same content_scripts entry as userscript-host.js, ahead of it, and the extension content
        // security policy allows dynamic code generation for this built package only.
        val entryJs = listOf("userscript-executor.js", "userscript-host.js")
        val csp = "script-src 'self' 'unsafe-eval'; object-src 'self';"
        assertTrue(entryJs.indexOf("userscript-executor.js") < entryJs.indexOf("userscript-host.js"))
        assertTrue(csp.startsWith("script-src 'self' 'unsafe-eval'"))
        assertTrue(csp.contains("object-src 'self'"))
        assertFalse("Snippet must not relax object-src", csp.contains("object-src 'unsafe-eval'"))

        // The asset header documents both halves so they cannot drift from the tested snippet.
        val header = source()
        assertTrue(header.contains("\"js\": [\"userscript-executor.js\", \"userscript-host.js\"]"))
        assertTrue(header.contains("\"content_security_policy\": \"$csp\""))
    }

    @Test
    fun `live manifest is consistent whenever it lists the executor`() {
        // Conditional on purpose: manifest.json is Captain-owned. Before the snippet is applied the
        // host still fails closed with executor_unavailable; once the executor is listed, it must
        // come before userscript-host.js in the same entry and the CSP must allow 'unsafe-eval'.
        val manifest = manifest()
        val hostEntries = contentScriptBlocks(manifest).filter { block ->
            Regex("\"userscript-host\\.js\"").containsMatchIn(block)
        }
        val executorEntries = contentScriptBlocks(manifest).filter { block ->
            Regex("\"userscript-executor\\.js\"").containsMatchIn(block)
        }
        if (executorEntries.isEmpty()) return
        assertEquals("Exactly one content_scripts entry lists the executor", 1, executorEntries.size)
        for (entry in hostEntries) {
            assertTrue(
                "Any entry listing userscript-host.js must list the executor in the same entry",
                entry.contains("\"userscript-executor.js\""),
            )
            val jsArray = Regex("\"js\"\\s*:\\s*\\[([^\\]]*)\\]").find(entry)?.groupValues?.get(1).orEmpty()
            val names = Regex("\"([^\"]+)\"").findAll(jsArray).map { it.groupValues[1] }.toList()
            val executorIndex = names.indexOf("userscript-executor.js")
            val hostIndex = names.indexOf("userscript-host.js")
            assertTrue("Executor must be listed in the entry's js array", executorIndex >= 0)
            assertTrue("Executor must load before userscript-host.js", executorIndex < hostIndex)
        }
        assertTrue(
            "manifest.json lists the executor so it must declare a content_security_policy",
            manifest.contains("\"content_security_policy\""),
        )
        val scriptSrc = Regex("\"content_security_policy\"\\s*:\\s*\"([^\"]*)\"").find(manifest)?.groupValues?.get(1).orEmpty()
        assertTrue("script-src must allow 'unsafe-eval'", Regex("script-src[^;]*'unsafe-eval'").containsMatchIn(scriptSrc))
        assertTrue("object-src 'self' must be kept", scriptSrc.contains("object-src 'self'"))
        assertFalse("Script-src must not allow remote code", scriptSrc.contains("http://") || scriptSrc.contains("https://"))
    }

    private fun contentScriptBlocks(manifest: String): List<String> {
        val start = manifest.indexOf("\"content_scripts\"")
        if (start < 0) return emptyList()
        val open = manifest.indexOf('[', start)
        if (open < 0) return emptyList()
        val blocks = mutableListOf<String>()
        var depth = 0
        var blockStart = -1
        var inString = false
        var i = open
        while (i < manifest.length) {
            val ch = manifest[i]
            if (inString) {
                if (ch == '\\') {
                    i += 2
                    continue
                }
                if (ch == '"') inString = false
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> {
                        if (depth == 1 && blockStart < 0) blockStart = i
                        depth++
                    }
                    '}' -> {
                        depth--
                        if (depth == 1 && blockStart >= 0) {
                            blocks += manifest.substring(blockStart, i + 1)
                            blockStart = -1
                        }
                    }
                    '[' -> depth++
                    ']' -> {
                        depth--
                        if (depth == 0) return blocks
                    }
                }
            }
            i++
        }
        return blocks
    }
}
