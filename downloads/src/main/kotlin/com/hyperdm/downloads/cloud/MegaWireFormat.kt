package com.hyperdm.downloads.cloud

import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext

/**
 * Wire/transport seam for [MegaResolver] (catalog 2.11.5, 2.11.8, decision H4).
 *
 * The resolver never touches OkHttp, Android or a JSON library directly: it speaks to a
 * [MegaHttpPort] (injectable fake in tests, [MegaHttpClientPort] in production) and to the
 * credential ports [MegaSessionTokenSource] / [MegaSessionSaver], which the `:app` layer adapts
 * over the W12-02 encrypted `CloudTokenStore` (`:downloads` must not depend on `:storage`).
 *
 * Privacy: MEGA request URLs carry the session id (`?sid=...`), response bodies can carry signed
 * download URLs (`g`), download tokens (`at`) and decryption material. None of them is ever
 * logged, echoed into a plan/node/error, or included in `toString` output.
 *
 * Live MEGA behaviour is unverified (decision H4); every flow is exercised only against the
 * synthetic fixtures in `CloudMockFixtures.Mega`.
 */
data class MegaHttpResponse(
    val status: Int,
    val body: String = "",
    val headers: Map<String, String> = emptyMap(),
) {
    /** Case-insensitive header lookup. */
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    override fun toString(): String =
        "MegaHttpResponse(status=$status, bodyChars=${body.length}, headerCount=${headers.size})"
}

/**
 * Injectable HTTP port for MEGA's JSON API: one `POST` to `{apiBase}/cs` with a JSON body and
 * headers.
 *
 * Production wires [MegaHttpClientPort] over the shared `:core` [HttpClient]; tests wire a port
 * backed by the synthetic `CloudMockRouter` fixtures (decision H4: no live MEGA call). The port
 * must propagate coroutine cancellation as [kotlinx.coroutines.CancellationException] and must
 * never log the URL, headers or body (the URL carries `sid`, the body can carry credentials).
 */
fun interface MegaHttpPort {
    suspend fun post(url: String, headers: Map<String, String>, body: String): MegaHttpResponse
}

/**
 * Production [MegaHttpPort] over the shared `:core` [HttpClient] so redirect and credential
 * scoping stay in one place. No URL, token or response body is logged here.
 */
class MegaHttpClientPort(
    private val client: HttpClient = HttpClient(),
) : MegaHttpPort {
    override suspend fun post(url: String, headers: Map<String, String>, body: String): MegaHttpResponse {
        val result = client.postJson(RequestContext(url = url, headers = headers), body)
        return MegaHttpResponse(
            status = result.code,
            body = result.bytes?.toString(Charsets.UTF_8).orEmpty(),
            headers = result.headers,
        )
    }
}

/**
 * Outcome of a stored-MEGA-session lookup. The session id is secret material:
 * [Available.toString] redacts it and callers must never log, persist or embed it.
 */
sealed interface MegaSessionTokenResult {
    data class Available(
        val sessionId: String,
        /** Stored wall-clock deadline when known; `null` when the source carries none. */
        val expiresAtEpochMillis: Long? = null,
    ) : MegaSessionTokenResult {
        override fun toString(): String =
            "Available(sessionId=<redacted>, expiresAtEpochMillis=$expiresAtEpochMillis)"
    }

    /** A typed W12-01 auth error (`SignInRequired`, `SessionExpired`, `AccountBlocked`, ...). */
    data class Unavailable(val error: CloudError) : MegaSessionTokenResult
}

/**
 * Credential seam for reading the stored MEGA session id.
 *
 * The production adapter lives in `:app` because `:downloads` must not depend on `:storage`:
 *
 * ```
 * class StoreBackedMegaSessionSource(
 *     private val store: CloudTokenStore,
 * ) : MegaSessionTokenSource {
 *     override suspend fun sessionToken(): MegaSessionTokenResult =
 *         when (val result = store.accessToken(CloudProvider.MEGA)) {
 *             is CloudResult.Success -> MegaSessionTokenResult.Available(result.value.accessToken)
 *             is CloudResult.Failure -> MegaSessionTokenResult.Unavailable(result.error)
 *         }
 * }
 * ```
 */
