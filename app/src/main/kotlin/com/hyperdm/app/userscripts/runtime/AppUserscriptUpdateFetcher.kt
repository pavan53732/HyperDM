package com.hyperdm.app.userscripts.runtime

import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import com.hyperdm.storage.userscript.UserscriptRecord
import com.hyperdm.storage.userscript.UserscriptUpdateDownload
import com.hyperdm.storage.userscript.UserscriptUpdateFetcher
import com.hyperdm.storage.userscript.UserscriptUpdateScheduler
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/**
 * One bounded GET through the shared `:core` HTTP client, injectable so the JVM tests never
 * touch the network. Production binds [HttpClientUserscriptUpdateTransport].
 */
fun interface UserscriptUpdateTransport {
    suspend fun get(request: RequestContext, maxBytes: Long): HttpClient.ProbeResult
}

/** Production transport over the single shared [HttpClient] (no new HTTP dependency). */
class HttpClientUserscriptUpdateTransport(
    private val http: HttpClient,
) : UserscriptUpdateTransport {
    override suspend fun get(request: RequestContext, maxBytes: Long): HttpClient.ProbeResult =
        http.probe(request, maxBytes)
}

/**
 * App-side [UserscriptUpdateFetcher] for the W14-04 daily update check (catalog 2.14.4).
 *
 * It fetches ONLY the installed script's own declared `@updateURL` (preferred) or `@downloadURL`;
 * no other URL is ever requested and no page URL, cookie, referrer or credential is attached to
 * the [RequestContext]. The target must be an absolute `https` URL with a host and no userinfo
 * (the W14-01 parser accepts `http`/`https` for metadata URLs, so the HTTPS-only rule is enforced
 * here). Each request is bounded by [maxBytes] (one byte over the cap is read so an oversized
 * candidate is still returned as truncated source and rejected by W14-04's evaluator instead of
 * downloading without bound) and by [timeoutMs].
 *
 * Results are typed for W14-04's [com.hyperdm.storage.userscript.UserscriptUpdateRunner]:
 * - `Downloaded(source)` for a 2xx body that differs from the approved source;
 * - `NotModified` for HTTP 304 or byte-identical content (no update);
 * - `Failed(reason)` for every other case, where `reason` is a fixed token or a numeric HTTP
 *   status ("http_status_404"). It never contains the URL, its host, a query string, a token,
 *   page data or exception text, and this class performs no logging at all.
 */
class AppUserscriptUpdateFetcher(
    private val transport: UserscriptUpdateTransport,
    private val maxBytes: Long = UserscriptUpdateScheduler.MAX_UPDATE_BYTES,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) : UserscriptUpdateFetcher {

    init {
        require(maxBytes > 0) { "maxBytes must be positive" }
        require(timeoutMs > 0) { "timeoutMs must be positive" }
    }

    /**
     * Drop-in production form over the shared [HttpClient] (`AppUserscriptUpdateFetcher(http)`),
     * matching the call shape used by the Hilt wiring.
     */
    constructor(
        http: HttpClient,
        maxBytes: Long = UserscriptUpdateScheduler.MAX_UPDATE_BYTES,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ) : this(HttpClientUserscriptUpdateTransport(http), maxBytes, timeoutMs)

    override suspend fun fetch(script: UserscriptRecord): UserscriptUpdateDownload {
        val raw = script.updateUrl?.takeIf { it.isNotEmpty() }
            ?: script.downloadUrl?.takeIf { it.isNotEmpty() }
            ?: return UserscriptUpdateDownload.Failed(REASON_NO_UPDATE_SOURCE)
        if (raw.any { it.isWhitespace() || it.isISOControl() }) {
            return UserscriptUpdateDownload.Failed(REASON_INVALID_URL)
        }
        val uri = try {
            URI(raw)
        } catch (_: URISyntaxException) {
            return UserscriptUpdateDownload.Failed(REASON_INVALID_URL)
        }
        if (!uri.scheme.equals("https", ignoreCase = true)) {
            return UserscriptUpdateDownload.Failed(REASON_INSECURE_URL)
        }
        if (uri.isOpaque || uri.host.isNullOrBlank() || uri.userInfo != null) {
            return UserscriptUpdateDownload.Failed(REASON_INVALID_URL)
        }
        // One byte over the cap: a body larger than maxBytes arrives truncated at maxBytes + 1,
        // which still decodes to more UTF-8 bytes than maxBytes, so the runner reports
        // RejectedTooLarge without an unbounded read.
        val readBound = if (maxBytes == Long.MAX_VALUE) Long.MAX_VALUE else maxBytes + 1
        val probe = try {
            withTimeout(timeoutMs) { transport.get(RequestContext(url = raw), readBound) }
        } catch (_: TimeoutCancellationException) {
            return UserscriptUpdateDownload.Failed(REASON_TIMEOUT)
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            return UserscriptUpdateDownload.Failed(REASON_NETWORK)
        } catch (_: IllegalArgumentException) {
            return UserscriptUpdateDownload.Failed(REASON_INVALID_URL)
        } catch (_: Exception) {
            // Unknown transport failures: never surface the exception text (it can embed the URL).
            return UserscriptUpdateDownload.Failed(REASON_NETWORK)
        }
        return when {
            probe.code == HTTP_NOT_MODIFIED -> UserscriptUpdateDownload.NotModified
            probe.code !in 200..299 -> UserscriptUpdateDownload.Failed("http_status_${probe.code}")
            else -> downloaded(script, probe.bytes)
        }
    }

    private fun downloaded(script: UserscriptRecord, bytes: ByteArray?): UserscriptUpdateDownload {
        if (bytes == null || bytes.isEmpty()) return UserscriptUpdateDownload.Failed(REASON_EMPTY_BODY)
        val source = String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")
        if (source == script.source) return UserscriptUpdateDownload.NotModified
        return UserscriptUpdateDownload.Downloaded(source)
    }

    companion object {
        /** Connect+read budget for one update fetch; well under WorkManager's execution window. */
        const val DEFAULT_TIMEOUT_MS: Long = 20_000L

        const val HTTP_NOT_MODIFIED: Int = 304

        const val REASON_NO_UPDATE_SOURCE: String = "no_update_source"
        const val REASON_INVALID_URL: String = "invalid_update_url"
        const val REASON_INSECURE_URL: String = "insecure_update_url"
        const val REASON_TIMEOUT: String = "fetch_timeout"
        const val REASON_NETWORK: String = "network_error"
        const val REASON_EMPTY_BODY: String = "empty_body"
    }
}
