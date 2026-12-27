package com.hyperdm.browser.autofill

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Strict envelope contract for the JS <-> Kotlin autofill bridge. Every rejection is a fixed
 * error token; parsing never throws.
 */
class AutofillCodecTest {

    private fun failureOf(raw: String): AutofillError {
        val result = AutofillBridgeCodec.parseInbound(raw)
        assertTrue("expected failure for: $raw", result is AutofillResult.Failure)
        return (result as AutofillResult.Failure).error
    }

    @Test fun `parses a well-formed documentReady envelope`() {
        val result = AutofillBridgeCodec.parseInbound(AutofillFixtures.documentReady())
        assertEquals(
            AutofillBridgeMessage.Inbound.DocumentReady(AutofillFixtures.documentToken),
            result.getOrNull(),
        )
        assertEquals(AutofillProtocol.PROTOCOL, result.getOrNull()?.protocol)
        assertEquals(AutofillProtocol.VERSION, result.getOrNull()?.version)
    }

    @Test fun `parses a well-formed formDetected envelope with classified kinds`() {
        val message = AutofillBridgeCodec.parseInbound(AutofillFixtures.formDetected()).getOrNull()
        val detected = message as? AutofillBridgeMessage.Inbound.FormDetected
            ?: error("expected FormDetected")
        assertEquals(AutofillFixtures.documentToken, detected.documentToken)
        assertEquals(1, detected.forms.size)
        assertEquals("fm1", detected.forms[0].formId)
        assertEquals(
            listOf(
                AutofillFieldDescriptor("af1", AutofillFieldKind.USERNAME),
                AutofillFieldDescriptor("af2", AutofillFieldKind.PASSWORD),
            ),
            detected.forms[0].fields,
        )
    }

    @Test fun `parses newPassword kind without treating it as a login password`() {
        val raw = AutofillFixtures.formDetected(
            formsJson = """[{"formId":"fm1","fields":[{"fieldId":"af1","kind":"newPassword"}]}]""",
        )
        val detected = AutofillBridgeCodec.parseInbound(raw).getOrNull()
            as? AutofillBridgeMessage.Inbound.FormDetected ?: error("expected FormDetected")
        assertEquals(AutofillFieldKind.NEW_PASSWORD, detected.forms[0].fields[0].kind)
    }

    @Test fun `parses a well-formed newPasswordSubmitted envelope`() {
        val raw = """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1,"type":"newPasswordSubmitted",""" +
            """"documentToken":"${AutofillFixtures.documentToken}","formId":"fm1",""" +
            """"username":"${AutofillFixtures.USERNAME}","password":"${AutofillFixtures.PASSWORD}"}"""
        val message = AutofillBridgeCodec.parseInbound(raw).getOrNull()
            as? AutofillBridgeMessage.Inbound.NewPasswordSubmitted
            ?: error("expected NewPasswordSubmitted")
        assertEquals(AutofillFixtures.documentToken, message.documentToken)
        assertEquals("fm1", message.formId)
        assertEquals(AutofillFixtures.USERNAME, message.username)
        assertEquals(AutofillFixtures.PASSWORD, message.password)
        // Redaction: the message never renders its credential values in toString().
        assertFalse(message.toString().contains(AutofillFixtures.USERNAME))
        assertFalse(message.toString().contains(AutofillFixtures.PASSWORD))
        assertTrue(message.toString().contains("redacted"))
    }

