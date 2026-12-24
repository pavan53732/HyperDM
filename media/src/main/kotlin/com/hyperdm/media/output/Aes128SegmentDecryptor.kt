package com.hyperdm.media.output

import java.math.BigInteger
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** RFC 8216 whole-segment AES-128/CBC decryption with PKCS#7 padding. */
object Aes128SegmentDecryptor {
    fun decrypt(ciphertext: ByteArray, key: ByteArray, explicitIvHex: String?, mediaSequence: Long): ByteArray {
        require(key.size == 16) { "AES-128 key must contain 16 bytes" }
        require(mediaSequence >= 0) { "Media sequence must be non-negative" }
        val iv = explicitIvHex?.let(::parseIv) ?: ByteBuffer16.sequence(mediaSequence)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(ciphertext)
    }

    private fun parseIv(value: String): ByteArray {
        val hex = value.removePrefix("0x").removePrefix("0X")
        require(hex.length <= 32 && hex.isNotEmpty() && hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
            "Invalid AES-128 IV"
        }
        val padded = hex.padStart(32, '0')
        return BigInteger(padded, 16).toByteArray().let { bytes ->
            when {
                bytes.size == 16 -> bytes
                bytes.size == 17 && bytes.first() == 0.toByte() -> bytes.copyOfRange(1, 17)
                else -> throw IllegalArgumentException("Invalid AES-128 IV")
            }
        }
    }

    private object ByteBuffer16 {
        fun sequence(value: Long): ByteArray = java.nio.ByteBuffer.allocate(16).putLong(0L).putLong(value).array()
    }
}
