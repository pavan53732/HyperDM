package com.hyperdm.storage.backup

/**
 * Minimal, dependency-free JSON codec for backup payloads. Runs on plain JVM (unit tests) and
 * Android without `org.json`, with a strict nesting-depth cap for untrusted backup files.
 */
object BackupJson {

    private const val MAX_DEPTH = 64

    class ParseException(message: String) : IllegalArgumentException(message)

    fun stringify(value: Any?): String {
        val out = StringBuilder()
        writeValue(out, value, 0)
        return out.toString()
    }

    private fun writeValue(out: StringBuilder, value: Any?, depth: Int) {
        if (depth > MAX_DEPTH) throw IllegalArgumentException("JSON nesting too deep")
        when (value) {
            null -> out.append("null")
            is String -> writeString(out, value)
            is Boolean -> out.append(if (value) "true" else "false")
            is Int, is Long, is Short, is Byte -> out.append(value.toString())
            is Double -> out.append(if (value.isFinite()) value.toString() else "null")
            is Float -> out.append(if (value.isFinite()) value.toDouble().toString() else "null")
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((k, v) in value) {
                    if (k !is String) continue
                    if (!first) out.append(',')
                    first = false
                    writeString(out, k)
                    out.append(':')
                    writeValue(out, v, depth + 1)
                }
                out.append('}')
            }
            is Iterable<*> -> {
                out.append('[')
                var first = true
                for (item in value) {
                    if (!first) out.append(',')
                    first = false
                    writeValue(out, item, depth + 1)
                }
                out.append(']')
            }
            else -> writeString(out, value.toString())
        }
    }

    private fun writeString(out: StringBuilder, raw: String) {
        out.append('"')
        for (ch in raw) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (ch.code < 0x20) {
                    out.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    out.append(ch)
                }
            }
        }
        out.append('"')
    }

    fun parse(text: String): Any? {
        val reader = Reader(text)
        reader.skipWhitespace()
        val result = reader.readValue(0)
        reader.skipWhitespace()
        if (!reader.atEnd) throw ParseException("Trailing data after JSON value")
        return result
    }

    private class Reader(private val s: String) {
        var pos: Int = 0
        val atEnd: Boolean get() = pos >= s.length

        fun skipWhitespace() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }

        fun readValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw ParseException("JSON nesting too deep")
            skipWhitespace()
            if (pos >= s.length) throw ParseException("Unexpected end of JSON")
            return when (val ch = s[pos]) {
                '{' -> readObject(depth)
                '[' -> readArray(depth)
                '"' -> readString()
                't' -> { expect("true"); true }
                'f' -> { expect("false"); false }
                'n' -> { expect("null"); null }
                '-', in '0'..'9' -> readNumber()
                else -> throw ParseException("Unexpected character '$ch'")
            }
        }

        private fun expect(literal: String) {
            if (!s.startsWith(literal, pos)) throw ParseException("Invalid token at $pos")
            pos += literal.length
        }

        private fun readObject(depth: Int): Map<String, Any?> {
            pos++ // '{'
            skipWhitespace()
            val map = LinkedHashMap<String, Any?>()
            if (pos < s.length && s[pos] == '}') { pos++; return map }
            while (true) {
                skipWhitespace()
                if (pos >= s.length || s[pos] != '"') throw ParseException("Expected object key at $pos")
                val key = readString()
                skipWhitespace()
                if (pos >= s.length || s[pos] != ':') throw ParseException("Expected ':' at $pos")
                pos++
                map[key] = readValue(depth + 1)
                skipWhitespace()
                if (pos >= s.length) throw ParseException("Unclosed object")
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> { pos++; return map }
                    else -> throw ParseException("Expected ',' or '}' at $pos")
                }
            }
        }

        private fun readArray(depth: Int): List<Any?> {
            pos++ // '['
            skipWhitespace()
            val list = ArrayList<Any?>()
            if (pos < s.length && s[pos] == ']') { pos++; return list }
            while (true) {
                list.add(readValue(depth + 1))
                skipWhitespace()
                if (pos >= s.length) throw ParseException("Unclosed array")
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> { pos++; return list }
                    else -> throw ParseException("Expected ',' or ']' at $pos")
                }
            }
        }

        private fun readString(): String {
            pos++ // opening quote
            val out = StringBuilder()
            while (pos < s.length) {
                val ch = s[pos++]
                when (ch) {
                    '"' -> return out.toString()
                    '\\' -> {
                        if (pos >= s.length) throw ParseException("Bad escape at EOF")
                        val esc = s[pos++]
                        when (esc) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) throw ParseException("Bad unicode escape")
                                val hex = s.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16) ?: throw ParseException("Bad unicode hex")
                                out.append(code.toChar())
                                pos += 4
                            }
                            else -> throw ParseException("Unknown escape \\$esc")
                        }
                    }
                    else -> {
                        if (ch.code < 0x20) throw ParseException("Unescaped control character in string")
                        out.append(ch)
                    }
                }
            }
            throw ParseException("Unterminated string")
        }

        private fun readNumber(): Any {
            val start = pos
            if (s[pos] == '-') pos++
            while (pos < s.length && s[pos] in '0'..'9') pos++
            var isDouble = false
            if (pos < s.length && s[pos] == '.') {
                isDouble = true
                pos++
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                isDouble = true
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            if (pos == start) throw ParseException("Invalid number at $start")
            val token = s.substring(start, pos)
            return if (isDouble) {
                token.toDoubleOrNull() ?: throw ParseException("Invalid number $token")
            } else {
                token.toLongOrNull() ?: (token.toDoubleOrNull() ?: throw ParseException("Invalid number $token"))
            }
        }
    }
}
