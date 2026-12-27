package com.hyperdm.browser.userscript

import com.hyperdm.core.userscript.UserscriptRunAt

/**
 * Wire values carried in a GM call result. Only these shapes cross the bridge: no arbitrary
 * objects, no functions, no DOM references, no page data.
 */
sealed interface UserscriptWireValue {
    data object Null : UserscriptWireValue
    data class Text(val value: String) : UserscriptWireValue
    data class NumberValue(val value: Double) : UserscriptWireValue
    data class Bool(val value: Boolean) : UserscriptWireValue
    data class TextList(val values: List<String>) : UserscriptWireValue

    /** Flat object of scalar string values; used for `GM_info` and network responses. */
    data class Fields(val fields: Map<String, String>) : UserscriptWireValue
}

/** Stable error code surfaced to the script world when a GM call is refused or fails. */
enum class UserscriptGmFailureCode(val wireName: String) {
    /** The permission gate refused the call. */
    DENIED("denied"),

    /** The request was malformed or exceeded a runtime bound. */
    INVALID_ARGS("invalid_args"),

    /** The script is paused, unknown or not injected in this session. */
    SCRIPT_UNAVAILABLE("script_unavailable"),

    /** The call had no effect because its target does not exist (for example an unknown key). */
    NOT_FOUND("not_found"),

    /** No body was provided by the app for the requested `@resource`. */
    RESOURCE_UNAVAILABLE("resource_unavailable"),

    /** The host runtime gave up waiting for the app's response. */
    TIMEOUT("timeout"),

    /** The host runtime's bounded in-flight queue was full. */
    BUSY("busy"),
    ;

    companion object {
        fun fromWireName(raw: String?): UserscriptGmFailureCode? =
            entries.firstOrNull { it.wireName == raw }
    }
}

/** Typed failure of a GM call. [detail] is always a safe, non-echoing explanation. */
data class UserscriptGmFailure(
    val code: UserscriptGmFailureCode,
    val detail: String,
) {
    companion object {
        fun denied(reason: GmDenialReason, detail: String): UserscriptGmFailure =
            UserscriptGmFailure(UserscriptGmFailureCode.DENIED, "${reason.name}: $detail")
    }
}

/** Host-side bounds and timeouts carried by every inject command. */
data class UserscriptHostOptions(
    val callTimeoutMs: Int = DEFAULT_CALL_TIMEOUT_MS,
    val networkTimeoutMs: Int = DEFAULT_NETWORK_TIMEOUT_MS,
    val maxInFlightCalls: Int = DEFAULT_MAX_IN_FLIGHT,
) {
    init {
        require(callTimeoutMs in 500..120_000) { "callTimeoutMs out of range" }
        require(networkTimeoutMs in 500..600_000) { "networkTimeoutMs out of range" }
        require(maxInFlightCalls in 1..256) { "maxInFlightCalls out of range" }
    }

    companion object {
        const val DEFAULT_CALL_TIMEOUT_MS: Int = 10_000
        const val DEFAULT_NETWORK_TIMEOUT_MS: Int = 60_000
        const val DEFAULT_MAX_IN_FLIGHT: Int = 32
    }
}

/** Why the host must tear a script down. Mirrors the engine-side removal paths. */
enum class UserscriptHostRemovalReason(val wireName: String) {
    USER_UNINSTALL("user_uninstall"),
    PAUSED("paused"),
    UPDATED("updated"),
    CLEARED_WITH_DATA("cleared_with_data"),
    SESSION_CLOSED("session_closed"),
    ;

    companion object {
        fun fromWireName(raw: String?): UserscriptHostRemovalReason? =
            entries.firstOrNull { it.wireName == raw }
    }
}

/**
 * Commands the app sends to `userscript-host.js` over the content-script channel. Every
 * command is bound to a [sessionId] (one per tab document) so the app layer can route it.
 */
sealed interface UserscriptHostCommand {
    val sessionId: String

