package com.hyperdm.testing.torrent

import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/**
 * Hash and percent-encoding helpers shared by the synthetic torrent fixtures.
 *
 * Everything here is pure JDK (`java.security`, `java.io`) so the `:testing` module
 * keeps zero production dependencies and can run on any JVM or on Android API 26+.
 */
object TorrentHashes {
    private const val HEX_DIGITS = "0123456789abcdef"

    /** SHA-1 digest, used for BitTorrent v1 (BEP 3) piece hashes and v1 info-hashes. */
    fun sha1(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(bytes)

    /** SHA-256 digest, used for BEP 52 (v2) merkle trees and v2 info-hashes. */
    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    /** Lowercase hex encoding. */
    fun hex(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            out.append(HEX_DIGITS[v ushr 4]).append(HEX_DIGITS[v and 0x0F])
        }
        return out.toString()
    }

    /** Parses a hex string (even length, case-insensitive) into raw bytes. */
    fun parseHex(hex: String): ByteArray {
        val trimmed = hex.trim()
        require(trimmed.length % 2 == 0) { "hex string must have an even length (was ${trimmed.length})" }
        val out = ByteArray(trimmed.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(trimmed[i * 2], 16)
            val lo = Character.digit(trimmed[i * 2 + 1], 16)
            require(hi >= 0 && lo >= 0) { "invalid hex character at index ${i * 2}" }
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    /**
     * RFC 3986 percent-encoding for raw bytes: only unreserved bytes
     * (`A-Z a-z 0-9 - . _ ~`) pass through, every other byte becomes `%XX`.
     *
     * This is what the tracker fixture uses for `info_hash` / `peer_id`: raw binary
     * values whose bytes must survive untouched (a literal `+` never means space).
     */
    fun percentEncode(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 3)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            if (isUnreserved(v)) {
                out.append(v.toChar())
            } else {
                out.append('%')
                out.append(HEX_DIGITS[v ushr 4].uppercaseChar())
                out.append(HEX_DIGITS[v and 0x0F].uppercaseChar())
            }
        }
        return out.toString()
    }

    /**
     * Decodes `%XX` escapes back to raw bytes. Unlike HTML form decoding, `+` is kept
     * as a literal plus byte unless [plusAsSpace] is true, so `info_hash`/`peer_id`
     * values that contain 0x2B survive unchanged.
     */
    fun percentDecodeToBytes(text: String, plusAsSpace: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '%' -> {
                    require(i + 2 < text.length) { "truncated percent escape at index $i" }
                    val hi = Character.digit(text[i + 1], 16)
                    val lo = Character.digit(text[i + 2], 16)
                    require(hi >= 0 && lo >= 0) { "invalid percent escape at index $i" }
                    out.write((hi shl 4) or lo)
                    i += 3
                }
                c == '+' && plusAsSpace -> {
                    out.write(' '.code)
                    i++
                }
                c.code < 0x80 -> {
                    out.write(c.code)
                    i++
                }
                else -> {
                    out.write(c.toString().toByteArray(Charsets.UTF_8))
                    i++
                }
            }
        }
        return out.toByteArray()
    }

    private fun isUnreserved(v: Int): Boolean =
        (v in 'A'.code..'Z'.code) ||
            (v in 'a'.code..'z'.code) ||
            (v in '0'.code..'9'.code) ||
            v == '-'.code || v == '.'.code || v == '_'.code || v == '~'.code
}
