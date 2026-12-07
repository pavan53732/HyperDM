package com.hyperdm.core.network

/**
 * The scoped request context a transfer or probe needs to reproduce an authorized request.
 *
 * Credentials and cookies are kept in memory only and must never be written to logs or exports.
 */
data class RequestContext(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val cookies: Map<String, String> = emptyMap(),
    val referrer: String? = null,
    val tabId: String? = null,
    val documentId: String? = null,
)