    /** Injects one script during [UserscriptInjection.phase]. */
    data class Inject(
        override val sessionId: String,
        val injection: UserscriptInjection,
        val options: UserscriptHostOptions = UserscriptHostOptions(),
    ) : UserscriptHostCommand

    /** Tears down one running script (uninstall, pause, update or clear-with-data). */
    data class Remove(
        override val sessionId: String,
        val scriptId: String,
        val reason: UserscriptHostRemovalReason,
    ) : UserscriptHostCommand

    /** Invokes a registered script menu command. */
    data class MenuInvoke(
        override val sessionId: String,
        val scriptId: String,
        val commandId: String,
    ) : UserscriptHostCommand

    /** Response to a `gm.call` the host forwarded for [scriptId]. */
    data class GmResult(
        override val sessionId: String,
        val scriptId: String,
        val callId: String,
        val ok: Boolean,
        val value: UserscriptWireValue? = null,
        val failure: UserscriptGmFailure? = null,
    ) : UserscriptHostCommand

    /** Removes every script from the document. */
    data class Clear(override val sessionId: String) : UserscriptHostCommand

    /** Liveness probe; the host answers `host.pong`. */
    data class Ping(override val sessionId: String, val requestId: String) : UserscriptHostCommand
}

/** A script-scoped GM API call decoded from the host runtime. */
data class UserscriptGmCallMessage(
    override val scriptId: String,
    val callId: String,
    val apiName: String,
    val args: UserscriptGmArgs,
) : UserscriptHostMessage

/** Bounded string arguments for one GM call. No field may carry page markup or scripts. */
data class UserscriptGmArgs(
    val key: String? = null,
    val defaultValue: String? = null,
    val value: String? = null,
    val resourceName: String? = null,
    val url: String? = null,
    val method: String? = null,
    val css: String? = null,
    val caption: String? = null,
    val accessKey: String? = null,
    val commandId: String? = null,
)

/** Messages the host runtime sends to the app. */
sealed interface UserscriptHostMessage {
    val scriptId: String?
}

/** The host runtime loaded and is ready to receive inject commands for the document phase. */
data class UserscriptHostReady(
    val topFrame: Boolean,
) : UserscriptHostMessage {
    override val scriptId: String? get() = null
}

/** Answer to [UserscriptHostCommand.Ping]. */
data class UserscriptHostPong(
    val requestId: String,
) : UserscriptHostMessage {
    override val scriptId: String? get() = null
}

/** The wrapper started executing [scriptId]. */
data class UserscriptScriptStarted(override val scriptId: String) : UserscriptHostMessage

/** The wrapper stopped executing [scriptId] after an uncaught error; [message] is bounded. */
data class UserscriptScriptError(
    override val scriptId: String,
    val message: String,
) : UserscriptHostMessage

/** The wrapper finished executing [scriptId]. */
data class UserscriptScriptStopped(override val scriptId: String) : UserscriptHostMessage

/** Console line captured from the script wrapper; redacted by the log buffer. */
data class UserscriptLogMessage(
    override val scriptId: String,
    val level: UserscriptLogLevel,
    val message: String,
) : UserscriptHostMessage

/**
 * JSON codec for the userscript runtime protocol, version 1.
 *
 * It is self-contained (no `org.json`, no Android classes) so the same protocol logic is
 * exercised by JVM unit tests. Encoding is deterministic: object keys are written in a fixed
 * order. Decoding is strict: unknown types, wrong versions, oversized strings, invalid ids and
 * non-conforming shapes return `null` instead of throwing.
 *
 * Frame: every message is a single JSON object with `v: 1` and `type`. The host JS wraps the
 * message in `{ kind: "userscript", message: … }` on the native-messaging port, matching the
 * translate channel convention.
 */
object UserscriptRuntimeProtocol {
    /** Protocol version carried in every message. */
    const val VERSION: Int = 1

    /** Channel name used on the native-messaging port (`connectNative('hyperdm', …)`). */
    const val PORT_NAME: String = "userscript"

    /** Envelope kind for `browser.runtime.connectNative` messages. */
    const val ENVELOPE_KIND: String = "userscript"

