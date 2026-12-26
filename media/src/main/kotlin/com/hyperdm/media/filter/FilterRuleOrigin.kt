package com.hyperdm.media.filter

/**
 * Where the ruleset returned by a [FilterRuleSource] actually came from.
 *
 * Surfaced so callers and settings screens can describe the active guard honestly instead of
 * assuming remote rules were loaded. A failed fetch reports [BUNDLED_SYNTHETIC], never
 * [REMOTE]; an unset or blank endpoint also reports [BUNDLED_SYNTHETIC] because nothing was
 * fetched at all.
 *
 * Never carries the URL, a host, or any reason string that could leak a signed endpoint.
 */
enum class FilterRuleOrigin {
    /** Rules parsed from a live fetch of a configured remote list. */
    REMOTE,

    /** The bundled synthetic fixture ruleset: the offline default and the failure fallback. */
    BUNDLED_SYNTHETIC,
}

/**
 * Precise state of the last [FilterRuleSource.load], including the failure modes that
 * [FilterRuleOrigin] deliberately collapses.
 *
 * The origin says what the rules *are*; this says *why*. Both derive from one field so they
 * can never disagree, and no variant carries a URL or host.
 */
internal enum class FilterRuleStatus {
    /** No endpoint is configured: no request attempted, cache not read. */
    NOT_CONFIGURED,

    /** A configured list was fetched, or served from a still-valid cache. */
    REMOTE,

    /** A configured list could not be fetched: connection, HTTP, or parse failure. */
    FETCH_FAILED,

    /** A configured list was fetched but contained no usable rules. */
    EMPTY_LIST,
    ;

    fun toOrigin(): FilterRuleOrigin = when (this) {
        REMOTE -> FilterRuleOrigin.REMOTE
        NOT_CONFIGURED, FETCH_FAILED, EMPTY_LIST -> FilterRuleOrigin.BUNDLED_SYNTHETIC
    }
}
