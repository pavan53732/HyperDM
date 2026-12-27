package com.hyperdm.browser.autofill

import com.hyperdm.core.vault.PasswordVaultRepository
import com.hyperdm.core.vault.VaultEntry
import com.hyperdm.core.vault.VaultMatchPolicy
import java.util.UUID
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Native transport from the bridge to the extension content script in one tab.
 *
 * Implementations forward [message] (already-serialized JSON) to the `autofill-document` port
 * belonging to that tab's current document and return whether it was delivered. The transport
 * must never log the message: outbound `fill` messages carry credential values.
 */
fun interface AutofillTransport {
    suspend fun post(tabId: String, message: String): Boolean
}

/**
 * Origin-strict GeckoView autofill bridge (catalog 2.13.3).
 *
 * Owns the native half of the `autofill.js` protocol: strict envelope validation, per-tab
 * document identity, origin-strict vault offering and fill dispatch. It deliberately contains no
 * vault storage, no save/update prompt UI and no Android Autofill Framework adapter (those are
 * W13-08 / W13-09): it only consumes the `:core` [PasswordVaultRepository] contract.
 *
 * ## Security invariants
 *  - The page URL and top-level flag come from [AutofillPageContext], which the native wiring
 *    resolves from the GeckoView session/sender -- never from a value sent by page JavaScript.
 *  - A fill is only dispatched for the exact tab document that handshaked with
 *    [AutofillBridgeMessage.Inbound.DocumentReady] and only when the vault entry's origin is
 *    identical to the active document origin.
 *  - Only username and current-password fields are filled; `newPassword` fields are detected
 *    and reported but never written with a saved credential.
 *  - Capture on form submit reports the typed login credential (`formSubmitted`) or the typed
 *    signup / change-password credential (`newPasswordSubmitted`, W13-12) for the exact active
 *    HTTPS document. GeckoView's autofill hints never emit `newPassword`, so the page-side
 *    classification in `autofill.js` is the only source for those fields.
 *  - Nothing in this class logs, prints or emits credential values, page URLs or page content.
 *    Every public operation returns an [AutofillResult]; no public function throws.
 */
