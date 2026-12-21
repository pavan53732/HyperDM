package com.hyperdm.media.discovery

/**
 * Decides whether an inferred candidate is suitable for an extra probe request
 * (ARCHITECTURE.md "Direct links and confirmation").
 *
 * The rule is deliberately conservative: anything that looks single-use, signed, or session-bound
 * is left unprobed, because a failed probe must never demote independently confirmed observations
 * and a probe must never burn an expiring link. Query parameter names are compared case-insensitively
 * against known signed-URL schemes (CloudFront, S3, GCS, generic token schemes).
 *
 * Parameter names fall into two groups:
 * - unambiguous signing names ([UNAMBIGUOUS_SIGNED_PARAM_NAMES] and the `x-amz-` / `x-goog-`
 *   prefixes) always mark the URL as signed;
 * - ambiguous short names ([AMBIGUOUS_SIGNED_PARAM_NAMES]) are also used by ordinary URLs, so they
 *   mark the URL as signed only when their value has a credential shape ([hasCredentialShape]).
 */
object ProbeEligibility {

    /**
     * Parameter names that belong to a signed-URL scheme (or are otherwise strong indicators of
     * one) whatever their value is.
     */
    private val UNAMBIGUOUS_SIGNED_PARAM_NAMES = setOf(
        "signature", "sig", "token", "auth", "authorization", "policy", "key-pair-id",
        "googleaccessid", "expires", "expiry", "cred", "mfa",
        // Two-letter signing names; too generic to reason about, so treated as always signed.
        "se", "sp", "st", "sv",
    )

    /** Vendor prefixes used by S3/GCS v4 signed URLs. */
    private val UNAMBIGUOUS_SIGNED_PARAM_PREFIXES = listOf("x-amz-", "x-goog-")

    /**
     * Short, ordinary-looking names that some signed-URL schemes also use. They only mark the URL
     * as signed when the value looks like a credential, so `?t=123` or `?u=user` stays probeable
     * while `?t=<opaque token>` does not.
     */
    private val AMBIGUOUS_SIGNED_PARAM_NAMES = setOf(
        "s", "e", "t", "h", "i", "d", "u", "k", "c", "q", "alt",
    )

    /** Shortest value considered a credential for an ambiguous parameter name. */
    private const val MIN_CREDENTIAL_LENGTH = 16

    /** URL-safe alphabet of base64, hex, JWT and percent-encoded credential values. */
    private val CREDENTIAL_ALPHABET = Regex("[A-Za-z0-9._~+/=%:-]+")

    /**
     * Conservative credential shape for an ambiguous parameter value: at least
     * [MIN_CREDENTIAL_LENGTH] characters from [CREDENTIAL_ALPHABET], and at least one of
     * - both a letter and a digit (opaque tokens, UUIDs, base64 with digits), or
     * - both an upper-case and a lower-case letter (mixed-case base64 without digits), or
     * - only hexadecimal digits (hex digests / signatures).
     *
     * A short numeric value (`123`), a plain word (`user`, `hd`) or a long all-lower-case word
     * (`internationalization`) does not match.
     */
    private fun hasCredentialShape(value: String): Boolean {
        if (value.length < MIN_CREDENTIAL_LENGTH) return false
        if (!CREDENTIAL_ALPHABET.matches(value)) return false
        val hasLetter = value.any { it.isLetter() }
        val hasDigit = value.any { it.isDigit() }
        val hasLower = value.any { it.isLowerCase() }
        val hasUpper = value.any { it.isUpperCase() }
        if (hasLetter && hasDigit) return true
        if (hasLower && hasUpper) return true
        return value.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }
    }

    /**
     * True when [url] may be probed under the probe limits. A required session ([sessionRequired])
     * makes probing ineligible because the request would need an extra authorization flow.
     */
    fun isProbeEligible(url: String, sessionRequired: Boolean = false): Boolean {
        if (sessionRequired) return false
        val query = url.substringAfter('?', "")
        if (query.isEmpty()) return true
        val params = query.split('&').mapNotNull {
            val name = it.substringBefore('=').trim().lowercase()
            if (name.isEmpty()) null else name to it.substringAfter('=', "").trim()
        }
        val signed = params.any { (name, value) ->
            name in UNAMBIGUOUS_SIGNED_PARAM_NAMES ||
                UNAMBIGUOUS_SIGNED_PARAM_PREFIXES.any { name.startsWith(it) } ||
                (name in AMBIGUOUS_SIGNED_PARAM_NAMES && hasCredentialShape(value))
        }
        if (signed) return false
        // Conservative heuristic: many parameters often mean a signed or one-time URL.
        if (params.size > 3) return false
        return true
    }
}
