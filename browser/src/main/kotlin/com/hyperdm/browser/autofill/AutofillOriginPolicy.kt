package com.hyperdm.browser.autofill

import com.hyperdm.core.vault.VaultDomainMatcher
import java.net.URI
import java.util.Locale

/**
 * Origin-strict eligibility policy for form detection offers and credential fills
 * (catalog 2.13.3).
 *
 * ## Rule
 *
 * A credential may only be offered or filled when the vault entry's stored site and the page
 * being visited resolve to the **same origin**: identical normalized host, identical effective
 * port, and HTTPS on both sides. This is deliberately stricter than
 * [com.hyperdm.core.vault.VaultMatchPolicy.REGISTRABLE_DOMAIN]: `login.example.com` and
 * `example.com`, `https://example.com:8443` and `https://example.com`, and `http://example.com`
 * and `https://example.com` are all different origins and never share credentials.
 *
 * Stored entries written as a bare host (`example.com`, `example.com:8443`) imply the HTTPS
 * scheme on the default port (443) or the explicit port. Entries with an explicit `http://`
 * scheme never match an HTTPS page. URLs with userinfo (`user@host`) are rejected outright so a
 * crafted authority cannot be mistaken for another origin. Host normalization (lowercasing,
 * trailing dot, IDN punycode, IPv4/IPv6 validation) is delegated to the `:core`
 * [VaultDomainMatcher], which is the vault contract's canonical host parser.
 */
class AutofillOriginPolicy(
    val matcher: VaultDomainMatcher = VaultDomainMatcher.Default,
) {

    /**
     * Resolves the origin of a page URL supplied by the native session (never by page script).
     *
     * Only absolute HTTPS URLs with a valid host and no userinfo are eligible; plain HTTP pages,
     * non-web schemes, malformed authorities and credentialed URLs return
     * [AutofillError.ORIGIN_NOT_ELIGIBLE].
     */
    fun pageOrigin(pageUrl: String): AutofillResult<AutofillOrigin> {
        val trimmed = pageUrl.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_URL_CHARS) {
            return AutofillResult.Failure(AutofillError.ORIGIN_NOT_ELIGIBLE)
        }
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return AutofillResult.Failure(AutofillError.ORIGIN_NOT_ELIGIBLE)
        if (uri.rawUserInfo != null) return AutofillResult.Failure(AutofillError.ORIGIN_NOT_ELIGIBLE)
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
            ?: return AutofillResult.Failure(AutofillError.ORIGIN_NOT_ELIGIBLE)
        if (scheme != "https") return AutofillResult.Failure(AutofillError.ORIGIN_NOT_ELIGIBLE)
        val host = matcher.host(trimmed)
            ?: return AutofillResult.Failure(AutofillError.ORIGIN_NOT_ELIGIBLE)
        val port = effectivePort(uri, scheme)
            ?: return AutofillResult.Failure(AutofillError.ORIGIN_NOT_ELIGIBLE)
        return AutofillResult.Success(AutofillOrigin(scheme, host, port))
    }

    /**
     * True when [storedSite] may be offered to, or filled into, [pageOrigin].
     *
     * The entry must resolve to an HTTPS origin with the exact same normalized host and
     * effective port as [pageOrigin]. Any other case (including an ineligible origin) is false.
     */
    fun entryMatchesOrigin(storedSite: String, pageOrigin: AutofillOrigin): Boolean {
        if (!pageOrigin.isSecure) return false
        val entry = entryOrigin(storedSite) ?: return false
        return entry.scheme == "https" &&
            entry.host == pageOrigin.host &&
            entry.port == pageOrigin.port
    }

    /** Parses a vault entry's stored site into its implied origin, or null when unusable. */
    fun entryOrigin(storedSite: String): AutofillOrigin? {
        val trimmed = storedSite.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_URL_CHARS) return null
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return null
        val schemeSeparator = trimmed.indexOf("://")
        val scheme: String
        val normalizedUrl: String
        if (schemeSeparator >= 0) {
            scheme = trimmed.substring(0, schemeSeparator).lowercase(Locale.ROOT)
            if (scheme != "http" && scheme != "https") return null
            normalizedUrl = trimmed
        } else {
            // Reject explicit non-authority schemes such as `mailto:` or `javascript:`.
            if (!trimmed.startsWith("[")) {
                val colon = trimmed.indexOf(':')
                val slash = trimmed.indexOfAny(charArrayOf('/', '\\', '?', '#'))
                val authorityLimit = if (slash < 0) trimmed.length else slash
                if (colon in 0 until authorityLimit) {
                    val after = trimmed.substring(colon + 1, authorityLimit)
                    val looksLikePort = after.isNotEmpty() && after.all { it.isDigit() }
                    if (!looksLikePort) return null
                }
            }
            scheme = "https"
            normalizedUrl = "https://$trimmed"
        }
        val uri = runCatching { URI(normalizedUrl) }.getOrNull() ?: return null
        if (uri.rawUserInfo != null) return null
        val host = matcher.host(normalizedUrl) ?: return null
        val port = effectivePort(uri, scheme) ?: return null
        return AutofillOrigin(scheme, host, port)
    }

    private fun effectivePort(uri: URI, scheme: String): Int? {
        val port = uri.port
        if (port != -1) return port.takeIf { it in 1..65535 }
        return when (scheme) {
            "https" -> 443
            "http" -> 80
            else -> null
        }
    }

    companion object {
        private const val MAX_URL_CHARS = 2048
    }
}
