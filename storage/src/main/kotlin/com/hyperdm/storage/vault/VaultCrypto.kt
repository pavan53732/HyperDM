package com.hyperdm.storage.vault

import com.hyperdm.core.security.SecretCipher
import com.hyperdm.core.security.SecretKeyAuthRequiredException
import com.hyperdm.core.security.SecretKeyInvalidatedException

/** Identifies the secret-bearing vault entry field a crypto failure happened on. Never a value. */
enum class VaultSecretField {
    USERNAME,
    PASSWORD,
    NOTES,
}

/** Machine-readable cause of a [VaultCryptoException]. */
enum class VaultCryptoFailureReason {
    /** [SecretCipher.encrypt] failed (for example Keystore unavailable); nothing was written. */
    ENCRYPT_FAILED,

    /**
     * Stored ciphertext could not be decrypted (wrong key, tampering, truncation).
     * No partial plaintext is ever returned.
     */
    DECRYPT_FAILED,

    /** Stored row is structurally invalid (for example blank id/site) and cannot become a model. */
    MALFORMED_RECORD,

    /** Auth-bound Keystore key requires fresh user authentication (300s window expired). */
    AUTH_REQUIRED,

    /** Keystore key was permanently invalidated by a biometric/lock-screen change. */
    KEY_INVALIDATED,
}

/**
 * Typed failure for vault encryption/decryption.
 *
 * `:storage` maps every cipher or corrupt-record failure of the vault repository to this single
 * type, so callers (the Wave 13 vault UI/ViewModel and backup tooling) can distinguish vault
 * crypto failures from database or programming errors without ever seeing plaintext, ciphertext
 * or raw cipher-library messages. The exception carries only the [reason], the non-secret entry
 * id (ids are rendered by `VaultEntry.toString` and are not secret) and the affected [field].
 *
 * The original throwable is deliberately **not** attached as `cause`, and [toString] renders the
 * same safe summary, so logging or crash-reporting this exception cannot leak vault contents.
 */
class VaultCryptoException(
    val reason: VaultCryptoFailureReason,
    val entryId: String? = null,
    val field: VaultSecretField? = null,
) : Exception(describe(reason, entryId, field)) {

    override fun toString(): String = buildString {
        append("VaultCryptoException(reason=").append(reason)
        append(", entryId=").append(entryId?.takeIf { it.isNotBlank() } ?: "<unknown>")
        append(", field=").append(field?.name ?: "<none>")
        append(')')
    }

    private companion object {
        fun describe(
            reason: VaultCryptoFailureReason,
            entryId: String?,
            field: VaultSecretField?,
        ): String = buildString {
            append("Vault ")
            append(
                when (reason) {
                    VaultCryptoFailureReason.ENCRYPT_FAILED -> "encryption failed"
                    VaultCryptoFailureReason.DECRYPT_FAILED -> "ciphertext could not be decrypted"
                    VaultCryptoFailureReason.MALFORMED_RECORD -> "record is malformed"
                    VaultCryptoFailureReason.AUTH_REQUIRED -> "user authentication required"
                    VaultCryptoFailureReason.KEY_INVALIDATED -> "key permanently invalidated"
                },
            )
            field?.let { append(" (field=").append(it.name).append(')') }
            entryId?.takeIf { it.isNotBlank() }?.let { append(" [entryId=").append(it).append(']') }
        }
    }
}

/**
 * Runs [SecretCipher] operations for the vault and converts any failure into the typed
 * [VaultCryptoException]. Cipher calls are synchronous and never suspend, so catching
 * [Exception] here cannot swallow coroutine cancellation.
 */
internal object VaultCrypto {

    fun encrypt(
        cipher: SecretCipher,
        plaintext: String,
        entryId: String,
        field: VaultSecretField,
    ): String = try {
        cipher.encrypt(plaintext)
    } catch (_: SecretKeyAuthRequiredException) {
        throw VaultCryptoException(VaultCryptoFailureReason.AUTH_REQUIRED, entryId, field)
    } catch (_: SecretKeyInvalidatedException) {
        throw VaultCryptoException(VaultCryptoFailureReason.KEY_INVALIDATED, entryId, field)
    } catch (_: Exception) {
        throw VaultCryptoException(VaultCryptoFailureReason.ENCRYPT_FAILED, entryId, field)
    }

    fun decrypt(
        cipher: SecretCipher,
        ciphertext: String,
        entryId: String,
        field: VaultSecretField,
    ): String = try {
        cipher.decrypt(ciphertext)
    } catch (_: SecretKeyAuthRequiredException) {
        throw VaultCryptoException(VaultCryptoFailureReason.AUTH_REQUIRED, entryId, field)
    } catch (_: SecretKeyInvalidatedException) {
        throw VaultCryptoException(VaultCryptoFailureReason.KEY_INVALIDATED, entryId, field)
    } catch (_: Exception) {
        throw VaultCryptoException(VaultCryptoFailureReason.DECRYPT_FAILED, entryId, field)
    }
}
