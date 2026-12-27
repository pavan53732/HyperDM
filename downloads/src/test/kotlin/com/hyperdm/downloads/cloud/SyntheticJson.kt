package com.hyperdm.downloads.cloud

/**
 * Minimal, dependency-free JSON reader used only by unit tests.
 *
 * The `:downloads` unit-test classpath has no JSON library and Android's `org.json` stubs throw in
 * plain JVM unit tests, so the cloud mock fixtures are validated and inspected with this strict
 * RFC 8259 subset parser instead. It is intentionally test-only and never shipped in the APK.
 */
sealed interface SyntheticJsonValue {
    data class Obj(val values: Map<String, SyntheticJsonValue>) : SyntheticJsonValue {
        operator fun get(key: String): SyntheticJsonValue? = values[key]
        fun containsKey(key: String): Boolean = values.containsKey(key)
    }

    data class Arr(val values: List<SyntheticJsonValue>) : SyntheticJsonValue

    data class Str(val value: String) : SyntheticJsonValue

    data class Num(val raw: String) : SyntheticJsonValue {
        val intOrNull: Int? get() = raw.toIntOrNull()
        val longOrNull: Long? get() = raw.toLongOrNull()
        val doubleOrNull: Double? get() = raw.toDoubleOrNull()
    }

    data class Bool(val value: Boolean) : SyntheticJsonValue

    data object Null : SyntheticJsonValue
}

class SyntheticJsonParseException(message: String, val offset: Int) :
    IllegalArgumentException("$message at offset $offset")

/** Strict JSON parser: rejects trailing data, trailing commas, comments, and unescaped controls. */
object SyntheticJson {
    fun parse(text: String): SyntheticJsonValue = Parser(text).parseDocument()

    fun parseObject(text: String): SyntheticJsonValue.Obj = parse(text).asObject()

    fun parseArray(text: String): SyntheticJsonValue.Arr = parse(text).asArray()

    fun isValid(text: String): Boolean = try {
        parse(text)
        true
    } catch (_: SyntheticJsonParseException) {
        false
    }

    private class Parser(private val text: String) {
        private var index = 0

        fun parseDocument(): SyntheticJsonValue {
            skipWhitespace()
            if (index >= text.length) fail("Empty JSON document")
            val value = parseValue()
            skipWhitespace()
            if (index != text.length) fail("Unexpected trailing character '${text[index]}'")
            return value
        }

        private fun parseValue(): SyntheticJsonValue {
            skipWhitespace()
            if (index >= text.length) fail("Unexpected end of input")
            return when (val c = text[index]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> SyntheticJsonValue.Str(parseString())
                't' -> parseLiteral("true", SyntheticJsonValue.Bool(true))
                'f' -> parseLiteral("false", SyntheticJsonValue.Bool(false))
                'n' -> parseLiteral("null", SyntheticJsonValue.Null)
                '-', in '0'..'9' -> SyntheticJsonValue.Num(parseNumber())
                else -> fail("Unexpected character '$c'")
            }
        }

        private fun parseLiteral(literal: String, value: SyntheticJsonValue): SyntheticJsonValue {
            if (!text.startsWith(literal, index)) fail("Invalid literal")
            index += literal.length
            return value
        }

        private fun parseObject(): SyntheticJsonValue.Obj {
            expect('{')
            skipWhitespace()
            val values = LinkedHashMap<String, SyntheticJsonValue>()
            if (peek() == '}') {
                index++
                return SyntheticJsonValue.Obj(values)
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') fail("Expected string key in object")
                val key = parseString()
                skipWhitespace()
                expect(':')
                val value = parseValue()
                values[key] = value
                skipWhitespace()
                when (peek()) {
                    ',' -> index++
                    '}' -> {
                        index++
                        return SyntheticJsonValue.Obj(values)
                    }
                    else -> fail("Expected ',' or '}' in object")
                }
            }
        }

