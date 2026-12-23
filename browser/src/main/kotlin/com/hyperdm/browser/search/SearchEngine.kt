package com.hyperdm.browser.search

import java.net.URLEncoder

/**
 * One selectable search engine.
 *
 * [searchTemplate] and [suggestTemplate] use `%s` for the URL-encoded query. A null
 * [suggestTemplate] means the engine has no remote auto-suggestion endpoint; local history
 * and bookmark suggestions still work.
 */
data class SearchEngine(
    val id: String,
    val displayName: String,
    val searchTemplate: String,
    val suggestTemplate: String?,
)

/**
 * Built-in search engines and their retired-id migration.
 *
 * Ask.com was removed as an engine; stored preferences that still point at Ask resolve to
 * Google so existing users keep searching without a settings error.
 */
object SearchEngineCatalog {
    const val DEFAULT_ENGINE_ID = "google"

    private const val UTF_8 = "UTF-8"

    val engines: List<SearchEngine> = listOf(
        SearchEngine(
            id = "google",
            displayName = "Google",
            searchTemplate = "https://www.google.com/search?q=%s",
            suggestTemplate = "https://suggestqueries.google.com/complete/search?client=firefox&q=%s",
        ),
        SearchEngine(
            id = "bing",
            displayName = "Bing",
            searchTemplate = "https://www.bing.com/search?q=%s",
            suggestTemplate = "https://api.bing.com/osjson.aspx?query=%s",
        ),
        SearchEngine(
            id = "yahoo",
            displayName = "Yahoo",
            searchTemplate = "https://search.yahoo.com/search?p=%s",
            suggestTemplate = "https://search.yahoo.com/sugg/os?command=%s",
        ),
        SearchEngine(
            id = "yahoo_japan",
            displayName = "Yahoo Japan",
            searchTemplate = "https://search.yahoo.co.jp/search?p=%s",
            suggestTemplate = "https://search.yahoo.co.jp/suggest?p=%s",
        ),
        SearchEngine(
            id = "yandex",
            displayName = "Yandex",
            searchTemplate = "https://yandex.com/search/?text=%s",
            suggestTemplate = "https://suggest.yandex.com/suggest-ff.cgi?part=%s",
        ),
        SearchEngine(
            id = "brave",
            displayName = "Brave",
            searchTemplate = "https://search.brave.com/search?q=%s",
            suggestTemplate = "https://search.brave.com/api/suggest?q=%s",
        ),
        SearchEngine(
            id = "aol",
            displayName = "AOL",
            searchTemplate = "https://search.aol.com/aol/search?q=%s",
            suggestTemplate = "https://search.aol.com/aol/suggest?q=%s",
        ),
    )

    private val byId: Map<String, SearchEngine> = engines.associateBy { it.id }

    private val retiredAliases: Map<String, String> = mapOf(
        "ask" to DEFAULT_ENGINE_ID,
        "ask.com" to DEFAULT_ENGINE_ID,
    )

    /** Canonical engine id; unknown or retired ids fall back to Google. */
    fun canonicalId(id: String?): String {
        val normalized = id?.trim()?.lowercase().orEmpty()
        retiredAliases[normalized]?.let { return it }
        return if (normalized in byId) normalized else DEFAULT_ENGINE_ID
    }

    fun find(id: String?): SearchEngine = byId.getValue(canonicalId(id))

    fun encodeQuery(query: String): String =
        URLEncoder.encode(query, UTF_8).replace("+", "%20")

    fun searchUrl(engine: SearchEngine, query: String): String =
        engine.searchTemplate.replace("%s", encodeQuery(query))

    fun searchUrl(engineId: String, query: String): String =
        searchUrl(find(engineId), query)

    fun suggestUrl(engine: SearchEngine, query: String): String? =
        engine.suggestTemplate?.replace("%s", encodeQuery(query))
}
