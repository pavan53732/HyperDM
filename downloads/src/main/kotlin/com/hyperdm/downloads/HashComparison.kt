package com.hyperdm.downloads

import java.io.File
import java.security.MessageDigest

/**
 * SHA-256 helpers for the Download properties dialog (1DM 2.8.7 / 2.9.11). Pure, JVM-testable.
 * Never logs or returns the source URL.
 */
object HashComparison {
    fun sha256(file: File): String? {
        if (!file.isFile) return null
        return try {
            file.inputStream().use { sha256(it) }
        } catch (_: Exception) {
            null
        }
    }

    /** SHA-256 of [input] as lowercase hex. The caller owns and closes the stream. */
    fun sha256(input: java.io.InputStream): String? {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
            digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        } catch (_: Exception) {
            null
        }
    }

    /** True when [actual] equals [expected] case-insensitively and both are non-blank. */
    fun matches(actual: String?, expected: String?): Boolean {
        if (actual.isNullOrBlank() || expected.isNullOrBlank()) return false
        return actual.trim().equals(expected.trim(), ignoreCase = true)
    }
}
