package com.hyperdm.app.settings

/**
 * Minimal, strict RFC 8259 JSON parser for untrusted strings received from external intents
 * and imported theme files.
 *
 * Pure Kotlin with no `org.json` or Android dependency so JVM unit tests exercise the exact
 * production parser. Bounds recursion depth and total node count to prevent stack overflows or
 * memory exhaustion from hostile inputs. Rejects trailing garbage, single quotes, unescaped
 * control characters, and leading zeros.
 */
object SafeJson {

    sealed class Result {
        data class Success(val value: Any?) : Result()
        data object Failure : Result()
    }

    fun parseResult(input: String, maxDepth: Int = 24, maxNodes: Int = 8192): Result {
        if (input.isEmpty() || input.length > MAX_INPUT_CHARS || maxDepth < 1) return Result.Failure
        return try {
            val parser = Parser(input, maxDepth, maxNodes)
            val value = parser.readValue(0)
            parser.skipWhitespace()
            if (parser.pos != input.length) Result.Failure else Result.Success(value)
        } catch (_: ParseException) {
            Result.Failure
        } catch (_: NumberFormatException) {
            Result.Failure
        }
    }

    fun parse(input: String, maxDepth: Int = 24, maxNodes: Int = 8192): Any? =
        (parseResult(input, maxDepth, maxNodes) as? Result.Success)?.value

    private const val MAX_INPUT_CHARS = 512 * 1024

    private class ParseException : Exception()

    private class Parser(
        private val text: String,
        private val maxDepth: Int,
        private val maxNodes: Int,
    ) {
        var pos: Int = 0
        private var nodes: Int = 0

        private fun countNode() {
            nodes++
            if (nodes > maxNodes) throw ParseException()
        }

        fun skipWhitespace() {
            while (pos < text.length) {
                when (text[pos]) {
                    ' ', '\t', '\n', '\r' -> pos++
                    else -> return
                }
            }
        }

        fun readValue(depth: Int): Any? {
            if (depth > maxDepth) throw ParseException()
            skipWhitespace()
            if (pos >= text.length) throw ParseException()
            return when (val c = text[pos]) {
                '{' -> readObject(depth)
                '[' -> readArray(depth)
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                '-', in '0'..'9' -> readNumber()
                else -> throw ParseException()
            }
        }

        private fun readObject(depth: Int): Map<String, Any?> {
            countNode()
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (pos < text.length && text[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                if (pos >= text.length || text[pos] != '"') throw ParseException()
                val key = readString()
                skipWhitespace()
                if (pos >= text.length || text[pos] != ':') throw ParseException()
                pos++
                val value = readValue(depth + 1)
                // Last value wins, consistent with common JSON object semantics.
                map[key] = value
                skipWhitespace()
                if (pos >= text.length) throw ParseException()
                when (text[pos]) {
                    ',' -> {
                        pos++
                        skipWhitespace()
                        // Trailing commas are invalid JSON.
                        if (pos < text.length && text[pos] == '}') throw ParseException()
                    }
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw ParseException()
                }
            }
        }

        private fun readArray(depth: Int): List<Any?> {
            countNode()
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
                if (pos >= text.length) throw ParseException()
                when (text[pos]) {
                    ',' -> {
                        pos++
                        skipWhitespace()
                        if (pos < text.length && text[pos] == ']') throw ParseException()
                    }
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw ParseException()
                }
            }
        }

        private fun readString(): String {
            pos++ // opening quote
            val sb = StringBuilder()
            while (pos < text.length) {
                val c = text[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (pos >= text.length) throw ParseException()
                        when (val esc = text[pos++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > text.length) throw ParseException()
                                val hex = text.substring(pos, pos + 4)
                                if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                                    throw ParseException()
                                }
                                sb.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> throw ParseException()
                        }
                    }
                    c.code < 0x20 -> throw ParseException()
                    else -> sb.append(c)
                }
            }
            throw ParseException()
        }

        private fun readLiteral(word: String, value: Any?): Any? {
            if (!text.startsWith(word, pos)) throw ParseException()
            pos += word.length
            return value
        }

        private fun readNumber(): Any {
            countNode()
            val start = pos
            if (text[pos] == '-') pos++
            if (pos >= text.length) throw ParseException()
            if (text[pos] == '0') {
                pos++
                // Leading zeros such as 01 are invalid.
                if (pos < text.length && text[pos] in '0'..'9') throw ParseException()
            } else if (text[pos] in '1'..'9') {
                while (pos < text.length && text[pos] in '0'..'9') pos++
            } else {
                throw ParseException()
            }
            var isDouble = false
            if (pos < text.length && text[pos] == '.') {
                isDouble = true
                pos++
                if (pos >= text.length || text[pos] !in '0'..'9') throw ParseException()
                while (pos < text.length && text[pos] in '0'..'9') pos++
            }
            if (pos < text.length && (text[pos] == 'e' || text[pos] == 'E')) {
                isDouble = true
                pos++
                if (pos < text.length && (text[pos] == '+' || text[pos] == '-')) pos++
                if (pos >= text.length || text[pos] !in '0'..'9') throw ParseException()
                while (pos < text.length && text[pos] in '0'..'9') pos++
            }
            val slice = text.substring(start, pos)
            return if (isDouble) {
                val d = slice.toDouble()
                if (!d.isFinite()) throw ParseException()
                d
            } else {
                slice.toLong()
            }
        }
    }
}