    @Test fun `newPasswordSubmitted keeps the strict envelope and value bounds`() {
        fun envelope(username: String = "u", password: String = "pw", tail: String = ""): String =
            """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1,"type":"newPasswordSubmitted",""" +
                """"documentToken":"${AutofillFixtures.documentToken}","formId":"fm1",""" +
                """"username":"$username","password":"$password"$tail}"""
        assertTrue(AutofillBridgeCodec.parseInbound(envelope()).isSuccess)
        // An extra page-supplied key (such as an origin or url) is refused.
        assertEquals(
            AutofillError.INVALID_ENVELOPE,
            failureOf(envelope(tail = ",\"url\":\"https://evil.example\"")),
        )
        // A missing key is refused.
        assertEquals(
            AutofillError.INVALID_ENVELOPE,
            failureOf(
                """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1,"type":"newPasswordSubmitted",""" +
                    """"documentToken":"${AutofillFixtures.documentToken}","formId":"fm1","password":"pw"}""",
            ),
        )
        // The new password is never empty; the username may be empty.
        assertEquals(AutofillError.INVALID_VALUE, failureOf(envelope(password = "")))
        assertTrue(AutofillBridgeCodec.parseInbound(envelope(username = "")).isSuccess)
        assertEquals(
            AutofillError.INVALID_VALUE,
            failureOf(envelope(password = "x".repeat(AutofillProtocol.MAX_PASSWORD_CHARS + 1))),
        )
        assertEquals(
            AutofillError.INVALID_VALUE,
            failureOf(envelope(username = "u".repeat(AutofillProtocol.MAX_USERNAME_CHARS + 1))),
        )
        // Wrong JSON type for the password is an envelope error, not a capture.
        assertEquals(
            AutofillError.INVALID_ENVELOPE,
            failureOf(
                """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1,"type":"newPasswordSubmitted",""" +
                    """"documentToken":"${AutofillFixtures.documentToken}","formId":"fm1",""" +
                    """"username":"u","password":123}""",
            ),
        )
    }

    @Test fun `parses a well-formed fillAcknowledged envelope`() {
        val message = AutofillBridgeCodec.parseInbound(
            AutofillFixtures.fillAcknowledged(requestId = "req-1", filled = 2, skipped = 1),
        ).getOrNull()
        assertEquals(
            AutofillBridgeMessage.Inbound.FillAcknowledged(AutofillFixtures.documentToken, "req-1", 2, 1),
            message,
        )
    }

    @Test fun `rejects a foreign protocol token`() {
        val raw = """{"protocol":"other-autofill","v":1,"type":"documentReady","documentToken":"${AutofillFixtures.documentToken}"}"""
        assertEquals(AutofillError.UNSUPPORTED_PROTOCOL, failureOf(raw))
    }

    @Test fun `rejects an unsupported protocol version`() {
        val raw = """{"protocol":"${AutofillProtocol.PROTOCOL}","v":2,"type":"documentReady","documentToken":"${AutofillFixtures.documentToken}"}"""
        assertEquals(AutofillError.UNSUPPORTED_VERSION, failureOf(raw))
    }

    @Test fun `rejects non-numeric and missing versions as envelope errors`() {
        val stringVersion = """{"protocol":"${AutofillProtocol.PROTOCOL}","v":"1","type":"documentReady","documentToken":"${AutofillFixtures.documentToken}"}"""
        assertEquals(AutofillError.INVALID_ENVELOPE, failureOf(stringVersion))
        val missingVersion = """{"protocol":"${AutofillProtocol.PROTOCOL}","type":"documentReady","documentToken":"${AutofillFixtures.documentToken}"}"""
        assertEquals(AutofillError.INVALID_ENVELOPE, failureOf(missingVersion))
        val fractionalVersion = """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1.5,"type":"documentReady","documentToken":"${AutofillFixtures.documentToken}"}"""
        assertEquals(AutofillError.INVALID_ENVELOPE, failureOf(fractionalVersion))
    }

    @Test fun `rejects an unknown message type`() {
        val raw = """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1,"type":"stealPassword","documentToken":"${AutofillFixtures.documentToken}"}"""
        assertEquals(AutofillError.UNKNOWN_TYPE, failureOf(raw))
    }

