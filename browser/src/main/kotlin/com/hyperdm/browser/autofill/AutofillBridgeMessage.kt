package com.hyperdm.browser.autofill

/**
 * Fixed wire protocol constants shared by the Kotlin bridge and `autofill.js`.
 *
 * The protocol is intentionally additive-hostile: every message has an exact key set, a fixed
 * protocol token and a fixed version, and every collection has a hard bound.
 */
object AutofillProtocol {
    const val PROTOCOL = "hyperdm-autofill"
    const val VERSION = 1L

    /** Native-messaging port name `autofill.js` opens with `runtime.connectNative`. */
    const val PORT_NAME = "hyperdm-autofill"

    /** Maximum size of one inbound bridge message in characters. */
    const val MAX_MESSAGE_CHARS = 16_384

    const val MAX_FORMS = 8
    const val MAX_FIELDS_PER_FORM = 32
    const val MAX_TOTAL_FIELDS = 64
    const val MAX_FILL_FIELDS = 16

    const val MIN_DOCUMENT_TOKEN_CHARS = 16
    const val MAX_DOCUMENT_TOKEN_CHARS = 64
    const val MAX_FORM_ID_CHARS = 32
    const val MAX_FIELD_ID_CHARS = 32
    const val MAX_REQUEST_ID_CHARS = 64

    const val MAX_USERNAME_CHARS = 1024
    const val MAX_PASSWORD_CHARS = 4096

    /** Largest accepted tab identifier (HashMap key only; never sent to the page). */
    const val MAX_TAB_ID_CHARS = 128

    private val TOKEN_REGEX = Regex("[A-Za-z0-9_-]+")
    private val ID_REGEX = Regex("[A-Za-z0-9_-]{1,32}")

    fun isDocumentToken(value: String): Boolean =
        value.length in MIN_DOCUMENT_TOKEN_CHARS..MAX_DOCUMENT_TOKEN_CHARS && TOKEN_REGEX.matches(value)

    fun isRequestId(value: String): Boolean =
        value.length in 1..MAX_REQUEST_ID_CHARS && TOKEN_REGEX.matches(value)

    fun isFormId(value: String): Boolean = ID_REGEX.matches(value)

    fun isFieldId(value: String): Boolean = ID_REGEX.matches(value)
}

/**
 * The typed JS <-> Kotlin autofill bridge message contract (plan Section C: `AutofillBridgeMessage`).
 *
 * Inbound messages carry no credentials and no page content: only the opaque document token,
 * opaque field/form ids, classified field kinds and fill counts. Outbound messages carry only a
 * fill payload (whose `toString` is redacted) or a fixed-token rejection.
 */
sealed interface AutofillBridgeMessage {
    val protocol: String
    val version: Long

    sealed interface Inbound : AutofillBridgeMessage {
        /** Content script announces its per-document random token for the tab's top document. */
        data class DocumentReady(
            val documentToken: String,
        ) : Inbound {
            override val protocol: String get() = AutofillProtocol.PROTOCOL
            override val version: Long get() = AutofillProtocol.VERSION
        }

        /** Content script reports classified fields for each credential form it found. */
        data class FormDetected(
            val documentToken: String,
            val forms: List<AutofillFormDescriptor>,
        ) : Inbound {
            override val protocol: String get() = AutofillProtocol.PROTOCOL
            override val version: Long get() = AutofillProtocol.VERSION
        }

        /** Content script confirms how many fields it filled or skipped; never includes values. */
        data class FillAcknowledged(
            val documentToken: String,
            val requestId: String,
            val filled: Int,
            val skipped: Int,
        ) : Inbound {
            override val protocol: String get() = AutofillProtocol.PROTOCOL
            override val version: Long get() = AutofillProtocol.VERSION
        }

        /**
         * Content script reports the credentials typed into a submitted login form so the app
         * layer can offer to save or update them (W13-08). This is the only inbound message that
         * carries a password; [toString] redacts both values and they are never logged.
         */
        data class FormSubmitted(
            val documentToken: String,
            val formId: String,
            val username: String,
            val password: String,
        ) : Inbound {
            override val protocol: String get() = AutofillProtocol.PROTOCOL
            override val version: Long get() = AutofillProtocol.VERSION

            override fun toString(): String =
                "FormSubmitted(documentToken=$documentToken, formId=$formId, " +
                    "username=<redacted>, password=<redacted>)"
        }

