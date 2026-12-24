package com.hyperdm.browser.search

import java.net.URI

sealed interface ResolvedAddress {
    /** A navigable HTTP(S) URL, kept in full for navigation. */
    data class Url(val url: String) : ResolvedAddress

    /** A search query routed to [engineId] with the ready-to-open [url]. */
    data class Search(
        val query: String,
        val engineId: String,
        val url: String,
    ) : ResolvedAddress
}

/**
 * Turns address-bar text into either a navigable HTTP(S) URL or a search URL for the selected
 * engine. Shared by the browser toolbar and the start page so both interpret input identically.
 */
class AddressInputResolver {
    fun resolve(input: String, engineId: String): ResolvedAddress? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null

        if (startsWithHttpScheme(trimmed)) {
            val url = explicitHttpUrl(trimmed)
            return if (url != null) ResolvedAddress.Url(url) else search(trimmed, engineId)
        }

        if (trimmed.any { it.isWhitespace() }) return search(trimmed, engineId)

        if (looksLikeHostOrUrl(trimmed)) {
            val url = explicitHttpUrl("https://$trimmed")
            if (url != null) return ResolvedAddress.Url(url)
        }

        return search(trimmed, engineId)
    }

    private fun search(trimmed: String, engineId: String): ResolvedAddress.Search {
        val engine = SearchEngineCatalog.find(engineId)
        return ResolvedAddress.Search(
            query = trimmed,
            engineId = engine.id,
            url = SearchEngineCatalog.searchUrl(engine, trimmed),
        )
    }

    private fun startsWithHttpScheme(value: String): Boolean =
        value.startsWith("http://", ignoreCase = true) ||
            value.startsWith("https://", ignoreCase = true)

    private fun explicitHttpUrl(raw: String): String? {
        val candidate = raw.replace(" ", "%20")
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        val authority = uri.rawAuthority.orEmpty()
        if (authority.isBlank()) return null
        val hostPart = authority.substringAfterLast('@')
        if (hostPart.isBlank() || hostPart.startsWith(":")) return null
        return candidate
    }

    private fun looksLikeHostOrUrl(token: String): Boolean {
        if (token.startsWith("/") || token.startsWith(".") || token.startsWith("?")) return false
        if (token.contains('\\')) return false

        val authorityEnd = token.indexOfFirst { it == '/' || it == '?' || it == '#' }
            .let { if (it < 0) token.length else it }
        val authority = token.substring(0, authorityEnd)
        if (authority.isEmpty()) return false
        if (authority.contains('@')) return false

        if (authority.startsWith("[")) {
            val close = authority.indexOf(']')
            if (close <= 1) return false
            if (!isIpv6Literal(authority.substring(1, close))) return false
            val tail = authority.substring(close + 1)
            if (tail.isEmpty()) return true
            if (!tail.startsWith(":")) return false
            return isValidPort(tail.substring(1))
        }

        val colon = authority.indexOf(':')
        val host: String
        if (colon >= 0) {
            if (authority.indexOf(':', colon + 1) >= 0) return false
            host = authority.substring(0, colon)
            if (!isValidPort(authority.substring(colon + 1))) return false
        } else {
            host = authority
        }
        return isHostnameOrIpv4(host)
    }

    private fun isValidPort(port: String): Boolean {
        if (port.isEmpty() || port.length > 5 || port.any { !it.isDigit() }) return false
        val parsed = port.toIntOrNull() ?: return false
        return parsed in 1..65535
    }

    private fun isIpv6Literal(inner: String): Boolean {
        if (!inner.contains(':')) return false
        return inner.all { ch ->
            ch.isDigit() || ch in 'a'..'f' || ch in 'A'..'F' || ch == ':' || ch == '.'
        }
    }

    private fun isHostnameOrIpv4(host: String): Boolean {
        if (host.equals("localhost", ignoreCase = true)) return true
        if (looksLikeIpv4(host)) return true
        val labels = host.split('.')
        if (labels.size < 2) return false
        if (labels.any { it.isEmpty() || it.length > 63 || it.startsWith('-') || it.endsWith('-') }) {
            return false
        }
        if (labels.any { label -> label.any { !(it.isLetterOrDigit() || it == '-') } }) return false
        val tld = labels.last()
        return tld.length >= 2 && tld.any { it.isLetter() }
    }

    private fun looksLikeIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all { it.isDigit() } &&
                (part.toIntOrNull() ?: -1) in 0..255
        }
    }
}
