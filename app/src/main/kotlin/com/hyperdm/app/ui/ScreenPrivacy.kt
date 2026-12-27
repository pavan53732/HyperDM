package com.hyperdm.app.ui

import com.hyperdm.app.features.vault.AutofillPromptState

/**
 * Port over the activity window's secure flag (W13-10 P1 privacy).
 *
 * The production adapter maps [setSecure] to
 * `WindowManager.LayoutParams.FLAG_SECURE` (`window.addFlags` / `window.clearFlags`), so the
 * content never lands in screenshots, screen recordings or the recents thumbnail while secure.
 * Tests use a recording fake instead of a real window.
 */
fun interface SecureWindowPort {
    fun setSecure(secure: Boolean)
}

/**
 * Lifecycle-scoped screenshot / recents protection for HyperDM.
 *
 * W13-10 found no `FLAG_SECURE` anywhere in the app, leaving the vault screens and the autofill
 * save/update prompt visible to screenshots and the recents thumbnail. Shielding every browser and
 * download screen permanently would be unnecessary, so the flag is driven by state instead:
 *
 *  - the vault destination ([vaultRouteActive]) is showing, locked or unlocked;
 *  - a vault session is currently unlocked ([vaultUnlocked]) while browsing;
 *  - the autofill prompt sheet is on screen ([autofillPromptVisible]).
 *
 * The controller only calls the port when the wanted state changes, so a recomposition storm does
 * not add or clear window flags repeatedly. Once the user leaves the vault, dismisses the prompt
 * or the vault locks again (lock button, auto-lock after backgrounding, process restart), the
 * next [onState] clears the flag. [clear] releases it when the host activity is destroyed.
 *
 * Pure Kotlin: no Android type is touched, the whole policy is unit-testable on a bare JVM.
 */
class ScreenPrivacyController(private val port: SecureWindowPort) {

    /** Last value handed to the port; `false` until the first secure state is requested. */
    var isSecure: Boolean = false
        private set

    /**
     * Feeds the current lifecycle inputs and applies the resulting flag state.
     * Idempotent: the port is called only when the wanted state differs from [isSecure].
     * Returns the applied state.
     */
    fun onState(
        vaultRouteActive: Boolean,
        vaultUnlocked: Boolean,
        autofillPromptVisible: Boolean,
    ): Boolean {
        val want = shouldSecure(vaultRouteActive, vaultUnlocked, autofillPromptVisible)
        if (want != isSecure) {
            isSecure = want
            port.setSecure(want)
        }
        return isSecure
    }

    /** Clears the flag (if set) when the host goes away. Safe to call repeatedly. */
    fun clear() {
        if (isSecure) {
            isSecure = false
            port.setSecure(false)
        }
    }

    companion object {
        /** Pure policy behind [onState]: secure whenever any sensitive surface is showing. */
        fun shouldSecure(
            vaultRouteActive: Boolean,
            vaultUnlocked: Boolean,
            autofillPromptVisible: Boolean,
        ): Boolean = vaultRouteActive || vaultUnlocked || autofillPromptVisible

        /**
         * Whether a prompt state renders a visible sheet. `Idle` and `Dismissed` render nothing;
         * `Offer`, `Submitting`, `Confirmation` and `Failed` are all on screen and may carry the
         * captured credential context (username, masked password), so they count as visible.
         */
        fun isPromptVisible(state: AutofillPromptState): Boolean = when (state) {
            AutofillPromptState.Idle, is AutofillPromptState.Dismissed -> false
            is AutofillPromptState.Offer,
            is AutofillPromptState.Submitting,
            is AutofillPromptState.Confirmation,
            is AutofillPromptState.Failed,
            -> true
        }
    }
}