    /** Largest accepted host → app message, in characters. */
    const val MAX_HOST_MESSAGE_CHARS: Int = 64 * 1024

    /** Largest accepted app → host command, in characters (includes script source). */
    const val MAX_COMMAND_CHARS: Int = 9 * 1024 * 1024

    /** Largest accepted `GM_setValue` value text, in characters. */
    const val MAX_VALUE_CHARS: Int = 256 * 1024

    /** Largest accepted log message from the host, in characters. */
    const val MAX_LOG_MESSAGE_CHARS: Int = 8 * 1024

    /** Largest accepted error text from the host, in characters. */
    const val MAX_ERROR_MESSAGE_CHARS: Int = 1024

    /** Largest accepted API name token. */
    const val MAX_API_NAME_CHARS: Int = 64

    /** Valid call and command ids. */
    val CALL_ID_REGEX: Regex = Regex("^[A-Za-z0-9._-]{1,32}$")

    private val API_TOKEN_REGEX = Regex("^[A-Za-z0-9_.]{1,64}$")

    // ---------------------------------------------------------------------------------------
    // Encoding: app → host commands
    // ---------------------------------------------------------------------------------------

    /** Encodes one [UserscriptHostCommand] as a protocol message. */
    fun encodeCommand(command: UserscriptHostCommand): String {
        val body = LinkedHashMap<String, Any?>()
        body["v"] = VERSION
        when (command) {
            is UserscriptHostCommand.Inject -> {
                body["type"] = "inject"
                body["sessionId"] = command.sessionId
                body["scriptId"] = command.injection.scriptId
                body["order"] = command.injection.order
                body["runAt"] = command.injection.runAt.id
                body["phase"] = command.injection.phase.wireName
                body["lateAttach"] = command.injection.lateAttach
                body["code"] = command.injection.code
                body["requires"] = command.injection.requires.map {
                    linkedMapOf<String, Any?>("url" to it.url, "code" to it.code)
                }
                body["resources"] = command.injection.resourceNames
                body["apis"] = command.injection.allowedApiNames
                body["options"] = linkedMapOf<String, Any?>(
                    "callTimeoutMs" to command.options.callTimeoutMs,
                    "networkTimeoutMs" to command.options.networkTimeoutMs,
                    "maxInFlightCalls" to command.options.maxInFlightCalls,
                )
            }

            is UserscriptHostCommand.Remove -> {
                body["type"] = "remove"
                body["sessionId"] = command.sessionId
                body["scriptId"] = command.scriptId
                body["reason"] = command.reason.wireName
            }

            is UserscriptHostCommand.MenuInvoke -> {
                body["type"] = "menu.invoke"
                body["sessionId"] = command.sessionId
                body["scriptId"] = command.scriptId
                body["commandId"] = command.commandId
            }

            is UserscriptHostCommand.GmResult -> {
                body["type"] = "gm.result"
                body["sessionId"] = command.sessionId
                body["scriptId"] = command.scriptId
                body["callId"] = command.callId
                body["ok"] = command.ok
                if (command.ok) {
                    body["value"] = encodeValue(command.value ?: UserscriptWireValue.Null)
                } else {
                    val failure = command.failure
                    body["error"] = linkedMapOf<String, Any?>(
                        "code" to (failure?.code?.wireName ?: UserscriptGmFailureCode.DENIED.wireName),
                        "detail" to (failure?.detail ?: "call refused"),
                    )
                }
            }

            is UserscriptHostCommand.Clear -> {
                body["type"] = "clear"
                body["sessionId"] = command.sessionId
            }

            is UserscriptHostCommand.Ping -> {
                body["type"] = "ping"
                body["sessionId"] = command.sessionId
                body["requestId"] = command.requestId
            }
        }
        return UserscriptJson.write(body)
    }

