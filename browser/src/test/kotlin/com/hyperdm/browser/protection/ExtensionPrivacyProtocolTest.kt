package com.hyperdm.browser.protection

import java.nio.file.Path
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Asset contract only; not proof of Gecko request interception on a device. */
class ExtensionPrivacyProtocolTest {
    private fun text(relative: String): String {
        var directory: Path? = java.nio.file.Paths.get("").toAbsolutePath()
        while (directory != null) {
            val file = directory.resolve(relative)
            if (java.nio.file.Files.isRegularFile(file)) return java.nio.file.Files.readString(file)
            directory = directory.parent
        }
        error("Missing contract source: $relative")
    }

    @Test fun `background routes source provenance to an exact document and awaits its native decision`() {
        val source = text("browser/src/main/assets/extensions/hyperdm/filter.js")
        assertTrue(source.contains("sourceUrl: details.originUrl || details.initiator"))
        assertTrue(source.contains("topDocument ? details.url : null"))
        assertTrue(source.contains("browser.tabs.sendMessage(tabId"))
        assertTrue(source.contains("{ frameId }"))
        assertTrue(source.contains("return requestDocument(details).then"))
        assertTrue(source.contains("Promise.resolve(browser.tabs.sendMessage(tabId"))
        assertFalse(source.contains("const port = browser.runtime.connectNative('hyperdm', { name: 'privacy-router' })"))
        assertTrue(source.contains("id: String(details.requestId"))
        assertTrue(source.contains("'main_document'"))
        assertFalse(source.contains("onBeforeSendHeaders"))
        assertFalse(source.contains("queue.request('filter', request(details))"))
    }

    @Test fun `save data is applied only for an exact top-document reply`() {
        val source = text("browser/src/main/kotlin/com/hyperdm/browser/protection/BrowserExtensionPort.kt")
        assertTrue(source.contains("request.optString(\"type\") == \"main_document\""))
        assertTrue(source.contains("topDocument && saveData && source != null"))
        assertFalse(source.contains("filteringEnabled = message.saveData"))
    }

    @Test fun `document work uses session ports not the selected tab`() {
        val port = text("browser/src/main/kotlin/com/hyperdm/browser/protection/BrowserExtensionPort.kt")
        val browser = text("browser/src/main/kotlin/com/hyperdm/browser/HyperDMBrowser.kt")
        assertTrue(browser.contains("port.sender.session"))
        assertTrue(port.contains("port.sender.session != null"))
        assertTrue(port.contains("MAX_ACTIVE_REQUESTS = 128"))
        assertFalse(port.contains("(Int) -> PageConnection"))
        assertFalse(port.contains("tabManager.selected"))
    }

    @Test fun `one early document port owns native filter and cosmetic actions`() {
        val content = text("browser/src/main/assets/extensions/hyperdm/content.js")
        val cosmetic = text("browser/src/main/assets/extensions/hyperdm/cosmetic.js")
        val manifest = text("browser/src/main/assets/extensions/hyperdm/manifest.json")
        assertTrue(cosmetic.contains("browser.runtime.connectNative('hyperdm', { name: 'privacy-document' })"))
        assertTrue(cosmetic.contains("documentQueue.request('filter', message.request)"))
        assertTrue(cosmetic.contains("queue.request('cosmetic-create'"))
        assertTrue(manifest.contains("\"js\": [\"native-queue.js\", \"cosmetic.js\"]"))
        assertTrue(manifest.contains("\"run_at\": \"document_start\""))
        assertTrue(manifest.contains("nativeMessagingFromContent"))
        assertFalse(content.contains("connectNative"))
        assertFalse(content.contains("requestDocumentCosmeticRules"))
        assertFalse(content.contains("NativeRequestQueue"))
    }
}
