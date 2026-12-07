package com.hyperdm.media.discovery

/**
 * Decides whether an inferred candidate is suitable for an extra probe request
 * (ARCHITECTURE.md "Direct links and confirmation").
 *
 * The rule is deliberately conservative: anything that looks single-use, signed, or session-bound
 * is left unprobed, because a failed probe must never demote independently confirmed observations
 * and a probe must never burn an expiring link. Query parameter names are compared case-insensitively
 * against known signed-URL schemes (CloudFront, S3, GCS, generic token schemes).
 */
object ProbeEligibility {

    private val SIGNED_PARAM_NAMES = setOf(
        "signature", "sig", "token", "auth", "authorization", "policy", "key-pair-id",
        "x-amz-signature", "x-amz-credential", "x-amz-security-token", "x-amz-algorithm",
        "x-amz-date", "x-amz-expires", "x-amz-signedheaders",
        "x-goog-signature", "x-goog-credential", "x-goog-algorithm", "x-goog-date",
        "x-goog-expires", "x-goog-signedheaders",
        "googleaccessid", "expires", "expiry", "se", "sp", "st", "sv", "s", "e", "t",
        "h", "i", "d", "u", "k", "c", "q", "alt", "cred", "mfa",
    )

    /**
     * True when [url] may be probed under the probe limits. A required session ([sessionRequired])
     * makes probing ineligible because the request would need an extra authorization flow.
     */
    fun isProbeEligible(url: String, sessionRequired: Boolean = false): Boolean {
        if (sessionRequired) return false
        val query = url.substringAfter('?', "")
        if (query.isEmpty()) return true
        val params = query.split('&').mapNotNull {
            it.substringBefore('=').trim().lowercase().takeIf { p -> p.isNotEmpty() }
        }
        if (params.any { it in SIGNED_PARAM_NAMES }) return false
        // Conservative heuristic: many parameters often mean a signed or one-time URL.
        if (params.size > 3) return false
        return true
    }
}
