package com.hyperdm.browser.translate

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static contract checks for the in-page translation content script.
 *
 * These are asset-level source checks only: they cannot prove GeckoView content-script
 * injection or strict-CSP runtime behaviour on a device. They guard against the forbidden
 * dynamic-code and HTML-injection APIs creeping into the script.
 */
class StrictCspTranslateScriptTest {
    private fun text(relative: String): String {
        var directory: Path? = Paths.get("").toAbsolutePath()
        while (directory != null) {
            val file = directory.resolve(relative)
            if (Files.isRegularFile(file)) return Files.readString(file)
            directory = directory.parent
        }
        error("Missing contract source: $relative")
    }

    private fun script(): String = text("browser/src/main/assets/extensions/hyperdm/translate.js")

    @Test fun `script avoids dynamic code and HTML injection APIs`() {
        val source = script()
        val forbiddenTokens = listOf(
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
            "setAttribute",
            "createElement",
            "createContextualFragment",
            "javascript:",
            "setTimeout(\"",
            "setTimeout('",
            "setInterval(",
            "import(",
        )
        for (token in forbiddenTokens) {
            assertFalse("Forbidden token in translate.js: $token", source.contains(token))
        }
        assertFalse("Inline style assignment is not allowed", Regex("\\.style\\b").containsMatchIn(source))
        assertFalse("Inline event handler property is not allowed", Regex("\\.on[a-z]+\\s*=").containsMatchIn(source))
        assertFalse("Inline <script> markup is not allowed", source.contains("<script"))
    }

    @Test fun `script performs no network access and keeps no persistent page state`() {
        val source = script()
        val forbiddenTokens = listOf(
            "fetch(",
            "XMLHttpRequest",
            "WebSocket",
            "EventSource",
            "sendBeacon",
            "localStorage",
            "sessionStorage",
            "indexedDB",
            "document.cookie",
            "navigator.clipboard",
            "browser.tabs.sendMessage",
            "window.open",
            "location.href",
        )
        for (token in forbiddenTokens) {
            assertFalse("Forbidden token in translate.js: $token", source.contains(token))
        }
        // The only native channel is the dedicated translate port to the HyperDM shell.
        assertTrue(source.contains("browser.runtime.connectNative('hyperdm', { name: 'translate' })"))
        assertTrue(source.contains("'use strict'"))
    }

    @Test fun `script walks text nodes only and skips non prose or editable elements`() {
        val source = script()
        assertTrue(source.contains("document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT"))
        assertTrue(source.contains("node.nodeType !== 3"))
        for (tag in listOf("SCRIPT", "STYLE", "CODE", "PRE", "TEXTAREA", "INPUT", "SELECT", "NOSCRIPT", "SVG")) {
            assertTrue("Skip list must include $tag", source.contains("$tag: true"))
        }
        assertTrue(source.contains("element.isContentEditable === true"))
        assertTrue(source.contains("contenteditable"))
        assertTrue(source.contains(".notranslate, [translate=\"no\"]"))
    }

    @Test fun `script caches original text and restores it without reloading`() {
        val source = script()
        assertTrue(source.contains("original: raw"))
        assertTrue(source.contains("entry.node.nodeValue = entry.original"))
        assertTrue(source.contains("entry.node.nodeValue !== entry.original"))
        assertTrue(source.contains("entry.node.nodeValue = next"))
        assertTrue(source.contains("nodeValue"))
        // Only text-node values are written; no element markup is replaced.
        assertTrue(source.contains("TYPE_RESTORE"))
        assertTrue(source.contains("restoredCount"))
        // The restore handler clears the cache so a later translate re-captures fresh text.
        assertTrue(source.contains("cacheActive = false"))
        assertTrue(source.contains("entries = []"))
    }

    @Test fun `script protocol constants match the Kotlin bridge contract`() {
        val source = script()
        assertTrue(source.contains("var PROTOCOL_VERSION = ${PageTranslateBridge.PROTOCOL_VERSION};"))
        for (type in listOf(
            PageTranslateBridge.TYPE_TRANSLATE,
            PageTranslateBridge.TYPE_APPLY,
            PageTranslateBridge.TYPE_RESTORE,
            PageTranslateBridge.TYPE_BLOCKS,
            PageTranslateBridge.TYPE_APPLIED,
            PageTranslateBridge.TYPE_RESTORED,
            PageTranslateBridge.TYPE_ERROR,
        )) {
            assertTrue("Missing wire type $type", source.contains("'$type'"))
        }
        for (field in listOf(
            "requestId", "sourceLanguage", "targetLanguage", "translations",
            "blocks", "translatedCount", "restoredCount", "code", "pageLanguage", "kind",
        )) {
            assertTrue("Missing wire field $field", source.contains(field))
        }
        assertTrue(source.contains("var MAX_BLOCKS = ${PageTranslateBridge.MAX_BLOCKS};"))
        assertTrue(source.contains("var MAX_BLOCK_CHARS = ${PageTranslateBridge.MAX_BLOCK_CHARS};"))
        assertTrue(source.contains("var MAX_TOTAL_CHARS = 120000;"))
        assertTrue(source.contains("var MAX_TRANSLATION_CHARS = ${PageTranslateBridge.MAX_TRANSLATED_CHARS};"))
        assertTrue(source.contains("var AUTO_LANGUAGE = '${TranslationLanguages.AUTO}';"))
    }

    @Test fun `script validates request ids languages and block counts`() {
        val source = script()
        assertTrue(source.contains("REQUEST_ID_PATTERN.test(trimmed)"))
        assertTrue(source.contains("validLanguage(message.sourceLanguage, true)"))
        assertTrue(source.contains("validLanguage(message.targetLanguage, false)"))
        assertTrue(source.contains("sendError(requestId, 'unsupported_language')"))
        assertTrue(source.contains("sendError(requestId, 'no_text')"))
        assertTrue(source.contains("sendError(null, 'invalid_message')"))
        assertTrue(source.contains("requestId !== activeRequestId"))
        assertTrue(source.contains("Number.isInteger(item.id)"))
        assertTrue(source.contains("translated.length > MAX_TRANSLATION_CHARS"))
        // No text block contents are ever interpolated into DOM markup or logged.
        assertFalse(source.contains("console."))
    }

    @Test fun `script handles only versioned envelopes for the translate port`() {
        val source = script()
        assertTrue(source.contains("envelope.kind !== 'translate'"))
        assertTrue(source.contains("message.v !== PROTOCOL_VERSION"))
        assertTrue(source.contains("port.postMessage({ kind: 'translate', message: message })"))
        assertTrue(source.contains("port.onMessage.addListener(handleEnvelope)"))
    }
}
