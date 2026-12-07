package com.hyperdm.media.ranking

/**
 * The single parser for the shared ranking response contract, used by both the synthetic connection
 * test (Test Connection) and live ranking.
 *
 * A valid response is a JSON object with exactly one field, `rankedCandidateIds`, whose value is an
 * array of strings listing every candidate ID from the request exactly once, in preferred order.
 * IDs are compared as case-sensitive strings.
 *
 * Rejections (all throw [RankingFormatException]):
 *  - empty or malformed JSON, Markdown fences, or surrounding prose;
 *  - a top-level value that is not an object;
 *  - duplicate object members anywhere in the document;
 *  - additional fields beyond `rankedCandidateIds`;
 *  - non-string array elements;
 *  - duplicate, missing, or unknown candidate IDs relative to the supplied snapshot.
 */
class RankingFormatException(message: String) : Exception(message)

internal class RankParseException(message: String) : Exception(message)

internal sealed class JsonValue {
    data class Obj(val members: LinkedHashMap<String, JsonValue>) : JsonValue()
    data class Arr(val items: List<JsonValue>) : JsonValue()
    data class Str(val value: String) : JsonValue()
    data class Num(val raw: String) : JsonValue()
    data object True : JsonValue()
    data object False : JsonValue()
    data object Null : JsonValue()
}

/**
 * A small, deterministic JSON parser. It is strict about everything the ranking contract cares
 * about: duplicate object members are rejected, and trailing non-whitespace content after the
 * top-level value is treated as an error (which rejects Markdown fences and surrounding prose).
 */
internal object StrictJson {

    private val numberRegex = Regex("-?(0|[1-9]\\d*)(\\.\\d+)?([eE][+-]?\\d+)?")

    private class Parser(private val s: String) {
        private var pos = 0

        fun parseDocument(): JsonValue {
            skipWs()
            if (atEnd()) throw RankParseException("Empty input")
            val value = parseValue()
            skipWs()
            if (!atEnd()) throw RankParseException("Trailing content after the JSON value")
            return value
        }

        private fun atEnd(): Boolean = pos >= s.length

        private fun peek(): Char = if (atEnd()) '\u0000' else s[pos]

        private fun skipWs() {
            while (!atEnd() && s[pos].isWhitespace()) pos++
        }

        private fun fail(message: String): Nothing = throw RankParseException("$message at offset $pos")

        private fun parseValue(): JsonValue = when (peek()) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> JsonValue.Str(parseString())
            't' -> literal("true") { JsonValue.True }
            'f' -> literal("false") { JsonValue.False }
            'n' -> literal("null") { JsonValue.Null }
            else -> if (peek() == '-' || peek().isDigit()) parseNumber() else fail("Unexpected character '${peek()}'")
        }

        private fun literal(word: String, make: () -> JsonValue): JsonValue {
            if (!s.regionMatches(pos, word, 0, word.length)) fail("Invalid literal")
            pos += word.length
            return make()
        }

        private fun parseObject(): JsonValue.Obj {
            expect('{')
            val members = LinkedHashMap<String, JsonValue>()
            skipWs()
            if (peek() == '}') {
                pos++
                return JsonValue.Obj(members)
            }
            while (true) {
                skipWs()
                if (peek() != '"') fail("Expected string key")
                val key = parseString()
                skipWs()
                expect(':')
                skipWs()
                val value = parseValue()
                if (members.containsKey(key)) fail("Duplicate object member \"$key\"")
                members[key] = value
                skipWs()
                when (peek()) {
                    ',' -> {
                        pos++
                        continue
                    }
                    '}' -> {
                        pos++
                        break
                    }
                    else -> fail("Expected ',' or '}'")
                }
            }
            return JsonValue.Obj(members)
        }

