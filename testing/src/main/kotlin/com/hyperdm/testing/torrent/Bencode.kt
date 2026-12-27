package com.hyperdm.testing.torrent

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/** Raised when a byte sequence is not valid bencode (or violates structural limits). */
class BencodeException(message: String) : IllegalArgumentException(message)

/**
 * Minimal bencode value model (BEP 3) used to build synthetic `.torrent` metainfo and
 * to decode both metainfo and tracker responses inside tests.
 */
sealed class BencodeValue {
    /** Byte string. Kept as raw bytes because torrent strings are not always UTF-8. */
    class BString(val bytes: ByteArray) : BencodeValue() {
        val text: String get() = String(bytes, StandardCharsets.UTF_8)
        val hex: String get() = TorrentHashes.hex(bytes)

        override fun equals(other: Any?): Boolean = other is BString && bytes.contentEquals(other.bytes)
        override fun hashCode(): Int = bytes.contentHashCode()
        override fun toString(): String = "BString(len=${bytes.size})"
    }

    data class BInt(val value: Long) : BencodeValue()

    data class BList(val items: List<BencodeValue>) : BencodeValue()

    /** Dictionary with string keys. Encoded with keys sorted by raw UTF-8 byte order. */
    class BDict(entries: Map<String, BencodeValue>) : BencodeValue() {
        val entries: Map<String, BencodeValue> = LinkedHashMap(entries)

        operator fun get(key: String): BencodeValue? = entries[key]
        fun string(key: String): BString? = entries[key] as? BString
        fun stringValue(key: String): String? = string(key)?.text
        fun int(key: String): Long? = (entries[key] as? BInt)?.value
        fun dict(key: String): BDict? = entries[key] as? BDict
        fun list(key: String): BList? = entries[key] as? BList
        fun contains(key: String): Boolean = entries.containsKey(key)

        /** Copy with [key] replaced or added. */
        fun with(key: String, value: BencodeValue): BDict =
            BDict(LinkedHashMap(entries).apply { put(key, value) })

        /** Copy without [key]. */
        fun without(key: String): BDict =
            BDict(LinkedHashMap(entries).apply { remove(key) })

        override fun equals(other: Any?): Boolean = other is BDict && entries == other.entries
        override fun hashCode(): Int = entries.hashCode()
        override fun toString(): String = "BDict(keys=${entries.keys})"
    }
}

private const val BENCODE_MAX_DEPTH = 64
private const val BENCODE_MAX_BYTES = 16 * 1024 * 1024

/**
 * Strict bencode encoder/decoder for test fixtures.
 *
 * Encoding is canonical: dictionary keys are sorted by raw UTF-8 byte order as required
 * by BEP 3, which keeps info-hashes stable across runs.
 *
 * Decoding rejects truncated input, trailing bytes, malformed or non-canonical integers
 * (leading zeros, negative zero), duplicate dictionary keys, unexpected type bytes and
 * nesting deeper than 64 levels. Key ordering is *not* enforced on decode so fixtures
 * built by other writers (or real-world samples) can still be inspected; the decoder is
 * a test helper, not a hardened parser for untrusted network input beyond a 16 MiB cap.
 */
object Bencode {
    fun string(value: String): BencodeValue.BString =
        BencodeValue.BString(value.toByteArray(StandardCharsets.UTF_8))

    fun string(bytes: ByteArray): BencodeValue.BString =
        BencodeValue.BString(bytes.copyOf())

    fun int(value: Long): BencodeValue.BInt = BencodeValue.BInt(value)

    fun int(value: Int): BencodeValue.BInt = BencodeValue.BInt(value.toLong())

    fun list(items: List<BencodeValue>): BencodeValue.BList = BencodeValue.BList(items)

    fun dict(entries: Map<String, BencodeValue>): BencodeValue.BDict = BencodeValue.BDict(entries)

    fun dict(vararg entries: Pair<String, BencodeValue>): BencodeValue.BDict =
        BencodeValue.BDict(linkedMapOf(*entries))

