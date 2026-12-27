package com.hyperdm.storage.vault

/**
 * Minimal, dependency-free, strict JSON writer/parser used only for the decrypted vault backup
 * payload (catalog 2.13.4).
 *
 * The vault backup payload deliberately supports a tiny JSON subset because the payload schema
 * only needs strings, integers, `null`, arrays and objects:
 * - Root and nested values may be objects, arrays, strings, integers and `null`.
 * - Booleans, floating-point numbers and exponents are rejected.
 * - Object keys must be unique; duplicate keys fail with [ParseException] (`duplicate_key`).
 * - Trailing data after the root value is rejected (`trailing_data`).
 * - Only RFC 8259 whitespace (` `, `\t`, `\n`, `\r`) is allowed between tokens.
 * - Nesting beyond [MAX_DEPTH] is rejected (`nesting_too_deep`) to bound recursion.
 * - Strings accept `\" \\ \/ \b \f \n \r \t \uXXXX`. Control characters below `U+0020` must be
 *   escaped. `\uXXXX` escapes are decoded into UTF-16 code units as-is (including surrogate
 *   code units), and the writer escapes every surrogate code unit, so any Kotlin [String]
 *   round-trips losslessly and the UTF-8 payload bytes never contain raw surrogates.
 *
 * Error reasons are fixed ASCII codes; no input text, key names, or values are ever included,
 * so parse failures cannot leak vault secrets.
 */
internal object VaultBackupJson {

    private const val MAX_DEPTH = 8
    private const val HEX = "0123456789abcdef"

    /** Carries a fixed, secret-free reason code. */
    class ParseException(val reason: String) : Exception(reason)

    /** Appends [value] as a JSON string literal to [out]. */
    fun appendString(out: StringBuilder, value: String) {
        out.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> {
                    val code = ch.code
                    if (code < 0x20 || code in 0xD800..0xDFFF) {
                        out.append("\\u")
                        out.append(HEX[(code ushr 12) and 0xF])
                        out.append(HEX[(code ushr 8) and 0xF])
                        out.append(HEX[(code ushr 4) and 0xF])
                        out.append(HEX[code and 0xF])
                    } else {
                        out.append(ch)
                    }
                }
            }
        }
        out.append('"')
    }

    /**
     * Parses [text] as a single strict JSON value. Objects become [LinkedHashMap], arrays become
     * [ArrayList], strings become [String], integers become [Long], and `null` becomes `null`.
     *
     * @throws ParseException with a fixed reason code on any malformed input.
     */
    fun parse(text: String): Any? {
        val reader = Reader(text)
        reader.skipWhitespace()
        if (reader.atEnd) throw ParseException("empty_payload")
        val value = reader.readValue(0)
        reader.skipWhitespace()
        if (!reader.atEnd) throw ParseException("trailing_data")
        return value
    }

    private class Reader(private val text: String) {
        private var pos: Int = 0

        val atEnd: Boolean get() = pos >= text.length

        fun skipWhitespace() {
            while (pos < text.length) {
                val ch = text[pos]
                if (ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r') pos++ else break
            }
        }

        fun readValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw ParseException("nesting_too_deep")
            skipWhitespace()
            if (pos >= text.length) throw ParseException("unexpected_end")
            return when (val ch = text[pos]) {
                '{' -> readObject(depth)
                '[' -> readArray(depth)
                '"' -> readString()
                'n' -> {
                    expect("null")
                    null
                }
                '-', in '0'..'9' -> readInteger()
                else -> throw ParseException("unexpected_token")
            }
        }

        private fun expect(literal: String) {
            if (!text.startsWith(literal, pos)) throw ParseException("unexpected_token")
            pos += literal.length
        }

        private fun readObject(depth: Int): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (pos < text.length && text[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                if (pos >= text.length || text[pos] != '"') throw ParseException("expected_object_key")
                val key = readString()
                if (map.containsKey(key)) throw ParseException("duplicate_key")
                skipWhitespace()
                if (pos >= text.length || text[pos] != ':') throw ParseException("expected_colon")
                pos++
                val value = readValue(depth + 1)
                map[key] = value
                skipWhitespace()
                if (pos >= text.length) throw ParseException("unclosed_object")
                when (text[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw ParseException("expected_comma_or_object_end")
                }
            }
        }

        private fun readArray(depth: Int): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (pos < text.length && text[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(readValue(depth + 1))
                skipWhitespace()
                if (pos >= text.length) throw ParseException("unclosed_array")
                when (text[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw ParseException("expected_comma_or_array_end")
                }
            }
        }

        private fun readString(): String {
            pos++ // opening quote
            val out = StringBuilder()
            while (pos < text.length) {
                val ch = text[pos++]
                when {
                    ch == '"' -> return out.toString()
                    ch == '\\' -> {
                        if (pos >= text.length) throw ParseException("invalid_escape")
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
                                if (pos + 4 > text.length) throw ParseException("invalid_unicode_escape")
                                var code = 0
                                for (i in 0 until 4) {
                                    val digit = hexValue(text[pos + i])
                                    if (digit < 0) throw ParseException("invalid_unicode_escape")
                                    code = (code shl 4) or digit
                                }
                                pos += 4
                                out.append(code.toChar())
                            }
                            else -> throw ParseException("invalid_escape")
                        }
                    }
                    ch.code < 0x20 -> throw ParseException("control_character_in_string")
                    else -> out.append(ch)
                }
            }
            throw ParseException("unterminated_string")
        }

        private fun readInteger(): Long {
            val start = pos
            if (text[pos] == '-') pos++
            if (pos >= text.length) throw ParseException("invalid_number")
            val first = text[pos]
            if (first == '0') {
                pos++
                if (pos < text.length && text[pos] in '0'..'9') throw ParseException("invalid_number")
            } else if (first in '1'..'9') {
                pos++
                while (pos < text.length && text[pos] in '0'..'9') pos++
            } else {
                throw ParseException("invalid_number")
            }
            if (pos < text.length) {
                val next = text[pos]
                if (next == '.' || next == 'e' || next == 'E') throw ParseException("invalid_number")
            }
            val token = text.substring(start, pos)
            return token.toLongOrNull() ?: throw ParseException("number_out_of_range")
        }

        private fun hexValue(ch: Char): Int = when (ch) {
            in '0'..'9' -> ch - '0'
            in 'a'..'f' -> ch - 'a' + 10
            in 'A'..'F' -> ch - 'A' + 10
            else -> -1
        }
    }
}