class AutofillBridge(
    private val vault: PasswordVaultRepository,
    private val transport: AutofillTransport,
    private val originPolicy: AutofillOriginPolicy = AutofillOriginPolicy(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val requestIdSource: () -> String = { "req-" + UUID.randomUUID().toString().replace("-", "") },
    private val maxTrackedTabs: Int = DEFAULT_MAX_TRACKED_TABS,
    private val maxPendingFills: Int = DEFAULT_MAX_PENDING_FILLS,
) {
    init {
        require(maxTrackedTabs >= 1) { "maxTrackedTabs must be >= 1" }
        require(maxPendingFills >= 1) { "maxPendingFills must be >= 1" }
    }

    private val lock = Any()
    private val documents = LinkedHashMap<String, ActiveDocument>()
    private val pendingFills = LinkedHashMap<String, PendingFill>()

    private val _events = MutableSharedFlow<AutofillEvent>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * Detection, dispatch and acknowledgement events for the prompt UI (W13-08). Events never
     * contain credential values, page URLs or page content.
     */
    val events: SharedFlow<AutofillEvent> = _events.asSharedFlow()

    private val _captures = MutableSharedFlow<AutofillCapture>(
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * Credentials typed into a submitted login form on an active, HTTPS document, for the
     * app-layer save/update prompt (W13-08). Unlike [events], these carry the password typed by
     * the user; they are never logged or persisted by this package.
     */
    val captures: SharedFlow<AutofillCapture> = _captures.asSharedFlow()

    /**
     * Handles one raw message from the extension content script.
     *
     * [context] must be resolved natively for the sending session. Returns a typed outcome or a
     * fixed-token failure; never throws. Rejections are reported back to the page as a
     * `rejected` message carrying only the error token.
     */
    suspend fun handleInbound(raw: String, context: AutofillPageContext): AutofillResult<AutofillInboundOutcome> {
        if (!isValidTabId(context.tabId)) return AutofillResult.Failure(AutofillError.INVALID_TOKEN)
        val result = try {
            when (val parsed = AutofillBridgeCodec.parseInbound(raw)) {
                is AutofillResult.Failure -> parsed
                is AutofillResult.Success -> when (val message = parsed.value) {
                    is AutofillBridgeMessage.Inbound.DocumentReady -> onDocumentReady(message, context)
                    is AutofillBridgeMessage.Inbound.FormDetected -> onFormDetected(message, context)
                    is AutofillBridgeMessage.Inbound.FillAcknowledged -> onFillAcknowledged(message, context)
                    is AutofillBridgeMessage.Inbound.FormSubmitted -> onFormSubmitted(message, context)
                    is AutofillBridgeMessage.Inbound.NewPasswordSubmitted ->
                        onNewPasswordSubmitted(message, context)
                }
            }
        } catch (failure: AutofillProtocolException) {
            AutofillResult.Failure(failure.error)
        } catch (_: Exception) {
            AutofillResult.Failure(AutofillError.INTERNAL_ERROR)
        }
        if (result is AutofillResult.Failure) {
            notifyRejected(context.tabId, result.error)
        }
        return result
    }

    /**
     * Drops the active document and pending fills for a tab when a navigation starts. The next
     * document must handshake with `documentReady` before it can report forms or receive a fill.
     */
    fun onNavigationStarted(tabId: String) {
        synchronized(lock) { forgetTab(tabId) }
    }

    /** Drops all state for a closed tab. */
    fun onTabClosed(tabId: String) {
        synchronized(lock) { forgetTab(tabId) }
    }

    /** Drops all tracked documents and pending fills. */
    fun clear() {
        synchronized(lock) {
            documents.clear()
            pendingFills.clear()
        }
    }

    /**
     * Recomputes origin-matched vault candidates for the tab's active document. Used by the
     * prompt UI after it receives [AutofillEvent.FormDetected] to refresh a chooser.
     */
    suspend fun credentialCandidates(tabId: String): AutofillResult<List<VaultEntry>> {
        if (!isValidTabId(tabId)) return AutofillResult.Failure(AutofillError.INVALID_TOKEN)
        val active = synchronized(lock) { documents[tabId] }
            ?: return AutofillResult.Failure(AutofillError.NO_ACTIVE_DOCUMENT)
        return candidatesForOrigin(active.origin)
    }

    /**
     * Dispatches credential values for [entryId] to the tab's active document.
     *
     * Re-validates the document token and the entry's origin at fill time; an entry offered
     * earlier cannot be filled after the page navigated or after its origin changed. Fills
     * username and current-password fields only. Returns a summary with no credential values.
     */
    suspend fun fill(
        tabId: String,
        documentToken: String,
        entryId: String,
    ): AutofillResult<AutofillFillOutcome> {
        if (!isValidTabId(tabId)) return AutofillResult.Failure(AutofillError.INVALID_TOKEN)
        if (!AutofillProtocol.isDocumentToken(documentToken)) {
            return AutofillResult.Failure(AutofillError.INVALID_TOKEN)
        }
        if (!isValidEntryId(entryId)) return AutofillResult.Failure(AutofillError.INVALID_TOKEN)
        return try {
            val active = synchronized(lock) {
                val document = documents[tabId]
                    ?: return AutofillResult.Failure(AutofillError.NO_ACTIVE_DOCUMENT)
                if (document.documentToken != documentToken) {
                    return AutofillResult.Failure(AutofillError.DOCUMENT_MISMATCH)
                }
                document
            }
            if (!active.origin.isSecure) return AutofillResult.Failure(AutofillError.ORIGIN_NOT_ELIGIBLE)
            val entry = vault.entry(entryId)
                ?: return AutofillResult.Failure(AutofillError.ENTRY_NOT_FOUND)
            if (!originPolicy.entryMatchesOrigin(entry.site, active.origin)) {
                return AutofillResult.Failure(AutofillError.ORIGIN_MISMATCH)
            }
            val fields = when (val targets = buildTargets(active.forms, entry)) {
                is AutofillResult.Failure -> return targets
                is AutofillResult.Success -> targets.value
            }
            val requestId = requestIdSource()
            if (!AutofillProtocol.isRequestId(requestId)) {
                return AutofillResult.Failure(AutofillError.INVALID_TOKEN)
            }
            val payload = AutofillFillPayload(
                requestId = requestId,
                documentToken = active.documentToken,
                fields = fields.fields,
            )
            val encoded = when (
                val encodedMessage = AutofillBridgeCodec.encodeOutbound(
                    AutofillBridgeMessage.Outbound.Fill(payload),
                )
            ) {
                is AutofillResult.Failure -> return encodedMessage
                is AutofillResult.Success -> encodedMessage.value
            }
            val delivered = try {
                transport.post(tabId, encoded)
            } catch (_: Exception) {
                false
            }
            if (!delivered) return AutofillResult.Failure(AutofillError.DELIVERY_FAILED)
            synchronized(lock) {
                // A concurrent navigation may have replaced the document while we were awaiting.
                val current = documents[tabId]
                if (current == null || current.documentToken != active.documentToken) {
                    return AutofillResult.Failure(AutofillError.DOCUMENT_MISMATCH)
                }
                pendingFills["$tabId|$requestId"] = PendingFill(
                    tabId = tabId,
                    requestId = requestId,
                    documentToken = active.documentToken,
                    createdAt = clock(),
                )
                while (pendingFills.size > maxPendingFills) {
                    val eldest = pendingFills.keys.firstOrNull() ?: break
                    pendingFills.remove(eldest)
                }
            }
            // Best-effort usage timestamp; a recording failure never undoes a delivered fill.
            runCatching { vault.markEntryUsed(entryId, clock()) }
            _events.tryEmit(
                AutofillEvent.FillDispatched(
                    tabId = tabId,
                    origin = active.origin,
                    requestId = requestId,
                    entryId = entryId,
                    filledKinds = fields.filledKinds,
                ),
            )
            AutofillResult.Success(
                AutofillFillOutcome(
                    requestId = requestId,
                    tabId = tabId,
                    documentToken = active.documentToken,
                    origin = active.origin,
                    entryId = entryId,
                    filledKinds = fields.filledKinds,
                ),
            )
        } catch (failure: AutofillProtocolException) {
            AutofillResult.Failure(failure.error)
        } catch (_: Exception) {
            AutofillResult.Failure(AutofillError.INTERNAL_ERROR)
        }
    }

    private fun onDocumentReady(
        message: AutofillBridgeMessage.Inbound.DocumentReady,
        context: AutofillPageContext,
    ): AutofillResult<AutofillInboundOutcome> {
        if (!context.isTopLevel) return AutofillResult.Failure(AutofillError.FRAME_NOT_TOP_LEVEL)
        val origin = when (val pageOrigin = originPolicy.pageOrigin(context.pageUrl)) {
            is AutofillResult.Failure -> return pageOrigin
            is AutofillResult.Success -> pageOrigin.value
        }
        synchronized(lock) {
            val existing = documents[context.tabId]
            if (existing != null &&
                existing.documentToken == message.documentToken &&
                existing.origin != origin
            ) {
                // The same document token cannot claim a second origin.
                return AutofillResult.Failure(AutofillError.DOCUMENT_MISMATCH)
            }
            documents.remove(context.tabId)
            documents[context.tabId] = ActiveDocument(
                tabId = context.tabId,
                documentToken = message.documentToken,
                origin = origin,
                forms = emptyList(),
                updatedAt = clock(),
            )
            while (documents.size > maxTrackedTabs) {
                val eldest = documents.keys.firstOrNull() ?: break
                documents.remove(eldest)
            }
            clearPendingForTab(context.tabId)
        }
        return AutofillResult.Success(
            AutofillInboundOutcome.DocumentRegistered(
                AutofillDocumentRegistered(context.tabId, message.documentToken, origin),
            ),
        )
    }

    private suspend fun onFormDetected(
        message: AutofillBridgeMessage.Inbound.FormDetected,
        context: AutofillPageContext,
    ): AutofillResult<AutofillInboundOutcome> {
        if (!context.isTopLevel) return AutofillResult.Failure(AutofillError.FRAME_NOT_TOP_LEVEL)
        val origin = when (val pageOrigin = originPolicy.pageOrigin(context.pageUrl)) {
            is AutofillResult.Failure -> return pageOrigin
            is AutofillResult.Success -> pageOrigin.value
        }
        val active = synchronized(lock) {
            val document = documents[context.tabId]
                ?: return AutofillResult.Failure(AutofillError.NO_ACTIVE_DOCUMENT)
            if (document.documentToken != message.documentToken) {
                return AutofillResult.Failure(AutofillError.DOCUMENT_MISMATCH)
            }
            if (document.origin != origin) {
                // The native page origin changed without a new handshake; refuse the stale document.
                return AutofillResult.Failure(AutofillError.DOCUMENT_MISMATCH)
            }
            val updated = document.copy(forms = message.forms, updatedAt = clock())
            documents[context.tabId] = updated
            updated
        }
        val candidates = when (val matched = candidatesForOrigin(active.origin)) {
            is AutofillResult.Failure -> return matched
            is AutofillResult.Success -> matched.value
        }
        val detection = AutofillDetection(
            tabId = context.tabId,
            documentToken = active.documentToken,
            origin = active.origin,
            forms = active.forms,
            candidates = candidates,
        )
        _events.tryEmit(
            AutofillEvent.FormDetected(
                tabId = detection.tabId,
                documentToken = detection.documentToken,
                origin = detection.origin,
                forms = detection.forms,
                candidates = detection.candidates,
            ),
        )
        return AutofillResult.Success(AutofillInboundOutcome.FormDetection(detection))
    }

    /**
     * Accepts credentials typed into a submitted login form and hands them to [captures] as
     * [AutofillCaptureKind.PASSWORD].
     *
     * Only accepted for the active top-level HTTPS document that handshaked with
     * `documentReady`, for a form that document already reported, and only when that form is a
     * login form: it must offer a username and a current-password field and no `newPassword`
     * field. A signup / change-password form (any `newPassword` field) is refused here and is
     * accepted only through [onNewPasswordSubmitted]. The origin comes from the native page
     * context, never from the page script.
     */
    private fun onFormSubmitted(
        message: AutofillBridgeMessage.Inbound.FormSubmitted,
        context: AutofillPageContext,
    ): AutofillResult<AutofillInboundOutcome> {
        val document = when (
            val resolved = resolveCaptureDocument(message.documentToken, message.formId, context)
        ) {
            is AutofillResult.Failure -> return resolved
            is AutofillResult.Success -> resolved.value
        }
        val form = document.forms.firstOrNull { it.formId == message.formId }
            ?: return AutofillResult.Failure(AutofillError.UNKNOWN_FORM)
        val kinds = form.fields.map { it.kind }
        if (AutofillFieldKind.USERNAME !in kinds ||
            AutofillFieldKind.PASSWORD !in kinds ||
            AutofillFieldKind.NEW_PASSWORD in kinds
        ) {
            return AutofillResult.Failure(AutofillError.CAPTURE_NOT_ELIGIBLE)
        }
        return emitCapture(
            document = document,
            formId = message.formId,
            username = message.username,
            password = message.password,
            kind = AutofillCaptureKind.PASSWORD,
            context = context,
        )
    }

    /**
     * Accepts the credential typed into a submitted signup / change-password form (W13-12) and
     * hands it to [captures] as [AutofillCaptureKind.NEW_PASSWORD].
     *
     * Same document, token and origin preconditions as [onFormSubmitted]. The reported form must
     * offer a username field and at least one `newPassword` field; a plain login form (no
     * `newPassword` field) is refused here and is accepted only through [onFormSubmitted].
     * GeckoView's autofill hints never emit `newPassword`, so this page-side path is the only
     * source for those fields.
     */
    private fun onNewPasswordSubmitted(
        message: AutofillBridgeMessage.Inbound.NewPasswordSubmitted,
        context: AutofillPageContext,
    ): AutofillResult<AutofillInboundOutcome> {
        val document = when (
            val resolved = resolveCaptureDocument(message.documentToken, message.formId, context)
        ) {
            is AutofillResult.Failure -> return resolved
            is AutofillResult.Success -> resolved.value
        }
        val form = document.forms.firstOrNull { it.formId == message.formId }
            ?: return AutofillResult.Failure(AutofillError.UNKNOWN_FORM)
        val kinds = form.fields.map { it.kind }
        if (AutofillFieldKind.USERNAME !in kinds || AutofillFieldKind.NEW_PASSWORD !in kinds) {
            return AutofillResult.Failure(AutofillError.CAPTURE_NOT_ELIGIBLE)
        }
        return emitCapture(
            document = document,
            formId = message.formId,
            username = message.username,
            password = message.password,
            kind = AutofillCaptureKind.NEW_PASSWORD,
            context = context,
        )
    }

    /**
     * Common capture gate: top-level frame, normalized HTTPS origin, and the tab's active
     * document must match the message token and the native origin and must already have
     * reported the form. The returned [ActiveDocument] is an immutable snapshot.
     */
    private fun resolveCaptureDocument(
        documentToken: String,
        formId: String,
        context: AutofillPageContext,
    ): AutofillResult<ActiveDocument> {
        if (!context.isTopLevel) return AutofillResult.Failure(AutofillError.FRAME_NOT_TOP_LEVEL)
        val origin = when (val pageOrigin = originPolicy.pageOrigin(context.pageUrl)) {
            is AutofillResult.Failure -> return pageOrigin
            is AutofillResult.Success -> pageOrigin.value
        }
        if (!origin.isSecure) return AutofillResult.Failure(AutofillError.ORIGIN_NOT_ELIGIBLE)
        return synchronized(lock) {
            val document = documents[context.tabId]
                ?: return AutofillResult.Failure(AutofillError.NO_ACTIVE_DOCUMENT)
            if (document.documentToken != documentToken || document.origin != origin) {
                return AutofillResult.Failure(AutofillError.DOCUMENT_MISMATCH)
            }
            if (document.forms.none { it.formId == formId }) {
                return AutofillResult.Failure(AutofillError.UNKNOWN_FORM)
            }
            AutofillResult.Success(document)
        }
    }

    private fun emitCapture(
        document: ActiveDocument,
        formId: String,
        username: String,
        password: String,
        kind: AutofillCaptureKind,
        context: AutofillPageContext,
    ): AutofillResult<AutofillInboundOutcome> {
        _captures.tryEmit(
            AutofillCapture(
                tabId = context.tabId,
                origin = document.origin,
                username = username,
                password = password,
                kind = kind,
            ),
        )
        return AutofillResult.Success(
            AutofillInboundOutcome.CredentialCaptured(
                tabId = context.tabId,
                origin = document.origin,
                formId = formId,
                username = username,
                kind = kind,
            ),
        )
    }

    private fun onFillAcknowledged(
        message: AutofillBridgeMessage.Inbound.FillAcknowledged,
        context: AutofillPageContext,
    ): AutofillResult<AutofillInboundOutcome> {
        if (!context.isTopLevel) return AutofillResult.Failure(AutofillError.FRAME_NOT_TOP_LEVEL)
        val origin = when (val pageOrigin = originPolicy.pageOrigin(context.pageUrl)) {
            is AutofillResult.Failure -> return pageOrigin
            is AutofillResult.Success -> pageOrigin.value
        }
        synchronized(lock) {
            val document = documents[context.tabId]
                ?: return AutofillResult.Failure(AutofillError.NO_ACTIVE_DOCUMENT)
            if (document.documentToken != message.documentToken || document.origin != origin) {
                return AutofillResult.Failure(AutofillError.DOCUMENT_MISMATCH)
            }
            val key = "${context.tabId}|${message.requestId}"
            val pending = pendingFills[key]
                ?: return AutofillResult.Failure(AutofillError.UNKNOWN_REQUEST)
            if (pending.documentToken != message.documentToken) {
                return AutofillResult.Failure(AutofillError.DOCUMENT_MISMATCH)
            }
            pendingFills.remove(key)
        }
        _events.tryEmit(
            AutofillEvent.FillAcknowledged(
                tabId = context.tabId,
                origin = origin,
                requestId = message.requestId,
                filled = message.filled,
                skipped = message.skipped,
            ),
        )
        return AutofillResult.Success(
            AutofillInboundOutcome.FillAcknowledged(
                tabId = context.tabId,
                origin = origin,
                requestId = message.requestId,
                filled = message.filled,
                skipped = message.skipped,
            ),
        )
    }

    /**
     * Origin-matched vault entries for [origin]: the vault matcher narrows by host, then the
     * strict origin policy rejects scheme, port and any host difference. Entries with neither a
     * username nor a password are not offered.
     */
    private suspend fun candidatesForOrigin(origin: AutofillOrigin): AutofillResult<List<VaultEntry>> {
        return try {
            val matches = vault.entriesForUrl(
                origin.toUrlString(),
                VaultMatchPolicy.EXACT_HOST,
                originPolicy.matcher,
            )
            val candidates = matches
                .map { it.entry }
                .filter { entry ->
                    originPolicy.entryMatchesOrigin(entry.site, origin) &&
                        (entry.username.isNotEmpty() || entry.password.isNotEmpty())
                }
                .distinctBy { it.id }
            AutofillResult.Success(candidates)
        } catch (_: Exception) {
            AutofillResult.Failure(AutofillError.INTERNAL_ERROR)
        }
    }

    /**
     * Builds the fill field list from the detected forms. Username fields receive the saved
     * username; current-password fields receive the saved password; `newPassword` fields are
     * never filled. At most [AutofillProtocol.MAX_FILL_FIELDS] fields are filled.
     */
    private fun buildTargets(
        forms: List<AutofillFormDescriptor>,
        entry: VaultEntry,
    ): AutofillResult<Targets> {
        if (entry.username.length > AutofillProtocol.MAX_USERNAME_CHARS ||
            entry.password.length > AutofillProtocol.MAX_PASSWORD_CHARS
        ) {
            return AutofillResult.Failure(AutofillError.INVALID_VALUE)
        }
        val fields = ArrayList<AutofillFillField>()
        val kinds = ArrayList<AutofillFieldKind>()
        val seenFieldIds = HashSet<String>()
        for (form in forms) {
            for (field in form.fields) {
                if (fields.size >= AutofillProtocol.MAX_FILL_FIELDS) break
                if (!seenFieldIds.add(field.fieldId)) continue
                val value = when (field.kind) {
                    AutofillFieldKind.USERNAME -> entry.username.takeIf { it.isNotEmpty() }
                    AutofillFieldKind.PASSWORD -> entry.password.takeIf { it.isNotEmpty() }
                    AutofillFieldKind.NEW_PASSWORD -> null
                } ?: continue
                fields.add(AutofillFillField(field.fieldId, value))
                kinds.add(field.kind)
            }
        }
        if (fields.isEmpty()) return AutofillResult.Failure(AutofillError.NO_FILL_TARGETS)
        return AutofillResult.Success(Targets(fields, kinds))
    }

    private suspend fun notifyRejected(tabId: String, error: AutofillError) {
        val encoded = AutofillBridgeCodec.encodeOutbound(
            AutofillBridgeMessage.Outbound.Rejected(error),
        ).getOrNull() ?: return
        try {
            transport.post(tabId, encoded)
        } catch (_: Exception) {
            // A page that already went away simply does not receive the rejection.
        }
    }

    private fun forgetTab(tabId: String) {
        documents.remove(tabId)
        clearPendingForTab(tabId)
    }

    private fun clearPendingForTab(tabId: String) {
        val prefix = "$tabId|"
        val iterator = pendingFills.keys.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().startsWith(prefix)) iterator.remove()
        }
    }

    private fun isValidTabId(tabId: String): Boolean =
        tabId.isNotBlank() && tabId.length <= AutofillProtocol.MAX_TAB_ID_CHARS &&
            tabId.none { it.isISOControl() }

    private fun isValidEntryId(entryId: String): Boolean =
        entryId.isNotBlank() && entryId.length <= MAX_ENTRY_ID_CHARS &&
            entryId.none { it.isISOControl() }

    private data class ActiveDocument(
        val tabId: String,
        val documentToken: String,
        val origin: AutofillOrigin,
        val forms: List<AutofillFormDescriptor>,
        val updatedAt: Long,
    ) {
        override fun toString(): String =
            "ActiveDocument(tabId=$tabId, documentToken=$documentToken, origin=$origin, forms=${forms.size})"
    }

    private data class PendingFill(
        val tabId: String,
        val requestId: String,
        val documentToken: String,
        val createdAt: Long,
    )

    private class Targets(
        val fields: List<AutofillFillField>,
        val filledKinds: List<AutofillFieldKind>,
    ) {
        override fun toString(): String = "Targets(fields=${fields.size}, filledKinds=$filledKinds)"
    }

    companion object {
        const val DEFAULT_MAX_TRACKED_TABS = 256
        const val DEFAULT_MAX_PENDING_FILLS = 64
        private const val MAX_ENTRY_ID_CHARS = 128
    }
}
