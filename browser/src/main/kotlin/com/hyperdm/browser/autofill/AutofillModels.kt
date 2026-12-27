package com.hyperdm.browser.autofill

import com.hyperdm.core.vault.VaultEntry

/**
 * Password-manager field roles detected by the content script (catalog 2.13.3).
 *
 * [wireValue] is the exact JSON token used on the JS <-> Kotlin bridge. Detection is pure
 * classification: no field value, name, id or placeholder ever crosses the bridge.
 */
enum class AutofillFieldKind(val wireValue: String) {
    /** Login/account identifier field. */
    USERNAME("username"),

    /** Existing password field (`autocomplete=current-password` or the last/first heuristic). */
    PASSWORD("password"),

    /** New-password field (`autocomplete=new-password` or signup heuristic). Never auto-filled. */
    NEW_PASSWORD("newPassword"),
    ;

    companion object {
        fun fromWire(value: String): AutofillFieldKind? = entries.firstOrNull { it.wireValue == value }
    }
}

/**
 * One detected form field: only the content script's generated opaque [fieldId] and its
 * classified [kind]. No page attribute, label or value is carried.
 */
data class AutofillFieldDescriptor(
    val fieldId: String,
    val kind: AutofillFieldKind,
)

/** One detected form grouping, identified by an opaque [formId]. */
data class AutofillFormDescriptor(
    val formId: String,
    val fields: List<AutofillFieldDescriptor>,
)

/**
 * A credential value bound for one field. [toString] is always redacted so a fill payload can
 * never leak through `toString()`, logging or crash reporting.
 */
data class AutofillFillField(
    val fieldId: String,
    val value: String,
) {
    override fun toString(): String = "AutofillFillField(fieldId=$fieldId, value=<redacted>)"
}

/**
 * The complete native -> page fill payload. Every value is a credential secret, so [toString]
 * renders only counts and identifiers: field values are never included.
 */
data class AutofillFillPayload(
    val requestId: String,
    val documentToken: String,
    val fields: List<AutofillFillField>,
) {
    override fun toString(): String =
        "AutofillFillPayload(requestId=$requestId, documentToken=$documentToken, " +
            "fields=${fields.size} redacted)"
}

/**
 * Normalized origin of a page or vault entry: scheme, normalized ASCII host and effective port.
 * Never contains path, query, fragment, credentials or page content.
 */
data class AutofillOrigin(
    val scheme: String,
    val host: String,
    val port: Int,
) {
    /** Only secure HTTPS origins are eligible for credential offers and fills. */
    val isSecure: Boolean get() = scheme == "https"

    val isDefaultPort: Boolean
        get() = (scheme == "https" && port == 443) || (scheme == "http" && port == 80)

    /** URL form used only for vault lookups; carries no page path or query. */
    fun toUrlString(): String = if (isDefaultPort) "$scheme://$host" else "$scheme://$host:$port"

    override fun toString(): String = toUrlString()
}

/**
 * Native-resolved context for one inbound bridge message.
 *
 * [pageUrl] is the URL of the sending document as known to GeckoView (the session URL, not a
 * value sent by page JavaScript). [isTopLevel] is GeckoView's sender frame classification. Both
 * are trusted inputs supplied by the native wiring; [toString] redacts the URL.
 */
data class AutofillPageContext(
    val tabId: String,
    val pageUrl: String,
    val isTopLevel: Boolean,
) {
    override fun toString(): String =
        "AutofillPageContext(tabId=$tabId, pageUrl=<redacted>, isTopLevel=$isTopLevel)"
}

/** Confirmation returned when a document handshake is accepted. */
data class AutofillDocumentRegistered(
    val tabId: String,
    val documentToken: String,
    val origin: AutofillOrigin,
)

/** Result of an accepted form detection report, including origin-matched vault candidates. */
data class AutofillDetection(
    val tabId: String,
    val documentToken: String,
    val origin: AutofillOrigin,
    val forms: List<AutofillFormDescriptor>,
    val candidates: List<VaultEntry>,
) {
    override fun toString(): String =
        "AutofillDetection(tabId=$tabId, documentToken=$documentToken, origin=$origin, " +
            "forms=${forms.size}, candidates=${candidates.size})"
}

