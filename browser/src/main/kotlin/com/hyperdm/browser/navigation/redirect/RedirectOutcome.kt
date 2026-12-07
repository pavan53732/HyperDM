package com.hyperdm.browser.navigation.redirect

/**
 * The policy's decision for a navigation hop or external-launch request.
 */
sealed class RedirectOutcome {

    /** The navigation or launch may proceed. */
    data object Allow : RedirectOutcome()

    /**
     * The hop or launch must not be committed.
     *
     * [reason] explains which guard fired; [url] is the blocked destination as requested, for
     * the protection panel (which renders only a redacted host label).
     */
    data class Block(val reason: BlockReason, val url: String) : RedirectOutcome()

    /**
     * Non-ad HTTP(S) cross-site same-tab hand-off from a page script under a trusted
     * activation: offer a one-time approval for this exact destination. The current tab keeps
     * focus and nothing is committed until the user approves.
     */
    data class OfferApproval(val destination: String) : RedirectOutcome()

    /**
     * The same hand-off was already offered for this document, activation, and destination and
     * is still pending. The UI must not show a second chip (coalescing).
     */
    data object ApprovalPending : RedirectOutcome()

    /**
     * A user-initiated external-app handoff: an explicit browser confirmation is required
     * before launching. This is not a one-time tab approval and cannot be pre-approved.
     */
    data class RequireConfirmation(val destination: String) : RedirectOutcome()
}

/** Why a navigation hop or external launch was blocked. */
enum class BlockReason {

    /** The destination matches an explicit navigation ad rule (top-level document or popup rule). */
    AD_RULE,

    /** The destination uses a non-HTTP(S) scheme that is not a recognized app-launch scheme. */
    NON_HTTP_SCHEME,

    /** The destination is an external-app launch (intent or recognized app scheme). */
    EXTERNAL_APP,

    /** The destination was already denied earlier for the same initiating activation. */
    DESTINATION_DENIED,

    /** Script-initiated cross-site fallback to a popup destination denied for the same document and activation. */
    POPUP_FALLBACK,

    /** Initial page-initiated cross-site navigation with no trusted activation and no approval. */
    UNTRUSTED_CROSS_SITE,
}