    /** Encodes [value] to canonical bencode bytes. */
    fun encode(value: BencodeValue): ByteArray {
        val out = ByteArrayOutputStream()
        write(out, value)
        return out.toByteArray()
    }

    /** Decodes one complete bencode value; trailing bytes are an error. */
    fun decode(bytes: ByteArray): BencodeValue {
        if (bytes.size > BENCODE_MAX_BYTES) {
            throw BencodeException("bencode input of ${bytes.size} bytes exceeds $BENCODE_MAX_BYTES")
        }
        val parser = BencodeParser(bytes)
        val value = parser.parseValue(0)
        if (parser.pos != bytes.size) {
            throw BencodeException("trailing bytes after bencode value at offset ${parser.pos}")
        }
        return value
    }

    /** Decodes when [bytes] is valid bencode, otherwise returns null. */
    fun decodeOrNull(bytes: ByteArray): BencodeValue? = try {
        decode(bytes)
    } catch (_: BencodeException) {
        null
    }

    /**
     * Returns the exact raw bencoded slice of the top-level dictionary entry [key],
     * without decoding and re-encoding it. For `key = "info"` this slice is what the
     * info-hash is computed over, so its bytes must match the original torrent file.
     *
     * Returns null when the dictionary has no such key; throws [BencodeException] when
     * the input is not a bencoded dictionary or is truncated before that entry.
     */
    fun rawTopLevelValue(bytes: ByteArray, key: String): ByteArray? {
        if (bytes.size > BENCODE_MAX_BYTES) {
            throw BencodeException("bencode input of ${bytes.size} bytes exceeds $BENCODE_MAX_BYTES")
        }
        val parser = BencodeParser(bytes)
        if (parser.pos >= bytes.size || bytes[parser.pos].toInt().toChar() != 'd') {
            throw BencodeException("top-level bencode value is not a dictionary")
        }
        parser.pos++
        val wanted = key.toByteArray(StandardCharsets.UTF_8)
        while (true) {
            if (parser.pos >= bytes.size) throw BencodeException("unterminated top-level dictionary")
            if (bytes[parser.pos].toInt().toChar() == 'e') {
                parser.pos++
                return null
            }
            val entryKey = parser.parseStringBytes()
            val start = parser.pos
            parser.parseValue(1)
            val end = parser.pos
            if (entryKey.contentEquals(wanted)) return bytes.copyOfRange(start, end)
        }
    }

    private fun write(out: ByteArrayOutputStream, value: BencodeValue) {
        when (value) {
            is BencodeValue.BString -> {
                out.write(value.bytes.size.toString().toByteArray(StandardCharsets.US_ASCII))
                out.write(':'.code)
                out.write(value.bytes)
            }
            is BencodeValue.BInt -> {
                out.write('i'.code)
                out.write(value.value.toString().toByteArray(StandardCharsets.US_ASCII))
                out.write('e'.code)
            }
            is BencodeValue.BList -> {
                out.write('l'.code)
                for (item in value.items) write(out, item)
                out.write('e'.code)
            }
            is BencodeValue.BDict -> {
                out.write('d'.code)
                val sorted = value.entries.entries.sortedWith { a, b ->
                    compareBytes(
                        a.key.toByteArray(StandardCharsets.UTF_8),
                        b.key.toByteArray(StandardCharsets.UTF_8),
                    )
                }
                for ((key, entry) in sorted) {
                    val keyBytes = key.toByteArray(StandardCharsets.UTF_8)
                    out.write(keyBytes.size.toString().toByteArray(StandardCharsets.US_ASCII))
                    out.write(':'.code)
                    out.write(keyBytes)
                    write(out, entry)
                }
                out.write('e'.code)
            }
        }
    }

    private fun compareBytes(a: ByteArray, b: ByteArray): Int {
        val n = minOf(a.size, b.size)
        for (i in 0 until n) {
            val diff = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (diff != 0) return diff
        }
        return a.size - b.size
    }
}

private class BencodeParser(private val bytes: ByteArray) {
    var pos: Int = 0

