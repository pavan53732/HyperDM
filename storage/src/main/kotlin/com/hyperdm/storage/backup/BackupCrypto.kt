package com.hyperdm.storage.backup

import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password-protected backup encryption (2.18.3): PBKDF2-HMAC-SHA256 key derivation + AES-256-GCM
 * authenticated encryption. Unencrypted backups use the same small header with flag 0 so restore
 * can detect encryption before asking for a password.
 *
 * Binary layout:
 * - bytes 0..4: ASCII `HD8B`
 * - byte 4: format version (1)
 * - byte 5: flags (bit 0 = AES-GCM encrypted)
 * - when encrypted: 4-byte big-endian iteration count, 16-byte salt, 12-byte IV, ciphertext+tag
 * - when not encrypted: raw UTF-8 JSON bytes
 *
 * The 6-byte header is bound as GCM additional authenticated data (AAD), so the format version and
 * flags cannot be altered without failing authentication.
 */
object BackupCrypto {

    const val DEFAULT_ITERATIONS = 600_000
    const val MAX_BACKUP_BYTES = 128 * 1024 * 1024
    private val MAGIC = byteArrayOf('H'.code.toByte(), 'D'.code.toByte(), '8'.code.toByte(), 'B'.code.toByte())
    private const val VERSION: Byte = 1
    private const val HEADER_SIZE = 6
    private const val FLAG_ENCRYPTED = 1
    private const val IV_BYTES = 12
    private const val SALT_BYTES = 16

    enum class FailureReason { PASSWORD_REQUIRED, WRONG_PASSWORD_OR_CORRUPT, UNSUPPORTED_FORMAT, TOO_LARGE }

    class BackupCryptoException(
        val reason: FailureReason,
        message: String = reason.name,
        cause: Throwable? = null,
    ) : Exception(message, cause)

    fun isEncrypted(bytes: ByteArray): Boolean {
        if (bytes.size < HEADER_SIZE) return false
        for (i in MAGIC.indices) if (bytes[i] != MAGIC[i]) return false
        return (bytes[5].toInt() and FLAG_ENCRYPTED) != 0
    }

    fun encode(
        plain: ByteArray,
        password: String?,
        iterations: Int = DEFAULT_ITERATIONS,
        secureRandom: SecureRandom = SecureRandom(),
    ): ByteArray {
        if (password.isNullOrEmpty()) {
            val out = ByteArray(HEADER_SIZE + plain.size)
            writeHeader(out, false)
            System.arraycopy(plain, 0, out, HEADER_SIZE, plain.size)
            return out
        }
        require(iterations in 10_000..2_000_000) { "Iterations out of allowed range" }
        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { secureRandom.nextBytes(it) }
        val header = ByteArray(HEADER_SIZE).also { writeHeader(it, true) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveKey(password, salt, iterations), GCMParameterSpec(128, iv))
        cipher.updateAAD(header)
        val cipherBytes = cipher.doFinal(plain)
        val out = ByteArray(HEADER_SIZE + 4 + SALT_BYTES + IV_BYTES + cipherBytes.size)
        System.arraycopy(header, 0, out, 0, HEADER_SIZE)
        writeInt(out, HEADER_SIZE, iterations)
        System.arraycopy(salt, 0, out, HEADER_SIZE + 4, SALT_BYTES)
        System.arraycopy(iv, 0, out, HEADER_SIZE + 4 + SALT_BYTES, IV_BYTES)
        System.arraycopy(cipherBytes, 0, out, HEADER_SIZE + 4 + SALT_BYTES + IV_BYTES, cipherBytes.size)
        return out
    }

    fun decode(bytes: ByteArray, password: String?): ByteArray {
        if (bytes.size > MAX_BACKUP_BYTES) throw BackupCryptoException(FailureReason.TOO_LARGE)
        if (bytes.size < HEADER_SIZE || !MAGIC.indices.all { bytes[it] == MAGIC[it] } || bytes[4] != VERSION) {
            throw BackupCryptoException(FailureReason.UNSUPPORTED_FORMAT)
        }
        val encrypted = (bytes[5].toInt() and FLAG_ENCRYPTED) != 0
        if (!encrypted) return bytes.copyOfRange(HEADER_SIZE, bytes.size)

        if (password.isNullOrEmpty()) {
            throw BackupCryptoException(FailureReason.PASSWORD_REQUIRED)
        }
        val minSize = HEADER_SIZE + 4 + SALT_BYTES + IV_BYTES + 16
        if (bytes.size < minSize) {
            throw BackupCryptoException(FailureReason.WRONG_PASSWORD_OR_CORRUPT)
        }
        val iterations = readInt(bytes, HEADER_SIZE)
        if (iterations !in 10_000..2_000_000) {
            throw BackupCryptoException(FailureReason.WRONG_PASSWORD_OR_CORRUPT)
        }
        val saltStart = HEADER_SIZE + 4
        val salt = bytes.copyOfRange(saltStart, saltStart + SALT_BYTES)
        val ivStart = saltStart + SALT_BYTES
        val iv = bytes.copyOfRange(ivStart, ivStart + IV_BYTES)
        val cipherBytes = bytes.copyOfRange(ivStart + IV_BYTES, bytes.size)
        val header = bytes.copyOfRange(0, HEADER_SIZE)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, deriveKey(password, salt, iterations), GCMParameterSpec(128, iv))
            cipher.updateAAD(header)
            cipher.doFinal(cipherBytes)
        } catch (e: AEADBadTagException) {
            throw BackupCryptoException(FailureReason.WRONG_PASSWORD_OR_CORRUPT, cause = e)
        } catch (e: GeneralSecurityException) {
            throw BackupCryptoException(FailureReason.WRONG_PASSWORD_OR_CORRUPT, cause = e)
        }
    }

    private fun deriveKey(password: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, 256)
        try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            return SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    private fun writeHeader(out: ByteArray, encrypted: Boolean) {
        System.arraycopy(MAGIC, 0, out, 0, MAGIC.size)
        out[4] = VERSION
        out[5] = if (encrypted) FLAG_ENCRYPTED.toByte() else 0
    }

    private fun writeInt(out: ByteArray, offset: Int, value: Int) {
        out[offset] = ((value ushr 24) and 0xFF).toByte()
        out[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        out[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        out[offset + 3] = (value and 0xFF).toByte()
    }

    private fun readInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
}
