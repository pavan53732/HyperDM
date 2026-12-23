package com.hyperdm.media.filter

import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * A [FilterRuleSource] that fetches a rule list (in HyperDM's line syntax) from a remote
 * URL, caches it on disk, and falls back to the synthetic ruleset on any failure.
 *
 * The cache is consulted first when it exists and is younger than [maxCacheAgeMs]; a fetch
 * is attempted otherwise. Network failures, HTTP errors, and parse problems never throw:
 * they fall back to [SyntheticFilterRules.rules] so filtering keeps working offline.
 */
class RemoteFilterRuleSource(
    private val url: String,
    private val cacheFile: File,
    private val maxCacheAgeMs: Long = DEFAULT_CACHE_AGE_MS,
    private val fallback: List<FilterRule> = SyntheticFilterRules.rules,
) : FilterRuleSource {

    override fun load(): List<FilterRule> {
        val cached = readCache()
        if (cached != null) return cached
        val fetched = fetchAndCache()
        return fetched ?: fallback
    }

    private fun readCache(): List<FilterRule>? {
        if (!cacheFile.isFile) return null
        if (System.currentTimeMillis() - cacheFile.lastModified() > maxCacheAgeMs) return null
        return runCatching { FilterRuleParser.parse(cacheFile.readText()) }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    private fun fetchAndCache(): List<FilterRule>? {
        return runCatching {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.instanceFollowRedirects = true
            connection.requestMethod = "GET"
            connection.useCaches = false
            connection.inputStream.use { input ->
                val text = input.bufferedReader().readText()
                val rules = FilterRuleParser.parse(text)
                if (rules.isEmpty()) return null
                runCatching { cacheFile.parentFile?.mkdirs(); cacheFile.writeText(text) }
                rules
            }
        }.getOrNull()
    }

    companion object {
        const val DEFAULT_CACHE_AGE_MS = 24L * 60 * 60 * 1000
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 30_000
    }
}
