package com.hyperdm.media.filter

/**
 * SYNTHETIC ruleset mirroring the paired loopback fixtures (`:testing` asset inventory),
 * not a real filter list and not EasyList/EasyPrivacy content. It exists so the guard's
 * JVM tests and the default no-op profile have deterministic rules that never touch real
 * URLs, credentials, or signed links.
 *
 * Fixture mapping (hosts from `FixtureHosts`):
 *  - `jump.redirect.test/ad-landing.html` — the explicitly ad-listed destination used by
 *    the popup-denied fallback test (both dispositions);
 *  - `jump.redirect.test/trap.html` — the same-tab redirect attempt and trap destinations;
 *  - `cdn.media.test/ads/fill.js` — the ad-dependency subresource of the ad-dependency
 *    player. It is a SUBRESOURCE rule only, so it can never block navigation; the player
 *    media (manifest, segments, clips) is deliberately absent from this set.
 *
 * Deliberately NOT listed: `jump.redirect.test/popup-target.html` (the unmatched popup
 * target), the sign-in destination on `player.media.test` (its `signin/…` paths),
 * every media endpoint, the delivery host, and the player pages — these are the
 * false-positive guards.
 */
object SyntheticFilterRules {

    val TEXT: String = """
        ! Synthetic HyperDM fixture rules — NOT a real filter list. Tests only.
        !
        ! Player with independent media: explicit ad-listed navigation destinations.
        popup||jump.redirect.test^/ad-landing.html
        document||jump.redirect.test^/ad-landing.html
        popup||jump.redirect.test^/trap.html
        document||jump.redirect.test^/trap.html
        !
        ! Wildcard example: ad content under the jump host's /ads/ directory.
        popup||jump.redirect.test^/ads/*
        document||jump.redirect.test^/ads/*
        !
        ! Player with ad dependency: the owned ad resource is a subresource only.
        ||cdn.media.test^/ads/fill.js
    """.trimIndent()

    val rules: List<FilterRule> by lazy { FilterRuleParser.parse(TEXT) }
}
