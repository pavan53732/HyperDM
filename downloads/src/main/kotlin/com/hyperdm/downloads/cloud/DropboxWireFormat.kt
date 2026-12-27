package com.hyperdm.downloads.cloud

/**
 * Minimal strict JSON reader used only for Dropbox wire payloads (metadata, folder listings).
 *
 * `:downloads` has no JSON library on its unit-test classpath and `org.json` is an Android stub in
 * local JVM tests, so the resolver parses the small, well-defined Dropbox response shapes with this
 * reader. It is intentionally strict: truncated bodies, trailing content, unexpected literals and
 * excessive nesting are rejected with [DropboxJsonException], which the resolver turns into
 * [CloudError.MalformedResponse]. Parsing never touches the network, logs values, or keeps any
 * reference to the raw response body.
 *
 * This is a wire reader, not a general-purpose JSON implementation: it produces an immutable value
 * tree, accepts every valid JSON token form, and keeps numbers as their raw text so callers decide
 * how to interpret them.
 */
internal sealed interface DropboxJsonValue {
    data class Obj(val fields: Map<String, DropboxJsonValue>) : DropboxJsonValue
    data class Arr(val items: List<DropboxJsonValue>) : DropboxJsonValue
    data class Str(val value: String) : DropboxJsonValue
    data class Num(val raw: String) : DropboxJsonValue {
        val longOrNull: Long? get() = raw.toLongOrNull()
    }
    data class Bool(val value: Boolean) : DropboxJsonValue
    data object Null : DropboxJsonValue
}

/** Thrown by [DropboxJson.parse] for a payload that is not valid JSON. Never carries body text. */
internal class DropboxJsonException(message: String) : Exception(message)

internal object DropboxJson {
    private const val MAX_DEPTH = 64

    /** Parses [text] as one JSON document; throws [DropboxJsonException] when it is not valid JSON. */
    fun parse(text: String): DropboxJsonValue = Parser(text).parseDocument()

    /** Parses [text] as a JSON object, or returns `null` when it is invalid or not an object. */
    fun parseObjectOrNull(text: String): DropboxJsonValue.Obj? = try {
        parse(text) as? DropboxJsonValue.Obj
    } catch (e: DropboxJsonException) {
        null
    }

    private class Parser(private val text: String) {
        private var index = 0
        private var depth = 0

        fun parseDocument(): DropboxJsonValue {
            skipWhitespace()
            val value = parseValue()
            skipWhitespace()
            if (index != text.length) fail("trailing content")
            return value
        }

        private fun parseValue(): DropboxJsonValue {
            skipWhitespace()
            if (index >= text.length) fail("unexpected end of input")
            return when (val ch = text[index]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> DropboxJsonValue.Str(parseString())
                't' -> { expectLiteral("true"); DropboxJsonValue.Bool(true) }
                'f' -> { expectLiteral("false"); DropboxJsonValue.Bool(false) }
                'n' -> { expectLiteral("null"); DropboxJsonValue.Null }
                else -> if (ch == '-' || ch in '0'..'9') parseNumber() else fail("unexpected token")
            }
        }

