package com.hyperdm.downloads.cloud

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Wire-format tests for the MEGA resolver seam (catalog 2.11.5, 2.11.8, W12-06, decision H4).
 *
 * Everything here is pure: strict JSON decoding of synthetic MEGA envelopes, request-body shapes,
 * session model redaction and resolver configuration validation. No network, no live MEGA call and
 * no real credential appears in this file; every placeholder is a synthetic fixture value.
 */
class MegaWireFormatTest {

    // region JSON reader

    @Test
    fun `json reader parses mega array envelopes with nested nodes`() {
        val envelope = MegaJson.parse(
            """[{"f":[{"h":"syn-mega-file-001","p":"syn-mega-folder-root-01","t":0,"a":{"n":"Clip.mp4","s":1048576},"ok":true,"z":null}],"e":-8}]""",
        ) as MegaJsonValue.Arr
        val root = envelope.items.single() as MegaJsonValue.Obj

        assertThat(root.longOrNull("e")).isEqualTo(-8L)
        val nodes = root.arrayOrNull("f")!!.items
        assertThat(nodes).hasSize(1)
        val node = nodes.single() as MegaJsonValue.Obj
        assertThat(node.stringOrNull("h")).isEqualTo("syn-mega-file-001")
        assertThat(node.stringOrNull("p")).isEqualTo("syn-mega-folder-root-01")
        assertThat(node.longOrNull("t")).isEqualTo(0L)
        assertThat(node.has("z")).isTrue()
        assertThat(node.has("missing")).isFalse()
        assertThat(node.objOrNull("a")!!.stringOrNull("n")).isEqualTo("Clip.mp4")
        assertThat(node.objOrNull("a")!!.longOrNull("s")).isEqualTo(1_048_576L)
        assertThat(node.objOrNull("missing")).isNull()
        assertThat(node.arrayOrNull("missing")).isNull()
    }

    @Test
    fun `json reader decodes string escapes and literals`() {
        val obj = MegaJson.parse(
            """{"quoted":"a\"b\\c\nA\/\u0042\b\f\r\t","literal":true,"off":false,"none":null}""",
        ) as MegaJsonValue.Obj

        assertThat(obj.stringOrNull("quoted")).isEqualTo("a\"b\\c\nA/B\b\u000C\r\t")
        assertThat(MegaJson.parse("true")).isEqualTo(MegaJsonValue.Bool(true))
        assertThat(MegaJson.parse("false")).isEqualTo(MegaJsonValue.Bool(false))
        assertThat(MegaJson.parse("null")).isEqualTo(MegaJsonValue.Null)
        assertThat(MegaJson.parse("42")).isEqualTo(MegaJsonValue.Num("42"))
    }

    @Test
    fun `typed number accessors accept json numbers exponent forms and numeric strings`() {
        val obj = MegaJson.parse(
            """{"int":1048576,"negative":-16,"fraction":1.9,"exponent":1.5e2,"text":"-15","badText":"abc"}""",
        ) as MegaJsonValue.Obj

        assertThat(obj.longOrNull("int")).isEqualTo(1_048_576L)
        assertThat(obj.longOrNull("negative")).isEqualTo(-16L)
        assertThat(obj.longOrNull("fraction")).isEqualTo(1L)
        assertThat(obj.longOrNull("exponent")).isEqualTo(150L)
        assertThat(obj.longOrNull("text")).isEqualTo(-15L)
        assertThat(obj.longOrNull("badText")).isNull()
    }

    @Test
    fun `json reader rejects malformed documents without throwing from parseOrNull`() {
        val malformed = listOf(
            "",
            "{",
            "[",
            "[]]",
            "{\"a\":1} trailing",
            "{\"a\":01}",
            "{\"a\":\"unterminated}",
            "{\"a\":\"raw\nnewline\"}",
            "{\"a\":\"\\u12\"}",
            "{\"a\":\"\\u12G4\"}",
            "[1,]",
            "{'a':1}",
            "nul",
            "tru",
            "{\"a\":1,}",
        )
        for (body in malformed) {
            assertThat(MegaJson.parseOrNull(body)).isNull()
        }
        assertThrows(MegaJsonException::class.java) { MegaJson.parse("{\"a\":") }
        assertThat(CloudMockFixtures.Mega.malformedJson).isNotNull()
        assertThat(MegaJson.parseOrNull(CloudMockFixtures.Mega.malformedJson)).isNull()
    }

    @Test
    fun `json reader bounds nesting depth and input size`() {
        val allowed = "[".repeat(32) + "0" + "]".repeat(32)
        val tooDeep = "[".repeat(33) + "0" + "]".repeat(33)
        assertThat(MegaJson.parseOrNull(allowed)).isNotNull()
        assertThat(MegaJson.parseOrNull(tooDeep)).isNull()

        val huge = "\"" + "a".repeat(2 * 1024 * 1024 + 10) + "\""
        assertThat(MegaJson.parseOrNull(huge)).isNull()
    }

    // endregion

    // region request shapes

