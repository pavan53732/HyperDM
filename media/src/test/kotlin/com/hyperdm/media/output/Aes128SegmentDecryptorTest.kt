package com.hyperdm.media.output

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class Aes128SegmentDecryptorTest {
    @Test
    fun `explicit IV decrypts AES CBC and removes padding`() {
        val key = ByteArray(16) { it.toByte() }
        val iv = ByteArray(16) { (15 - it).toByte() }
        val plaintext = "finite HLS media segment".toByteArray()
        val encrypted = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
            init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.IvParameterSpec(iv))
        }.doFinal(plaintext)

        assertThat(Aes128SegmentDecryptor.decrypt(encrypted, key, "0x0f0e0d0c0b0a09080706050403020100", mediaSequence = 99))
            .isEqualTo(plaintext)
    }

    @Test
    fun `default IV is the 128 bit media sequence`() {
        val key = ByteArray(16) { (it * 2).toByte() }
        val sequence = 0x102030405L
        val iv = java.nio.ByteBuffer.allocate(16).putLong(0L).putLong(sequence).array()
        val plaintext = byteArrayOf(1, 3, 3, 7)
        val encrypted = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
            init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.IvParameterSpec(iv))
        }.doFinal(plaintext)

        assertThat(Aes128SegmentDecryptor.decrypt(encrypted, key, null, sequence)).isEqualTo(plaintext)
    }

    @Test
    fun `invalid key and IV are rejected without leaking key material`() {
        val failure = runCatching {
            Aes128SegmentDecryptor.decrypt(ByteArray(16), ByteArray(15), "not hex", 1)
        }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(failure!!.message).doesNotContain("not hex")
    }

    @Test
    fun `invalid IV hex and wrong key sizes are rejected`() {
        val key = ByteArray(16)
        val failures = listOf(
            runCatching { Aes128SegmentDecryptor.decrypt(ByteArray(16), key, "zzzz", 1) }.exceptionOrNull(),
            runCatching { Aes128SegmentDecryptor.decrypt(ByteArray(16), key, "0x" + "1".repeat(33), 1) }.exceptionOrNull(),
            runCatching { Aes128SegmentDecryptor.decrypt(ByteArray(16), ByteArray(15), null, 1) }.exceptionOrNull(),
            runCatching { Aes128SegmentDecryptor.decrypt(ByteArray(16), ByteArray(17), null, 1) }.exceptionOrNull(),
        )
        failures.forEach { assertThat(it).isInstanceOf(IllegalArgumentException::class.java) }
    }
}
