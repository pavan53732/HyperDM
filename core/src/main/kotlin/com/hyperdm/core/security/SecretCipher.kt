package com.hyperdm.core.security

/** Symmetric authenticated encryption used to protect secrets at rest. */
interface SecretCipher {
    /** Encrypts [plaintext] and returns a portable representation (e.g. Base64(iv || ciphertext)). */
    fun encrypt(plaintext: String): String

    /** Decrypts a value produced by [encrypt]. Throws on tampering or wrong key. */
    fun decrypt(ciphertext: String): String
}

/**
 * Thrown by a [SecretCipher] when an auth-bound key requires fresh user authentication
 * (e.g., Android Keystore `UserNotAuthenticatedException` after the validity window expires).
 * Callers should trigger biometric/device-credential re-authentication and retry once.
 */
class SecretKeyAuthRequiredException(
    message: String = "User authentication required to access key",
) : RuntimeException(message)

/**
 * Thrown by a [SecretCipher] when a key has been permanently invalidated (e.g., Android Keystore
 * `KeyPermanentlyInvalidatedException` after a biometric enrollment change). Ciphertexts produced
 * by the invalidated key are no longer decryptable; callers must surface an explicit recovery flow
 * with a data-loss warning and must never silently wipe stored data.
 */
class SecretKeyInvalidatedException(
    message: String = "Key permanently invalidated by device security change",
) : RuntimeException(message)

