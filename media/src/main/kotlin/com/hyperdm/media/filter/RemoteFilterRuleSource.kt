package com.hyperdm.media.filter

import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * A [FilterRuleSource] that fetches a rule list (in HyperDM's line syntax) from a remote
 * URL, caches it on disk, and falls back to the synthetic ruleset on any failure.
 *
 * A **blank** [url] means no list is configured. No connection is attempted and the cache is
 * not consulted, because a cache can only be the residue of an earlier fetch of an endpoint
 * the user has since removed. That case reports [FilterRuleStatus.NOT_CONFIGURED] so callers
 * never have to guess.
 *
 * When a URL is configured the cache is consulted first if it exists and is younger than
 * [maxCacheAgeMs]; a fetch is attempted otherwise. Network failures, HTTP errors and parse
 * problems never throw: they fall back to [SyntheticFilterRules.rules] so filtering keeps
 * working offline, and the reason is exposed through [status].
 *
 * [fetch] is an internal seam so tests can prove that no connection is attempted without
 * standing up a server. Production always uses the default, which performs the real GET.
 */
class RemoteFilterRuleSource(
    private val url: String,
    private val cacheFile: File,
    private val maxCacheAgeMs: Long = DEFAULT_CACHE_AGE_MS,
    private val fallback: List<FilterRule> = SyntheticFilterRules.rules,
    private val fetch: (String) -> FetchedRules? = ::defaultFetch,
) : FilterRuleSource {

    /** Why the last [load] returned what it did. Nothing is attempted before the first call. */
    @Volatile
    internal var status: FilterRuleStatus = FilterRuleStatus.NOT_CONFIGURED
        private set

    /** Honest provenance of the active rules. Never contains a URL or host. */
    internal val origin: FilterRuleOrigin
        get() = status.toOrigin()

    override fun load(): List<FilterRule> {
        if (url.isBlank()) {
            status = FilterRuleStatus.NOT_CONFIGURED
            return fallback
        }
        readCache()?.let {
            status = FilterRuleStatus.REMOTE
            return it
        }
        val fetched = fetch(url)
        return when {
            fetched == null -> {
                status = FilterRuleStatus.FETCH_FAILED
                fallback
            }
            fetched.rules.isEmpty() -> {
                status = FilterRuleStatus.EMPTY_LIST
                fallback
            }
            else -> {
                writeCache(fetched.text)
                status = FilterRuleStatus.REMOTE
                fetched.rules
            }
        }
    }

    private fun readCache(): List<FilterRule>? {
        if (!cacheFile.isFile) return null
        if (System.currentTimeMillis() - cacheFile.lastModified() > maxCacheAgeMs) return null
        return runCatching { FilterRuleParser.parse(cacheFile.readText()) }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    private fun writeCache(text: String) {
        runCatching {
            cacheFile.parentFile?.mkdirs()
            cacheFile.writeText(text)
        }
    }

    /**
     * A successfully fetched body paired with the rules parsed from it.
     *
     * Public because it appears in the public constructor's [fetch] parameter type; it holds no
     * URL and no request metadata, so exposing it leaks nothing.
     */
    data class FetchedRules(val text: String, val rules: List<FilterRule>)

    companion object {
        const val DEFAULT_CACHE_AGE_MS = 24L * 60 * 60 * 1000
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 30_000

        /**
         * Performs the real HTTP GET and parses the body. Returns null on any failure so the
         * caller can report [FilterRuleStatus.FETCH_FAILED] without a URL or stack trace
         * escaping into a log or the UI.
         */
        private fun defaultFetch(url: String): FetchedRules? = runCatching {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.instanceFollowRedirects = true
            connection.requestMethod = "GET"
            connection.useCaches = false
            connection.inputStream.use { input ->
                val text = input.bufferedReader().readText()
                FetchedRules(text, FilterRuleParser.parse(text))
            }
        }.getOrNull()
    }
}
