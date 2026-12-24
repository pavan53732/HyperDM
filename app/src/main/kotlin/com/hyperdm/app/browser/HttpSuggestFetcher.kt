package com.hyperdm.app.browser

import com.hyperdm.browser.search.SuggestFetcher
import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext

/**
 * Fetches engine auto-suggest JSON through the shared `:core` HTTP client. Only the typed
 * query is sent to the engine in the request URL; no cookies, tab context, or referrer are
 * attached because [RequestContext] carries none here.
 */
class HttpSuggestFetcher(
    private val http: HttpClient,
) : SuggestFetcher {
    override suspend fun fetch(url: String): String? {
        val result = http.probe(RequestContext(url = url), maxBytes = MAX_BYTES)
        if (result.code !in 200..299) return null
        return result.bytes?.toString(Charsets.UTF_8)
    }

    private companion object {
        const val MAX_BYTES = 64L * 1024
    }
}