        private fun parseArray(): JsonValue.Arr {
            expect('[')
            val items = ArrayList<JsonValue>()
            skipWs()
            if (peek() == ']') {
                pos++
                return JsonValue.Arr(items)
            }
            while (true) {
                skipWs()
                items += parseValue()
                skipWs()
                when (peek()) {
                    ',' -> {
                        pos++
                        continue
                    }
                    ']' -> {
                        pos++
                        break
                    }
                    else -> fail("Expected ',' or ']'")
                }
            }
            return JsonValue.Arr(items)
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) fail("Unterminated string")
                when (val c = s[pos]) {
                    '"' -> {
                        pos++
                        return sb.toString()
                    }
                    '\\' -> {
                        pos++
                        if (atEnd()) fail("Unterminated escape")
                        when (val e = s[pos]) {
                            '"', '\\', '/' -> {
                                sb.append(e)
                                pos++
                            }
                            'b' -> {
                                sb.append('\b')
                                pos++
                            }
                            'f' -> {
                                sb.append('\u000C')
                                pos++
                            }
                            'n' -> {
                                sb.append('\n')
                                pos++
                            }
                            'r' -> {
                                sb.append('\r')
                                pos++
                            }
                            't' -> {
                                sb.append('\t')
                                pos++
                            }
                            'u' -> {
                                if (pos + 4 >= s.length) fail("Invalid \\u escape")
                                val hex = s.substring(pos + 1, pos + 5)
                                val code = hex.toIntOrNull(16) ?: fail("Invalid \\u escape")
                                sb.append(code.toChar())
                                pos += 5
                            }
                            else -> fail("Invalid escape '\\$e'")
                        }
                    }
                    else -> {
                        sb.append(c)
                        pos++
                    }
                }
            }
        }

        private fun parseNumber(): JsonValue.Num {
            val start = pos
            while (!atEnd() && (s[pos].isDigit() || s[pos] in "-+.eE")) pos++
            val raw = s.substring(start, pos)
            if (!numberRegex.matches(raw)) fail("Invalid number \"$raw\"")
            return JsonValue.Num(raw)
        }

        private fun expect(c: Char) {
            if (peek() != c) fail("Expected '$c'")
            pos++
        }
    }

    fun parse(text: String): JsonValue = Parser(text).parseDocument()
}

object RankParser {

    /**
     * Parses [content] against the candidate snapshot [candidateIds].
     *
     * @return the ranked candidate IDs in the order the model returned them.
     * @throws RankingFormatException for any violation of the contract.
     */
    fun parse(content: String, candidateIds: List<String>): List<String> {
        if (content.isBlank()) throw RankingFormatException("Empty response")

        val root = try {
            StrictJson.parse(content)
        } catch (e: RankParseException) {
            // Covers Markdown fences, surrounding prose, malformed JSON, and trailing junk.
            throw RankingFormatException("Response is not a raw JSON object: ${e.message}")
        }
        if (root !is JsonValue.Obj) throw RankingFormatException("Response must be a JSON object")

        if (root.members.size != 1) {
            throw RankingFormatException("Object must contain exactly one field: rankedCandidateIds")
        }
        val field = root.members.entries.single()
        if (field.key != "rankedCandidateIds") {
            throw RankingFormatException("Unexpected field \"${field.key}\"; the only allowed field is rankedCandidateIds")
        }
        val array = field.value
        if (array !is JsonValue.Arr) throw RankingFormatException("rankedCandidateIds must be an array of strings")

        val ids = ArrayList<String>(array.items.size)
        val seen = HashSet<String>()
        array.items.forEachIndexed { index, item ->
            if (item !is JsonValue.Str) {
                throw RankingFormatException("Non-string ID at index $index")
            }
            val id = item.value
            if (!seen.add(id)) throw RankingFormatException("Duplicate ID: $id")
            ids.add(id)
        }

        val expected = candidateIds.toSet()
        for (id in ids) {
            if (id !in expected) throw RankingFormatException("Unknown ID: $id")
        }
        for (id in expected) {
            if (id !in seen) throw RankingFormatException("Missing ID: $id")
        }
        return ids
    }
}
