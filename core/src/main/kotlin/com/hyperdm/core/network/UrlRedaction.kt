package com.hyperdm.core.network

import java.net.URI

/**
 * Owns URL redaction for user-facing surfaces. Only the host and an ellipsis are ever rendered by
 * the native download sheet; full URLs stay internal to the transfer path.
 */
object UrlRedaction {

    private const val UNKNOWN_HOST = "unknown"

    fun hostLabel(url: String): String {
        val host = runCatching { URI(url).host }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: UNKNOWN_HOST
        return "$host/…"
    }
}