package com.hyperdm.browser.search

import kotlinx.coroutines.CancellationException

/** Transport seam for engine auto-suggest; `:app` implements it over the shared HTTP client. */
fun interface SuggestFetcher {
    suspend fun fetch(url: String): String?
}

/**
 * Requests and parses remote search suggestions for an engine. Network errors, non-2xx
 * responses, and malformed payloads degrade to an empty list.
 */
class RemoteSuggestClient(
    private val fetcher: SuggestFetcher,
) {
    suspend fun suggest(engineId: String, query: String): List<String> {
        val trimmed = query.trim()
        if (trimmed.length < MIN_QUERY_LENGTH) return emptyList()
        val engine = SearchEngineCatalog.find(engineId)
        val url = SearchEngineCatalog.suggestUrl(engine, trimmed) ?: return emptyList()
        val body = try {
            fetcher.fetch(url)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        return SearchSuggestParser.parse(body)
    }

    private companion object {
        const val MIN_QUERY_LENGTH = 2
    }
}