fun interface MegaSessionTokenSource {
    /** Returns the stored session id, or a typed auth error. Must not log the value. */
    suspend fun sessionToken(): MegaSessionTokenResult
}

/**
 * MEGA session produced by a successful `us` login and handed to [MegaSessionSaver].
 *
 * [sessionId] is secret: it is redacted from [toString] and must never be logged. [accountLabel]
 * is the sign-in email and is treated as personal data (only its presence is reported in
 * [toString]). The session lifetime is a local conservative policy bound chosen by the resolver
 * (MEGA does not report a session deadline); the W12-02 store requires a finite deadline and never
 * treats a token as forever-valid.
 */
data class MegaSessionRecord(
    val sessionId: String,
    val obtainedAtEpochMillis: Long,
    val expiresAtEpochMillis: Long,
    val accountLabel: String? = null,
    val userHandle: String? = null,
) {
    init {
        require(sessionId.isNotBlank()) { "MEGA session id must not be blank" }
        require(obtainedAtEpochMillis >= 0L) { "MEGA session obtain time must not be negative" }
        require(expiresAtEpochMillis > obtainedAtEpochMillis) {
            "MEGA session expiry must be later than the obtain time"
        }
        require(accountLabel == null || accountLabel.isNotBlank()) {
            "MEGA account label must be null or non-blank"
        }
        require(userHandle == null || userHandle.isNotBlank()) {
            "MEGA user handle must be null or non-blank"
        }
    }

    override fun toString(): String =
        "MegaSessionRecord(sessionId=<redacted>, obtainedAtEpochMillis=$obtainedAtEpochMillis, " +
            "expiresAtEpochMillis=$expiresAtEpochMillis, hasAccountLabel=${accountLabel != null}, " +
            "hasUserHandle=${userHandle != null})"
}

/**
 * Persists a signed-in MEGA session. Production adapts the W12-02 encrypted `CloudTokenStore`
 * (`save`/`update` of a `CloudTokenRecord` for `CloudProvider.MEGA`); tests use an in-memory fake.
 * The password is never part of [MegaSessionRecord] and must never be stored by an adapter.
 */
fun interface MegaSessionSaver {
    /** Stores [session]. Must not log it. May throw on secure-storage failure. */
    suspend fun save(session: MegaSessionRecord)
}

/**
 * Non-secret summary of a successful [MegaResolver.signIn]. Carries no session id, token or
 * password: only the account label presence and the local session deadline.
 */
data class MegaSessionSummary(
    val accountLabel: String?,
    val userHandle: String?,
    val obtainedAtEpochMillis: Long,
    val expiresAtEpochMillis: Long,
) {
    override fun toString(): String =
        "MegaSessionSummary(hasAccountLabel=${accountLabel != null}, hasUserHandle=${userHandle != null}, " +
            "obtainedAtEpochMillis=$obtainedAtEpochMillis, expiresAtEpochMillis=$expiresAtEpochMillis)"
}

/**
 * Tunables for [MegaResolver]. Defaults are conservative caps so a hostile or accidentally
 * cyclic shared folder can never make expansion unbounded (2.11.5, 2.11.8).
 */
data class MegaResolverConfig(
    /** MEGA JSON API base; overridable for mock/fixture routing only. */
    val apiBase: String = "https://g.api.mega.co.nz",
    /** Maximum listing nodes accepted across one folder expansion before it is reported incomplete. */
    val maxFolderNodes: Int = 2_000,
    /** Maximum folder nesting listed below the requested folder (0 = list no children). */
    val maxFolderDepth: Int = 16,
    /**
     * Local session deadline (milliseconds) written into the [MegaSessionRecord] at sign-in.
     * MEGA does not report a session deadline; the W12-02 store requires a finite one, so the
     * resolver picks a conservative bound. This is a local policy value, not a provider claim.
     */
    val sessionLifetimeMillis: Long = DEFAULT_SESSION_LIFETIME_MILLIS,
) {
    init {
        require(apiBase.startsWith("https://") && !apiBase.endsWith("/")) {
            "apiBase must be an https origin without a trailing slash"
        }
        require(maxFolderNodes >= 1) { "maxFolderNodes must be at least 1" }
        require(maxFolderDepth >= 0) { "maxFolderDepth must not be negative" }
        require(sessionLifetimeMillis > 0L) { "sessionLifetimeMillis must be positive" }
    }

    companion object {
        /** 30 days: conservative local bound for a MEGA session deadline. */
        const val DEFAULT_SESSION_LIFETIME_MILLIS: Long = 30L * 24L * 60L * 60L * 1000L
    }
}

