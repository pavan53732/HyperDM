package com.hyperdm.browser.reader

/**
 * Script-side half of the Reader extraction bridge (2.1.16), owned by W14-11.
 *
 * Builds the single JavaScript expression a tab must evaluate to (1) install the
 * `assets/reader/reader-extract.js` content script when its source is supplied and (2) trigger
 * `globalThis.__hyperdmReaderExtract(requestId)` via [ReaderBridgeProtocol.buildTriggerScript].
 *
 * The expression evaluates to the raw `reader-extract-result` JSON message string (or null when
 * the script is absent or throws). Parsing stays on the native side in
 * [parseResultMessage], so no page HTML ever crosses back into the app.
 *
 * Pure Kotlin (no Android/GeckoView types) so it is testable on the JVM.
 */
object ReaderJsBridge {

    /** Envelope kind the content script stamps on every result it posts. */
    const val MESSAGE_KIND_RESULT = "readerResult"

    /**
     * @param scriptSource optional source of `reader-extract.js`; null/blank when the script is
     * already installed in the page (for example by an extension content script).
     * @param requestId bounded request id echoed back in the result message.
     */
    fun buildExtractionScript(scriptSource: String?, requestId: String): String {
        val trigger = ReaderBridgeProtocol.buildTriggerScript(requestId)
        val sb = StringBuilder(trigger.length + (scriptSource?.length ?: 0) + 96)
        sb.append("(function(){")
        if (!scriptSource.isNullOrBlank()) {
            // The asset is a strict-mode IIFE that assigns globalThis.__hyperdmReaderExtract.
            sb.append("try{").append(scriptSource).append("\n;}catch(e){}")
        }
        sb.append("try{var r=").append(trigger).append(';')
        sb.append("return typeof r==='string'?r:JSON.stringify(r);}catch(e){return null;}})()")
        return sb.toString()
    }

    /**
     * Validates the `{ kind: "readerResult", type: "reader-extract-result", v: 1, ... }` envelope
     * the content script documents, then hands the message to [ReaderBridgeProtocol].
     *
     * A message whose `kind` is present but is not `readerResult`, or whose `v` is present but is
     * not the supported version, is rejected as [ReaderBridgeProtocol.Response.Invalid]. Messages
     * without those optional envelope fields are still delegated so a bare `type` message parses.
     * Never throws.
     */
    fun parseResultMessage(raw: String?): ReaderBridgeProtocol.Response {
        if (raw.isNullOrBlank()) return ReaderBridgeProtocol.Response.Invalid("empty")
        val parsed = ReaderJson.parse(raw) ?: return ReaderBridgeProtocol.Response.Invalid("malformed-json")
        val obj = parsed as? Map<*, *> ?: return ReaderBridgeProtocol.Response.Invalid("not-object")
        val kind = obj["kind"]
        if (kind != null && kind != MESSAGE_KIND_RESULT) {
            return ReaderBridgeProtocol.Response.Invalid("unexpected-kind")
        }
        val version = obj["v"]
        if (version != null && version != ReaderBridgeProtocol.VERSION.toLong()) {
            return ReaderBridgeProtocol.Response.Invalid("unsupported-version")
        }
        return ReaderBridgeProtocol.parseResponseJson(raw)
    }
}
