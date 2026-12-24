package com.hyperdm.core.network

/** Scoped request data needed to reproduce an authorized transfer. Never logged or exported. */
data class RequestContext(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val cookies: Map<String, String> = emptyMap(),
    val referrer: String? = null,
    val tabId: String? = null,
    val documentId: String? = null,
    /** False bypasses platform proxies; true uses the shared client's configured proxy policy. */
    val useProxy: Boolean = false,
)
