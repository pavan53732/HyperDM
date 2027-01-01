package com.hyperdm.storage.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import com.hyperdm.core.security.SecretCipher
import com.hyperdm.core.security.SecretKeyAuthRequiredException
import com.hyperdm.core.security.SecretKeyInvalidatedException
import java.security.InvalidAlgorithmParameterException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-GCM encryption backed by an Android Keystore key. The key material never leaves the
 * Keystore; this class only ever handles ciphertext.
 *
 * Ciphertext layout: Base64(version (1 byte) || iv (12 bytes) || ciphertext). AES-GCM provides
 * authenticated encryption, so tampering or use of a wrong key fails decryption.
 *
 * The key alias is bound as GCM additional authenticated data (AAD), so a ciphertext cannot be
 * replayed against a different alias. Newly written ciphertexts are prefixed with
 * [V2_AAD_VERSION]; for those blobs AAD is mandatory and there is no no-AAD fallback, so a
 * downgrade or tamper attempt fails instead of decrypting unauthenticated. Legacy unversioned
 * blobs (`iv || ciphertext`) remain readable via a one-shot fallback in [decrypt].
 *
 * When [requireUserAuth] is true the key is generated with a user-authentication requirement, so
 * the Keystore only releases it for [authValiditySeconds] after a successful biometric or device
 * credential check. If the device has no lock screen (or the environment cannot support auth-bound
 * keys, e.g. some test setups) key generation falls back to an unbound key rather than crashing;
 * callers can inspect [isDeviceAuthBound] to surface a "not device-bound" warning in the UI.
 *
 * Keystore [UserNotAuthenticatedException] and [KeyPermanentlyInvalidatedException] (including
 * when wrapped as a cause) are translated into the pure-JVM [SecretKeyAuthRequiredException] and
 * [SecretKeyInvalidatedException] so upper layers can handle re-authentication and recovery
 * uniformly without depending on Android framework types.
 */
