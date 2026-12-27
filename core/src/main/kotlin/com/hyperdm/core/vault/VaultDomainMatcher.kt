package com.hyperdm.core.vault

import java.net.IDN
import java.util.Locale

/**
 * How a stored vault entry's site is compared with the page being visited.
 */
enum class VaultMatchPolicy {
    /**
     * Bitwarden-style "base domain" matching: an entry saved for `example.com` also matches
     * `www.example.com` and `login.example.com`, and vice versa. IP literals, `localhost` and
     * single-label hosts never fan out; they only match an identical host.
     */
    REGISTRABLE_DOMAIN,

    /** Only the exact normalized host matches. Strictest option for shared-hosting concerns. */
    EXACT_HOST,
}

/** Why a vault entry matched a page URL. */
enum class VaultMatchKind {
    /** The normalized hosts are identical. */
    EXACT_HOST,

    /** Hosts differ, but both share the same registrable domain. */
    REGISTRABLE_DOMAIN,
}

/**
 * A matched entry plus the reason it matched. [toString] inherits [VaultEntry]'s redaction.
 */
data class VaultSiteMatch(
    val entry: VaultEntry,
    val kind: VaultMatchKind,
) {
    override fun toString(): String = "VaultSiteMatch(kind=$kind, entry=$entry)"
}

/**
 * Pure-Kotlin site/URL matching used by the vault UI and autofill bridge.
 *
 * ## Honest limits
 * A full Public Suffix List (including its private/hosting section) is **not bundled** in
 * `:core`. This matcher ships a compact bootstrap table of common multi-part registries plus a
 * curated set of shared-hosting suffixes (for example `github.io`, `pages.dev`,
 * `appspot.com`). Consequences:
 *  - Unlisted multi-part public suffixes (for example obscure regional registries) reduce to
 *    their last two labels, which can make unrelated sites under the same suffix look
 *    same-site.
 *  - Unlisted shared-hosting/private suffixes (for example a small PaaS domain) also reduce to
 *    their last two labels, so `alice.<hosting>.com` and `bob.<hosting>.com` would match under
 *    [VaultMatchPolicy.REGISTRABLE_DOMAIN]. Callers that need stricter isolation can add
 *    suffixes via [extraMultiPartSuffixes] or use [VaultMatchPolicy.EXACT_HOST].
 *
 * Parsing follows browser-like authority rules: credentials are stripped, the port is ignored
 * for matching, backslashes terminate the authority (so `https://evil.com\@example.com/`
 * resolves to `evil.com`), IDN hostnames are converted to ASCII punycode, and only `http` /
 * `https` URLs are accepted as web pages.
 */
