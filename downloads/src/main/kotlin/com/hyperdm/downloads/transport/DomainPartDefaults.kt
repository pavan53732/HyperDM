package com.hyperdm.downloads.transport

import java.net.IDN
import java.util.Locale

/**
 * Immutable mapping from a server domain to the default parts for new direct downloads.
 * Per-download options and active transfers are deliberately not changed by this policy.
 */
class DomainPartDefaults(
    defaultParts: Int = DEFAULT_PARTS,
    overrides: Map<String, Int> = emptyMap(),
) {
    val defaultParts: Int = defaultParts.also(::requireValidParts)
    val overrides: Map<String, Int> = overrides.toMap().also { saved ->
        require(saved.size <= MAX_SAVED_DOMAINS) { "Too many saved domain defaults." }
        saved.forEach { (domain, parts) ->
            require(parseDomain(domain) == domain) { INVALID_DOMAIN_MESSAGE }
            requireValidParts(parts)
        }
    }

    /** With no matching domain, returns the bounded global default. No network access occurs. */
    fun partsFor(domain: String?): Int = domain?.let { normalizeDomain(it) }?.let { host ->
        overrides[host]
    } ?: defaultParts

    fun withDomain(domain: String, parts: Int): DomainPartDefaults {
        val validDomain = requireNotNull(parseDomain(domain)) { INVALID_DOMAIN_MESSAGE }
        requireValidParts(parts)
        return DomainPartDefaults(defaultParts, overrides + (validDomain to parts))
    }

    fun withDefault(parts: Int): DomainPartDefaults {
        requireValidParts(parts)
        return DomainPartDefaults(parts, overrides)
    }

    fun withoutDomain(domain: String): DomainPartDefaults {
        val key = normalizeDomain(domain) ?: return this
        return DomainPartDefaults(defaultParts, overrides - key)
    }

    companion object {
        const val MIN_PARTS = 1
        const val MAX_PARTS = 32
        const val DEFAULT_PARTS = 1
        const val MAX_SAVED_DOMAINS = 256
        private const val INVALID_DOMAIN_MESSAGE = "Enter a valid domain name."

        fun requireValidParts(parts: Int) {
            require(parts in MIN_PARTS..MAX_PARTS) {
                "Number of parts must be between $MIN_PARTS and $MAX_PARTS."
            }
        }

        /** Accepts a host only: not a URL, network address, port, path or credential string. */
        fun parseDomain(input: String): String? {
            val candidate = input.trim().trimEnd('.').lowercase(Locale.ROOT)
            if (candidate.isEmpty() || candidate.length > 253 || candidate.any(Char::isWhitespace)) {
                return null
            }
            if (candidate.any { it == '/' || it == '\\' || it == '@' || it == ':' || it == '?' || it == '#' }) {
                return null
            }
            val ascii = try {
                IDN.toASCII(candidate, IDN.USE_STD3_ASCII_RULES)
            } catch (_: IllegalArgumentException) {
                return null
            }
            val label = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
            return ascii.takeIf { value ->
                value.length <= 253 && value.split('.').all { label.matches(it) }
            }
        }

        private fun normalizeDomain(domain: String): String? = parseDomain(domain)
    }
}