class KeystoreSecretCipher(
    val alias: String = KEY_ALIAS,
    private val requireUserAuth: Boolean = false,
    private val authValiditySeconds: Int = DEFAULT_AUTH_VALIDITY_SECONDS,
    /**
     * Read-only device-state probe used by [isDeviceAuthBound] when no Keystore entry exists yet.
     * Defaults to `false` so a read-only UI check never creates a key as a side effect; production
     * callers can pass `KeyguardManager::isKeyguardSecure`.
     */
    private val keyguardSecureProvider: () -> Boolean = { false },
) : SecretCipher {

    /**
     * Returns true if the current Keystore entry for [alias] requires user authentication.
     *
     * This is a read-only check: it never creates a key. If no entry exists yet, the device's
     * keyguard state ([keyguardSecureProvider]) is reported instead, because whether a future key
     * would be auth-bound is not knowable without generating it. Returns false if the key is
     * unbound or unavailable (e.g. no lock screen enrolled on the device).
     */
    fun isDeviceAuthBound(): Boolean {
        return try {
            if (!hasKey()) return keyguardSecureProvider()
            val key = secretKey()
            val factory = SecretKeyFactory.getInstance(key.algorithm, KEYSTORE_PROVIDER)
            val info = factory.getKeySpec(key, KeyInfo::class.java) as KeyInfo
            info.isUserAuthenticationRequired
        } catch (_: Exception) {
            false
        }
    }

    /** True when the Keystore already contains an entry for [alias]. */
    fun hasKey(): Boolean = try {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        keyStore.containsAlias(alias)
    } catch (_: Exception) {
        false
    }

    /**
     * Deletes the Keystore entry for [alias] if present. Intended strictly for explicit
     * user-confirmed recovery flows (e.g., after [SecretKeyInvalidatedException]).
     */
    @Synchronized
    fun deleteKey() {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (keyStore.containsAlias(alias)) {
            keyStore.deleteEntry(alias)
        }
    }

    override fun encrypt(plaintext: String): String = mapKeystoreErrors {
        ensureKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        cipher.updateAAD(aad())
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val payload = byteArrayOf(V2_AAD_VERSION) + cipher.iv + ciphertext
        Base64.getEncoder().encodeToString(payload)
    }

    override fun decrypt(encoded: String): String = mapKeystoreErrors {
        val bytes = Base64.getDecoder().decode(encoded)
        if (bytes.isNotEmpty() && bytes[0] == V2_AAD_VERSION) {
            require(bytes.size > 1 + IV_LENGTH_BYTES) { "Ciphertext too short" }
            val iv = bytes.copyOfRange(1, 1 + IV_LENGTH_BYTES)
            val ciphertext = bytes.copyOfRange(1 + IV_LENGTH_BYTES, bytes.size)
            try {
                // V2 blobs are always AAD-bound. There is deliberately no no-AAD fallback here:
                // a tampered or downgraded blob must fail rather than decrypt unauthenticated.
                decryptWithAad(ciphertext, iv, aad())
            } catch (e: AEADBadTagException) {
                // A legacy (unversioned) blob whose random IV happens to begin with the version
                // byte. Retry the legacy layout, still requiring AAD.
                decryptLegacy(bytes, allowNoAadFallback = false)
            }
        } else {
            decryptLegacy(bytes, allowNoAadFallback = true)
        }
    }

    private fun decryptLegacy(bytes: ByteArray, allowNoAadFallback: Boolean): String {
        require(bytes.size > IV_LENGTH_BYTES) { "Ciphertext too short" }
        val iv = bytes.copyOfRange(0, IV_LENGTH_BYTES)
        val ciphertext = bytes.copyOfRange(IV_LENGTH_BYTES, bytes.size)
        return try {
            decryptWithAad(ciphertext, iv, aad())
        } catch (e: AEADBadTagException) {
            if (!allowNoAadFallback) throw e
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

    private inline fun <T> mapKeystoreErrors(block: () -> T): T {
        return try {
            block()
        } catch (t: Throwable) {
            when {
                t.hasInCauseChain<UserNotAuthenticatedException>() ->
                    throw SecretKeyAuthRequiredException()
                t.hasInCauseChain<KeyPermanentlyInvalidatedException>() ->
                    throw SecretKeyInvalidatedException()
                else -> throw t
            }
        }
    }

    private inline fun <reified E : Throwable> Throwable.hasInCauseChain(): Boolean {
        var cur: Throwable? = this
        val seen = HashSet<Throwable>()
        while (cur != null && seen.add(cur)) {
            if (cur is E) return true
            cur = cur.cause
        }
        return false
    }

    private fun aad(): ByteArray = alias.toByteArray(Charsets.UTF_8)

    @Synchronized
    private fun ensureKey() {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (keyStore.containsAlias(alias)) return
        if (requireUserAuth) {
            try {
                generateKey(authBound = true)
                return
            } catch (_: InvalidAlgorithmParameterException) {
                // No lock screen / biometrics enrolled, or the environment cannot create
                // auth-bound keys. Fall through to an unbound key so first use never crashes.
            }
        }
        generateKey(authBound = false)
    }

    private fun generateKey(authBound: Boolean) {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_SIZE_BITS)
        if (authBound) {
            spec.setUserAuthenticationRequired(true)
            spec.setInvalidatedByBiometricEnrollment(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                spec.setUserAuthenticationParameters(
                    authValiditySeconds,
                    KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
                )
            } else {
                @Suppress("DEPRECATION")
                spec.setUserAuthenticationValidityDurationSeconds(authValiditySeconds)
            }
        }
        generator.init(spec.build())
        generator.generateKey()
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        return keyStore.getKey(alias, null) as SecretKey
    }

    companion object {
        const val KEY_ALIAS = "hyperdm_ai_ranking_key"

        /** Leading format marker for AAD-bound ciphertexts written by this class. */
        const val V2_AAD_VERSION: Byte = 0x02
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH_BYTES = 12
        private const val TAG_LENGTH_BITS = 128
        private const val KEY_SIZE_BITS = 256
        const val DEFAULT_AUTH_VALIDITY_SECONDS = 300
    }
}

