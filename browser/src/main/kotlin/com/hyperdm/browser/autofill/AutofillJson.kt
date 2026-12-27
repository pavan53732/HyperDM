package com.hyperdm.browser.autofill

/**
 * Dependency-free strict JSON reader/writer for the autofill bridge.
 *
 * Unlike the lenient search-suggestion reader, this parser rejects everything the bridge
 * envelope does not allow: duplicate object keys, trailing content, comments, trailing commas,
 * unescaped control characters, non-standard whitespace, excessive nesting and non-finite or
 * malformed numbers. Numbers are returned as [Long] when integral and [Double] otherwise so the
 * envelope layer can require integers. Parsing never throws; it returns
 * [AutofillResult.Failure] with a fixed token.
 */
internal object AutofillJson {

    /** Parses [text] into `Map<String, Any?>`, `List<Any?>`, `String`, `Long`, `Double`, `Boolean` or null. */
    fun parse(text: String): AutofillResult<Any?> {
        if (text.length > AutofillProtocol.MAX_MESSAGE_CHARS) {
            return AutofillResult.Failure(AutofillError.MESSAGE_TOO_LARGE)
        }
        if (text.isBlank()) return AutofillResult.Failure(AutofillError.MALFORMED_JSON)
        return try {
            val reader = Reader(text)
            val value = reader.readValue(0)
            reader.skipWhitespace()
            if (reader.pos != text.length) {
                AutofillResult.Failure(AutofillError.MALFORMED_JSON)
            } else {
                AutofillResult.Success(value)
            }
        } catch (failure: AutofillProtocolException) {
            AutofillResult.Failure(failure.error)
        } catch (_: Exception) {
            AutofillResult.Failure(AutofillError.MALFORMED_JSON)
        }
    }

    /** Appends [value] as a JSON string literal to [out], escaping quotes, backslashes and controls. */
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
                else -> if (ch < ' ') {
                    out.append("\\u")
                    val hex = Integer.toHexString(ch.code)
                    repeat(4 - hex.length) { out.append('0') }
                    out.append(hex)
                } else {
                    out.append(ch)
                }
            }
        }
        out.append('"')
    }

    private class Reader(private val text: String) {
        var pos = 0

        fun skipWhitespace() {
            while (pos < text.length) {
                when (text[pos]) {
                    ' ', '\t', '\n', '\r' -> pos++
                    else -> return
                }
            }
        }

        fun readValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) malformed()
            skipWhitespace()
            if (pos >= text.length) malformed()
            return when (val ch = text[pos]) {
                '{' -> readObject(depth + 1)
                '[' -> readArray(depth + 1)
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                else -> if (ch == '-' || ch in '0'..'9') readNumber() else malformed()
            }
        }

        private fun readObject(depth: Int): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') malformed()
                val key = readString()
                if (map.containsKey(key)) {
                    throw AutofillProtocolException(AutofillError.INVALID_ENVELOPE)
                }
                skipWhitespace()
                if (peek() != ':') malformed()
                pos++
                map[key] = readValue(depth)
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> malformed()
                }
            }
        }

        private fun readArray(depth: Int): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(readValue(depth))
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> malformed()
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
                        if (pos >= text.length) malformed()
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
                                if (pos + 4 > text.length) malformed()
                                val code = text.substring(pos, pos + 4).toIntOrNull(16) ?: malformed()
                                out.append(code.toChar())
                                pos += 4
                            }
                            else -> malformed()
                        }
                    }
                    ch < ' ' -> malformed()
                    else -> out.append(ch)
                }
            }
            malformed()
        }

        private fun readNumber(): Any {
            val start = pos
            if (peek() == '-') pos++
            when {
                peek() == '0' -> pos++
                peek() in '1'..'9' -> while (pos < text.length && text[pos] in '0'..'9') pos++
                else -> malformed()
            }
            var integral = true
            if (peek() == '.') {
                integral = false
                pos++
                if (peek() !in '0'..'9') malformed()
                while (pos < text.length && text[pos] in '0'..'9') pos++
            }
            if (peek() == 'e' || peek() == 'E') {
                integral = false
                pos++
                if (peek() == '+' || peek() == '-') pos++
                if (peek() !in '0'..'9') malformed()
                while (pos < text.length && text[pos] in '0'..'9') pos++
            }
            val raw = text.substring(start, pos)
            if (integral) {
                raw.toLongOrNull()?.let { return it }
            }
            return raw.toDoubleOrNull() ?: malformed()
        }

        private fun readLiteral(word: String, value: Any?): Any? {
            if (!text.startsWith(word, pos)) malformed()
            pos += word.length
            return value
        }

        private fun peek(): Char = if (pos < text.length) text[pos] else '\u0000'

        private fun malformed(): Nothing = throw AutofillProtocolException(AutofillError.MALFORMED_JSON)
    }

    private const val MAX_DEPTH = 8
}
