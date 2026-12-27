package com.hyperdm.downloads.cloud

import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext

/**
 * Wire/transport seam for [GoogleDriveResolver] (catalog 2.11.1–2.11.3, decision H4).
 *
 * The resolver never touches OkHttp, Android or a JSON library directly: it speaks to a
 * [GoogleDriveHttpPort] (injectable fake in tests, [HttpClientGoogleDrivePort] in production) and
 * to a [GoogleDriveTokenSource] (implemented in `:app` over the W12-02 `CloudTokenStore`).
 *
 * Privacy: request URLs may carry a Drive `resourceKey` and request headers carry a bearer token;
 * neither is ever logged, stored in a plan/node/error or included in `toString` output.
 */
data class GoogleDriveHttpResponse(
    val statusCode: Int,
    val body: String,
    val headers: Map<String, String> = emptyMap(),
) {
    /** Case-insensitive header lookup. */
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    override fun toString(): String =
        "GoogleDriveHttpResponse(statusCode=$statusCode, bodyChars=${body.length}, headerCount=${headers.size})"
}

/**
 * Minimal HTTP port used by [GoogleDriveResolver]. Only GET is needed: Drive metadata, listings and
 * a bounded media verification probe.
 *
 * Implementations must:
 * - never log the URL or headers (they can contain a bearer token or a Drive `resourceKey`);
 * - throw [java.io.IOException] (or any exception) on transport failure;
 * - cooperate with coroutine cancellation.
 */
interface GoogleDriveHttpPort {
    suspend fun get(url: String, headers: Map<String, String> = emptyMap()): GoogleDriveHttpResponse
}

/**
 * Production adapter over the shared `:core` HTTP client, so Drive metadata calls inherit the
 * project's single redirect/credential-scope policy.
 *
 * Cancellation: [HttpClient.probe] executes a blocking OkHttp call on `Dispatchers.IO`, so a call
 * already in flight is not aborted mid-read; cancellation surfaces as a [kotlinx.coroutines.CancellationException]
 * when the call returns, and [GoogleDriveResolver] additionally checks the coroutine context between
 * every request, page and folder so an expansion stops promptly.
 */
class HttpClientGoogleDrivePort(
    private val client: HttpClient,
    private val maxBodyBytes: Long = DEFAULT_MAX_BODY_BYTES,
) : GoogleDriveHttpPort {
    init {
        require(maxBodyBytes > 0L) { "maxBodyBytes must be positive" }
    }

    override suspend fun get(url: String, headers: Map<String, String>): GoogleDriveHttpResponse {
        val result = client.probe(
            ctx = RequestContext(url = url, headers = headers, useProxy = true),
            maxBytes = maxBodyBytes,
        )
        return GoogleDriveHttpResponse(
            statusCode = result.code,
            body = result.bytes?.toString(Charsets.UTF_8).orEmpty(),
            headers = result.headers,
        )
    }

    companion object {
        /** Drive metadata pages and listings are small; this caps a hostile/oversized response. */
        const val DEFAULT_MAX_BODY_BYTES: Long = 4L * 1024L * 1024L
    }
}

/**
 * Outcome of an access-token lookup or refresh. The token is secret material:
 * [Available.toString] redacts it and callers must never log, persist or embed it.
 */
sealed interface GoogleDriveTokenResult {
    data class Available(val accessToken: String) : GoogleDriveTokenResult {
        override fun toString(): String = "Available(accessToken=<redacted>)"
    }

    /** A typed W12-01 auth error (`SignInRequired`, `SessionExpired`, `AccountBlocked`, ...). */
    data class Unavailable(val error: CloudError) : GoogleDriveTokenResult
}

/**
 * Credential seam for [GoogleDriveResolver].
 *
 * Extends [CloudTokenProvider] (the W12-02 `CloudTokenStore` already satisfies `authState`) with the
 * two secret-bearing operations a resolver needs. The production adapter lives in `:app` because
 * `:downloads` must not depend on `:storage` or on the W12-04 OAuth flow:
 *
 * ```
 * class StoreBackedDriveTokenSource(
 *     private val store: CloudTokenStore,
 *     private val refresher: DriveTokenRefresher,
 * ) : GoogleDriveTokenSource {
 *     override suspend fun authState(provider: CloudProvider) = store.authState(provider)
 *     override suspend fun accessToken() = when (val r = store.accessToken(CloudProvider.GOOGLE_DRIVE)) {
 *         is CloudResult.Success -> GoogleDriveTokenResult.Available(r.value.value)
 *         is CloudResult.Failure -> GoogleDriveTokenResult.Unavailable(r.error)
 *     }
 *     override suspend fun refreshAccessToken(): GoogleDriveTokenResult = refresher.refresh() // W12-04
 * }
 * ```
 */