    private fun encodeValue(value: UserscriptWireValue): Any? = when (value) {
        UserscriptWireValue.Null -> null
        is UserscriptWireValue.Text -> value.value
        is UserscriptWireValue.NumberValue -> value.value
        is UserscriptWireValue.Bool -> value.value
        is UserscriptWireValue.TextList -> value.values
        is UserscriptWireValue.Fields -> LinkedHashMap<String, Any?>().apply {
            for ((k, v) in value.fields) put(k, v)
        }
    }

    private fun decodeValue(raw: Any?): UserscriptWireValue? = when (raw) {
        null -> UserscriptWireValue.Null
        is String -> UserscriptWireValue.Text(raw)
        is Boolean -> UserscriptWireValue.Bool(raw)
        is Double -> UserscriptWireValue.NumberValue(raw)
        is List<*> -> {
            if (raw.size > 1024) return null
            val strings = ArrayList<String>(raw.size)
            for (item in raw) {
                if (item !is String) return null
                strings.add(item)
            }
            UserscriptWireValue.TextList(strings)
        }

        is Map<*, *> -> {
            if (raw.size > 64) return null
            val fields = LinkedHashMap<String, String>()
            for ((k, v) in raw) {
                if (k !is String) return null
                if (v !is String) return null
                fields[k] = v
            }
            UserscriptWireValue.Fields(fields)
        }

        else -> null
    }

    // ---------------------------------------------------------------------------------------
    // Decoding: host → app messages
    // ---------------------------------------------------------------------------------------

    /**
     * Decodes one host → app message. Returns `null` for malformed, wrongly-versioned,
     * oversized, unknown-type or out-of-range input. A decoded API name is not checked against
     * the allowlist here: the permission gate is the single authority that denies unknown APIs.
     */
    fun decodeHostMessage(raw: String): UserscriptHostMessage? {
        if (raw.isEmpty() || raw.length > MAX_HOST_MESSAGE_CHARS) return null
        val root = UserscriptJson.parse(raw) as? Map<*, *> ?: return null
        if (!isVersionOne(root["v"])) return null
        val type = root["type"] as? String ?: return null
        return when (type) {
            "host.ready" -> UserscriptHostReady(topFrame = root["topFrame"] as? Boolean ?: true)
            "host.pong" -> {
                val requestId = root["requestId"] as? String ?: return null
                if (!CALL_ID_REGEX.matches(requestId)) return null
                UserscriptHostPong(requestId)
            }

            "script.started" -> {
                val scriptId = readScriptId(root) ?: return null
                UserscriptScriptStarted(scriptId)
            }

            "script.stopped" -> {
                val scriptId = readScriptId(root) ?: return null
                UserscriptScriptStopped(scriptId)
            }

            "script.error" -> {
                val scriptId = readScriptId(root) ?: return null
                val message = boundedString(root["message"], MAX_ERROR_MESSAGE_CHARS) ?: return null
                UserscriptScriptError(scriptId, message)
            }

            "log" -> {
                val scriptId = readScriptId(root) ?: return null
                val message = boundedString(root["message"], MAX_LOG_MESSAGE_CHARS) ?: return null
                val level = UserscriptLogLevel.fromWireName(root["level"] as? String)
                UserscriptLogMessage(scriptId, level, message)
            }

            "gm.call" -> {
                val scriptId = readScriptId(root) ?: return null
                val callId = root["callId"] as? String ?: return null
                if (!CALL_ID_REGEX.matches(callId)) return null
                val apiName = root["api"] as? String ?: return null
                if (!API_TOKEN_REGEX.matches(apiName)) return null
                val args = decodeArgs(root["args"]) ?: return null
                UserscriptGmCallMessage(scriptId, callId, apiName, args)
            }

            else -> null
        }
    }

    private val ARG_FIELD_LIMITS: Map<String, Int> = linkedMapOf(
        "key" to 256,
        "defaultValue" to MAX_VALUE_CHARS,
        "value" to MAX_VALUE_CHARS,
        "resourceName" to 128,
        "url" to 4096,
        "method" to 16,
        "css" to UserscriptRuntimeLimits.MAX_STYLE_CHARS,
        "caption" to UserscriptRuntimeLimits.MAX_MENU_CAPTION_CHARS,
        "accessKey" to UserscriptRuntimeLimits.MAX_MENU_ACCESS_KEY_CHARS,
        "commandId" to 32,
    )