    @Test fun `rejects missing, extra and duplicate envelope keys`() {
        val extra = """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1,"type":"documentReady","documentToken":"${AutofillFixtures.documentToken}","url":"https://evil.example"}"""
        assertEquals(AutofillError.INVALID_ENVELOPE, failureOf(extra))
        val missing = """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1,"type":"documentReady"}"""
        assertEquals(AutofillError.INVALID_ENVELOPE, failureOf(missing))
        val duplicate = """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1,"type":"documentReady","documentToken":"${AutofillFixtures.documentToken}","documentToken":"${AutofillFixtures.documentToken}"}"""
        assertEquals(AutofillError.INVALID_ENVELOPE, failureOf(duplicate))
    }

    @Test fun `rejects wrong JSON types for envelope fields`() {
        assertEquals(
            AutofillError.INVALID_ENVELOPE,
            failureOf("""{"protocol":"${AutofillProtocol.PROTOCOL}","v":1,"type":["documentReady"],"documentToken":"${AutofillFixtures.documentToken}"}"""),
        )
        assertEquals(
            AutofillError.INVALID_ENVELOPE,
            failureOf("""{"protocol":"${AutofillProtocol.PROTOCOL}","v":1,"type":"documentReady","documentToken":42}"""),
        )
        assertEquals(
            AutofillError.INVALID_ENVELOPE,
            failureOf("""["not","an","envelope"]"""),
        )
        assertEquals(
            AutofillError.INVALID_ENVELOPE,
            failureOf("""true"""),
        )
    }

    @Test fun `rejects tokens outside the fixed charset and length bounds`() {
        val tooShort = "a".repeat(AutofillProtocol.MIN_DOCUMENT_TOKEN_CHARS - 1)
        val tooLong = "a".repeat(AutofillProtocol.MAX_DOCUMENT_TOKEN_CHARS + 1)
        val badChars = "abcdefghijklmnop!"
        val unicode = "abcdefghijklmnop\u00e9"
        for (token in listOf(tooShort, tooLong, badChars, unicode, "")) {
            val raw = AutofillFixtures.documentReady(token)
            assertEquals("token=$token", AutofillError.INVALID_TOKEN, failureOf(raw))
        }
    }

    @Test fun `accepts token boundaries and URL-safe characters`() {
        val min = "a".repeat(AutofillProtocol.MIN_DOCUMENT_TOKEN_CHARS)
        val max = "A".repeat(20) + "_" + "-".repeat(AutofillProtocol.MAX_DOCUMENT_TOKEN_CHARS - 21)
        assertTrue(AutofillBridgeCodec.parseInbound(AutofillFixtures.documentReady(min)).isSuccess)
        assertTrue(AutofillBridgeCodec.parseInbound(AutofillFixtures.documentReady(max)).isSuccess)
    }

    @Test fun `rejects an unknown field kind`() {
        val raw = AutofillFixtures.formDetected(
            formsJson = """[{"formId":"fm1","fields":[{"fieldId":"af1","kind":"creditCard"}]}]""",
        )
        assertEquals(AutofillError.INVALID_FIELD_KIND, failureOf(raw))
    }

    @Test fun `rejects duplicate form and field ids`() {
        val duplicateForm = AutofillFixtures.formDetected(
            formsJson = """[{"formId":"fm1","fields":[{"fieldId":"af1","kind":"password"}]},""" +
                """{"formId":"fm1","fields":[{"fieldId":"af2","kind":"password"}]}]""",
        )
        assertEquals(AutofillError.INVALID_ENVELOPE, failureOf(duplicateForm))
        val duplicateFieldAcrossForms = AutofillFixtures.formDetected(
            formsJson = """[{"formId":"fm1","fields":[{"fieldId":"af1","kind":"password"}]},""" +
                """{"formId":"fm2","fields":[{"fieldId":"af1","kind":"password"}]}]""",
        )
        assertEquals(AutofillError.INVALID_ENVELOPE, failureOf(duplicateFieldAcrossForms))
        val duplicateFieldInForm = AutofillFixtures.formDetected(
            formsJson = """[{"formId":"fm1","fields":[{"fieldId":"af1","kind":"password"},""" +
                """{"fieldId":"af1","kind":"username"}]}]""",
        )
        assertEquals(AutofillError.INVALID_ENVELOPE, failureOf(duplicateFieldInForm))
    }

