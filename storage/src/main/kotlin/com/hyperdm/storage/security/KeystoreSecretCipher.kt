package com.hyperdm.storage.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.hyperdm.core.security.SecretCipher
import java.security.KeyStore
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-GCM encryption backed by an Android Keystore key. The key material never leaves the
 * Keystore; this class only ever handles ciphertext.
 *
 * Ciphertext layout: Base64(iv (12 bytes) || ciphertext). AES-GCM provides authenticated
 * encryption, so tampering or use of a wrong key fails decryption.
 *
 * The key alias is bound as GCM additional authenticated data (AAD), so a ciphertext cannot be
 * replayed against a different alias. Ciphertexts written before AAD binding are still readable
 * via a one-shot fallback in [decrypt].
 */
class KeystoreSecretCipher(
    private val alias: String = KEY_ALIAS,
) : SecretCipher {

    override fun encrypt(plaintext: String): String {
        ensureKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        cipher.updateAAD(aad())
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(cipher.iv + ciphertext)
    }

    override fun decrypt(encoded: String): String {
        val bytes = Base64.getDecoder().decode(encoded)
        require(bytes.size > IV_LENGTH_BYTES) { "Ciphertext too short" }
        val iv = bytes.copyOfRange(0, IV_LENGTH_BYTES)
        val ciphertext = bytes.copyOfRange(IV_LENGTH_BYTES, bytes.size)
        return try {
            decryptWithAad(ciphertext, iv, aad())
        } catch (_: AEADBadTagException) {
            // Legacy ciphertext written before the alias was bound as AAD.
            decryptWithAad(ciphertext, iv, null)
        }
    }

    private fun decryptWithAad(ciphertext: ByteArray, iv: ByteArray, aad: ByteArray?): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_LENGTH_BITS, iv))
        if (aad != null) cipher.updateAAD(aad)
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    private fun aad(): ByteArray = alias.toByteArray(Charsets.UTF_8)

    @Synchronized
    private fun ensureKey() {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (!keyStore.containsAlias(alias)) {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            generator.init(
                KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(KEY_SIZE_BITS)
                    .build(),
            )
            generator.generateKey()
        }
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        return keyStore.getKey(alias, null) as SecretKey
    }

    private companion object {
        const val KEY_ALIAS = "hyperdm_ai_ranking_key"
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LENGTH_BYTES = 12
        const val TAG_LENGTH_BITS = 128
        const val KEY_SIZE_BITS = 256
    }
}
