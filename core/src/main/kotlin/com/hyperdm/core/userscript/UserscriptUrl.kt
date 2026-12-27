package com.hyperdm.core.userscript

/** Why a URL was rejected by [UserscriptUrlParser.validateMetadataUrl]. */
enum class UserscriptUrlIssue {
    EMPTY,
    TOO_LONG,
    WHITESPACE_OR_CONTROL,
    MISSING_SCHEME,
    UNSUPPORTED_SCHEME,
    MISSING_HOST,
    INVALID_HOST,
    INVALID_PORT,
    CREDENTIALS_NOT_ALLOWED,
    MALFORMED,
}

/** Result of validating a metadata URL (`@require`, `@resource`, `@updateURL`, …). */
sealed interface UserscriptUrlValidation {
    /**
     * A normalised absolute `http`/`https` URL. Scheme and host are lowercased and an explicit
     * root path is added (`https://example.com` → `https://example.com/`).
     */
    data class Valid(val url: String, val scheme: String, val host: String) : UserscriptUrlValidation

    /** The URL is rejected; [detail] is safe to show and never echoes the raw value. */
    data class Invalid(val issue: UserscriptUrlIssue, val detail: String) : UserscriptUrlValidation
}

/** A parsed absolute `http`/`https` URL used by match patterns and include rules. */
internal data class ParsedHttpUrl(
    val scheme: String,
    /** Lowercased host; bracketed IPv6 literals keep their brackets. */
    val host: String,
    /** Effective port (defaults to 80/443 when no explicit port is present). */
    val port: Int,
    val explicitPort: Boolean,
    val path: String,
    val query: String?,
    val fragment: String?,
) {
    /** Chrome match-pattern path input: the URL path plus `?query` when present. */
    val pathAndQuery: String
        get() = if (query == null) path else "$path?$query"

    /** Matcher input for `@include` / `@exclude`: userinfo stripped, scheme/host lowercased. */
    val normalized: String
        get() = buildString {
            append(scheme)
            append("://")
            append(host)
            if (explicitPort) {
                append(':')
                append(port)
            }
            append(path)
            if (query != null) {
                append('?')
                append(query)
            }
            if (fragment != null) {
                append('#')
                append(fragment)
            }
        }
}

internal sealed interface HttpUrlParseResult {
    data class Parsed(val url: ParsedHttpUrl) : HttpUrlParseResult
    data class Rejected(val issue: UserscriptUrlIssue, val detail: String) : HttpUrlParseResult
}

/**
 * Dependency-free HTTP(S) URL parsing and validation for userscript metadata.
 *
 * Two strictness levels are used:
 * - metadata URLs (`@require`, `@resource`, `@updateURL`, …) must be plain absolute `http`/`https`
 *   URLs with a valid host, no whitespace/control characters and no embedded credentials;
 * - page URLs being matched are parsed more permissively (embedded credentials are discarded,
 *   unusual but syntactically possible hosts are accepted) so a page is never silently skipped by
 *   a matcher quirk.
 */
internal object UserscriptUrlParser {
    private val SCHEME_REGEX = Regex("^[A-Za-z][A-Za-z0-9+.-]*$")

    fun validateMetadataUrl(raw: String): UserscriptUrlValidation =
        when (val result = parse(raw, strict = true)) {
            is HttpUrlParseResult.Parsed ->
                UserscriptUrlValidation.Valid(result.url.normalized, result.url.scheme, result.url.host)

            is HttpUrlParseResult.Rejected ->
                UserscriptUrlValidation.Invalid(result.issue, result.detail)
        }

    fun parseHttp(raw: String): ParsedHttpUrl? =
        (parse(raw, strict = false) as? HttpUrlParseResult.Parsed)?.url

    private fun reject(issue: UserscriptUrlIssue, detail: String): HttpUrlParseResult.Rejected =
        HttpUrlParseResult.Rejected(issue, detail)

