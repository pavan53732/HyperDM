package com.hyperdm.downloads.transfer

import java.security.MessageDigest

/** Describes the HTTP and encryption identity of one ordered manifest input, never logged directly. */
data class ManifestPlanIdentity(
    val partKey: String,
    val uri: String,
    val byteRange: String,
    val encryption: String?,
)

/** Fingerprint for durable resume: changing key/IV or init encryption must invalidate old parts. */
fun manifestPlanSignature(parts: List<ManifestPlanIdentity>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    parts.sortedBy { it.partKey }.forEach { part ->
        listOf(part.partKey, part.uri, part.byteRange, part.encryption ?: "plain").forEach { value ->
            digest.update(value.toByteArray(Charsets.UTF_8))
            digest.update(0)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