    fun parseValue(depth: Int): BencodeValue {
        if (depth > BENCODE_MAX_DEPTH) {
            throw BencodeException("bencode nesting exceeds $BENCODE_MAX_DEPTH levels")
        }
        if (pos >= bytes.size) throw BencodeException("unexpected end of bencode input at offset $pos")
        val c = bytes[pos].toInt().toChar()
        return when {
            c == 'i' -> parseInt()
            c == 'l' -> parseList(depth)
            c == 'd' -> parseDict(depth)
            c in '0'..'9' -> BencodeValue.BString(parseStringBytes())
            else -> throw BencodeException(
                "invalid bencode type byte 0x${Integer.toHexString(bytes[pos].toInt() and 0xFF)} at offset $pos"
            )
        }
    }

    fun parseStringBytes(): ByteArray {
        val start = pos
        if (pos >= bytes.size || bytes[pos].toInt().toChar() !in '0'..'9') {
            throw BencodeException("expected a byte-string length at offset $pos")
        }
        while (pos < bytes.size && bytes[pos].toInt().toChar() != ':') {
            val c = bytes[pos].toInt().toChar()
            if (c !in '0'..'9') throw BencodeException("invalid byte-string length at offset $start")
            pos++
        }
        if (pos >= bytes.size) throw BencodeException("unterminated byte-string length at offset $start")
        val lengthText = String(bytes, start, pos - start, StandardCharsets.US_ASCII)
        if (lengthText.length > 1 && lengthText[0] == '0') {
            throw BencodeException("byte-string length has leading zeros at offset $start")
        }
        val length = lengthText.toIntOrNull()
            ?: throw BencodeException("byte-string length out of range at offset $start")
        pos++ // ':'
        if (length < 0 || pos + length > bytes.size) {
            throw BencodeException("byte string of length $length exceeds input at offset $start")
        }
        val out = bytes.copyOfRange(pos, pos + length)
        pos += length
        return out
    }

    private fun parseInt(): BencodeValue.BInt {
        pos++ // 'i'
        val start = pos
        while (pos < bytes.size && bytes[pos].toInt().toChar() != 'e') pos++
        if (pos >= bytes.size) throw BencodeException("unterminated integer at offset $start")
        val text = String(bytes, start, pos - start, StandardCharsets.US_ASCII)
        pos++ // 'e'
        if (text.isEmpty()) throw BencodeException("empty integer at offset $start")
        val digits = if (text[0] == '-') text.substring(1) else text
        if (digits.isEmpty() || !digits.all { it in '0'..'9' }) {
            throw BencodeException("malformed integer '$text' at offset $start")
        }
        if (digits.length > 1 && digits[0] == '0') {
            throw BencodeException("integer has leading zeros at offset $start")
        }
        if (text == "-0") throw BencodeException("negative zero is not valid bencode at offset $start")
        val value = text.toLongOrNull() ?: throw BencodeException("integer out of range at offset $start")
        return BencodeValue.BInt(value)
    }

    private fun parseList(depth: Int): BencodeValue.BList {
        pos++ // 'l'
        val items = ArrayList<BencodeValue>()
        while (true) {
            if (pos >= bytes.size) throw BencodeException("unterminated list")
            if (bytes[pos].toInt().toChar() == 'e') {
                pos++
                break
            }
            items.add(parseValue(depth + 1))
        }
        return BencodeValue.BList(items)
    }

    private fun parseDict(depth: Int): BencodeValue.BDict {
        pos++ // 'd'
        val entries = LinkedHashMap<String, BencodeValue>()
        while (true) {
            if (pos >= bytes.size) throw BencodeException("unterminated dictionary")
            if (bytes[pos].toInt().toChar() == 'e') {
                pos++
                break
            }
            val key = String(parseStringBytes(), StandardCharsets.UTF_8)
            if (entries.containsKey(key)) throw BencodeException("duplicate dictionary key '$key'")
            entries[key] = parseValue(depth + 1)
        }
        return BencodeValue.BDict(entries)
    }
}