    /**
     * Strictly decodes the `args` object of a `gm.call` frame. A missing `args` object, an
     * unknown field, a non-string value or an over-length value rejects the whole message.
     */
    private fun decodeArgs(raw: Any?): UserscriptGmArgs? {
        val map = raw as? Map<*, *> ?: return null
        if (map.size > ARG_FIELD_LIMITS.size) return null
        val values = HashMap<String, String>(map.size)
        for ((k, v) in map) {
            if (k !is String) return null
            val max = ARG_FIELD_LIMITS[k] ?: return null
            if (v !is String) return null
            if (v.length > max) return null
            values[k] = v
        }
        return UserscriptGmArgs(
            key = values["key"]?.ifEmpty { null },
            defaultValue = values["defaultValue"],
            value = values["value"],
            resourceName = values["resourceName"]?.ifEmpty { null },
            url = values["url"]?.ifEmpty { null },
            method = values["method"]?.ifEmpty { null },
            css = values["css"],
            caption = values["caption"],
            accessKey = values["accessKey"]?.ifEmpty { null },
            commandId = values["commandId"]?.ifEmpty { null },
        )
    }

    // ---------------------------------------------------------------------------------------
    // Encoding: host → app messages (used by tests; the JS host writes the same shape)
    // ---------------------------------------------------------------------------------------

    /** Encodes one host → app message. Mirrors `userscript-host.js`. */
    fun encodeHostMessage(message: UserscriptHostMessage): String {
        val body = LinkedHashMap<String, Any?>()
        body["v"] = VERSION
        when (message) {
            is UserscriptHostReady -> {
                body["type"] = "host.ready"
                body["topFrame"] = message.topFrame
            }

            is UserscriptHostPong -> {
                body["type"] = "host.pong"
                body["requestId"] = message.requestId
            }

            is UserscriptScriptStarted -> {
                body["type"] = "script.started"
                body["scriptId"] = message.scriptId
            }

            is UserscriptScriptStopped -> {
                body["type"] = "script.stopped"
                body["scriptId"] = message.scriptId
            }

            is UserscriptScriptError -> {
                body["type"] = "script.error"
                body["scriptId"] = message.scriptId
                body["message"] = message.message
            }

            is UserscriptLogMessage -> {
                body["type"] = "log"
                body["scriptId"] = message.scriptId
                body["level"] = message.level.wireName
                body["message"] = message.message
            }

            is UserscriptGmCallMessage -> {
                body["type"] = "gm.call"
                body["scriptId"] = message.scriptId
                body["callId"] = message.callId
                body["api"] = message.apiName
                val args = LinkedHashMap<String, Any?>()
                message.args.key?.let { args["key"] = it }
                message.args.defaultValue?.let { args["defaultValue"] = it }
                message.args.value?.let { args["value"] = it }
                message.args.resourceName?.let { args["resourceName"] = it }
                message.args.url?.let { args["url"] = it }
                message.args.method?.let { args["method"] = it }
                message.args.css?.let { args["css"] = it }
                message.args.caption?.let { args["caption"] = it }
                message.args.accessKey?.let { args["accessKey"] = it }
                message.args.commandId?.let { args["commandId"] = it }
                body["args"] = args
            }
        }
        return UserscriptJson.write(body)
    }

    // ---------------------------------------------------------------------------------------
    // Decoding: app → host commands (mirrors the JS decoder; used by round-trip tests)
    // ---------------------------------------------------------------------------------------