        private fun parseObject(): DropboxJsonValue.Obj {
            enter()
            index += 1 // consume '{'
            val fields = LinkedHashMap<String, DropboxJsonValue>()
            skipWhitespace()
            if (peek() == '}') {
                index += 1
                leave()
                return DropboxJsonValue.Obj(fields)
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
                        return DropboxJsonValue.Obj(fields)
                    }
                    else -> fail("expected ',' or '}'")
                }
            }
        }

        private fun parseArray(): DropboxJsonValue.Arr {
            enter()
            index += 1 // consume '['
            val items = ArrayList<DropboxJsonValue>()
            skipWhitespace()
            if (peek() == ']') {
                index += 1
                leave()
                return DropboxJsonValue.Arr(items)
            }
            while (true) {
                items.add(parseValue())
                skipWhitespace()
                when (peek()) {
                    ',' -> index += 1
                    ']' -> {
                        index += 1
                        leave()
                        return DropboxJsonValue.Arr(items)
                    }
                    else -> fail("expected ',' or ']'")
                }
            }
        }

        private fun parseString(): String {
            index += 1 // consume opening quote
            val out = StringBuilder()
            while (index < text.length) {
                val ch = text[index]
                when {
                    ch == '"' -> {
                        index += 1
                        return out.toString()
                    }
                    ch == '\\' -> {
                        index += 1
                        if (index >= text.length) fail("unterminated escape")
                        when (val escaped = text[index]) {
                            '"', '\\', '/' -> { out.append(escaped); index += 1 }
                            'b' -> { out.append('\b'); index += 1 }
                            'f' -> { out.append('\u000C'); index += 1 }
                            'n' -> { out.append('\n'); index += 1 }
                            'r' -> { out.append('\r'); index += 1 }
                            't' -> { out.append('\t'); index += 1 }
                            'u' -> {
                                if (index + 4 >= text.length) fail("truncated unicode escape")
                                val code = text.substring(index + 1, index + 5).toIntOrNull(16)
                                    ?: fail("invalid unicode escape")
                                out.append(code.toChar())
                                index += 5
                            }
                            else -> fail("invalid escape")
                        }
                    }
                    ch < ' ' -> fail("raw control character in string")
                    else -> { out.append(ch); index += 1 }
                }
            }
            fail("unterminated string")
            error("unreachable")
        }

        private fun parseNumber(): DropboxJsonValue.Num {
            val start = index
            if (peek() == '-') index += 1
            val digitsStart = index
            while (index < text.length && text[index] in '0'..'9') index += 1
            if (index == digitsStart) fail("invalid number")
            if (index < text.length && text[index] == '.') {
                index += 1
                val fractionStart = index
                while (index < text.length && text[index] in '0'..'9') index += 1
                if (index == fractionStart) fail("invalid fraction")
            }
            if (index < text.length && (text[index] == 'e' || text[index] == 'E')) {
                index += 1
                if (index < text.length && (text[index] == '+' || text[index] == '-')) index += 1
                val exponentStart = index
                while (index < text.length && text[index] in '0'..'9') index += 1
                if (index == exponentStart) fail("invalid exponent")
            }
            return DropboxJsonValue.Num(text.substring(start, index))
        }

        private fun expectLiteral(literal: String) {
            if (!text.startsWith(literal, index)) fail("unexpected literal")
            index += literal.length
        }

        private fun peek(): Char {
            if (index >= text.length) fail("unexpected end of input")
            return text[index]
        }

        private fun skipWhitespace() {
            while (index < text.length) {
                when (text[index]) {
                    ' ', '\t', '\n', '\r' -> index += 1
                    else -> return
                }
            }
        }

        private fun enter() {
            depth += 1
            if (depth > MAX_DEPTH) fail("nesting too deep")
        }

        private fun leave() {
            depth -= 1
        }

        private fun fail(message: String): Nothing = throw DropboxJsonException(message)
    }
}

internal fun DropboxJsonValue.Obj.objectOrNull(key: String): DropboxJsonValue.Obj? =
    fields[key] as? DropboxJsonValue.Obj

internal fun DropboxJsonValue.Obj.arrayOrNull(key: String): DropboxJsonValue.Arr? =
    fields[key] as? DropboxJsonValue.Arr

internal fun DropboxJsonValue.Obj.stringOrNull(key: String): String? =
    (fields[key] as? DropboxJsonValue.Str)?.value

internal fun DropboxJsonValue.Obj.longOrNull(key: String): Long? =
    (fields[key] as? DropboxJsonValue.Num)?.longOrNull

internal fun DropboxJsonValue.Obj.booleanOrNull(key: String): Boolean? =
    (fields[key] as? DropboxJsonValue.Bool)?.value

/**
 * Encodes [value] as a JSON string literal, quotes included, escaping quotes, backslashes and
 * control characters. Used to build Dropbox request bodies (share link, folder id, cursor). The
 * encoded text is a request body, never logged.
 */
internal fun jsonStringLiteral(value: String): String {
    val out = StringBuilder(value.length + 2)
    out.append('"')
    for (character in value) {
        when {
            character == '"' -> out.append("\\\"")
            character == '\\' -> out.append("\\\\")
            character == '\n' -> out.append("\\n")
            character == '\r' -> out.append("\\r")
            character == '\t' -> out.append("\\t")
            character < ' ' -> {
                out.append("\\u")
                val code = character.code
                out.append(HEX_DIGITS[(code shr 12) and 0xF])
                out.append(HEX_DIGITS[(code shr 8) and 0xF])
                out.append(HEX_DIGITS[(code shr 4) and 0xF])
                out.append(HEX_DIGITS[code and 0xF])
            }
            else -> out.append(character)
        }
    }
    out.append('"')
    return out.toString()
}

private const val HEX_DIGITS = "0123456789abcdef"