class VaultDomainMatcher(
    extraMultiPartSuffixes: Set<String> = emptySet(),
) {

    private val multiPartSuffixes: Set<String> = run {
        val extras = extraMultiPartSuffixes.map { raw ->
            val normalized = raw.trim().trimEnd('.').lowercase(Locale.ROOT)
            require(normalized.isNotEmpty() && normalized.split('.').all { LABEL.matches(it) }) {
                "Invalid multi-part suffix: $raw"
            }
            normalized
        }
        DEFAULT_MULTI_PART_SUFFIXES + extras
    }

    /**
     * Normalized host for a bare host, host:port, or `http(s)://` URL. Returns `null` for
     * anything else (unsupported schemes, malformed labels, invalid IPv4, blank input).
     * Credentials, paths, queries, fragments and ports never appear in the result.
     */
    fun host(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it.isISOControl() }) return null
        val schemeEnd = trimmed.indexOf("://")
        val authorityRaw: String
        if (schemeEnd >= 0) {
            val scheme = trimmed.substring(0, schemeEnd).lowercase(Locale.ROOT)
            if (scheme != "http" && scheme != "https") return null
            authorityRaw = trimmed.substring(schemeEnd + 3)
        } else {
            // Reject explicit non-http schemes such as mailto:, javascript:, ftp:, data:.
            // For bracketed IPv6 literals the colons belong to the address, not a scheme.
            if (!trimmed.startsWith("[")) {
                val slashOrQuery = trimmed.indexOfAny(charArrayOf('/', '\\', '?', '#'))
                val authorityLimit = if (slashOrQuery < 0) trimmed.length else slashOrQuery
                val colon = trimmed.indexOf(':')
                if (colon in 0 until authorityLimit) {
                    val afterColon = trimmed.substring(colon + 1, authorityLimit)
                    val looksLikePort = afterColon.isNotEmpty() && afterColon.all { it.isDigit() }
                    if (!looksLikePort) return null
                }
            }
            authorityRaw = trimmed
        }
        val authorityEnd = authorityRaw.indexOfAny(charArrayOf('/', '\\', '?', '#'))
        var authority = if (authorityEnd < 0) authorityRaw else authorityRaw.substring(0, authorityEnd)
        val at = authority.lastIndexOf('@')
        if (at >= 0) authority = authority.substring(at + 1)
        if (authority.isEmpty()) return null
        return normalizeAuthorityHost(authority)
    }

    /**
     * Registrable domain (eTLD+1 per the bootstrap suffix table) for a site or URL; falls back
     * to the exact normalized host for IP literals, `localhost`, single-label hosts and hosts
     * that are themselves a listed suffix. Returns `null` when [input] is not a valid site.
     */
    fun siteKey(input: String): String? {
        val normalizedHost = host(input) ?: return null
        if (isIpLiteralHost(normalizedHost)) return normalizedHost
        if (normalizedHost == "localhost") return normalizedHost
        val labels = normalizedHost.split('.')
        if (labels.size <= 1) return normalizedHost
        val suffixLabels = suffixLabelCount(labels)
        if (suffixLabels == 0) return labels.takeLast(2).joinToString(".")
        if (labels.size <= suffixLabels) return normalizedHost
        return labels.takeLast(suffixLabels + 1).joinToString(".")
    }

    /** True when [url] is an absolute `http://` or `https://` URL with a valid host. */
    fun isWebUrl(url: String): Boolean {
        val trimmed = url.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        return host(trimmed) != null
    }

    /**
     * Whether an entry saved for [storedSite] may fill [pageUrl] under [policy].
     *
     * [pageUrl] must be an absolute `http(s)://` URL. [storedSite] may be a bare host or an
     * `http(s)://` URL. Scheme (`http` vs `https`) and port are ignored for the match itself;
     * autofill callers should apply their own HTTPS or warning policy.
     */
    fun matches(
        storedSite: String,
        pageUrl: String,
        policy: VaultMatchPolicy = VaultMatchPolicy.REGISTRABLE_DOMAIN,
    ): Boolean = matchKind(storedSite, pageUrl, policy) != null

    /**
     * Classifies the match between [storedSite] and [pageUrl], or returns `null` when they do
     * not match under [policy].
     */
    fun matchKind(
        storedSite: String,
        pageUrl: String,
        policy: VaultMatchPolicy = VaultMatchPolicy.REGISTRABLE_DOMAIN,
    ): VaultMatchKind? {
        if (!isWebUrl(pageUrl)) return null
        val pageHost = host(pageUrl) ?: return null
        val storedHost = host(storedSite) ?: return null
        if (storedHost == pageHost) return VaultMatchKind.EXACT_HOST
        if (policy != VaultMatchPolicy.REGISTRABLE_DOMAIN) return null
        if (isIpLiteralHost(storedHost) || isIpLiteralHost(pageHost)) return null
        val storedKey = siteKey(storedHost) ?: return null
        val pageKey = siteKey(pageHost) ?: return null
        return if (storedKey == pageKey) VaultMatchKind.REGISTRABLE_DOMAIN else null
    }

    /**
     * Matches all [entries] against [pageUrl], ordering exact-host matches before
     * registrable-domain matches, then most recently used, then title (case-insensitive,
     * `Locale.ROOT`), then id for determinism.
     */
    fun matchEntries(
        entries: List<VaultEntry>,
        pageUrl: String,
        policy: VaultMatchPolicy = VaultMatchPolicy.REGISTRABLE_DOMAIN,
    ): List<VaultSiteMatch> {
        if (!isWebUrl(pageUrl)) return emptyList()
        return entries.mapNotNull { entry ->
            matchKind(entry.site, pageUrl, policy)?.let { kind -> VaultSiteMatch(entry, kind) }
        }.sortedWith(
            compareBy<VaultSiteMatch> { it.kind.ordinal }
                .thenByDescending { it.entry.lastUsedAtEpochMillis ?: Long.MIN_VALUE }
                .thenBy { it.entry.title.lowercase(Locale.ROOT) }
                .thenBy { it.entry.id },
        )
    }

    private fun suffixLabelCount(labels: List<String>): Int {
        val max = minOf(3, labels.size)
        for (count in max downTo 2) {
            if (labels.takeLast(count).joinToString(".") in multiPartSuffixes) return count
        }
        return 0
    }

    private fun normalizeAuthorityHost(authority: String): String? {
        if (authority.startsWith("[")) {
            val close = authority.indexOf(']')
            if (close <= 1) return null
            val literal = authority.substring(0, close + 1).lowercase(Locale.ROOT)
            val inner = literal.substring(1, literal.length - 1)
            if (inner.isEmpty() || ':' !in inner || !IPV6_CHARS.matches(inner)) return null
            val suffix = authority.substring(close + 1)
            if (suffix.isNotEmpty()) {
                if (!suffix.startsWith(":")) return null
                if (!validPort(suffix.substring(1))) return null
            }
            return literal
        }
        val colon = authority.indexOf(':')
        val rawHost: String
        if (colon >= 0) {
            if (authority.indexOf(':', colon + 1) >= 0) return null
            rawHost = authority.substring(0, colon)
            if (!validPort(authority.substring(colon + 1))) return null
        } else {
            rawHost = authority
        }
        return normalizeHostname(rawHost)
    }

    private fun validPort(port: String): Boolean =
        port.isNotEmpty() &&
            port.length <= 5 &&
            port.all { it.isDigit() } &&
            port.toInt() in 1..65535

    private fun normalizeHostname(rawHost: String): String? {
        val lower = rawHost.trimEnd('.').lowercase(Locale.ROOT)
        if (lower.isEmpty() || lower.length > 253) return null
        if (lower.all { it.isDigit() || it == '.' }) {
            return lower.takeIf { IPV4.matches(it) }
        }
        val ascii = try {
            IDN.toASCII(lower, IDN.USE_STD3_ASCII_RULES)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (ascii.isEmpty() || ascii.length > 253) return null
        if (ascii.split('.').any { !LABEL.matches(it) }) return null
        return ascii
    }

    private fun isIpLiteralHost(host: String): Boolean =
        host.startsWith("[") || IPV4.matches(host)

    companion object {
        private val LABEL = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
        private val IPV4 = Regex(
            "(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(?:\\.(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}",
        )
        private val IPV6_CHARS = Regex("[0-9a-f:.]+")

        /**
         * Bootstrap multi-part suffix table (two-label registries) mirrored from the browser's
         * `DefaultSiteKeyProvider`, plus a curated subset of shared-hosting/private suffixes.
         * This is NOT the full Public Suffix List; see the class documentation.
         */
        internal val DEFAULT_MULTI_PART_SUFFIXES: Set<String> = setOf(
            // United Kingdom
            "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk", "net.uk", "sch.uk",
            // Ireland
            "co.ie", "org.ie", "gov.ie", "ac.ie",
            // Australia / New Zealand
            "com.au", "net.au", "org.au", "edu.au", "gov.au",
            "co.nz", "net.nz", "org.nz", "govt.nz", "ac.nz",
            // Canada
            "com.ca", "net.ca", "org.ca", "gc.ca", "ac.ca",
            // United States
            "com.us", "net.us", "org.us", "gov.us", "mil.us",
            // India
            "co.in", "net.in", "org.in", "gov.in", "edu.in", "firm.in", "gen.in", "ind.in",
            // Japan / Korea
            "co.jp", "ne.jp", "or.jp", "ac.jp", "go.jp", "ad.jp", "gr.jp",
            "co.kr", "ne.kr", "or.kr", "go.kr", "ac.kr", "re.kr",
            // China / Taiwan / Hong Kong
            "com.cn", "net.cn", "org.cn", "gov.cn", "edu.cn",
            "com.tw", "net.tw", "org.tw", "gov.tw", "edu.tw", "idv.tw",
            "com.hk", "net.hk", "org.hk", "gov.hk", "edu.hk",
            // SE Asia
            "com.sg", "net.sg", "org.sg", "gov.sg", "edu.sg",
            "com.my", "net.my", "org.my", "gov.my", "edu.my",
            "co.th", "or.th", "go.th", "ac.th", "in.th",
            "com.vn", "net.vn", "org.vn", "gov.vn", "edu.vn",
            "com.ph", "net.ph", "org.ph", "gov.ph", "edu.ph",
            "co.id", "or.id", "go.id", "ac.id", "web.id", "sch.id",
            // Latin America
            "com.br", "net.br", "org.br", "gov.br", "edu.br",
            "com.mx", "org.mx", "gob.mx", "edu.mx", "net.mx",
            "com.ar", "net.ar", "org.ar", "gov.ar", "edu.ar",
            "com.co", "net.co", "org.co", "gov.co", "edu.co",
            "com.pe", "net.pe", "org.pe", "gob.pe", "edu.pe",
            "com.cl", "net.cl", "gob.cl", "edu.cl",
            "com.ec", "net.ec", "org.ec", "gob.ec", "edu.ec",
            "com.uy", "net.uy", "org.uy", "gub.uy", "edu.uy",
            "com.bo", "net.bo", "org.bo", "gob.bo", "edu.bo",
            "com.py", "net.py", "org.py", "gov.py", "edu.py",
            "com.ve", "net.ve", "org.ve", "gob.ve", "edu.ve",
            // Europe
            "com.de", "net.de", "org.de", "gov.de", "edu.de",
            "com.fr", "net.fr", "org.fr", "gouv.fr", "edu.fr",
            "com.it", "net.it", "org.it", "gov.it", "edu.it",
            "com.es", "net.es", "org.es", "gob.es", "edu.es",
            "com.pt", "net.pt", "org.pt", "gov.pt", "edu.pt",
            "com.pl", "net.pl", "org.pl", "gov.pl", "edu.pl",
            "com.ru", "net.ru", "org.ru", "gov.ru", "edu.ru",
            "com.gr", "net.gr", "org.gr", "gov.gr", "edu.gr",
            "com.tr", "net.tr", "org.tr", "gov.tr", "edu.tr", "gen.tr", "web.tr",
            "com.ro", "net.ro", "org.ro", "gov.ro", "edu.ro",
            "com.cz", "net.cz", "org.cz", "gov.cz", "edu.cz",
            "com.hu", "net.hu", "org.hu", "gov.hu", "edu.hu",
            "com.sk", "net.sk", "org.sk", "gov.sk", "edu.sk",
            "com.si", "net.si", "org.si", "gov.si", "edu.si",
            "com.hr", "net.hr", "org.hr", "gov.hr", "edu.hr",
            "com.bg", "net.bg", "org.bg", "gov.bg", "edu.bg",
            "com.ua", "net.ua", "org.ua", "gov.ua", "edu.ua", "in.ua",
            "com.by", "net.by", "org.by", "gov.by", "edu.by",
            "com.kz", "net.kz", "org.kz", "gov.kz", "edu.kz",
            "com.ge", "net.ge", "org.ge", "gov.ge", "edu.ge",
            "com.am", "net.am", "org.am", "gov.am", "edu.am",
            "com.az", "net.az", "org.az", "gov.az", "edu.az",
            // Africa / Middle East
            "co.za", "org.za", "net.za", "gov.za", "ac.za",
            "com.eg", "net.eg", "org.eg", "gov.eg", "edu.eg",
            "com.ma", "net.ma", "org.ma", "gov.ma", "ac.ma",
            "com.tn", "net.tn", "org.tn", "gov.tn",
            "com.ng", "net.ng", "org.ng", "gov.ng", "edu.ng",
            "com.gh", "net.gh", "org.gh", "gov.gh", "edu.gh",
            "co.ke", "or.ke", "go.ke", "ac.ke", "ne.ke",
            "co.tz", "or.tz", "go.tz", "ac.tz", "ne.tz",
            "co.ug", "or.ug", "go.ug", "ac.ug", "ne.ug",
            "co.mw", "org.mw", "gov.mw", "ac.mw",
            "co.mz", "org.mz", "gov.mz", "ac.mz",
            "com.ae", "net.ae", "org.ae", "gov.ae", "ac.ae", "sch.ae",
            "com.sa", "net.sa", "org.sa", "gov.sa", "edu.sa",
            "com.qa", "net.qa", "org.qa", "gov.qa", "edu.qa",
            "com.kw", "net.kw", "org.kw", "gov.kw", "edu.kw",
            "com.om", "net.om", "org.om", "gov.om", "edu.om",
            "com.bh", "net.bh", "org.bh", "gov.bh", "edu.bh",
            "com.jo", "net.jo", "org.jo", "gov.jo", "edu.jo",
            "com.lb", "net.lb", "org.lb", "gov.lb", "edu.lb",
            "com.cy", "net.cy", "org.cy", "gov.cy", "ac.cy",
            "com.mt", "net.mt", "org.mt", "gov.mt", "edu.mt",
            "com.il", "org.il", "net.il", "gov.il", "ac.il", "muni.il",
            // Shared-hosting / private suffixes (curated subset, not exhaustive)
            "github.io", "gitlab.io", "pages.dev", "workers.dev",
            "netlify.app", "vercel.app", "herokuapp.com", "appspot.com",
            "blogspot.com", "wordpress.com", "azurewebsites.net", "cloudfront.net",
            "firebaseapp.com", "web.app", "fly.dev", "onrender.com",
            "glitch.me", "surge.sh", "wixsite.com", "squarespace.com",
        )

        /**
         * Shared default matcher; safe to reuse, stateless after construction. Declared after
         * [DEFAULT_MULTI_PART_SUFFIXES] so companion initialization order never passes a null set
         * to the constructor.
         */
        val Default = VaultDomainMatcher()
    }
}
