package com.hyperdm.downloads

import java.net.URI

/**
 * Extracts http(s) links from pasted text for the multi-link / batch import of the download
 * editor (2.9.3). Pure and JVM-testable; the raw text and links are never logged.
 */
object LinkBatchParser {

    /**
     * Every distinct http(s) link in [text], in the order they appear. Links may be separated by
     * whitespace, newlines, commas, quotes or angle brackets; trailing punctuation that is not
     * part of the link is dropped. Links with a missing host are discarded.
     */
    fun parse(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val found = LinkedHashSet<String>()
        for (raw in text.trim().split(WHITESPACE)) {
            val candidate = clean(raw)
            if (isValidLink(candidate)) found += candidate
        }
        return found.toList()
    }

    /** True when [value] is an http(s) link with a host. */
    fun isValidLink(value: String): Boolean {
        val uri = runCatching { URI(value) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase()
        return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
    }

    /** Removes wrapping quotes/brackets and trailing sentence punctuation, then a fragment. */
    fun clean(token: String): String {
        var value = token.trim().trim('<', '>', '"', '\'', '(', '[')
        while (value.isNotEmpty() && value.last() in TRAILING) {
            value = value.dropLast(1)
        }
        // A fragment is never sent to a server and is not part of the download link.
        val hash = value.indexOf('#')
        return if (hash >= 0) value.substring(0, hash) else value
    }

    private val WHITESPACE = Regex("\\s+")
    private val TRAILING = setOf(')', ']', ',', ';', '.', '"', '\'', '>')
}
