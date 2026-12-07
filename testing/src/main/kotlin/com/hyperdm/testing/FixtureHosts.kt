package com.hyperdm.testing

/**
 * Fixture authorities served by [FixtureServer] on one shared loopback port.
 *
 * Registrable domains (synthetic, resolved only via GeckoView's loopback DNS
 * configuration):
 *  - `player.media.test`   — main player page (registrable domain `media.test`).
 *  - `cdn.media.test`      — same-site, different host (also `media.test`).
 *  - `jump.redirect.test`  — redirector / trap / popup targets (`redirect.test`).
 *  - `files.delivery.test` — delivery hosts, landing page, media-looking destinations (`delivery.test`).
 *
 * All four share one port so site classification is exercised purely by the Host
 * header, not by the listener.
 */
object FixtureHosts {
    const val PLAYER_HOST = "player.media.test"
    const val CDN_HOST = "cdn.media.test"
    const val JUMP_HOST = "jump.redirect.test"
    const val DELIVERY_HOST = "files.delivery.test"

    /**
     * The full set used for the GeckoView `network.dns.localDomains` preflight.
     * See [GeckoDebugConfig.localDomainsYaml].
     */
    val ALL_HOSTS: List<String> = listOf(
        PLAYER_HOST,
        CDN_HOST,
        JUMP_HOST,
        DELIVERY_HOST,
    )
}