        /**
         * Content script reports the credentials typed into a submitted signup / change-password
         * form (a username plus at least one `newPassword` field) so the app layer can offer to
         * save the new credential (W13-12). GeckoView's autofill hints never emit `newPassword`,
         * so this page-side classification is the only source for those fields. It carries the
         * same privacy rules as [FormSubmitted]: [toString] redacts both values and they are
         * never logged.
         */
        data class NewPasswordSubmitted(
            val documentToken: String,
            val formId: String,
            val username: String,
            val password: String,
        ) : Inbound {
            override val protocol: String get() = AutofillProtocol.PROTOCOL
            override val version: Long get() = AutofillProtocol.VERSION

            override fun toString(): String =
                "NewPasswordSubmitted(documentToken=$documentToken, formId=$formId, " +
                    "username=<redacted>, password=<redacted>)"
        }
    }

    sealed interface Outbound : AutofillBridgeMessage {
        /** Credential fill request for the exact document that handshaked. */
        data class Fill(
            val payload: AutofillFillPayload,
        ) : Outbound {
            override val protocol: String get() = AutofillProtocol.PROTOCOL
            override val version: Long get() = AutofillProtocol.VERSION

            override fun toString(): String = "Fill(payload=$payload)"
        }

        /** Fixed-token rejection; carries no page or credential data. */
        data class Rejected(
            val reason: AutofillError,
        ) : Outbound {
            override val protocol: String get() = AutofillProtocol.PROTOCOL
            override val version: Long get() = AutofillProtocol.VERSION
        }
    }
}

/**
 * Strict envelope parser and serializer for [AutofillBridgeMessage].
 *
 * Parsing rejects malformed JSON, duplicate keys, wrong protocol/version, unknown types, unknown
 * or missing keys, wrong JSON types, invalid token charsets, and oversized collections. It never
 * throws: every rejection is an [AutofillResult.Failure] with a fixed [AutofillError] token.
 */
object AutofillBridgeCodec {

    /** Parses one raw JS message into a validated [AutofillBridgeMessage.Inbound]. */
    fun parseInbound(raw: String): AutofillResult<AutofillBridgeMessage.Inbound> {
        if (raw.length > AutofillProtocol.MAX_MESSAGE_CHARS) {
            return AutofillResult.Failure(AutofillError.MESSAGE_TOO_LARGE)
        }
        return try {
            val root = when (val parsed = AutofillJson.parse(raw)) {
                is AutofillResult.Failure -> return parsed
                is AutofillResult.Success -> parsed.value
            }
            val map = root as? Map<*, *> ?: return AutofillResult.Failure(AutofillError.INVALID_ENVELOPE)
            @Suppress("UNCHECKED_CAST")
            val envelope = map as Map<String, Any?>
            val protocol = requireString(envelope, "protocol", 1, 32, null)
            if (protocol != AutofillProtocol.PROTOCOL) {
                return AutofillResult.Failure(AutofillError.UNSUPPORTED_PROTOCOL)
            }
            val version = requireLong(envelope, "v")
            if (version != AutofillProtocol.VERSION) {
                return AutofillResult.Failure(AutofillError.UNSUPPORTED_VERSION)
            }
            val type = requireString(envelope, "type", 1, 32, null)
            val message: AutofillBridgeMessage.Inbound = when (type) {
                "documentReady" -> parseDocumentReady(envelope)
                "formDetected" -> parseFormDetected(envelope)
                "fillAcknowledged" -> parseFillAcknowledged(envelope)
                "formSubmitted" -> parseFormSubmitted(envelope)
                "newPasswordSubmitted" -> parseNewPasswordSubmitted(envelope)
                else -> throw AutofillProtocolException(AutofillError.UNKNOWN_TYPE)
            }
            AutofillResult.Success(message)
        } catch (failure: AutofillProtocolException) {
            AutofillResult.Failure(failure.error)
        } catch (_: Exception) {
            AutofillResult.Failure(AutofillError.INTERNAL_ERROR)
        }
    }

