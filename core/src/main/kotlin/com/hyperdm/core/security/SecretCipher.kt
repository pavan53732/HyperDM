package com.hyperdm.core.security

/** Symmetric authenticated encryption used to protect secrets at rest. */
interface SecretCipher {
    /** Encrypts [plaintext] and returns a portable representation (e.g. Base64(iv || ciphertext)). */
    fun encrypt(plaintext: String): String

    /** Decrypts a value produced by [encrypt]. Throws on tampering or wrong key. */
    fun decrypt(ciphertext: String): String
}