    @Test fun `rejects form, field and collection bounds`() {
        val form = """{"formId":"fm1","fields":[{"fieldId":"af1","kind":"password"}]}"""
        val nineForms = (1..AutofillProtocol.MAX_FORMS + 1)
            .joinToString(",", "[", "]") { form.replace("fm1", "fm$it") }
        assertEquals(AutofillError.TOO_MANY_ITEMS, failureOf(AutofillFixtures.formDetected(formsJson = nineForms)))

        val tooManyPerForm = (1..AutofillProtocol.MAX_FIELDS_PER_FORM + 1)
            .joinToString(",", """[{"formId":"fm1","fields":[""", "]}]") { """{"fieldId":"af$it","kind":"password"}""" }
        assertEquals(
            AutofillError.TOO_MANY_ITEMS,
            failureOf(AutofillFixtures.formDetected(formsJson = tooManyPerForm)),
        )

        var field = 0
        val forms = (1..AutofillProtocol.MAX_FORMS).joinToString(",", "[", "]") { formIndex ->
            val perForm = 12
            val fields = (1..perForm).joinToString(",", "[", "]") {
                field += 1
                """{"fieldId":"af$field","kind":"password"}"""
            }
            """{"formId":"fm$formIndex","fields":$fields}"""
        }
        // 8 forms x 12 fields = 96 > MAX_TOTAL_FIELDS (64) while each form and the form count fit.
        assertEquals(AutofillError.TOO_MANY_ITEMS, failureOf(AutofillFixtures.formDetected(formsJson = forms)))
    }

    @Test fun `rejects out-of-range fill counts and invalid request ids`() {
        val negative = AutofillFixtures.fillAcknowledged(requestId = "req-1", filled = -1, skipped = 0)
        assertEquals(AutofillError.INVALID_ENVELOPE, failureOf(negative))
        val tooLarge = AutofillFixtures.fillAcknowledged(requestId = "req-1", filled = 65, skipped = 0)
        assertEquals(AutofillError.INVALID_ENVELOPE, failureOf(tooLarge))
        val sumTooLarge = AutofillFixtures.fillAcknowledged(requestId = "req-1", filled = 40, skipped = 25)
        assertEquals(AutofillError.INVALID_ENVELOPE, failureOf(sumTooLarge))
        val fractional = """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1,"type":"fillAcknowledged","documentToken":"${AutofillFixtures.documentToken}","requestId":"req-1","filled":1.5,"skipped":0}"""
        assertEquals(AutofillError.INVALID_ENVELOPE, failureOf(fractional))
        val badRequestId = AutofillFixtures.fillAcknowledged(requestId = "bad request!", filled = 1, skipped = 0)
        assertEquals(AutofillError.INVALID_TOKEN, failureOf(badRequestId))
    }

    @Test fun `rejects malformed JSON syntax without throwing`() {
        val malformed = listOf(
            "",
            "   ",
            "{",
            "{}}",
            """{"protocol":"${AutofillProtocol.PROTOCOL}",}""",
            """{"protocol":"${AutofillProtocol.PROTOCOL}" "v":1}""",
            """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1} trailing""",
            """/* comment */ {"protocol":"${AutofillProtocol.PROTOCOL}"}""",
            "{'protocol':'single'}",
            """{"protocol":"${AutofillProtocol.PROTOCOL}","v":01}""",
            """{"protocol":"${AutofillProtocol.PROTOCOL}","v":NaN}""",
            """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1e999}""",
            "\uFEFF" + AutofillFixtures.documentReady(),
            """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1,"type":"documentReady","documentToken":"abcdefghijklmnop\q"}""",
            """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1,"type":"documentReady","documentToken":"raw""",
            """{"a":{"a":{"a":{"a":{"a":{"a":{"a":{"a":{"a":{}}}}}}}}}}""",
        )
        for (raw in malformed) {
            val error = failureOf(raw)
            assertTrue("raw=$raw error=$error", error == AutofillError.MALFORMED_JSON || error == AutofillError.INVALID_ENVELOPE)
        }
    }