    /** Decodes one app → host command, or `null` when malformed. */
    fun decodeCommand(raw: String): UserscriptHostCommand? {
        if (raw.isEmpty() || raw.length > MAX_COMMAND_CHARS) return null
        val root = UserscriptJson.parse(raw) as? Map<*, *> ?: return null
        if (!isVersionOne(root["v"])) return null
        val type = root["type"] as? String ?: return null
        val sessionId = boundedString(root["sessionId"], 64) ?: return null
        if (!UserscriptRuntimeLimits.isValidId(sessionId)) return null
        return when (type) {
            "inject" -> decodeInject(root, sessionId)
            "remove" -> {
                val scriptId = readScriptId(root) ?: return null
                val reason = UserscriptHostRemovalReason.fromWireName(root["reason"] as? String) ?: return null
                UserscriptHostCommand.Remove(sessionId, scriptId, reason)
            }

            "menu.invoke" -> {
                val scriptId = readScriptId(root) ?: return null
                val commandId = boundedString(root["commandId"], 32) ?: return null
                if (!CALL_ID_REGEX.matches(commandId)) return null
                UserscriptHostCommand.MenuInvoke(sessionId, scriptId, commandId)
            }

            "gm.result" -> {
                val scriptId = readScriptId(root) ?: return null
                val callId = boundedString(root["callId"], 32) ?: return null
                if (!CALL_ID_REGEX.matches(callId)) return null
                val ok = root["ok"] as? Boolean ?: return null
                if (ok) {
                    val value = decodeValue(root["value"]) ?: return null
                    UserscriptHostCommand.GmResult(sessionId, scriptId, callId, ok = true, value = value)
                } else {
                    val error = root["error"] as? Map<*, *> ?: return null
                    val code = UserscriptGmFailureCode.fromWireName(error["code"] as? String) ?: return null
                    val detail = boundedString(error["detail"], 512) ?: return null
                    UserscriptHostCommand.GmResult(
                        sessionId, scriptId, callId, ok = false, failure = UserscriptGmFailure(code, detail),
                    )
                }
            }

            "clear" -> UserscriptHostCommand.Clear(sessionId)
            "ping" -> {
                val requestId = boundedString(root["requestId"], 32) ?: return null
                if (!CALL_ID_REGEX.matches(requestId)) return null
                UserscriptHostCommand.Ping(sessionId, requestId)
            }

            else -> null
        }
    }

    private fun decodeInject(root: Map<*, *>, sessionId: String): UserscriptHostCommand? {
        val scriptId = readScriptId(root) ?: return null
        val order = (root["order"] as? Double)?.toInt() ?: return null
        if (order < 0) return null
        val runAt = UserscriptRunAt.fromId(root["runAt"] as? String ?: return null) ?: return null
        val phase = UserscriptDocumentPhase.fromWireName(root["phase"] as? String) ?: return null
        val lateAttach = root["lateAttach"] as? Boolean ?: false
        val code = root["code"] as? String ?: return null
        if (code.isEmpty() || code.toByteArray(Charsets.UTF_8).size.toLong() > UserscriptRuntimeLimits.MAX_SCRIPT_BYTES) {
            return null
        }
        val requiresRaw = root["requires"] as? List<*> ?: return null
        if (requiresRaw.size > UserscriptRuntimeLimits.MAX_REQUIRE_SOURCES) return null
        val requires = ArrayList<UserscriptProvidedRequire>(requiresRaw.size)
        for (item in requiresRaw) {
            val map = item as? Map<*, *> ?: return null
            val url = boundedString(map["url"], UserscriptRuntimeLimits.MAX_URL_CHARS) ?: return null
            val body = map["code"] as? String ?: return null
            if (body.length > UserscriptRuntimeLimits.MAX_REQUIRE_SOURCE_CHARS) return null
            requires.add(UserscriptProvidedRequire(url, null, body))
        }
        val resourcesRaw = root["resources"] as? List<*> ?: return null
        if (resourcesRaw.size > UserscriptRuntimeLimits.MAX_RESOURCES) return null
        val resourceNames = resourcesRaw.map { it as? String ?: return null }
        if (resourceNames.any { !UserscriptRuntimeLimits.RESOURCE_NAME_REGEX.matches(it) }) return null
        val apisRaw = root["apis"] as? List<*> ?: return null
        if (apisRaw.size > GmApi.entries.size) return null
        val apis = apisRaw.map { it as? String ?: return null }
        if (apis.any { GmApi.fromName(it) == null }) return null
        val optionsMap = root["options"] as? Map<*, *> ?: return null
        val callTimeout = (optionsMap["callTimeoutMs"] as? Double)?.toInt() ?: return null
        val networkTimeout = (optionsMap["networkTimeoutMs"] as? Double)?.toInt() ?: return null
        val maxInFlight = (optionsMap["maxInFlightCalls"] as? Double)?.toInt() ?: return null
        val options = runCatching {
            UserscriptHostOptions(callTimeout, networkTimeout, maxInFlight)
        }.getOrNull() ?: return null
        val injection = UserscriptInjection(
            scriptId = scriptId,
            order = order,
            runAt = runAt,
            phase = phase,
            code = code,
            requires = requires,
            resourceNames = resourceNames,
            allowedApiNames = apis,
            lateAttach = lateAttach,
        )
        return UserscriptHostCommand.Inject(sessionId, injection, options)
    }

