package com.hyperdm.browser.search

/**
 * Renders a page URL the way 1DM shows it in the address bar: without the `http`/`https`
 * scheme, without a leading `www.`, and without credentials or a bare root slash.
 *
 * Non-HTTP(S) values pass through unchanged except `about:blank`, which has no visible
 * address. The formatted value is display-only; navigation always uses the full URL.
 */
object UrlDisplayFormatter {
    fun format(rawUrl: String?): String {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.equals("about:blank", ignoreCase = true)) return ""
        val schemeEnd = trimmed.indexOf("://")
        if (schemeEnd <= 0) return trimmed
        val scheme = trimmed.substring(0, schemeEnd).lowercase()
        if (scheme != "http" && scheme != "https") return trimmed

        val rest = trimmed.substring(schemeEnd + 3)
        if (rest.isEmpty()) return ""
        val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
            .let { if (it < 0) rest.length else it }
        val authority = rest.substring(0, authorityEnd)
        var tail = rest.substring(authorityEnd)
        if (tail == "/") tail = ""

        val hostPort = authority.substringAfterLast('@')
        return stripWww(hostPort) + tail
    }

    private fun stripWww(hostPort: String): String {
        if (hostPort.startsWith("[")) {
            val close = hostPort.indexOf(']')
            if (close > 0) {
                val host = hostPort.substring(0, close + 1).lowercase()
                return host + hostPort.substring(close + 1)
            }
        }
        val colon = hostPort.lastIndexOf(':')
        val host = if (colon >= 0) hostPort.substring(0, colon) else hostPort
        val port = if (colon >= 0) hostPort.substring(colon) else ""
        return host.lowercase().removePrefix("www.") + port
    }
}