interface GoogleDriveTokenSource : CloudTokenProvider {
    /** Returns the currently stored access token, or a typed auth error. Never log the token. */
    suspend fun accessToken(): GoogleDriveTokenResult

    /** Attempts an OAuth refresh and returns the new access token, or a typed auth error. */
    suspend fun refreshAccessToken(): GoogleDriveTokenResult
}

/**
 * Tunables for [GoogleDriveResolver]. Defaults are conservative caps so a hostile or accidentally
 * recursive shared folder can never make expansion unbounded (2.11.2).
 */
data class GoogleDriveConfig(
    /** Drive API base; overridable for mock/fixture routing only. */
    val apiBase: String = "https://www.googleapis.com",
    /** `files.list` page size (Drive maximum is 1000; the fixtures serve 100-file pages). */
    val pageSize: Int = 100,
    /** Maximum listing pages fetched per folder before the folder is reported incomplete. */
    val maxPagesPerFolder: Int = 20,
    /** Maximum number of folders listed in one resolution. */
    val maxFolders: Int = 200,
    /** Maximum number of file nodes kept in one resolution. */
    val maxFiles: Int = 2_000,
    /** Maximum folder nesting depth followed during recursive expansion. */
    val maxDepth: Int = 20,
    /**
     * When true (default) a directly resolved binary file is verified with a one-byte ranged
     * `alt=media` probe so an owner-disabled download or locked video is reported honestly before a
     * transfer starts. Folder children are never probed (that would be one request per file).
     */
    val verifyFileDownloads: Boolean = true,
) {
    init {
        require(apiBase.startsWith("https://") && !apiBase.endsWith("/")) { "apiBase must be an https origin without a trailing slash" }
        require(pageSize in 1..1_000) { "pageSize must be between 1 and 1000" }
        require(maxPagesPerFolder >= 1) { "maxPagesPerFolder must be positive" }
        require(maxFolders >= 0) { "maxFolders must not be negative" }
        require(maxFiles >= 0) { "maxFiles must not be negative" }
        require(maxDepth >= 0) { "maxDepth must not be negative" }
    }
}

/**
 * Minimal, dependency-free JSON reader used to decode Drive API responses.
 *
 * `:downloads` has no JSON library and Android's `org.json` stubs throw in plain JVM unit tests, so
 * the resolver decodes the small Drive metadata/list shapes with this strict subset parser. It is
 * intentionally narrow: it returns `null` for malformed input (which the resolver maps to
 * [CloudError.MalformedResponse]) and never throws.
 */
internal sealed interface DriveJsonValue {
    data class Obj(val values: Map<String, DriveJsonValue>) : DriveJsonValue {
        operator fun get(key: String): DriveJsonValue? = values[key]
        fun string(key: String): String? = (values[key] as? Str)?.value
        fun obj(key: String): Obj? = values[key] as? Obj
        fun array(key: String): Arr? = values[key] as? Arr
        fun bool(key: String): Boolean? = (values[key] as? Bool)?.value
        fun long(key: String): Long? = when (val value = values[key]) {
            is Str -> value.value.toLongOrNull()
            is Num -> value.raw.toLongOrNull()
            else -> null
        }
    }

    data class Arr(val values: List<DriveJsonValue>) : DriveJsonValue

    data class Str(val value: String) : DriveJsonValue

    data class Num(val raw: String) : DriveJsonValue

    data class Bool(val value: Boolean) : DriveJsonValue

    data object Null : DriveJsonValue
}

internal object DriveJson {
    private const val MAX_DEPTH = 32
    private const val MAX_INPUT_CHARS = 4 * 1024 * 1024

    fun parse(text: String): DriveJsonValue? {
        if (text.isEmpty() || text.length > MAX_INPUT_CHARS) return null
        return try {
            val parser = DriveJsonParser(text)
            val value = parser.parseDocument()
            value
        } catch (_: DriveJsonParseException) {
            null
        } catch (_: IndexOutOfBoundsException) {
            null
        }
    }