    @Test
    fun `request bodies encode the synthetic mega actions`() {
        val login = MegaJson.parse(MegaWire.loginBody("synthetic-user@example.invalid", "p\"w\\\n")) as MegaJsonValue.Obj
        assertThat(login.stringOrNull("a")).isEqualTo(MegaWire.ACTION_LOGIN)
        assertThat(login.stringOrNull("user")).isEqualTo("synthetic-user@example.invalid")
        assertThat(login.stringOrNull("password")).isEqualTo("p\"w\\\n")

        val folder = MegaJson.parse(MegaWire.fetchNodesBody("syn-mega-folder-root-01")) as MegaJsonValue.Obj
        assertThat(folder.stringOrNull("a")).isEqualTo(MegaWire.ACTION_FETCH_NODES)
        assertThat(folder.stringOrNull("c")).isEqualTo("syn-mega-folder-root-01")
        assertThat(folder.longOrNull("r")).isEqualTo(1L)

        val account = MegaJson.parse(MegaWire.fetchNodesBody(null)) as MegaJsonValue.Obj
        assertThat(account.stringOrNull("a")).isEqualTo(MegaWire.ACTION_FETCH_NODES)
        assertThat(account.has("c")).isFalse()
        assertThat(account.has("r")).isFalse()

        val download = MegaJson.parse(MegaWire.downloadLinkBody("syn-mega-file-001")) as MegaJsonValue.Obj
        assertThat(download.stringOrNull("a")).isEqualTo(MegaWire.ACTION_DOWNLOAD_LINK)
        assertThat(download.longOrNull("g")).isEqualTo(1L)
        assertThat(download.stringOrNull("n")).isEqualTo("syn-mega-file-001")

        assertThat(MegaWire.API_PATH).isEqualTo("/cs")
    }

    @Test
    fun `json string literal escapes quotes backslashes and control characters`() {
        val literal = megaJsonStringLiteral("a\"b\\c\n\r\t\b\u000C\u0001")
        assertThat(literal).isEqualTo("\"a\\\"b\\\\c\\n\\r\\t\\b\\f\\u0001\"")
        assertThat(MegaJson.parse(literal)).isEqualTo(MegaJsonValue.Str("a\"b\\c\n\r\t\b\u000C\u0001"))
    }

    // endregion

    // region envelopes

    @Test
    fun `envelope parser reports negative mega error codes`() {
        val expired = MegaWire.parseEnvelope("""[{"e": -8}]""")
        assertThat(expired.isError).isTrue()
        assertThat(expired.errorCode).isEqualTo(-8)
        assertThat(expired.first).isNotNull()
        assertThat(expired.first!!.longOrNull("e")).isEqualTo(-8L)

        val stringCode = MegaWire.parseEnvelope("""[{"e":"-15"}]""")
        assertThat(stringCode.isError).isTrue()
        assertThat(stringCode.errorCode).isEqualTo(-15)

        val zero = MegaWire.parseEnvelope("""[{"e": 0}]""")
        assertThat(zero.isError).isFalse()
        assertThat(zero.errorCode).isNull()

        val positive = MegaWire.parseEnvelope("""[{"e": 12}]""")
        assertThat(positive.isError).isFalse()
    }

    @Test
    fun `envelope parser accepts result objects and rejects non-envelope bodies`() {
        val listing = MegaWire.parseEnvelope(CloudMockFixtures.Mega.fetchNodesResponseJson)
        assertThat(listing.isError).isFalse()
        assertThat(listing.errorCode).isNull()
        assertThat(listing.first!!.arrayOrNull("f")!!.items).hasSize(8)

        val download = MegaWire.parseEnvelope(CloudMockFixtures.Mega.fileDownloadLinkResponseJson)
        assertThat(download.isError).isFalse()
        assertThat(download.first!!.stringOrNull("g")).isEqualTo(CloudMockFixtures.Mega.fileDownloadUrl)
        assertThat(download.first!!.longOrNull("s")).isEqualTo(CloudMockFixtures.Mega.VIDEO_ONE_SIZE_BYTES)

        val bareObject = MegaWire.parseEnvelope("""{"g":"https://synthetic.invalid/x","s":7}""")
        assertThat(bareObject.first!!.longOrNull("s")).isEqualTo(7L)

        for (body in listOf("", "[]", "[1]", "null", "not json", "{\"e\":-8")) {
            val envelope = MegaWire.parseEnvelope(body)
            assertThat(envelope.first).isNull()
            assertThat(envelope.isError).isFalse()
        }
    }

    // endregion

    // region redaction and validation

    @Test
    fun `http response tostring redacts body headers and signed urls`() {
        val response = MegaHttpResponse(
            status = 200,
            body = """{"g":"https://downloads.example.invalid/mega/syn-mega-file-001?syn_token=syn-not-a-real-token-0003"}""",
            headers = mapOf("Set-Cookie" to "synthetic-cookie-value"),
        )

        val text = response.toString()
        assertThat(text).contains("status=200")
        assertThat(text).contains("bodyChars=")
        assertThat(text).contains("headerCount=1")
        assertThat(text).doesNotContain("downloads.example.invalid")
        assertThat(text).doesNotContain("syn-not-a-real-token-0003")
        assertThat(text).doesNotContain("Set-Cookie")
        assertThat(text).doesNotContain("synthetic-cookie-value")
        assertThat(response.header("set-cookie")).isEqualTo("synthetic-cookie-value")
        assertThat(response.header("missing")).isNull()
    }

