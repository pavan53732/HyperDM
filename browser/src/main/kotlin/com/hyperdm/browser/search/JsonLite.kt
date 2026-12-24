package com.hyperdm.browser.search

/**
 * Minimal dependency-free JSON reader for search-suggestion payloads.
 *
 * Returns [Map], [List], [String], [Double], [Boolean], or null. Malformed input returns null
 * instead of throwing so a bad engine response never breaks address-bar input.
 */
internal object JsonLite {
    fun parse(text: String): Any? {
        val reader = Reader(text)
        return runCatching {
            val value = reader.readValue(0)
            reader.skipWhitespace()
            if (reader.pos != text.length) null else value
        }.getOrNull()
    }

    private class Reader(private val text: String) {
        var pos = 0

        fun skipWhitespace() {
            while (pos < text.length && text[pos].isWhitespace()) pos++
        }

        fun readValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw IllegalArgumentException("depth")
            skipWhitespace()
            if (pos >= text.length) throw IllegalArgumentException("eof")
            return when (val c = text[pos]) {
                '{' -> readObject(depth + 1)
                '[' -> readArray(depth + 1)
                '"' -> readString()
                't' -> { expect("true"); true }
                'f' -> { expect("false"); false }
                'n' -> { expect("null"); null }
                else -> if (c == '-' || c.isDigit()) readNumber() else throw IllegalArgumentException("token")
            }
        }

        private fun readObject(depth: Int): Map<String, Any?> {
            pos++
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') { pos++; return map }
            while (true) {
                skipWhitespace()
                if (peek() != '"') throw IllegalArgumentException("key")
                val key = readString()
                skipWhitespace()
                expectChar(':')
                val value = readValue(depth)
                map[key] = value
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> { pos++; return map }
                    else -> throw IllegalArgumentException("object")
                }
            }
        }

        private fun readArray(depth: Int): List<Any?> {
            pos++
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') { pos++; return list }
            while (true) {
                list += readValue(depth)
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> { pos++; return list }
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
                            else -> throw IllegalArgumentException("escape $esc")
                        }
                    }
                    else -> out.append(c)
                }
            }
            throw IllegalArgumentException("unterminated")
        }

        private fun readNumber(): Double {
            val start = pos
            if (peek() == '-') pos++
            while (pos < text.length && (text[pos].isDigit() || text[pos] == '.' ||
                    text[pos] == 'e' || text[pos] == 'E' || text[pos] == '+' || text[pos] == '-')
            ) {
                pos++
            }
            return text.substring(start, pos).toDouble()
        }

        private fun expect(word: String) {
            if (!text.startsWith(word, pos)) throw IllegalArgumentException("literal")
            pos += word.length
        }

        private fun expectChar(expected: Char) {
            skipWhitespace()
            if (peek() != expected) throw IllegalArgumentException("char $expected")
            pos++
        }

        private fun peek(): Char = text.getOrNull(pos) ?: '\u0000'
    }

    private const val MAX_DEPTH = 32
}