    /**
     * Serializes an outbound message into the exact JSON shape `autofill.js` validates.
     * Returns [AutofillError.INVALID_TOKEN] if the request id or document token is not valid.
     */
    fun encodeOutbound(message: AutofillBridgeMessage.Outbound): AutofillResult<String> {
        return try {
            val out = StringBuilder()
            out.append('{')
            appendField(out, "protocol", AutofillProtocol.PROTOCOL, first = true)
            out.append(",\"v\":").append(AutofillProtocol.VERSION)
            when (message) {
                is AutofillBridgeMessage.Outbound.Rejected -> {
                    out.append(",\"type\":\"rejected\"")
                    out.append(",\"reason\":")
                    AutofillJson.appendString(out, message.reason.token)
                }
                is AutofillBridgeMessage.Outbound.Fill -> {
                    val payload = message.payload
                    if (!AutofillProtocol.isRequestId(payload.requestId)) {
                        return AutofillResult.Failure(AutofillError.INVALID_TOKEN)
                    }
                    if (!AutofillProtocol.isDocumentToken(payload.documentToken)) {
                        return AutofillResult.Failure(AutofillError.INVALID_TOKEN)
                    }
                    if (payload.fields.isEmpty() || payload.fields.size > AutofillProtocol.MAX_FILL_FIELDS) {
                        return AutofillResult.Failure(AutofillError.TOO_MANY_ITEMS)
                    }
                    out.append(",\"type\":\"fill\"")
                    appendField(out, "requestId", payload.requestId, first = false)
                    appendField(out, "documentToken", payload.documentToken, first = false)
                    out.append(",\"fields\":[")
                    payload.fields.forEachIndexed { index, field ->
                        if (!AutofillProtocol.isFieldId(field.fieldId)) {
                            return AutofillResult.Failure(AutofillError.INVALID_TOKEN)
                        }
                        if (index > 0) out.append(',')
                        out.append('{')
                        appendField(out, "fieldId", field.fieldId, first = true)
                        out.append(',')
                        out.append("\"value\":")
                        AutofillJson.appendString(out, field.value)
                        out.append('}')
                    }
                    out.append(']')
                }
            }
            out.append('}')
            AutofillResult.Success(out.toString())
        } catch (_: Exception) {
            AutofillResult.Failure(AutofillError.INTERNAL_ERROR)
        }
    }

    private fun appendField(out: StringBuilder, key: String, value: String, first: Boolean) {
        if (!first) out.append(',')
        out.append('"').append(key).append("\":")
        AutofillJson.appendString(out, value)
    }

    private fun parseDocumentReady(envelope: Map<String, Any?>): AutofillBridgeMessage.Inbound.DocumentReady {
        requireExactKeys(envelope, setOf("protocol", "v", "type", "documentToken"))
        val token = requireString(
            envelope, "documentToken",
            AutofillProtocol.MIN_DOCUMENT_TOKEN_CHARS, AutofillProtocol.MAX_DOCUMENT_TOKEN_CHARS,
            AutofillProtocol::isDocumentToken, AutofillError.INVALID_TOKEN,
        )
        return AutofillBridgeMessage.Inbound.DocumentReady(token)
    }