    @Test fun `rejects raw control characters inside strings`() {
        val raw = "{\"protocol\":\"" + AutofillProtocol.PROTOCOL + "\",\"v\":1,\"type\":\"documentReady\",\"documentToken\":\"abc\u0001defghijklmnop\"}"
        assertEquals(AutofillError.MALFORMED_JSON, failureOf(raw))
    }

    @Test fun `rejects a message above the fixed size bound`() {
        val padding = " ".repeat(AutofillProtocol.MAX_MESSAGE_CHARS)
        assertEquals(AutofillError.MESSAGE_TOO_LARGE, failureOf(AutofillFixtures.documentReady() + padding))
        val giantToken = AutofillFixtures.documentReady("a".repeat(AutofillProtocol.MAX_MESSAGE_CHARS + 1))
        assertEquals(AutofillError.MESSAGE_TOO_LARGE, failureOf(giantToken))
    }

    @Test fun `parser never throws on random garbage`() {
        val random = Random(20261227)
        val alphabet = "{}[]\":,0123456789abcvprotocoltype\\u\n\t-+.eE truefalsnul"
        for (round in 1..400) {
            val length = random.nextInt(0, 160)
            val raw = buildString { repeat(length) { append(alphabet[random.nextInt(alphabet.length)]) } }
            val result = AutofillBridgeCodec.parseInbound(raw)
            assertTrue("round=$round result=$result", result is AutofillResult.Failure || result is AutofillResult.Success)
        }
    }

    @Test fun `parser never throws on adversarial JSON shapes`() {
        val shapes = listOf(
            "null",
            "[]",
            "{}",
            """{"protocol":null}""",
            """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1,"type":"formDetected","documentToken":"${AutofillFixtures.documentToken}","forms":null}""",
            """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1,"type":"formDetected","documentToken":"${AutofillFixtures.documentToken}","forms":[{"formId":"fm1","fields":"nope"}]}""",
            """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1,"type":"formDetected","documentToken":"${AutofillFixtures.documentToken}","forms":[["fm1"]]}""",
            """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1,"type":"formDetected","documentToken":"${AutofillFixtures.documentToken}","forms":[{"formId":"fm1","fields":[{"fieldId":"af1"}]}]}""",
            """{"protocol":"${AutofillProtocol.PROTOCOL}","v":1,"type":"formDetected","documentToken":"${AutofillFixtures.documentToken}","forms":[{"formId":"fm1","fields":[{"fieldId":"af1","kind":"password","value":"leaked"}]}]}""",
        )
        for (raw in shapes) {
            val result = AutofillBridgeCodec.parseInbound(raw)
            assertTrue("raw=$raw", result is AutofillResult.Failure)
            assertFalse("raw=$raw", result.errorOrNull() == null)
        }
    }

    @Test fun `rejects a form field carrying a credential value`() {
        val raw = AutofillFixtures.formDetected(
            formsJson = """[{"formId":"fm1","fields":[{"fieldId":"af1","kind":"password","value":"leaked"}]}]""",
        )
        assertEquals(AutofillError.INVALID_ENVELOPE, failureOf(raw))
    }

    @Test fun `encodes a fixed-token rejection with no page or credential data`() {
        val encoded = AutofillBridgeCodec.encodeOutbound(
            AutofillBridgeMessage.Outbound.Rejected(AutofillError.ORIGIN_MISMATCH),
        ).getOrNull()
        assertEquals(
            """{"protocol":"hyperdm-autofill","v":1,"type":"rejected","reason":"ORIGIN_MISMATCH"}""",
            encoded,
        )
    }

