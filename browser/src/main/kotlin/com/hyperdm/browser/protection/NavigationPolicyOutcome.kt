package com.hyperdm.browser.protection

/**
 * Minimal public outcome contract consumed from the navigation policy
 * (Assignments 6/7).
 *
 * NOTE: The full navigation-policy interfaces from Assignments 6/7 are not yet
 * present in the repository. This sealed type is the dependency boundary the
 * protection layer relies on; the navigation-policy implementer maps its decision
 * onto [Blocked] (or ignores outcomes it allows). The protection layer never
 * inspects the engine or the policy internals directly.
 */
sealed interface NavigationPolicyOutcome {

    /** A request was blocked by the navigation/ad policy. */
    data class Blocked(
        val reason: BlockReason,
        /** Redacted destination host for the panel/chip. */
        val destinationHost: String,
        /** Full destination URL; in-memory only, never persisted or logged. */
        val destinationUrl: String? = null,
        /**
         * Id of the initiating trusted activation, when known. Requests sharing an
         * activation id coalesce into one approval.
         */
        val activationId: String? = null,
        val disposition: ApprovalDisposition? = null,
        /** True when the block follows a trusted activation (tap/keyboard/a11y). */
        val trustedActivation: Boolean = false,
        /** True when the blocked request came from a visible link the user deliberately activated. */
        val visibleDeliberateLink: Boolean = false,
    ) : NavigationPolicyOutcome

    data object Allowed : NavigationPolicyOutcome
}