/**
 * Minimal strict JSON reader used only for MEGA wire payloads (array envelopes, node lists,
 * login and download-link results).
 *
 * `:downloads` has no JSON library on its unit-test classpath and `org.json` is an Android stub in
 * local JVM tests, so the resolver decodes the small, well-defined MEGA response shapes with this
 * reader. It is intentionally strict: truncated bodies, trailing content, unexpected literals and
 * excessive nesting are rejected with [MegaJsonException], which the resolver turns into
 * [CloudError.MalformedResponse]. Parsing never touches the network, logs values, or keeps any
 * reference to the raw response body.
 */
internal sealed interface MegaJsonValue {
    data class Obj(val fields: Map<String, MegaJsonValue>) : MegaJsonValue
    data class Arr(val items: List<MegaJsonValue>) : MegaJsonValue
    data class Str(val value: String) : MegaJsonValue
    data class Num(val raw: String) : MegaJsonValue
    data class Bool(val value: Boolean) : MegaJsonValue
    data object Null : MegaJsonValue
}

/** Thrown by [MegaJson.parse] for a payload that is not valid JSON. Never carries body text. */
internal class MegaJsonException(message: String) : Exception(message)

internal object MegaJson {
    private const val MAX_DEPTH = 32
    private const val MAX_INPUT_CHARS = 2 * 1024 * 1024

    /** Parses [text] as one JSON document; throws [MegaJsonException] when it is not valid JSON. */
    fun parse(text: String): MegaJsonValue {
        if (text.length > MAX_INPUT_CHARS) throw MegaJsonException("input too large")
        val parser = MegaJsonParser(text, MAX_DEPTH)
        val value = parser.parseDocument()
        return value
    }

    /** Parses [text] or returns `null` when it is not valid JSON. Never throws. */
    fun parseOrNull(text: String): MegaJsonValue? = try {
        parse(text)
    } catch (_: MegaJsonException) {
        null
    }
}

private class MegaJsonParser(private val text: String, private val maxDepth: Int) {
    private var index = 0
    private var depth = 0

    fun parseDocument(): MegaJsonValue {
        skipWhitespace()
        val value = parseValue()
        skipWhitespace()
        if (index != text.length) fail("trailing content")
        return value
    }

