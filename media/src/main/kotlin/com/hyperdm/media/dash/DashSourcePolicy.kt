package com.hyperdm.media.dash

import java.net.URI

/**
 * Decides which resources an MPD may reference. The policy is supplied by the page/transfer
 * context: the browser's authorized session covers the origins the page and its players
 * legitimately talk to (typically the document origin plus allowed embed/CDN origins). Any
 * reference outside the allowed origins (or with a non-HTTP(S) scheme) is unauthorized.
 * Semantics mirror the HLS source policy (Assignment 12) so downstream callers can treat both
 * manifest families uniformly.
 */
interface DashSourcePolicy {

    /** True when [url] may be fetched as part of the authorized MPD. */
    fun isAuthorized(url: String): Boolean

    companion object {
        /**
         * A policy allowing exactly the given origins. Each entry is an origin in the form
         * `scheme://host[:port]`; the effective port defaults for http (80) and https (443),
         * hosts are case-insensitive.
         */
        fun allowing(origins: Collection<String>): DashSourcePolicy = AllowOriginDashPolicy(origins)

        /** A policy allowing only the origin of the MPD URL itself. */
        fun sameOriginAs(mpdUrl: String): DashSourcePolicy = AllowOriginDashPolicy(listOf(mpdUrl))

        /**
         * A policy allowing any valid HTTP(S) origin referenced by an authorized MPD
         * (e.g., CDN base URLs on a separate host). Non-HTTP(S) schemes remain rejected.
         */
        fun anyHttp(): DashSourcePolicy = object : DashSourcePolicy {
            override fun isAuthorized(url: String): Boolean = DashOrigin.parse(url) != null
        }
    }
}

/** An origin normalized for comparison: lowercase scheme/host with an effective port. */
class DashOrigin private constructor(
    private val scheme: String,
    private val host: String,
    private val port: Int,
) {
    override fun equals(other: Any?): Boolean =
        other is DashOrigin && other.scheme == scheme && other.host == host && other.port == port

    override fun hashCode(): Int = 31 * (31 * scheme.hashCode() + host.hashCode()) + port

    companion object {
        fun parse(url: String): DashOrigin? {
            val uri = runCatching { URI(url) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            val host = uri.host?.lowercase() ?: return null
            val port = when (val p = uri.port) {
                -1 -> if (scheme == "https") 443 else 80
                else -> p
            }
            return DashOrigin(scheme, host, port)
        }
    }
}

/** [DashSourcePolicy] backed by an allow-list of origins. */
class AllowOriginDashPolicy(allowedOrigins: Collection<String>) : DashSourcePolicy {

    private val allowed: Set<DashOrigin> = allowedOrigins.mapNotNull { DashOrigin.parse(it) }.toSet()

    override fun isAuthorized(url: String): Boolean {
        val origin = DashOrigin.parse(url) ?: return false
        return origin in allowed
    }
}