/** Outcome of a dispatched fill request. Contains no credential values. */
data class AutofillFillOutcome(
    val requestId: String,
    val tabId: String,
    val documentToken: String,
    val origin: AutofillOrigin,
    val entryId: String,
    val filledKinds: List<AutofillFieldKind>,
) {
    override fun toString(): String =
        "AutofillFillOutcome(requestId=$requestId, tabId=$tabId, documentToken=$documentToken, " +
            "origin=$origin, entryId=$entryId, filledKinds=$filledKinds)"
}

/** Outcome returned by [AutofillBridge.handleInbound]. */
sealed interface AutofillInboundOutcome {
    data class DocumentRegistered(val registration: AutofillDocumentRegistered) : AutofillInboundOutcome
    data class FormDetection(val detection: AutofillDetection) : AutofillInboundOutcome
    data class FillAcknowledged(
        val tabId: String,
        val origin: AutofillOrigin,
        val requestId: String,
        val filled: Int,
        val skipped: Int,
    ) : AutofillInboundOutcome

    /** A credential form was submitted with typed values; they were handed to [AutofillBridge.captures]. */
    data class CredentialCaptured(
        val tabId: String,
        val origin: AutofillOrigin,
        val formId: String,
        val username: String,
        val kind: AutofillCaptureKind = AutofillCaptureKind.PASSWORD,
    ) : AutofillInboundOutcome {
        override fun toString(): String =
            "CredentialCaptured(tabId=$tabId, origin=$origin, formId=$formId, kind=$kind, " +
                "username=<redacted>)"
    }
}

/**
 * Form shape that produced an [AutofillCapture].
 */
enum class AutofillCaptureKind {
    /** Login form: username + existing password (`formSubmitted`). */
    PASSWORD,

    /**
     * Signup / change-password form: username + at least one `newPassword` field
     * (`newPasswordSubmitted`, W13-12). GeckoView's autofill hints never emit `newPassword`
     * (see `AutofillCompatHelper`), so this page-side capture is the only source for those fields.
     */
    NEW_PASSWORD,
}

/**
 * Credentials captured from a submitted credential form on the active, HTTPS document, for the
 * app-layer save/update prompt (W13-08 / W13-12).
 *
 * [kind] records the form shape: [AutofillCaptureKind.PASSWORD] for a login form and
 * [AutofillCaptureKind.NEW_PASSWORD] for a signup / change-password form. Both reach the same
 * prompt path (`AutofillPromptStateMachine.offer`), which decides SAVE (no entry for the origin
 * and username) or UPDATE (matching entry).
 *
 * Deliberately not part of [AutofillEvent]: those never carry field values, while a save prompt
 * needs the typed password. The value exists only in memory, is never logged or persisted here,
 * and [toString] redacts both username and password. The app layer reads it only through
 * [revealPassword] and passes it straight to `AutofillPromptCredential`.
 */
class AutofillCapture(
    val tabId: String,
    val origin: AutofillOrigin,
    val username: String,
    password: String,
    val kind: AutofillCaptureKind = AutofillCaptureKind.PASSWORD,
) {
    private val secret: String = password

    /** App-layer accessor for the save prompt; never log the result. */
    fun revealPassword(): String = secret

    val hasPassword: Boolean get() = secret.isNotEmpty()

    override fun toString(): String =
        "AutofillCapture(tabId=$tabId, origin=$origin, kind=$kind, username=<redacted>, " +
            "password=<redacted>)"
}

/**
 * Events emitted by [AutofillBridge.events] for the app layer (W13-08 prompt UI and W13-09
 * compatibility layer). No event carries a password, page URL, page content or field value.
 * Candidates are the real `:core` vault contract type whose `toString()` is redacted.
 */
sealed interface AutofillEvent {
    data class FormDetected(
        val tabId: String,
        val documentToken: String,
        val origin: AutofillOrigin,
        val forms: List<AutofillFormDescriptor>,
        val candidates: List<VaultEntry>,
    ) : AutofillEvent {
        override fun toString(): String =
            "FormDetected(tabId=$tabId, documentToken=$documentToken, origin=$origin, " +
                "forms=${forms.size}, candidates=${candidates.size})"
    }

    data class FillDispatched(
        val tabId: String,
        val origin: AutofillOrigin,
        val requestId: String,
        val entryId: String,
        val filledKinds: List<AutofillFieldKind>,
    ) : AutofillEvent

    data class FillAcknowledged(
        val tabId: String,
        val origin: AutofillOrigin,
        val requestId: String,
        val filled: Int,
        val skipped: Int,
    ) : AutofillEvent
}