    private fun parseValue(): MegaJsonValue {
        skipWhitespace()
        if (index >= text.length) fail("unexpected end of input")
        return when (val ch = text[index]) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> MegaJsonValue.Str(parseString())
            't' -> {
                expectLiteral("true")
                MegaJsonValue.Bool(true)
            }
            'f' -> {
                expectLiteral("false")
                MegaJsonValue.Bool(false)
            }
            'n' -> {
                expectLiteral("null")
                MegaJsonValue.Null
            }
            else -> if (ch == '-' || ch in '0'..'9') parseNumber() else fail("unexpected token")
        }
    }

    private fun parseObject(): MegaJsonValue.Obj {
        enter()
        index += 1 // consume '{'
        val fields = LinkedHashMap<String, MegaJsonValue>()
        skipWhitespace()
        if (peek() == '}') {
            index += 1
            leave()
            return MegaJsonValue.Obj(fields)
        }
        while (true) {
            skipWhitespace()
            if (peek() != '"') fail("expected object key")
            val key = parseString()
            skipWhitespace()
            if (peek() != ':') fail("expected ':'")
            index += 1
            fields[key] = parseValue()
            skipWhitespace()
            when (peek()) {
                ',' -> index += 1
                '}' -> {
                    index += 1
                    leave()
                    return MegaJsonValue.Obj(fields)
                }
                else -> fail("expected ',' or '}'")
            }
        }
    }

    private fun parseArray(): MegaJsonValue.Arr {
        enter()
        index += 1 // consume '['
        val items = ArrayList<MegaJsonValue>()
        skipWhitespace()
        if (peek() == ']') {
            index += 1
            leave()
            return MegaJsonValue.Arr(items)
        }
        while (true) {
            items.add(parseValue())
            skipWhitespace()
            when (peek()) {
                ',' -> index += 1
                ']' -> {
                    index += 1
                    leave()
                    return MegaJsonValue.Arr(items)
                }
                else -> fail("expected ',' or ']'")
            }
        }
    }

    private fun parseString(): String {
        if (peek() != '"') fail("expected string")
        index += 1
        val out = StringBuilder()
        while (index < text.length) {
            val ch = text[index]
            index += 1
            when {
                ch == '"' -> return out.toString()
                ch == '\\' -> {
                    if (index >= text.length) fail("unterminated escape")
                    when (val escape = text[index]) {
                        '"' -> { out.append('"'); index += 1 }
                        '\\' -> { out.append('\\'); index += 1 }
                        '/' -> { out.append('/'); index += 1 }
                        'b' -> { out.append('\b'); index += 1 }
                        'f' -> { out.append('\u000C'); index += 1 }
                        'n' -> { out.append('\n'); index += 1 }
                        'r' -> { out.append('\r'); index += 1 }
                        't' -> { out.append('\t'); index += 1 }
                        'u' -> {
                            if (index + 5 > text.length) fail("unterminated unicode escape")
                            val hex = text.substring(index + 1, index + 5)
                            if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                                fail("invalid unicode escape")
                            }
                            out.append(hex.toInt(16).toChar())
                            index += 5
                        }
                        else -> {
                            // Unknown escape: keep the character without failing on provider quirks.
                            out.append(escape)
                            index += 1
                        }
                    }
                }
                ch.code < 0x20 -> fail("control character in string")
                else -> out.append(ch)
            }
        }
        fail("unterminated string")
    }

    private fun parseNumber(): MegaJsonValue.Num {
        val start = index
        if (peek() == '-') index += 1
        if (index >= text.length) fail("malformed number")
        if (text[index] == '0') {
            index += 1
        } else if (text[index] in '1'..'9') {
            while (index < text.length && text[index].isDigit()) index += 1
        } else {
            fail("malformed number")
        }
        if (index < text.length && text[index] == '.') {
            index += 1
            if (index >= text.length || !text[index].isDigit()) fail("malformed fraction")
            while (index < text.length && text[index].isDigit()) index += 1
        }
        if (index < text.length && (text[index] == 'e' || text[index] == 'E')) {
            index += 1
            if (index < text.length && (text[index] == '+' || text[index] == '-')) index += 1
            if (index >= text.length || !text[index].isDigit()) fail("malformed exponent")
            while (index < text.length && text[index].isDigit()) index += 1
        }
        return MegaJsonValue.Num(text.substring(start, index))
    }

    private fun enter() {
        depth += 1
        if (depth > maxDepth) fail("nesting too deep")
    }

    private fun leave() {
        depth -= 1
    }

    private fun expectLiteral(literal: String) {
        if (!text.startsWith(literal, index)) fail("unexpected literal")
        index += literal.length
    }

    private fun skipWhitespace() {
        while (index < text.length && text[index] in " \t\r\n") index += 1
    }

    private fun peek(): Char? = if (index < text.length) text[index] else null

    private fun fail(message: String): Nothing = throw MegaJsonException(message)
}

internal fun MegaJsonValue.Obj.stringOrNull(key: String): String? = (fields[key] as? MegaJsonValue.Str)?.value

