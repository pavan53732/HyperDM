package com.hyperdm.media.filter

import java.io.BufferedInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URI

/** Bounded HTTP client for subscriptions. HTTPS is required for remote rule downloads. */
class HttpSubscriptionFetcher(
    private val maxBytes: Int = DEFAULT_MAX_BYTES,
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 30_000,
) {
    fun fetch(address: String): ByteArray {
        val uri = URI(address)
        require(uri.scheme == "https" && !uri.host.isNullOrBlank()) { "Only an HTTPS filter subscription is accepted." }
        val connection = (uri.toURL().openConnection() as? HttpURLConnection)
            ?: error("HTTPS subscriptions use an HTTP URL.")
        return try {
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.instanceFollowRedirects = false // Do not silently downgrade HTTPS.
            val status = connection.responseCode
            if (status !in 200..299) error("Subscription server returned HTTP $status.")
            val declared = connection.contentLengthLong
            if (declared > maxBytes) error("Subscription exceeds the ${maxBytes / 1_048_576} MB limit.")
            BufferedInputStream(connection.inputStream).use { input ->
                val content = input.readNBytes(maxBytes + 1)
                if (content.size > maxBytes) error("Subscription exceeds the size limit.")
                content
            }
        } finally {
            connection.disconnect()
        }
    }

    companion object { const val DEFAULT_MAX_BYTES = 4 * 1024 * 1024 }
}