    @Test
    fun `session token result and session models redact secret fields`() {
        val sessionId = CloudMockFixtures.Mega.SESSION_PLACEHOLDER
        val email = CloudMockFixtures.Mega.SYNTHETIC_EMAIL
        val userHandle = CloudMockFixtures.Mega.USER_HANDLE_PLACEHOLDER

        val available = MegaSessionTokenResult.Available(sessionId = sessionId, expiresAtEpochMillis = 123L)
        assertThat(available.toString()).contains("sessionId=<redacted>")
        assertThat(available.toString()).doesNotContain(sessionId)

        val record = MegaSessionRecord(
            sessionId = sessionId,
            obtainedAtEpochMillis = 1_000L,
            expiresAtEpochMillis = 2_000L,
            accountLabel = email,
            userHandle = userHandle,
        )
        val recordText = record.toString()
        assertThat(recordText).contains("sessionId=<redacted>")
        assertThat(recordText).contains("hasAccountLabel=true")
        assertThat(recordText).contains("hasUserHandle=true")
        assertThat(recordText).doesNotContain(sessionId)
        assertThat(recordText).doesNotContain(email)
        assertThat(recordText).doesNotContain(userHandle)

        val summary = MegaSessionSummary(
            accountLabel = email,
            userHandle = userHandle,
            obtainedAtEpochMillis = 1_000L,
            expiresAtEpochMillis = 2_000L,
        )
        val summaryText = summary.toString()
        assertThat(summaryText).contains("hasAccountLabel=true")
        assertThat(summaryText).contains("hasUserHandle=true")
        assertThat(summaryText).doesNotContain(email)
        assertThat(summaryText).doesNotContain(userHandle)
        assertThat(summaryText).doesNotContain(sessionId)
    }

    @Test
    fun `session record rejects blank or inconsistent bounds`() {
        assertThrows(IllegalArgumentException::class.java) {
            MegaSessionRecord(sessionId = "   ", obtainedAtEpochMillis = 1_000L, expiresAtEpochMillis = 2_000L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MegaSessionRecord(sessionId = "syn-mega-session", obtainedAtEpochMillis = -1L, expiresAtEpochMillis = 2_000L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MegaSessionRecord(sessionId = "syn-mega-session", obtainedAtEpochMillis = 2_000L, expiresAtEpochMillis = 2_000L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MegaSessionRecord(
                sessionId = "syn-mega-session",
                obtainedAtEpochMillis = 1_000L,
                expiresAtEpochMillis = 2_000L,
                accountLabel = " ",
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            MegaSessionRecord(
                sessionId = "syn-mega-session",
                obtainedAtEpochMillis = 1_000L,
                expiresAtEpochMillis = 2_000L,
                userHandle = "",
            )
        }

        val minimal = MegaSessionRecord(
            sessionId = "syn-mega-session",
            obtainedAtEpochMillis = 0L,
            expiresAtEpochMillis = 1L,
        )
        assertThat(minimal.toString()).contains("hasAccountLabel=false")
        assertThat(minimal.toString()).contains("hasUserHandle=false")
    }

    @Test
    fun `resolver config validates the api origin and conservative bounds`() {
        val defaults = MegaResolverConfig()
        assertThat(defaults.apiBase).isEqualTo(CloudMockFixtures.Mega.API_BASE)
        assertThat(defaults.maxFolderNodes).isEqualTo(2_000)
        assertThat(defaults.maxFolderDepth).isEqualTo(16)
        assertThat(defaults.sessionLifetimeMillis).isEqualTo(30L * 24L * 60L * 60L * 1_000L)
        assertThat(MegaResolverConfig.DEFAULT_SESSION_LIFETIME_MILLIS).isEqualTo(2_592_000_000L)

        val custom = MegaResolverConfig(
            apiBase = "https://fixture.example.invalid",
            maxFolderNodes = 1,
            maxFolderDepth = 0,
            sessionLifetimeMillis = 1L,
        )
        assertThat(custom.apiBase).isEqualTo("https://fixture.example.invalid")
        assertThat(custom.maxFolderNodes).isEqualTo(1)
        assertThat(custom.maxFolderDepth).isEqualTo(0)
        assertThat(custom.sessionLifetimeMillis).isEqualTo(1L)

        assertThrows(IllegalArgumentException::class.java) { MegaResolverConfig(apiBase = "http://g.api.mega.co.nz") }
        assertThrows(IllegalArgumentException::class.java) { MegaResolverConfig(apiBase = "https://g.api.mega.co.nz/") }
        assertThrows(IllegalArgumentException::class.java) { MegaResolverConfig(maxFolderNodes = 0) }
        assertThrows(IllegalArgumentException::class.java) { MegaResolverConfig(maxFolderDepth = -1) }
        assertThrows(IllegalArgumentException::class.java) { MegaResolverConfig(sessionLifetimeMillis = 0L) }
    }

    // endregion
}
