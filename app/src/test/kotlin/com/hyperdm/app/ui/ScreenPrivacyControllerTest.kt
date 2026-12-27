package com.hyperdm.app.ui

import com.google.common.truth.Truth.assertThat
import com.hyperdm.app.features.vault.AutofillConfirmationOutcome
import com.hyperdm.app.features.vault.AutofillDismissReason
import com.hyperdm.app.features.vault.AutofillOfferKind
import com.hyperdm.app.features.vault.AutofillPromptError
import com.hyperdm.app.features.vault.AutofillPromptState
import com.hyperdm.app.features.vault.AutofillPromptState.Confirmation
import com.hyperdm.app.features.vault.AutofillPromptState.Dismissed
import com.hyperdm.app.features.vault.AutofillPromptState.Failed
import com.hyperdm.app.features.vault.AutofillPromptState.Idle
import com.hyperdm.app.features.vault.AutofillPromptState.Offer
import com.hyperdm.app.features.vault.AutofillPromptState.Submitting
import org.junit.Test

/** Fake window-flags port: records every call in order. */
private class RecordingWindowPort : SecureWindowPort {
    val calls = ArrayList<Boolean>()
    override fun setSecure(secure: Boolean) {
        calls += secure
    }
}

/** W13-10 P1: screenshot / recents protection follows the vault route, vault session and prompt. */
class ScreenPrivacyControllerTest {

    private val origin = "https://example.com"
    private val host = "example.com"

    @Test
    fun enteringVaultRouteSetsSecureFlagOnce() {
        val port = RecordingWindowPort()
        val controller = ScreenPrivacyController(port)

        assertThat(controller.onState(vaultRouteActive = true, vaultUnlocked = false, autofillPromptVisible = false)).isTrue()
        assertThat(controller.onState(vaultRouteActive = true, vaultUnlocked = false, autofillPromptVisible = false)).isTrue()

        assertThat(port.calls).containsExactly(true).inOrder()
        assertThat(controller.isSecure).isTrue()
    }

    @Test
    fun leavingVaultRouteWhileLockedClearsSecureFlag() {
        val port = RecordingWindowPort()
        val controller = ScreenPrivacyController(port)

        controller.onState(vaultRouteActive = true, vaultUnlocked = false, autofillPromptVisible = false)
        controller.onState(vaultRouteActive = false, vaultUnlocked = false, autofillPromptVisible = false)
        controller.onState(vaultRouteActive = false, vaultUnlocked = false, autofillPromptVisible = false)

        assertThat(port.calls).containsExactly(true, false).inOrder()
        assertThat(controller.isSecure).isFalse()
    }

    @Test
    fun ordinaryBrowserWithLockedVaultNeverSetsFlag() {
        val port = RecordingWindowPort()
        val controller = ScreenPrivacyController(port)

        controller.onState(vaultRouteActive = false, vaultUnlocked = false, autofillPromptVisible = false)

        assertThat(port.calls).isEmpty()
        assertThat(controller.isSecure).isFalse()
    }

    @Test
    fun unlockedVaultSessionKeepsFlagWhileBrowsingAndClearsOnLock() {
        val port = RecordingWindowPort()
        val controller = ScreenPrivacyController(port)

        controller.onState(vaultRouteActive = false, vaultUnlocked = true, autofillPromptVisible = false)
        assertThat(controller.isSecure).isTrue()
        // Lock now / auto-lock after backgrounding.
        controller.onState(vaultRouteActive = false, vaultUnlocked = false, autofillPromptVisible = false)

        assertThat(port.calls).containsExactly(true, false).inOrder()
    }

    @Test
    fun backgroundingWhileOnVaultRouteKeepsFlagForRecentsThumbnail() {
        val port = RecordingWindowPort()
        val controller = ScreenPrivacyController(port)

        controller.onState(vaultRouteActive = true, vaultUnlocked = true, autofillPromptVisible = false)
        // Backgrounding does not change route or unlock state: the flag must stay set so the
        // recents thumbnail and any screenshot attempt are blank.
        controller.onState(vaultRouteActive = true, vaultUnlocked = true, autofillPromptVisible = false)

        assertThat(port.calls).containsExactly(true).inOrder()
        assertThat(controller.isSecure).isTrue()
    }

    @Test
    fun autofillPromptShownSetsFlagAndDismissClearsIt() {
        val port = RecordingWindowPort()
        val controller = ScreenPrivacyController(port)

        controller.onState(vaultRouteActive = false, vaultUnlocked = false, autofillPromptVisible = true)
        controller.onState(vaultRouteActive = false, vaultUnlocked = true, autofillPromptVisible = true)
        // Dismiss: the prompt is gone; the vault session stays unlocked until locked.
        controller.onState(vaultRouteActive = false, vaultUnlocked = true, autofillPromptVisible = false)
        controller.onState(vaultRouteActive = false, vaultUnlocked = false, autofillPromptVisible = false)

        assertThat(port.calls).containsExactly(true, false).inOrder()
        assertThat(controller.isSecure).isFalse()
    }