    private fun parseFormDetected(envelope: Map<String, Any?>): AutofillBridgeMessage.Inbound.FormDetected {
        requireExactKeys(envelope, setOf("protocol", "v", "type", "documentToken", "forms"))
        val token = requireString(
            envelope, "documentToken",
            AutofillProtocol.MIN_DOCUMENT_TOKEN_CHARS, AutofillProtocol.MAX_DOCUMENT_TOKEN_CHARS,
            AutofillProtocol::isDocumentToken, AutofillError.INVALID_TOKEN,
        )
        val rawForms = requireArray(envelope, "forms", AutofillProtocol.MAX_FORMS)
        val seenForms = HashSet<String>()
        val seenFields = HashSet<String>()
        var totalFields = 0
        val forms = ArrayList<AutofillFormDescriptor>(rawForms.size)
        for (rawForm in rawForms) {
            val formMap = rawForm as? Map<*, *> ?: throw AutofillProtocolException(AutofillError.INVALID_ENVELOPE)
            @Suppress("UNCHECKED_CAST")
            val form = formMap as Map<String, Any?>
            requireExactKeys(form, setOf("formId", "fields"))
            val formId = requireString(
                form, "formId", 1, AutofillProtocol.MAX_FORM_ID_CHARS, AutofillProtocol::isFormId,
                AutofillError.INVALID_TOKEN,
            )
            if (!seenForms.add(formId)) throw AutofillProtocolException(AutofillError.INVALID_ENVELOPE)
            val rawFields = requireArray(form, "fields", AutofillProtocol.MAX_FIELDS_PER_FORM)
            totalFields += rawFields.size
            if (totalFields > AutofillProtocol.MAX_TOTAL_FIELDS) {
                throw AutofillProtocolException(AutofillError.TOO_MANY_ITEMS)
            }
            val fields = ArrayList<AutofillFieldDescriptor>(rawFields.size)
            for (rawField in rawFields) {
                val fieldMap = rawField as? Map<*, *> ?: throw AutofillProtocolException(AutofillError.INVALID_ENVELOPE)
                @Suppress("UNCHECKED_CAST")
                val field = fieldMap as Map<String, Any?>
                requireExactKeys(field, setOf("fieldId", "kind"))
                val fieldId = requireString(
                    field, "fieldId", 1, AutofillProtocol.MAX_FIELD_ID_CHARS, AutofillProtocol::isFieldId,
                    AutofillError.INVALID_TOKEN,
                )
                if (!seenFields.add(fieldId)) throw AutofillProtocolException(AutofillError.INVALID_ENVELOPE)
                val kindToken = requireString(field, "kind", 1, 16, null)
                val kind = AutofillFieldKind.fromWire(kindToken)
                    ?: throw AutofillProtocolException(AutofillError.INVALID_FIELD_KIND)
                fields.add(AutofillFieldDescriptor(fieldId, kind))
            }
            forms.add(AutofillFormDescriptor(formId, fields))
        }
        return AutofillBridgeMessage.Inbound.FormDetected(token, forms)
    }

    private fun parseFillAcknowledged(envelope: Map<String, Any?>): AutofillBridgeMessage.Inbound.FillAcknowledged {
        requireExactKeys(envelope, setOf("protocol", "v", "type", "documentToken", "requestId", "filled", "skipped"))
        val token = requireString(
            envelope, "documentToken",
            AutofillProtocol.MIN_DOCUMENT_TOKEN_CHARS, AutofillProtocol.MAX_DOCUMENT_TOKEN_CHARS,
            AutofillProtocol::isDocumentToken, AutofillError.INVALID_TOKEN,
        )
        val requestId = requireString(
            envelope, "requestId", 1, AutofillProtocol.MAX_REQUEST_ID_CHARS,
            AutofillProtocol::isRequestId, AutofillError.INVALID_TOKEN,
        )
        val filled = requireInt(envelope, "filled", 0..AutofillProtocol.MAX_TOTAL_FIELDS)
        val skipped = requireInt(envelope, "skipped", 0..AutofillProtocol.MAX_TOTAL_FIELDS)
        if (filled + skipped > AutofillProtocol.MAX_TOTAL_FIELDS) {
            throw AutofillProtocolException(AutofillError.INVALID_ENVELOPE)
        }
        return AutofillBridgeMessage.Inbound.FillAcknowledged(token, requestId, filled, skipped)
    }

