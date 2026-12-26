package com.hyperdm.media.hls

import java.net.URI

/**
 * Decides which resources a playlist may reference. The policy is supplied by the page/transfer
 * context: the browser's authorized session covers the origins the page and its players
 * legitimately talk to (typically the document origin plus allowed embed/CDN origins). Any
 * reference outside the allowed origins (or with a non-HTTP(S) scheme) is unauthorized.
 */
interface HlsSourcePolicy {

    /** True when [url] may be fetched as part of the authorized playlist. */
    fun isAuthorized(url: String): Boolean

    companion object {
        /**
         * A policy allowing exactly the given origins. Each entry is an origin in the form
         * `scheme://host[:port]`; the effective port defaults for http (80) and https (443),
         * hosts are case-insensitive.
         */
        fun allowing(origins: Collection<String>): HlsSourcePolicy = AllowOriginSourcePolicy(origins)

        /** A policy allowing only the origin of the playlist URL itself. */
        fun sameOriginAs(playlistUrl: String): HlsSourcePolicy = AllowOriginSourcePolicy(listOf(playlistUrl))

        /**
         * A policy allowing any valid HTTP(S) origin referenced by an authorized playlist
         * (e.g., master playlist pointing to variants or segments on a separate CDN host).
         * Non-HTTP(S) schemes remain rejected. Cross-origin credential stripping is enforced
         * downstream by `:core` HttpClient.
         */
        fun anyHttp(): HlsSourcePolicy = object : HlsSourcePolicy {
            override fun isAuthorized(url: String): Boolean = Origin.parse(url) != null
        }
    }
}

/** An origin normalized for comparison: lowercase scheme/host with an effective port. */
class Origin private constructor(
    private val scheme: String,
    private val host: String,
    private val port: Int,
) {
    override fun equals(other: Any?): Boolean =
        other is Origin && other.scheme == scheme && other.host == host && other.port == port

    override fun hashCode(): Int = 31 * (31 * scheme.hashCode() + host.hashCode()) + port

    companion object {
        fun parse(url: String): Origin? {
            val uri = runCatching { URI(url) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            val host = uri.host?.lowercase() ?: return null
            val port = when (val p = uri.port) {
                -1 -> if (scheme == "https") 443 else 80
                else -> p
            }
            return Origin(scheme, host, port)
        }
    }
}

/** [HlsSourcePolicy] backed by an allow-list of origins. */
class AllowOriginSourcePolicy(allowedOrigins: Collection<String>) : HlsSourcePolicy {

    private val allowed: Set<Origin> = allowedOrigins.mapNotNull { Origin.parse(it) }.toSet()

    override fun isAuthorized(url: String): Boolean {
        val origin = Origin.parse(url) ?: return false
        return origin in allowed
    }
}