    // ---------------------------------------------------------------------------------------
    // Shared readers
    // ---------------------------------------------------------------------------------------

    private fun isVersionOne(raw: Any?): Boolean = raw is Double && raw == 1.0

    private fun readScriptId(root: Map<*, *>): String? {
        val scriptId = root["scriptId"] as? String ?: return null
        return if (UserscriptRuntimeLimits.isValidId(scriptId)) scriptId else null
    }

    private fun boundedString(raw: Any?, maxChars: Int): String? {
        if (raw !is String) return null
        if (raw.length > maxChars) return null
        return raw
    }
}

/**
 * Minimal strict JSON reader/writer used only by [UserscriptRuntimeProtocol].
 *
 * The reader accepts `Map`/`List`/`String`/`Double`/`Boolean`/`null`, enforces a depth limit and
 * rejects trailing content. The writer escapes control characters and writes object keys in the
 * map's iteration order so output is deterministic.
 */
internal object UserscriptJson {
    private const val MAX_DEPTH = 24

    /** Parses [text], or returns `null` when it is not a single well-formed JSON value. */
    fun parse(text: String): Any? {
        val reader = Reader(text)
        val value = runCatching {
            val parsed = reader.readValue(0)
            reader.skipWhitespace()
            if (reader.pos != text.length) null else parsed
        }.getOrNull()
        return value
    }

    /** Serialises [value]; throws [IllegalArgumentException] for unsupported types. */
    fun write(value: Any?): String {
        val out = StringBuilder()
        writeValue(out, value, 0)
        return out.toString()
    }

