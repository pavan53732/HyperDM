package com.hyperdm.browser.reader

/**
 * Minimal, allocation-bounded JSON reader/writer for the Reader bridge.
 *
 * The browser module's unit tests run on the plain JVM where `org.json` is only a stub, so the
 * bridge uses this pure-Kotlin codec. Parsing is iterative over nesting depth and returns null
 * for malformed input instead of throwing; callers treat null as an invalid message.
 */
internal object ReaderJson {

    const val MAX_DEPTH = 32
    const val MAX_INPUT_CHARS = 4_000_000

    fun parse(raw: String): Any? {
        if (raw.length > MAX_INPUT_CHARS) return null
        val parser = Parser(raw)
        return try {
            parser.skipWhitespace()
            val value = parser.readValue(0)
            parser.skipWhitespace()
            if (value == null || !parser.atEnd()) null else value
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun quote(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (ch < ' ' || ch == '\u2028' || ch == '\u2029') {
                    sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private class Parser(private val s: String) {
        private var i = 0

        fun atEnd(): Boolean = i >= s.length

        fun skipWhitespace() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n' || s[i] == '\r')) i++
        }

        fun readValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw IllegalArgumentException("depth")
            skipWhitespace()
            if (i >= s.length) throw IllegalArgumentException("eof")
            return when (s[i]) {
                '{' -> readObject(depth + 1)
                '[' -> readArray(depth + 1)
                '"' -> readString()
                't' -> if (expect("true")) true else throw IllegalArgumentException("literal")
                'f' -> if (expect("false")) false else throw IllegalArgumentException("literal")
                'n' -> if (expect("null")) null else throw IllegalArgumentException("literal")
                else -> readNumber()
            }
        }

        private fun readObject(depth: Int): Map<String, Any?> {
            i++ // {
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (i < s.length && s[i] == '}') {
                i++
                return map
            }
            var guard = 0
            while (i < s.length) {
                if (++guard > 65_536) throw IllegalArgumentException("object-size")
                skipWhitespace()
                if (i >= s.length || s[i] != '"') throw IllegalArgumentException("key")
                val key = readString()
                skipWhitespace()
                if (i >= s.length || s[i] != ':') throw IllegalArgumentException("colon")
                i++
                val value = readValue(depth)
                map[key] = value
                skipWhitespace()
                if (i >= s.length) throw IllegalArgumentException("eof")
                when (s[i]) {
                    ',' -> i++
                    '}' -> {
                        i++
                        return map
                    }
                    else -> throw IllegalArgumentException("object-separator")
                }
            }
            throw IllegalArgumentException("eof")
        }

        private fun readArray(depth: Int): List<Any?> {
            i++ // [
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (i < s.length && s[i] == ']') {
                i++
                return list
            }
            while (i < s.length) {
                if (list.size > 65_536) throw IllegalArgumentException("array-size")
                list.add(readValue(depth))
                skipWhitespace()
                if (i >= s.length) throw IllegalArgumentException("eof")
                when (s[i]) {
                    ',' -> i++
                    ']' -> {
                        i++
                        return list
                    }
                    else -> throw IllegalArgumentException("array-separator")
                }
            }
            throw IllegalArgumentException("eof")
        }

        private fun readString(): String {
            i++ // opening quote
            val sb = StringBuilder()
            while (i < s.length) {
                val ch = s[i++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= s.length) throw IllegalArgumentException("escape")
                        when (val esc = s[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) throw IllegalArgumentException("unicode")
                                val code = s.substring(i, i + 4).toIntOrNull(16)
                                    ?: throw IllegalArgumentException("unicode")
                                sb.append(code.toChar())
                                i += 4
                            }
                            else -> throw IllegalArgumentException("escape:$esc")
                        }
                    }
                    else -> {
                        if (ch < ' ') throw IllegalArgumentException("control")
                        sb.append(ch)
                    }
                }
                if (sb.length > MAX_INPUT_CHARS) throw IllegalArgumentException("string-size")
            }
            throw IllegalArgumentException("unterminated")
        }

        private fun readNumber(): Any {
            val start = i
            if (i < s.length && s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] == '.' || s[i] == 'e' || s[i] == 'E' || s[i] == '+' || s[i] == '-')) i++
            if (i == start) throw IllegalArgumentException("number")
            val raw = s.substring(start, i)
            return raw.toLongOrNull() ?: raw.toDoubleOrNull() ?: throw IllegalArgumentException("number")
        }

        private fun expect(literal: String): Boolean {
            if (!s.regionMatches(i, literal, 0, literal.length)) return false
            i += literal.length
            return true
        }
    }
}
