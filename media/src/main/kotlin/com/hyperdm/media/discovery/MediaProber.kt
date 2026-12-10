package com.hyperdm.media.discovery

import com.hyperdm.core.media.MediaObservation
import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import com.hyperdm.media.MediaCandidate
import com.hyperdm.media.MediaCatalog
import com.hyperdm.media.SessionRequirement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Confirms inferred candidates with at most one bounded probe each, through the shared `:core`
 * HTTP client and with the tab's authorized [RequestContext].
 *
 * Rules from ARCHITECTURE.md "Direct links and confirmation":
 *  - Only inferred (unconfirmed) candidates are probed, and only when [ProbeEligibility] accepts
 *    them. Signed, single-use, session-required, or otherwise uncertain URLs are left alone.
 *  - The probe is a bounded read ([HttpClient.probe]); `:core` enforces the byte limit and
 *    re-evaluates credential, cookie, and referrer scope on every redirect.
 *  - HTML, a filename extension, or HTTP success alone is insufficient: the returned content
 *    type or the leading container/manifest signature must validate via [FormatSignature].
 *  - A failed or unsupported probe never demotes a browser-confirmed candidate and never
 *    enqueues a download. A manifest probe stays possible until stream eligibility is parsed.
 *  - At most [MAX_CONCURRENT_PROBES] probes run at once, and one URL is probed at most once per
 *    document ([DiscoveryStore.tryBeginProbe]).
 *  - Nothing here logs or stores a raw URL in a label.
 *
 * Wiring (lead, `BrowserViewModel`):
 * ```
 * // On every document change (before any observation is processed):
 * discovery.beginDocument(tabId, documentId)
 * probeJob?.cancel()                       // cancel pending probes for the old document
 *
 * // After mediaCatalog.observe(observation) / observeDeclared(observation):
 * probeJob = viewModelScope.launch {
 *     val base = RequestContext(
 *         url = observation.url,           // retargeted per candidate below
 *         headers = tabAuthorizedHeaders,  // same per-tab authorization as the browser request
 *         cookies = cookieJar.cookiesForTab(tabId),
 *         referrer = documentUrl,
 *         tabId = tabId,
 *         documentId = documentId,
 *     )
 *     mediaCatalog.candidates.value
 *         .filter { !it.confirmed }
 *         .forEach { prober.consider(it, base.copy(url = it.url)) }
 * }
 * ```
 * `consider` is safe to call repeatedly: duplicates, in-flight URLs, terminal results, and
 * stale-document results are suppressed by the store.
 */
class MediaProber(
    /** The catalog of the tab that owns a candidate (one catalog per tab). */
    private val catalogFor: (String?) -> MediaCatalog?,
    private val discovery: DiscoveryStore,
    private val http: HttpClient,
    maxConcurrentProbes: Int = MAX_CONCURRENT_PROBES,
) {

    private val permits = Semaphore(maxConcurrentProbes.coerceAtLeast(1))

    /**
     * Probes [candidate] once when it is eligible and not already settled for its document.
     *
     * [context] must carry the tab's authorized request material (headers, cookies, referrer,
     * tab id). Only the target URL and document attribution are normalized; authorization
     * fields are preserved verbatim. This function never throws for transport failures.
     */
    suspend fun consider(candidate: MediaCandidate, context: RequestContext) {
        // A confirmed candidate needs no probe; never risk demoting established evidence.
        if (candidate.confirmed) return

        val documentId = candidate.documentId
            ?: discovery.currentDocument
            ?: context.documentId
            ?: return

        val sessionRequired = candidate.sessionRequirement == SessionRequirement.REQUIRED
        if (!ProbeEligibility.isProbeEligible(candidate.url, sessionRequired)) return

        if (!discovery.tryBeginProbe(documentId, candidate.url)) return

        var settled = false
        try {
            permits.withPermit {
                // The document may have changed while this probe waited for a permit.
                if (discovery.currentDocument != documentId) return@withPermit

                val result = http.probe(contextFor(candidate, context, documentId))
                settled = true
                record(candidate, documentId, result)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            // Transport errors are terminal for this URL in this document. The message is not
            // recorded: an exception message can contain the request URL.
            settled = true
            discovery.finishProbe(documentId, candidate.url, ProbeStatus.FAILED)
        } finally {
            if (!settled) discovery.abandonProbe(documentId, candidate.url)
        }
    }

    private fun contextFor(
        candidate: MediaCandidate,
        context: RequestContext,
        documentId: String,
    ): RequestContext = context.copy(
        url = candidate.url,
        tabId = context.tabId ?: candidate.tabId,
        documentId = documentId,
    )

    private suspend fun record(
        candidate: MediaCandidate,
        documentId: String,
        result: HttpClient.ProbeResult,
    ) {
        if (result.code !in 200..299) {
            discovery.finishProbe(documentId, candidate.url, ProbeStatus.FAILED)
            return
        }

        if (!FormatSignature.looksLikeSupportedMedia(result.contentType, result.bytes)) {
            discovery.finishProbe(documentId, candidate.url, ProbeStatus.UNSUPPORTED)
            return
        }

        val manifest = FormatSignature.looksLikeManifest(result.contentType, result.bytes)
        discovery.finishProbe(
            documentId = documentId,
            key = candidate.url,
            status = if (manifest) ProbeStatus.SUPPORTED_MANIFEST else ProbeStatus.SUPPORTED,
            contentType = result.contentType,
        )

        // Feed the validated response back to the catalog. Direct media becomes confirmed and
        // available; a manifest stays possible and unsupported until eligibility is parsed.
        catalogFor(candidate.tabId)?.observe(
            MediaObservation(
                url = candidate.url,
                contentType = result.contentType,
                statusCode = result.code,
                tabId = candidate.tabId,
                documentId = documentId,
                contentLength = result.contentLength,
                contentDisposition = result.contentDisposition,
                resourceType = null,
            ),
        )
    }

    companion object {
        /** Architecture limit for explicit confirmation probes: at most two at a time. */
        const val MAX_CONCURRENT_PROBES = 2
    }
}