    private fun parse(raw: String, strict: Boolean): HttpUrlParseResult {
        if (raw.isEmpty()) return reject(UserscriptUrlIssue.EMPTY, "URL is empty")
        if (raw.length > UserscriptLimits.MAX_URL_LENGTH) {
            return reject(UserscriptUrlIssue.TOO_LONG, "URL exceeds ${UserscriptLimits.MAX_URL_LENGTH} characters")
        }
        if (raw.any { it.isWhitespace() || it.isISOControl() || it == '\uFEFF' }) {
            return reject(UserscriptUrlIssue.WHITESPACE_OR_CONTROL, "URL contains whitespace or control characters")
        }
        if ('\\' in raw) {
            return reject(UserscriptUrlIssue.MALFORMED, "URL must not contain backslashes")
        }

        val separator = raw.indexOf("://")
        if (separator <= 0) {
            return reject(UserscriptUrlIssue.MISSING_SCHEME, "URL must be an absolute http or https URL")
        }
        val schemeText = raw.substring(0, separator)
        if (!SCHEME_REGEX.matches(schemeText)) {
            return reject(UserscriptUrlIssue.MISSING_SCHEME, "URL scheme is malformed or missing")
        }
        val scheme = schemeText.lowercase()
        if (scheme != "http" && scheme != "https") {
            return reject(UserscriptUrlIssue.UNSUPPORTED_SCHEME, "Only http and https URLs are supported")
        }

        val rest = raw.substring(separator + 3)
        val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
            .let { if (it < 0) rest.length else it }
        var authority = rest.substring(0, authorityEnd)
        val remainder = rest.substring(authorityEnd)

        val atIndex = authority.lastIndexOf('@')
        if (atIndex >= 0) {
            if (strict) {
                return reject(UserscriptUrlIssue.CREDENTIALS_NOT_ALLOWED, "URL must not contain embedded credentials")
            }
            authority = authority.substring(atIndex + 1)
        }
        if (authority.isEmpty()) {
            return reject(UserscriptUrlIssue.MISSING_HOST, "URL has no host")
        }

        var host: String
        var portText: String? = null
        if (authority.startsWith("[")) {
            val close = authority.indexOf(']')
            if (close <= 1) return reject(UserscriptUrlIssue.INVALID_HOST, "IPv6 host literal is malformed")
            host = authority.substring(0, close + 1)
            val after = authority.substring(close + 1)
            if (after.isNotEmpty()) {
                if (!after.startsWith(":") || after.length == 1) {
                    return reject(UserscriptUrlIssue.INVALID_PORT, "URL port is malformed")
                }
                portText = after.substring(1)
            }
        } else {
            val firstColon = authority.indexOf(':')
            if (firstColon >= 0) {
                if (authority.indexOf(':', firstColon + 1) >= 0) {
                    return reject(UserscriptUrlIssue.INVALID_HOST, "URL host or port is malformed")
                }
                host = authority.substring(0, firstColon)
                portText = authority.substring(firstColon + 1)
            } else {
                host = authority
            }
        }

        host = host.lowercase()
        if (host.isEmpty()) return reject(UserscriptUrlIssue.MISSING_HOST, "URL has no host")

        if (strict) {
            val validHost = if (host.startsWith("[")) isValidBracketedIpv6(host) else isValidDomainHost(host)
            if (!validHost) return reject(UserscriptUrlIssue.INVALID_HOST, "URL host is not a valid hostname")
        } else if (!isPermissiveHost(host)) {
            return reject(UserscriptUrlIssue.INVALID_HOST, "URL host is malformed")
        }

        var port = if (scheme == "https") 443 else 80
        var explicitPort = false
        if (portText != null) {
            val parsedPort = parsePort(portText)
                ?: return reject(UserscriptUrlIssue.INVALID_PORT, "URL port must be between 1 and 65535")
            port = parsedPort
            explicitPort = true
        }

        val hashIndex = remainder.indexOf('#')
        val beforeFragment = if (hashIndex >= 0) remainder.substring(0, hashIndex) else remainder
        val fragment = if (hashIndex >= 0) remainder.substring(hashIndex + 1) else null
        val queryIndex = beforeFragment.indexOf('?')
        val pathPart = if (queryIndex >= 0) beforeFragment.substring(0, queryIndex) else beforeFragment
        val query = if (queryIndex >= 0) beforeFragment.substring(queryIndex + 1) else null
        val path = if (pathPart.isEmpty()) "/" else pathPart

        return HttpUrlParseResult.Parsed(
            ParsedHttpUrl(
                scheme = scheme,
                host = host,
                port = port,
                explicitPort = explicitPort,
                path = path,
                query = query,
                fragment = fragment,
            ),
        )
    }

    private fun parsePort(portText: String): Int? {
        if (portText.isEmpty() || portText.length > 5 || portText.any { it !in '0'..'9' }) return null
        val value = portText.toIntOrNull() ?: return null
        return if (value in 1..65535) value else null
    }

    private fun isPermissiveHost(host: String): Boolean {
        if (host.isEmpty()) return false
        if (host.startsWith('[') || host.endsWith(']')) return isValidBracketedIpv6(host)
        return host.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '.' || it == '_' }
    }
}

/** True for an ASCII DNS hostname (no wildcard, no scheme, no port), already lowercased. */
internal fun isValidDomainHost(host: String): Boolean {
    if (host.length !in 1..253) return false
    return host.split('.').all(::isValidHostLabel)
}

private fun isValidHostLabel(label: String): Boolean {
    if (label.isEmpty() || label.length > 63) return false
    if (label.first() == '-' || label.last() == '-') return false
    return label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
}

/** True for a bracketed IPv6 literal such as `[2001:db8::1]` (already lowercased). */
internal fun isValidBracketedIpv6(host: String): Boolean {
    if (!host.startsWith("[") || !host.endsWith("]")) return false
    val inner = host.substring(1, host.length - 1)
    if (inner.isEmpty() || ':' !in inner) return false
    return inner.all {
        it in '0'..'9' || it in 'a'..'f' || it == ':' || it == '.'
    }
}