/** Reads an integral value; accepts numeric text as well as JSON numbers. */
internal fun MegaJsonValue.Obj.longOrNull(key: String): Long? = when (val value = fields[key]) {
    is MegaJsonValue.Num -> value.raw.toLongOrNull() ?: value.raw.toDoubleOrNull()?.toLong()
    is MegaJsonValue.Str -> value.value.toLongOrNull()
    else -> null
}

internal fun MegaJsonValue.Obj.objOrNull(key: String): MegaJsonValue.Obj? = fields[key] as? MegaJsonValue.Obj

internal fun MegaJsonValue.Obj.arrayOrNull(key: String): MegaJsonValue.Arr? = fields[key] as? MegaJsonValue.Arr

internal fun MegaJsonValue.Obj.has(key: String): Boolean = fields.containsKey(key)

/** Escapes [value] as a JSON string literal for MEGA request bodies. */
internal fun megaJsonStringLiteral(value: String): String {
    val out = StringBuilder(value.length + 2)
    out.append('"')
    for (ch in value) {
        when (ch) {
            '"' -> out.append("\\\"")
            '\\' -> out.append("\\\\")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            '\b' -> out.append("\\b")
            '\u000C' -> out.append("\\f")
            else -> if (ch.code < 0x20) {
                out.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
            } else {
                out.append(ch)
            }
        }
    }
    out.append('"')
    return out.toString()
}

/**
 * Parsed MEGA array envelope: the API responds `[ { ... } ]` for both results and errors.
 * [errorCode] is the negative API error `e` of the first element (`null` when absent or
 * non-negative); [first] is the first result object.
 */
internal data class MegaEnvelope(val first: MegaJsonValue.Obj?, val errorCode: Int?) {
    val isError: Boolean get() = errorCode != null
}

/** MEGA JSON API request shapes and envelope decoding (synthetic fixture contract, decision H4). */
internal object MegaWire {
    const val API_PATH = "/cs"
    const val ACTION_LOGIN = "us"
    const val ACTION_FETCH_NODES = "f"
    const val ACTION_DOWNLOAD_LINK = "g"

    /**
     * Login body. Synthetic-contract approximation: real MEGA derives a password key client-side
     * before sending `us`; the fixture routes match the action and the synthetic email only.
     * The password appears only in this request body and is never logged or stored.
     */
    fun loginBody(email: String, password: String): String =
        "{\"a\":\"$ACTION_LOGIN\",\"user\":${megaJsonStringLiteral(email)}," +
            "\"password\":${megaJsonStringLiteral(password)}}"

    /**
     * Node listing body. With a folder handle this is the public-shared-folder form
     * (`"c": <handle>, "r": 1`); without one it lists the signed-in account tree (`"a":"f"`).
     */
    fun fetchNodesBody(folderHandle: String?): String = if (folderHandle.isNullOrEmpty()) {
        "{\"a\":\"$ACTION_FETCH_NODES\"}"
    } else {
        "{\"a\":\"$ACTION_FETCH_NODES\",\"c\":${megaJsonStringLiteral(folderHandle)},\"r\":1}"
    }

    /** Download-link request for one file handle (`g: 1` asks for the direct URL). */
    fun downloadLinkBody(handle: String): String =
        "{\"a\":\"$ACTION_DOWNLOAD_LINK\",\"g\":1,\"n\":${megaJsonStringLiteral(handle)}}"

    /**
     * Parses a MEGA envelope. A bare result object is accepted as well as the usual one-element
     * array. Returns an empty envelope (both fields `null`) for bodies that are not a MEGA
     * envelope, so callers map the status/malformed outcome themselves.
     */
    fun parseEnvelope(body: String): MegaEnvelope {
        val root = MegaJson.parseOrNull(body)
        val first = when (root) {
            is MegaJsonValue.Arr -> root.items.firstOrNull() as? MegaJsonValue.Obj
            is MegaJsonValue.Obj -> root
            else -> null
        } ?: return MegaEnvelope(first = null, errorCode = null)
        val errorCode = first.longOrNull("e")
            ?.takeIf { it < 0L && it >= Int.MIN_VALUE }
            ?.toInt()
        return MegaEnvelope(first = first, errorCode = errorCode)
    }
}