    @Test
    fun promptDismissedOnLockedVaultClearsFlag() {
        val port = RecordingWindowPort()
        val controller = ScreenPrivacyController(port)

        controller.onState(vaultRouteActive = false, vaultUnlocked = false, autofillPromptVisible = true)
        controller.onState(vaultRouteActive = false, vaultUnlocked = false, autofillPromptVisible = false)

        assertThat(port.calls).containsExactly(true, false).inOrder()
    }

    @Test
    fun backgroundThenReturnWithLockedVaultClearsFlag() {
        val port = RecordingWindowPort()
        val controller = ScreenPrivacyController(port)

        // Vault route shown; user unlocks then backgrounds the app; auto-lock fires.
        controller.onState(vaultRouteActive = true, vaultUnlocked = true, autofillPromptVisible = false)
        // Back on the browser after the session locked: nothing sensitive remains on screen.
        controller.onState(vaultRouteActive = false, vaultUnlocked = false, autofillPromptVisible = false)

        assertThat(port.calls).containsExactly(true, false).inOrder()
        assertThat(controller.isSecure).isFalse()
    }

    @Test
    fun clearOnDestroyReleasesFlagAndIsIdempotent() {
        val port = RecordingWindowPort()
        val controller = ScreenPrivacyController(port)

        controller.onState(vaultRouteActive = true, vaultUnlocked = false, autofillPromptVisible = false)
        controller.clear()
        controller.clear()

        assertThat(port.calls).containsExactly(true, false).inOrder()
        assertThat(controller.isSecure).isFalse()
    }

    @Test
    fun clearWithoutFlagDoesNotCallPort() {
        val port = RecordingWindowPort()
        val controller = ScreenPrivacyController(port)

        controller.clear()

        assertThat(port.calls).isEmpty()
    }

    @Test
    fun reenteringVaultAfterClearingSetsFlagAgain() {
        val port = RecordingWindowPort()
        val controller = ScreenPrivacyController(port)

        controller.onState(vaultRouteActive = false, vaultUnlocked = false, autofillPromptVisible = false)
        controller.onState(vaultRouteActive = true, vaultUnlocked = false, autofillPromptVisible = false)
        controller.onState(vaultRouteActive = false, vaultUnlocked = false, autofillPromptVisible = false)
        controller.onState(vaultRouteActive = true, vaultUnlocked = false, autofillPromptVisible = false)

        assertThat(port.calls).containsExactly(true, false, true).inOrder()
    }

    @Test
    fun policyTruthTable() {
        assertThat(ScreenPrivacyController.shouldSecure(false, false, false)).isFalse()
        assertThat(ScreenPrivacyController.shouldSecure(true, false, false)).isTrue()
        assertThat(ScreenPrivacyController.shouldSecure(false, true, false)).isTrue()
        assertThat(ScreenPrivacyController.shouldSecure(false, false, true)).isTrue()
        assertThat(ScreenPrivacyController.shouldSecure(true, true, true)).isTrue()
    }

    @Test
    fun promptStatesMapToVisibleOnlyWhenSheetIsOnScreen() {
        assertThat(ScreenPrivacyController.isPromptVisible(Idle)).isFalse()
        assertThat(
            ScreenPrivacyController.isPromptVisible(Dismissed(origin = origin, host = host, reason = AutofillDismissReason.USER)),
        ).isFalse()
        assertThat(ScreenPrivacyController.isPromptVisible(offerState())).isTrue()
        assertThat(ScreenPrivacyController.isPromptVisible(submittingState())).isTrue()
        assertThat(ScreenPrivacyController.isPromptVisible(confirmationState())).isTrue()
        assertThat(ScreenPrivacyController.isPromptVisible(Failed(offer = offerState(), error = AutofillPromptError.VAULT_LOCKED))).isTrue()
    }

    private fun offerState(): Offer = Offer(
        kind = AutofillOfferKind.SAVE,
        origin = origin,
        host = host,
        username = "user@example.com",
    )

    private fun submittingState(): Submitting = Submitting(
        kind = AutofillOfferKind.SAVE,
        origin = origin,
        host = host,
        username = "user@example.com",
    )

    private fun confirmationState(): Confirmation = Confirmation(
        outcome = AutofillConfirmationOutcome.SAVED,
        origin = origin,
        host = host,
        username = "user@example.com",
    )
}
