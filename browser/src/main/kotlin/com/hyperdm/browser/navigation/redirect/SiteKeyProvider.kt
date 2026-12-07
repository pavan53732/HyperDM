package com.hyperdm.browser.navigation.redirect

/**
 * Produces the site key for a URL, used for same-site / cross-site classification.
 *
 * The architecture specifies the registrable domain from a pinned Public Suffix List snapshot
 * (including its private section) as the site key, with the exact normalized host for IP
 * literals, `localhost`, and hosts without a registrable domain. The provider interface is the
 * seam for that pinned snapshot; [DefaultSiteKeyProvider] is a compact bootstrap implementation
 * that must be replaced or extended when the pinned PSL snapshot is introduced.
 */
fun interface SiteKeyProvider {

    /** Returns the site key for [url]. Equal keys mean same-site. */
    fun siteKey(url: String): String
}

/**
 * Bootstrap site-key provider with a small built-in multi-part suffix table.
 *
 * This is a temporary stand-in for the pinned Public Suffix List snapshot; it covers common
 * second-level registries but is not exhaustive. Do not treat it as the final PSL source.
 * Hosts without a registrable domain (IP literals, `localhost`) use the exact normalized host.
 */
object DefaultSiteKeyProvider : SiteKeyProvider {

    private val MULTI_PART_SUFFIXES = setOf(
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
    )

    override fun siteKey(url: String): String {
        val host = hostOf(url) ?: return url.trim().lowercase()
        if (host == "localhost" || isIpLiteral(host)) return host
        val labels = host.split('.')
        if (labels.size <= 1) return host
        val tail = labels.takeLast(2).joinToString(".")
        return if (tail in MULTI_PART_SUFFIXES && labels.size > 2) {
            labels.takeLast(3).joinToString(".")
        } else {
            tail
        }
    }

    private fun hostOf(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        val schemeEnd = trimmed.indexOf("://")
        val authorityStart = if (schemeEnd >= 0) schemeEnd + 3 else 0
        if (authorityStart >= trimmed.length) return null
        val authorityEnd = trimmed.indexOfAny(charArrayOf('/', '?', '#'), authorityStart)
            .let { if (it < 0) trimmed.length else it }
        if (authorityEnd <= authorityStart) return null
        var authority = trimmed.substring(authorityStart, authorityEnd)
        val at = authority.lastIndexOf('@')
        if (at >= 0) authority = authority.substring(at + 1)
        if (authority.startsWith("[")) {
            val close = authority.indexOf(']')
            if (close > 0) return authority.substring(0, close + 1).lowercase()
            return null
        }
        val colon = authority.indexOf(':')
        val host = if (colon >= 0) authority.substring(0, colon) else authority
        return host.lowercase().ifEmpty { null }
    }

    private fun isIpLiteral(host: String): Boolean {
        if (host.all { it.isDigit() || it == '.' }) {
            return host.count { it == '.' } == 3
        }
        return host.contains(':'); // bracketed IPv6 literal
    }
}