    private fun parseFormSubmitted(envelope: Map<String, Any?>): AutofillBridgeMessage.Inbound.FormSubmitted {
        requireExactKeys(envelope, setOf("protocol", "v", "type", "documentToken", "formId", "username", "password"))
        val token = requireString(
            envelope, "documentToken",
            AutofillProtocol.MIN_DOCUMENT_TOKEN_CHARS, AutofillProtocol.MAX_DOCUMENT_TOKEN_CHARS,
            AutofillProtocol::isDocumentToken, AutofillError.INVALID_TOKEN,
        )
        val formId = requireString(
            envelope, "formId", 1, AutofillProtocol.MAX_FORM_ID_CHARS,
            AutofillProtocol::isFormId, AutofillError.INVALID_TOKEN,
        )
        // Username may be empty (the page may not have one); the password is never empty.
        val username = requireString(
            envelope, "username", 0, AutofillProtocol.MAX_USERNAME_CHARS,
            null, AutofillError.INVALID_VALUE,
        )
        val password = requireString(
            envelope, "password", 1, AutofillProtocol.MAX_PASSWORD_CHARS,
            null, AutofillError.INVALID_VALUE,
        )
        return AutofillBridgeMessage.Inbound.FormSubmitted(token, formId, username, password)
    }

    /**
     * Parses the signup / change-password capture message. The envelope, token, id and value
     * bounds are identical to [parseFormSubmitted]; only the type token differs, so a capture
     * for one form shape can never be replayed as the other.
     */
    private fun parseNewPasswordSubmitted(envelope: Map<String, Any?>): AutofillBridgeMessage.Inbound.NewPasswordSubmitted {
        requireExactKeys(envelope, setOf("protocol", "v", "type", "documentToken", "formId", "username", "password"))
        val token = requireString(
            envelope, "documentToken",
            AutofillProtocol.MIN_DOCUMENT_TOKEN_CHARS, AutofillProtocol.MAX_DOCUMENT_TOKEN_CHARS,
            AutofillProtocol::isDocumentToken, AutofillError.INVALID_TOKEN,
        )
        val formId = requireString(
            envelope, "formId", 1, AutofillProtocol.MAX_FORM_ID_CHARS,
            AutofillProtocol::isFormId, AutofillError.INVALID_TOKEN,
        )
        // The username may be empty (some signup pages omit it); the new password is never empty.
        val username = requireString(
            envelope, "username", 0, AutofillProtocol.MAX_USERNAME_CHARS,
            null, AutofillError.INVALID_VALUE,
        )
        val password = requireString(
            envelope, "password", 1, AutofillProtocol.MAX_PASSWORD_CHARS,
            null, AutofillError.INVALID_VALUE,
        )
        return AutofillBridgeMessage.Inbound.NewPasswordSubmitted(token, formId, username, password)
    }

    private fun requireExactKeys(map: Map<String, Any?>, expected: Set<String>) {
        if (map.keys != expected) throw AutofillProtocolException(AutofillError.INVALID_ENVELOPE)
    }

    private fun requireString(
        map: Map<String, Any?>,
        key: String,
        minLength: Int,
        maxLength: Int,
        validator: ((String) -> Boolean)? = null,
        invalidToken: AutofillError = AutofillError.INVALID_ENVELOPE,
    ): String {
        val value = map[key] as? String ?: throw AutofillProtocolException(AutofillError.INVALID_ENVELOPE)
        if (value.length !in minLength..maxLength) {
            throw AutofillProtocolException(invalidToken)
        }
        if (validator != null && !validator(value)) {
            throw AutofillProtocolException(invalidToken)
        }
        return value
    }

    private fun requireLong(map: Map<String, Any?>, key: String): Long {
        val value = map[key]
        return value as? Long ?: throw AutofillProtocolException(AutofillError.INVALID_ENVELOPE)
    }

    private fun requireInt(map: Map<String, Any?>, key: String, range: IntRange): Int {
        val value = requireLong(map, key)
        if (value < range.first || value > range.last) {
            throw AutofillProtocolException(AutofillError.INVALID_ENVELOPE)
        }
        return value.toInt()
    }

    private fun requireArray(map: Map<String, Any?>, key: String, maxSize: Int): List<Any?> {
        val value = map[key] as? List<*> ?: throw AutofillProtocolException(AutofillError.INVALID_ENVELOPE)
        if (value.size > maxSize) throw AutofillProtocolException(AutofillError.TOO_MANY_ITEMS)
        return value
    }
}
