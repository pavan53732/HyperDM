package com.hyperdm.media.discovery

import com.hyperdm.core.network.RequestContext

/**
 * Contract for confirming an inferred candidate with an explicit, bounded probe. The probe runs
 * through the shared `:core` HTTP client with the original authorized [RequestContext]; `:core`
 * enforces the read limit and re-evaluates credential/cookie/referrer scope on every redirect.
 *
 * Live wiring is the next dependency: a concrete implementation uses `HttpClient.probe` with
 * [FormatSignature] validation, respecting [ProbeEligibility], and parses supported manifests in
 * the eligibility stage. Discovery itself never issues a portability probe.
 */
interface CandidateProber {

    /**
     * Probes [candidate] with a bounded read. Implementations must never probe candidates that
     * fail [ProbeEligibility.isProbeEligible]. A failed probe must not demote an independently
     * confirmed browser observation.
     */
    suspend fun probe(candidate: DiscoveryCandidate, context: RequestContext): ProbeOutcome
}

/** Outcome of a bounded probe. */
sealed interface ProbeOutcome {

    /** The response is supported media (content type and/or signature validated). */
    data class Supported(
        val contentType: String?,
        val contentLength: Long?,
    ) : ProbeOutcome

    /** The response is not supported media; the candidate stays possible. */
    data class Unsupported(val reason: String) : ProbeOutcome

    /** The probe failed (transport, non-2xx, or read policy). Candidate stays possible. */
    data class Failed(val detail: String?) : ProbeOutcome
}