    private fun writeValue(out: StringBuilder, value: Any?, depth: Int) {
        require(depth <= MAX_DEPTH) { "json depth" }
        when (value) {
            null -> out.append("null")
            is Boolean -> out.append(if (value) "true" else "false")
            is Int -> out.append(value.toString())
            is Long -> out.append(value.toString())
            is Double -> {
                require(!value.isNaN() && !value.isInfinite()) { "json number" }
                out.append(if (value == Math.floor(value) && Math.abs(value) < 1e15) {
                    value.toLong().toString()
                } else {
                    value.toString()
                })
            }

            is String -> writeString(out, value)
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((k, v) in value) {
                    val key = k as? String ?: throw IllegalArgumentException("json key")
                    if (!first) out.append(',')
                    first = false
                    writeString(out, key)
                    out.append(':')
                    writeValue(out, v, depth + 1)
                }
                out.append('}')
            }

            is List<*> -> {
                out.append('[')
                var first = true
                for (item in value) {
                    if (!first) out.append(',')
                    first = false
                    writeValue(out, item, depth + 1)
                }
                out.append(']')
            }

            else -> throw IllegalArgumentException("json type")
        }
    }

    private fun writeString(out: StringBuilder, value: String) {
        out.append('"')
        for (c in value) {
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c < ' ' -> out.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> out.append(c)
            }
        }
        out.append('"')
    }

    private class Reader(private val text: String) {
        var pos = 0

        fun skipWhitespace() {
            while (pos < text.length && (text[pos] == ' ' || text[pos] == '\n' || text[pos] == '\r' || text[pos] == '\t')) {
                pos++
            }
        }

        fun readValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw IllegalArgumentException("depth")
            skipWhitespace()
            if (pos >= text.length) throw IllegalArgumentException("eof")
            return when (val c = text[pos]) {
                '{' -> readObject(depth + 1)
                '[' -> readArray(depth + 1)
                '"' -> readString()
                't' -> {
                    expect("true"); true
                }

                'f' -> {
                    expect("false"); false
                }

                'n' -> {
                    expect("null"); null
                }

                else -> if (c == '-' || c in '0'..'9') readNumber() else throw IllegalArgumentException("token")
            }
        }

        private fun readObject(depth: Int): Map<String, Any?> {
            pos++
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') {
                pos++; return map
            }
            var count = 0
            while (true) {
                if (++count > MAX_OBJECT_KEYS) throw IllegalArgumentException("keys")
                skipWhitespace()
                if (peek() != '"') throw IllegalArgumentException("key")
                val key = readString()
                skipWhitespace()
                if (peek() != ':') throw IllegalArgumentException("colon")
                pos++
                val value = readValue(depth)
                map[key] = value
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++; return map
                    }

                    else -> throw IllegalArgumentException("object")
                }
            }
        }

        private fun readArray(depth: Int): List<Any?> {
            pos++
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') {
                pos++; return list
            }
            var count = 0
            while (true) {
                if (++count > MAX_ARRAY_ITEMS) throw IllegalArgumentException("items")
                list.add(readValue(depth))
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++; return list
                    }

                    else -> throw IllegalArgumentException("array")
                }
            }
        }

        private fun readString(): String {
            pos++
            val out = StringBuilder()
            while (pos < text.length) {
                val c = text[pos++]
                when (c) {
                    '"' -> return out.toString()
                    '\\' -> {
                        if (pos >= text.length) throw IllegalArgumentException("escape")
                        when (val esc = text[pos++]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (pos + 4 > text.length) throw IllegalArgumentException("unicode")
                                val code = text.substring(pos, pos + 4).toIntOrNull(16)
                                    ?: throw IllegalArgumentException("unicode")
                                out.append(code.toChar())
                                pos += 4
                            }

                            else -> throw IllegalArgumentException("escape")
                        }
                    }

                    else -> {
                        if (c < ' ') throw IllegalArgumentException("control")
                        out.append(c)
                    }
                }
            }
            throw IllegalArgumentException("unterminated")
        }

        private fun readNumber(): Double {
            val start = pos
            if (peek() == '-') pos++
            var digits = 0
            while (pos < text.length && text[pos] in '0'..'9') {
                pos++; digits++
            }
            if (digits == 0) throw IllegalArgumentException("number")
            if (peek() == '.') {
                pos++
                var frac = 0
                while (pos < text.length && text[pos] in '0'..'9') {
                    pos++; frac++
                }
                if (frac == 0) throw IllegalArgumentException("number")
            }
            if (peek() == 'e' || peek() == 'E') {
                pos++
                if (peek() == '+' || peek() == '-') pos++
                var exp = 0
                while (pos < text.length && text[pos] in '0'..'9') {
                    pos++; exp++
                }
                if (exp == 0) throw IllegalArgumentException("number")
            }
            val raw = text.substring(start, pos)
            return raw.toDoubleOrNull() ?: throw IllegalArgumentException("number")
        }

        private fun expect(word: String) {
            if (!text.startsWith(word, pos)) throw IllegalArgumentException("literal")
            pos += word.length
        }

        private fun peek(): Char = text.getOrNull(pos) ?: '\u0000'
    }

    private const val MAX_OBJECT_KEYS = 128
    private const val MAX_ARRAY_ITEMS = 1024
}
