package com.hyperdm.browser.autofill

/**
 * Fixed protocol error tokens for the browser autofill bridge.
 *
 * Every failure path in this package returns one of these tokens inside
 * [AutofillResult.Failure]; no public function throws. The tokens are stable wire values: the
 * native shell, the extension script and tests switch on them, and [token] is the only text
 * ever sent back to a page (`rejected` messages) or shown in diagnostics. Tokens never contain
 * URLs, field values, credentials, page content or exception messages.
 */
enum class AutofillError(val token: String) {
    /** Input was not syntactically valid JSON. */
    MALFORMED_JSON("MALFORMED_JSON"),

    /** Input exceeded [AutofillProtocol.MAX_MESSAGE_CHARS]. */
    MESSAGE_TOO_LARGE("MESSAGE_TOO_LARGE"),

    /** Envelope shape was wrong: missing, extra, duplicate or mistyped keys. */
    INVALID_ENVELOPE("INVALID_ENVELOPE"),

    /** `protocol` did not equal [AutofillProtocol.PROTOCOL]. */
    UNSUPPORTED_PROTOCOL("UNSUPPORTED_PROTOCOL"),

    /** `v` was not the supported protocol version. */
    UNSUPPORTED_VERSION("UNSUPPORTED_VERSION"),

    /** `type` was not one of the known message types. */
    UNKNOWN_TYPE("UNKNOWN_TYPE"),

    /** An identifier or token failed its fixed charset/length rule. */
    INVALID_TOKEN("INVALID_TOKEN"),

    /** A collection exceeded its fixed element bound. */
    TOO_MANY_ITEMS("TOO_MANY_ITEMS"),

    /** A field `kind` was not username / password / newPassword. */
    INVALID_FIELD_KIND("INVALID_FIELD_KIND"),

    /** A credential value failed its fixed length bound. */
    INVALID_VALUE("INVALID_VALUE"),

    /** No `documentReady` handshake is active for the tab. */
    NO_ACTIVE_DOCUMENT("NO_ACTIVE_DOCUMENT"),

    /** Message document token or origin did not match the active document. */
    DOCUMENT_MISMATCH("DOCUMENT_MISMATCH"),

    /** The sender is not the tab's top-level document. */
    FRAME_NOT_TOP_LEVEL("FRAME_NOT_TOP_LEVEL"),

    /** The page origin is not eligible for credentials (only secure HTTPS origins are). */
    ORIGIN_NOT_ELIGIBLE("ORIGIN_NOT_ELIGIBLE"),

    /** The saved entry's origin differs from the active page origin. */
    ORIGIN_MISMATCH("ORIGIN_MISMATCH"),

    /** No vault entry exists for the requested id. */
    ENTRY_NOT_FOUND("ENTRY_NOT_FOUND"),

    /** The detected forms contain no field a saved credential may fill. */
    NO_FILL_TARGETS("NO_FILL_TARGETS"),

    /** The native transport refused or failed to deliver the fill message. */
    DELIVERY_FAILED("DELIVERY_FAILED"),

    /** A fill acknowledgement referenced no pending request for this document. */
    UNKNOWN_REQUEST("UNKNOWN_REQUEST"),

    /** A captured-credential report referenced no form detected for the active document. */
    UNKNOWN_FORM("UNKNOWN_FORM"),

    /** The reported form is not a login form that may be offered for saving. */
    CAPTURE_NOT_ELIGIBLE("CAPTURE_NOT_ELIGIBLE"),

    /** The request was rejected to bound work. */
    RATE_LIMITED("RATE_LIMITED"),

    /** An unexpected internal failure was contained and mapped to a typed error. */
    INTERNAL_ERROR("INTERNAL_ERROR"),
    ;

    override fun toString(): String = token
}

/** Result of every bridge operation: either a value or one fixed [AutofillError] token. */
sealed interface AutofillResult<out T> {
    data class Success<T>(val value: T) : AutofillResult<T>
    data class Failure(val error: AutofillError) : AutofillResult<Nothing>

    val isSuccess: Boolean get() = this is Success

    fun getOrNull(): T? = (this as? Success)?.value

    fun errorOrNull(): AutofillError? = (this as? Failure)?.error
}

/** Internal control-flow exception used inside the package; never escapes a public function. */
internal class AutofillProtocolException(val error: AutofillError) : Exception(error.token)
