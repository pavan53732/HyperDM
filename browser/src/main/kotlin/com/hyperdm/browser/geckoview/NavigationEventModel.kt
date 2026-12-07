package com.hyperdm.browser.geckoview

/**
 * Engine-neutral navigation event model shared by the GeckoView adapter and the
 * navigation policy workers (Assignments 6/7).
 *
 * These types carry no GeckoView dependency so the routing logic stays JVM-testable.
 */

/** Target window of a load request, mirroring GeckoView's `TARGET_WINDOW_*` values. */
enum class NavigationTarget {
    /** No target information; treated as the current tab. */
    NONE,

    /** The current tab/window. */
    CURRENT,

    /** A new tab/window (popup). */
    NEW,
}

/**
 * A translated load request the policy layer decides on.
 */
data class NavigationRequest(
    /** The URI to be loaded. */
    val url: String,

    /** Window the request targets. */
    val target: NavigationTarget = NavigationTarget.CURRENT,

    /** True when there was an active user gesture when the load was requested. */
    val hasUserGesture: Boolean = false,

    /** True when the request was triggered by an HTTP redirect. */
    val isRedirect: Boolean = false,

    /** True when initiated by a direct navigation from the application (e.g. back/forward). */
    val isDirectNavigation: Boolean = false,

    /** True for subframe (iframe) requests; top-level requests are false. */
    val isSubframe: Boolean = false,

    /** URI of the origin page that triggered the request; null for initial loads. */
    val triggerUri: String? = null,
)

/** Policy outcome for a load request. */
enum class NavigationAction {
    ALLOW,
    DENY,
}

/**
 * A translated new-session (popup) request.
 */
data class NewSessionRequest(
    /** The URI the popup requested (informational; do not load it here). */
    val url: String,

    /** URI of the origin page that triggered the request; null when unknown. */
    val triggerUri: String? = null,

    /**
     * GeckoView does not expose the gesture on `onNewSession` itself; the policy layer
     * can correlate this with the preceding [NavigationRequest] whose target was
     * [NavigationTarget.NEW] (that request does carry [NavigationRequest.hasUserGesture]).
     */
    val hasUserGesture: Boolean = false,
)

/** Policy outcome for a new-session request. */
enum class NewSessionAction {
    ALLOW,
    DENY,
}

/**
 * A translated external response: content Gecko cannot handle (e.g. a download),
 * or a response that explicitly requests opening another Android application.
 */
data class ExternalResponseRequest(
    /** The response URI. */
    val url: String,

    /** HTTP status code of the response, when available. */
    val statusCode: Int? = null,

    /** Content-Type header of the response, when available. */
    val contentType: String? = null,

    /** True when the response requests to be opened in another Android application. */
    val requestExternalApp: Boolean = false,
)
