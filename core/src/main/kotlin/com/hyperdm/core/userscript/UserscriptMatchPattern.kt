package com.hyperdm.core.userscript

/** Why an `@match` / `@exclude-match` pattern was rejected. */
enum class UserscriptMatchPatternIssue {
    EMPTY,
    TOO_LONG,
    INVALID_CHARACTER,
    MISSING_SCHEME,
    INVALID_SCHEME,
    UNSUPPORTED_SCHEME,
    MISSING_HOST,
    INVALID_HOST,
    INVALID_PORT,
    MISSING_PATH,
    FRAGMENT_NOT_ALLOWED,
}

/** Result of parsing a single Chrome-style match pattern. */
sealed interface UserscriptMatchPatternResult {
    data class Valid(val pattern: UserscriptMatchPattern) : UserscriptMatchPatternResult
    data class Invalid(val issue: UserscriptMatchPatternIssue, val detail: String) : UserscriptMatchPatternResult
}

/**
 * A Chrome-compatible match pattern: `<scheme>://<host><path>`.
 *
 * Semantics implemented here:
 * - Scheme is `http`, `https` or `*` (both `http` and `https`). Other schemes are rejected.
 * - Host is `*` (any host), an exact hostname, or `*.domain` (the domain itself and any subdomain,
 *   but never a look-alike such as `badexample.com` or `example.com.evil`).
 * - Port: an explicit `:port` on the pattern host must equal the URL's effective port. A pattern
 *   without a port matches URLs on any port (Chrome match patterns do not restrict the port).
 * - Path must start with `/` and is matched against the URL path **plus `?query` when present**
 *   (Chrome matches `PathForRequest`); `*` matches any sequence of characters including `/`, `?`
 *   and `&`. Fragments in the URL are ignored for match-pattern purposes.
 * - Path case is preserved; scheme and host are matched case-insensitively (hosts are normalised
 *   to lowercase).
 */