    fun parseObject(text: String): DriveJsonValue.Obj? = parse(text) as? DriveJsonValue.Obj
}

private class DriveJsonParseException : IllegalArgumentException()

private class DriveJsonParser(private val text: String) {
    private var index = 0

    fun parseDocument(): DriveJsonValue {
        skipWhitespace()
        val value = parseValue(0)
        skipWhitespace()
        if (index != text.length) fail()
        return value
    }

    private fun parseValue(depth: Int): DriveJsonValue {
        if (depth > 32) fail()
        skipWhitespace()
        if (index >= text.length) fail()
        return when (val c = text[index]) {
            '{' -> parseObject(depth)
            '[' -> parseArray(depth)
            '"' -> DriveJsonValue.Str(parseString())
            't' -> {
                literal("true")
                DriveJsonValue.Bool(true)
            }
            'f' -> {
                literal("false")
                DriveJsonValue.Bool(false)
            }
            'n' -> {
                literal("null")
                DriveJsonValue.Null
            }
            else -> {
                if (c == '-' || c in '0'..'9') DriveJsonValue.Num(parseNumber()) else fail()
            }
        }
    }

    private fun literal(expected: String) {
        if (!text.startsWith(expected, index)) fail()
        index += expected.length
    }

    private fun parseObject(depth: Int): DriveJsonValue.Obj {
        expect('{')
        skipWhitespace()
        val values = LinkedHashMap<String, DriveJsonValue>()
        if (peek() == '}') {
            index++
            return DriveJsonValue.Obj(values)
        }
        while (true) {
            skipWhitespace()
            if (peek() != '"') fail()
            val key = parseString()
            skipWhitespace()
            expect(':')
            values[key] = parseValue(depth + 1)
            skipWhitespace()
            when (peek()) {
                ',' -> index++
                '}' -> {
                    index++
                    return DriveJsonValue.Obj(values)
                }
                else -> fail()
            }
        }
    }

    private fun parseArray(depth: Int): DriveJsonValue.Arr {
        expect('[')
        skipWhitespace()
        val values = ArrayList<DriveJsonValue>()
        if (peek() == ']') {
            index++
            return DriveJsonValue.Arr(values)
        }
        while (true) {
            values.add(parseValue(depth + 1))
            skipWhitespace()
            when (peek()) {
                ',' -> index++
                ']' -> {
                    index++
                    return DriveJsonValue.Arr(values)
                }
                else -> fail()
            }
        }
    }

    private fun parseString(): String {
        expect('"')
        val out = StringBuilder()
        while (true) {
            if (index >= text.length) fail()
            val c = text[index++]
            when {
                c == '"' -> return out.toString()
                c == '\\' -> {
                    if (index >= text.length) fail()
                    when (val escape = text[index++]) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        '/' -> out.append('/')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            if (index + 4 > text.length) fail()
                            val hex = text.substring(index, index + 4)
                            if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) fail()
                            out.append(hex.toInt(16).toChar())
                            index += 4
                        }
                        else -> fail()
                    }
                }
                c.code < 0x20 -> fail()
                else -> out.append(c)
            }
        }
    }

    private fun parseNumber(): String {
        val start = index
        if (peek() == '-') index++
        if (index >= text.length) fail()
        if (text[index] == '0') {
            index++
        } else if (text[index] in '1'..'9') {
            while (index < text.length && text[index].isDigit()) index++
        } else {
            fail()
        }
        if (index < text.length && text[index] == '.') {
            index++
            if (index >= text.length || text[index] !in '0'..'9') fail()
            while (index < text.length && text[index].isDigit()) index++
        }
        if (index < text.length && (text[index] == 'e' || text[index] == 'E')) {
            index++
            if (index < text.length && (text[index] == '+' || text[index] == '-')) index++
            if (index >= text.length || text[index] !in '0'..'9') fail()
            while (index < text.length && text[index].isDigit()) index++
        }
        return text.substring(start, index)
    }

    private fun skipWhitespace() {
        while (index < text.length && text[index] in " \t\r\n") index++
    }

    private fun peek(): Char? = if (index < text.length) text[index] else null

    private fun expect(expected: Char) {
        if (peek() != expected) fail()
        index++
    }

    private fun fail(): Nothing = throw DriveJsonParseException()
}
