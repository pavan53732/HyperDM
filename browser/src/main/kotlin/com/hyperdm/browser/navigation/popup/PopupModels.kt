package com.hyperdm.browser.navigation.popup

import java.util.UUID

/**
 * Where a page-requested navigation wants to land: a fresh tab or the current tab.
 *
 * A popup/new-session request is [NEW_TAB]; the script fallback that re-targets the
 * same destination at the current tab is [SAME_TAB].
 */
enum class RequestDisposition {
    NEW_TAB,
    SAME_TAB,
}

/**
 * How a [UserActivation] was produced.
 *
 * Tap, keyboard, and accessibility are trusted activations; [NONE] means the request
 * arrived without any trusted input (script-initiated or delayed).
 */
enum class ActivationKind {
    TAP,
    KEYBOARD,
    ACCESSIBILITY,
    NONE,
}

/**
 * What the trusted activation targeted, as classified by the browser's DOM/gesture
 * observation layer. Only visible elements are ever reported; classification of
 * sign-in controls and player controls lives in that layer.
 */
sealed interface ActivationTarget {

    /** A visible link whose href is [href]. */
    data class Link(val href: String, val visible: Boolean = true) : ActivationTarget

    /** A recognized sign-in control (form or link classified as sign-in). */
    data object SignInControl : ActivationTarget

    /** The player's Play control (or an element inside the embedded player). */
    data object PlayControl : ActivationTarget

    /** Any other trusted target (toolbar button, Share control, pop-out control, ...). */
    data object Other : ActivationTarget

    /** No target; used when there was no trusted activation. */
    data object None : ActivationTarget
}

/** Identity of one trusted gesture; used to coalesce requests from the same activation. */
@JvmInline
value class ActivationId(val value: String) {
    companion object {
        fun random(): ActivationId = ActivationId(UUID.randomUUID().toString())
    }
}

/**
 * The trusted-activation signal for a request.
 *
 * A trusted activation is a real user gesture (tap/keyboard/accessibility) observed by
 * the browser. Trusted activations always carry an [activationId] minted by the gesture
 * source, so the policy can coalesce repeats from the same activation. Requests without
 * trusted input ([kind] == [ActivationKind.NONE]) are never authorized by this model.
 */
data class UserActivation(
    val kind: ActivationKind = ActivationKind.NONE,
    val target: ActivationTarget = ActivationTarget.None,
    val activationId: ActivationId? = null,
) {
    init {
        if (kind != ActivationKind.NONE) {
            require(activationId != null) { "A trusted activation requires an activation id" }
        }
    }

    val isTrusted: Boolean get() = kind != ActivationKind.NONE
}

/** A page-requested new tab or same-tab fallback submitted to [PopupPolicy]. */
data class PopupRequest(
    val destination: String,
    val disposition: RequestDisposition = RequestDisposition.NEW_TAB,
    val tabId: String,
    val documentId: String,
    /**
     * Registrable site key of the page that requested the popup, when known.
     *
     * Consulted only for saved popup exceptions ([PopupPolicy]); it is never rendered or
     * logged. Null means the source site could not be resolved, so no exception can match.
     */
    val sourceSite: String? = null,
)

/** The decisions a [PopupPolicy] can produce. */
enum class PopupDecision {
    /** Trusted activation of a visible link matching the destination (or a saved exception). */
    ALLOW_NEW_TAB,

    /** Recognized user-initiated sign-in flow: open the sign-in destination directly. */
    ALLOW_SIGNIN,

    /**
     * Silently blocked: ad-rule match, no trusted input, or a trusted Play tap.
     * Recorded for the protection panel. A deliberately activated visible ad-listed
     * link additionally exposes a quiet notice via [PopupPolicy.pendingAdNotice].
     */
    SILENT_BLOCK,

    /** Blocked after trusted input; show the one-time "Open anyway?" chip. */
    BLOCK_SHOW_APPROVAL,
}