        private fun parseArray(): SyntheticJsonValue.Arr {
            expect('[')
            skipWhitespace()
            val values = ArrayList<SyntheticJsonValue>()
            if (peek() == ']') {
                index++
                return SyntheticJsonValue.Arr(values)
            }
            while (true) {
                values += parseValue()
                skipWhitespace()
                when (peek()) {
                    ',' -> index++
                    ']' -> {
                        index++
                        return SyntheticJsonValue.Arr(values)
                    }
                    else -> fail("Expected ',' or ']' in array")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val result = StringBuilder()
            while (true) {
                if (index >= text.length) fail("Unterminated string")
                val c = text[index++]
                when {
                    c == '"' -> return result.toString()
                    c == '\\' -> {
                        if (index >= text.length) fail("Unterminated escape sequence")
                        when (val escape = text[index++]) {
                            '"' -> result.append('"')
                            '\\' -> result.append('\\')
                            '/' -> result.append('/')
                            'b' -> result.append('\b')
                            'f' -> result.append('\u000C')
                            'n' -> result.append('\n')
                            'r' -> result.append('\r')
                            't' -> result.append('\t')
                            'u' -> {
                                if (index + 4 > text.length) fail("Incomplete unicode escape")
                                val hex = text.substring(index, index + 4)
                                if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                                    fail("Invalid unicode escape")
                                }
                                result.append(hex.toInt(16).toChar())
                                index += 4
                            }
                            else -> fail("Invalid escape sequence '\\$escape'")
                        }
                    }
                    c.code < 0x20 -> fail("Unescaped control character in string")
                    else -> result.append(c)
                }
            }
        }

        private fun parseNumber(): String {
            val start = index
            if (peek() == '-') index++
            if (index >= text.length) fail("Incomplete number")
            when {
                text[index] == '0' -> index++
                text[index] in '1'..'9' -> while (index < text.length && text[index].isDigit()) index++
                else -> fail("Invalid number")
            }
            if (index < text.length && text[index] == '.') {
                index++
                if (index >= text.length || text[index] !in '0'..'9') fail("Invalid fraction in number")
                while (index < text.length && text[index].isDigit()) index++
            }
            if (index < text.length && (text[index] == 'e' || text[index] == 'E')) {
                index++
                if (index < text.length && (text[index] == '+' || text[index] == '-')) index++
                if (index >= text.length || text[index] !in '0'..'9') fail("Invalid exponent in number")
                while (index < text.length && text[index].isDigit()) index++
            }
            return text.substring(start, index)
        }

        private fun skipWhitespace() {
            while (index < text.length && text[index] in " \t\r\n") index++
        }

        private fun peek(): Char? = if (index < text.length) text[index] else null

        private fun expect(expected: Char) {
            if (peek() != expected) fail("Expected '$expected' but found '${peek() ?: "<eof>"}'")
            index++
        }

        private fun fail(message: String): Nothing = throw SyntheticJsonParseException(message, index)
    }
}

fun SyntheticJsonValue.asObject(): SyntheticJsonValue.Obj =
    this as? SyntheticJsonValue.Obj ?: throw IllegalArgumentException("Expected JSON object")

fun SyntheticJsonValue.asArray(): SyntheticJsonValue.Arr =
    this as? SyntheticJsonValue.Arr ?: throw IllegalArgumentException("Expected JSON array")

fun SyntheticJsonValue.asString(): String =
    (this as? SyntheticJsonValue.Str)?.value ?: throw IllegalArgumentException("Expected JSON string")

fun SyntheticJsonValue.asLong(): Long =
    (this as? SyntheticJsonValue.Num)?.longOrNull ?: throw IllegalArgumentException("Expected JSON integer")

fun SyntheticJsonValue.asBoolean(): Boolean =
    (this as? SyntheticJsonValue.Bool)?.value ?: throw IllegalArgumentException("Expected JSON boolean")

fun SyntheticJsonValue.Obj.require(key: String): SyntheticJsonValue =
    values[key] ?: throw IllegalArgumentException("Missing JSON key '$key'")

fun SyntheticJsonValue.Obj.requireObject(key: String): SyntheticJsonValue.Obj = require(key).asObject()

fun SyntheticJsonValue.Obj.requireArray(key: String): SyntheticJsonValue.Arr = require(key).asArray()

fun SyntheticJsonValue.Obj.requireString(key: String): String = require(key).asString()

fun SyntheticJsonValue.Obj.requireLong(key: String): Long = require(key).asLong()

fun SyntheticJsonValue.Obj.requireBoolean(key: String): Boolean = require(key).asBoolean()

fun SyntheticJsonValue.Obj.objectOrNull(key: String): SyntheticJsonValue.Obj? = values[key] as? SyntheticJsonValue.Obj

fun SyntheticJsonValue.Obj.arrayOrNull(key: String): SyntheticJsonValue.Arr? = values[key] as? SyntheticJsonValue.Arr

fun SyntheticJsonValue.Obj.stringOrNull(key: String): String? = values[key]?.asStringOrNull()

fun SyntheticJsonValue.Obj.longOrNull(key: String): Long? = (values[key] as? SyntheticJsonValue.Num)?.longOrNull

fun SyntheticJsonValue.Obj.booleanOrNull(key: String): Boolean? =
    (values[key] as? SyntheticJsonValue.Bool)?.value

fun SyntheticJsonValue.Arr.objects(): List<SyntheticJsonValue.Obj> = values.map { it.asObject() }

fun SyntheticJsonValue.Arr.strings(): List<String> = values.map { it.asString() }

private fun SyntheticJsonValue.asStringOrNull(): String? = (this as? SyntheticJsonValue.Str)?.value