    @Test fun `encodes a fill payload that round-trips credential values exactly`() {
        val unusual = "p@ss \"quote\" \\ back\nslash\ttab \u00e9\u4e2d\u6587 \uD83D\uDD10"
        val payload = AutofillFillPayload(
            requestId = "req-42",
            documentToken = AutofillFixtures.documentToken,
            fields = listOf(
                AutofillFillField("af1", AutofillFixtures.USERNAME),
                AutofillFillField("af2", unusual),
            ),
        )
        val encoded = AutofillBridgeCodec.encodeOutbound(AutofillBridgeMessage.Outbound.Fill(payload)).getOrNull()
            ?: error("expected encoded fill")
        val parsed = AutofillJson.parse(encoded).getOrNull() as? Map<*, *> ?: error("expected object")
        assertEquals(AutofillProtocol.PROTOCOL, parsed["protocol"])
        assertEquals(1L, parsed["v"])
        assertEquals("fill", parsed["type"])
        assertEquals("req-42", parsed["requestId"])
        assertEquals(AutofillFixtures.documentToken, parsed["documentToken"])
        val fields = parsed["fields"] as? List<*> ?: error("expected fields")
        assertEquals(2, fields.size)
        val second = fields[1] as Map<*, *>
        assertEquals("af2", second["fieldId"])
        assertEquals(unusual, second["value"])
    }

    @Test fun `fill encoding rejects invalid tokens and field list sizes`() {
        fun fill(payload: AutofillFillPayload) =
            AutofillBridgeCodec.encodeOutbound(AutofillBridgeMessage.Outbound.Fill(payload))

        assertEquals(
            AutofillError.INVALID_TOKEN,
            fill(AutofillFillPayload("bad request", AutofillFixtures.documentToken, listOf(AutofillFillField("af1", "v")))).errorOrNull(),
        )
        assertEquals(
            AutofillError.INVALID_TOKEN,
            fill(AutofillFillPayload("req-1", "short", listOf(AutofillFillField("af1", "v")))).errorOrNull(),
        )
        assertEquals(
            AutofillError.INVALID_TOKEN,
            fill(AutofillFillPayload("req-1", AutofillFixtures.documentToken, listOf(AutofillFillField("bad id!", "v")))).errorOrNull(),
        )
        assertEquals(
            AutofillError.TOO_MANY_ITEMS,
            fill(AutofillFillPayload("req-1", AutofillFixtures.documentToken, emptyList())).errorOrNull(),
        )
        val tooMany = (1..AutofillProtocol.MAX_FILL_FIELDS + 1).map { AutofillFillField("af$it", "v") }
        assertEquals(
            AutofillError.TOO_MANY_ITEMS,
            fill(AutofillFillPayload("req-1", AutofillFixtures.documentToken, tooMany)).errorOrNull(),
        )
    }

    @Test fun `fill encoding does not leak credentials through toString`() {
        val payload = AutofillFillPayload(
            requestId = "req-42",
            documentToken = AutofillFixtures.documentToken,
            fields = listOf(AutofillFillField("af2", AutofillFixtures.PASSWORD)),
        )
        val message = AutofillBridgeMessage.Outbound.Fill(payload)
        for (rendered in listOf(payload.toString(), message.toString(), payload.fields[0].toString())) {
            assertFalse(rendered.contains(AutofillFixtures.PASSWORD))
            assertFalse(rendered.contains(AutofillFixtures.USERNAME))
        }
        assertTrue(payload.toString().contains("redacted"))
    }

    @Test fun `outbound fill message shape matches the documented JS envelope keys`() {
        val payload = AutofillFillPayload(
            requestId = "req-7",
            documentToken = AutofillFixtures.documentToken,
            fields = listOf(AutofillFillField("af1", "v")),
        )
        val encoded = AutofillBridgeCodec.encodeOutbound(AutofillBridgeMessage.Outbound.Fill(payload)).getOrNull()!!
        assertTrue(encoded.startsWith("""{"protocol":"hyperdm-autofill","v":1,"type":"fill","requestId":"req-7","documentToken":"${AutofillFixtures.documentToken}","fields":[{"fieldId":"af1","value":"v"}]}"""))
    }
}