class UserscriptMatchPattern private constructor(
    val raw: String,
    val scheme: Scheme,
    val hostKind: HostKind,
    /** Lowercased host for [HostKind.EXACT]/[HostKind.SUBDOMAIN], or `*` for [HostKind.ANY]. */
    val host: String,
    /** Explicit port from the pattern, or `null` when the pattern accepts any port. */
    val port: Int?,
    val path: String,
) {
    enum class Scheme { ANY, HTTP, HTTPS }

    enum class HostKind { ANY, EXACT, SUBDOMAIN }

    /** True when [url] is an `http`/`https` URL matched by this pattern. */
    fun matchesUrl(url: String): Boolean {
        val parsed = UserscriptUrlParser.parseHttp(url) ?: return false
        return matches(parsed)
    }

    internal fun matches(url: ParsedHttpUrl): Boolean {
        when (scheme) {
            Scheme.ANY -> Unit
            Scheme.HTTP -> if (url.scheme != "http") return false
            Scheme.HTTPS -> if (url.scheme != "https") return false
        }
        if (port != null && url.port != port) return false
        val hostMatches = when (hostKind) {
            HostKind.ANY -> true
            HostKind.EXACT -> url.host == host
            HostKind.SUBDOMAIN -> url.host == host || url.host.endsWith(".$host")
        }
        if (!hostMatches) return false
        return UserscriptGlobMatcher.matches(path, url.pathAndQuery)
    }

    override fun toString(): String = raw

    companion object {
        private val SCHEME_SYNTAX = Regex("^[A-Za-z][A-Za-z0-9+.-]*$")

        fun parse(raw: String): UserscriptMatchPatternResult {
            if (raw.isEmpty()) return invalid(UserscriptMatchPatternIssue.EMPTY, "Match pattern is empty")
            if (raw.length > UserscriptLimits.MAX_PATTERN_LENGTH) {
                return invalid(
                    UserscriptMatchPatternIssue.TOO_LONG,
                    "Match pattern exceeds ${UserscriptLimits.MAX_PATTERN_LENGTH} characters",
                )
            }
            if (raw.any { it.isWhitespace() || it.isISOControl() || it == '\uFEFF' }) {
                return invalid(UserscriptMatchPatternIssue.INVALID_CHARACTER, "Match pattern contains whitespace or control characters")
            }

            val separator = raw.indexOf("://")
            if (separator <= 0) {
                return invalid(UserscriptMatchPatternIssue.MISSING_SCHEME, "Match pattern must start with <scheme>://")
            }
            val schemeText = raw.substring(0, separator)
            val scheme = when (schemeText.lowercase()) {
                "*" -> Scheme.ANY
                "http" -> Scheme.HTTP
                "https" -> Scheme.HTTPS
                else -> {
                    if (!SCHEME_SYNTAX.matches(schemeText)) {
                        return invalid(UserscriptMatchPatternIssue.INVALID_SCHEME, "Match pattern scheme is malformed")
                    }
                    return invalid(UserscriptMatchPatternIssue.UNSUPPORTED_SCHEME, "Only *, http and https match schemes are supported")
                }
            }

            val rest = raw.substring(separator + 3)
            val pathStart = rest.indexOf('/')
            if (pathStart < 0) {
                return invalid(UserscriptMatchPatternIssue.MISSING_PATH, "Match pattern must include a path starting with /")
            }
            val authority = rest.substring(0, pathStart)
            val path = rest.substring(pathStart)
            if (authority.isEmpty()) {
                return invalid(UserscriptMatchPatternIssue.MISSING_HOST, "Match pattern has no host")
            }
            if (authority.any { it == '?' || it == '#' || it == '@' || it == '\\' }) {
                return invalid(UserscriptMatchPatternIssue.INVALID_HOST, "Match pattern host is malformed")
            }
            if ('#' in path) {
                return invalid(UserscriptMatchPatternIssue.FRAGMENT_NOT_ALLOWED, "Match patterns must not include a URL fragment")
            }

            var hostPart: String
            var portText: String? = null
            if (authority.startsWith("[")) {
                val close = authority.indexOf(']')
                if (close <= 1) return invalid(UserscriptMatchPatternIssue.INVALID_HOST, "Match pattern IPv6 host is malformed")
                hostPart = authority.substring(0, close + 1)
                val after = authority.substring(close + 1)
                if (after.isNotEmpty()) {
                    if (!after.startsWith(":") || after.length == 1) {
                        return invalid(UserscriptMatchPatternIssue.INVALID_PORT, "Match pattern port is malformed")
                    }
                    portText = after.substring(1)
                }
            } else {
                val firstColon = authority.indexOf(':')
                if (firstColon >= 0) {
                    if (authority.indexOf(':', firstColon + 1) >= 0) {
                        return invalid(UserscriptMatchPatternIssue.INVALID_HOST, "Match pattern host or port is malformed")
                    }
                    hostPart = authority.substring(0, firstColon)
                    portText = authority.substring(firstColon + 1)
                } else {
                    hostPart = authority
                }
            }

            var port: Int? = null
            if (portText != null) {
                if (portText.isEmpty() || portText.length > 5 || portText.any { it !in '0'..'9' }) {
                    return invalid(UserscriptMatchPatternIssue.INVALID_PORT, "Match pattern port must be between 1 and 65535")
                }
                val parsedPort = portText.toIntOrNull()
                if (parsedPort == null || parsedPort !in 1..65535) {
                    return invalid(UserscriptMatchPatternIssue.INVALID_PORT, "Match pattern port must be between 1 and 65535")
                }
                port = parsedPort
            }

            hostPart = hostPart.lowercase()
            val hostKind: HostKind
            val normalizedHost: String
            when {
                hostPart == "*" -> {
                    hostKind = HostKind.ANY
                    normalizedHost = "*"
                }

                hostPart.startsWith("*.") -> {
                    val base = hostPart.substring(2)
                    if (base.isEmpty() || '*' in base || !isValidDomainHost(base)) {
                        return invalid(UserscriptMatchPatternIssue.INVALID_HOST, "Match pattern wildcard host is malformed")
                    }
                    hostKind = HostKind.SUBDOMAIN
                    normalizedHost = base
                }

                hostPart.startsWith("[") -> {
                    if (!isValidBracketedIpv6(hostPart)) {
                        return invalid(UserscriptMatchPatternIssue.INVALID_HOST, "Match pattern IPv6 host is malformed")
                    }
                    hostKind = HostKind.EXACT
                    normalizedHost = hostPart
                }

                else -> {
                    if ('*' in hostPart || !isValidDomainHost(hostPart)) {
                        return invalid(UserscriptMatchPatternIssue.INVALID_HOST, "Match pattern host is not a valid hostname or wildcard")
                    }
                    hostKind = HostKind.EXACT
                    normalizedHost = hostPart
                }
            }

            return UserscriptMatchPatternResult.Valid(
                UserscriptMatchPattern(
                    raw = raw,
                    scheme = scheme,
                    hostKind = hostKind,
                    host = normalizedHost,
                    port = port,
                    path = path,
                ),
            )
        }

        private fun invalid(issue: UserscriptMatchPatternIssue, detail: String): UserscriptMatchPatternResult.Invalid =
            UserscriptMatchPatternResult.Invalid(issue, detail)
    }
}
