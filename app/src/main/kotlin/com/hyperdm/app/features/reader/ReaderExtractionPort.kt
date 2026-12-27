package com.hyperdm.app.features.reader

import com.hyperdm.browser.reader.ReaderBridgeProtocol
import com.hyperdm.browser.reader.ReaderDocument
import com.hyperdm.browser.reader.ReaderFailure
import com.hyperdm.browser.reader.ReaderJsBridge
import com.hyperdm.browser.reader.ReaderPortBridge
import com.hyperdm.browser.reader.ReaderPortOutcome
import kotlinx.coroutines.CancellationException
import java.util.UUID

/**
 * Outcome of one Reader extraction request (2.1.16).
 *
 * [Extracted.rawMessage] and [Failed.rawMessage] carry the original JSON message so the W14-08
 * [ReaderController.applyBridgeResponse] token flow stays the single owner of tab state. A blind
 * or malformed response yields [Failed] with a null [Failed.rawMessage] and [ReaderFailure.MALFORMED].
 */
sealed interface ReaderExtractionOutcome {

    data class Extracted(
        val document: ReaderDocument,
        val rawMessage: String,
    ) : ReaderExtractionOutcome

    data class Failed(
        val failure: ReaderFailure,
        val rawMessage: String?,
    ) : ReaderExtractionOutcome
}

/**
 * Port between the Reader UI and whatever can run `assets/reader/reader-extract.js` in the active
 * tab. Kept as an interface so the ViewModel is unit-testable with a pure-JVM fake.
 */
interface ReaderExtractionPort {

    /** Requests a Reader extraction for [tabId]; never throws for page failures. */
    suspend fun extract(tabId: String): ReaderExtractionOutcome
}

/**
 * Production Reader extraction adapter backed by [ReaderPortBridge] / [com.hyperdm.browser.reader.ReaderPortChannel].
 *
 * GeckoView 161 exposes no `evaluateJS`, so extraction runs over the extension's `"reader"` native
 * port (`reader-extract.js` + `reader-host.js`). Never logs page URLs or extracted content.
 */
class ReaderPortExtractionAdapter(
    private val bridge: ReaderPortBridge,
) : ReaderExtractionPort {

    override suspend fun extract(tabId: String): ReaderExtractionOutcome =
        when (val outcome = bridge.extract(tabId)) {
            is ReaderPortOutcome.Response -> when (val response = outcome.response) {
                is ReaderBridgeProtocol.Response.Extracted ->
                    ReaderExtractionOutcome.Extracted(response.document, outcome.raw)
                is ReaderBridgeProtocol.Response.Failed ->
                    ReaderExtractionOutcome.Failed(response.failure, outcome.raw)
                is ReaderBridgeProtocol.Response.Invalid ->
                    ReaderExtractionOutcome.Failed(ReaderFailure.MALFORMED, null)
            }
            is ReaderPortOutcome.Timeout,
            is ReaderPortOutcome.Unavailable,
            -> ReaderExtractionOutcome.Failed(ReaderFailure.MALFORMED, null)
        }
}

/**
 * Legacy evaluate-based bridge kept for existing JVM tests.
 *
 * Superseded by [ReaderPortExtractionAdapter] / [ReaderPortBridge] because pinned GeckoView 161
 * exposes no JavaScript evaluation API (`evaluateJS`).
 */
@Deprecated(
    message = "Superseded by ReaderPortExtractionAdapter / ReaderPortBridge over the 'reader' native port.",
    replaceWith = ReplaceWith("ReaderPortExtractionAdapter(bridge)"),
)
class ReaderJsExtractionBridge(
    private val evaluate: suspend (script: String) -> Any?,
    private val scriptSource: String? = null,
    private val requestId: () -> String = { "reader-" + UUID.randomUUID().toString() },
) : ReaderExtractionPort {

    override suspend fun extract(tabId: String): ReaderExtractionOutcome {
        val id = requestId().take(MAX_REQUEST_ID_CHARS)
        val script = ReaderJsBridge.buildExtractionScript(scriptSource, id)
        val raw = try {
            evaluate(script)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: RuntimeException) {
            return ReaderExtractionOutcome.Failed(ReaderFailure.MALFORMED, null)
        }
        val message = when (raw) {
            is String -> raw
            null -> null
            // The script stringifies any non-string reply itself; anything else is not our contract.
            else -> null
        }
        return when (val response = ReaderJsBridge.parseResultMessage(message)) {
            is ReaderBridgeProtocol.Response.Extracted ->
                ReaderExtractionOutcome.Extracted(response.document, message ?: "")
            is ReaderBridgeProtocol.Response.Failed ->
                ReaderExtractionOutcome.Failed(response.failure, message)
            is ReaderBridgeProtocol.Response.Invalid ->
                // Never forward a payload that failed envelope validation.
                ReaderExtractionOutcome.Failed(ReaderFailure.MALFORMED, null)
        }
    }

    private companion object {
        const val MAX_REQUEST_ID_CHARS = 64
    }
}
