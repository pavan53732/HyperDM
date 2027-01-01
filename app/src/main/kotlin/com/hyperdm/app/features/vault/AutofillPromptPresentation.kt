package com.hyperdm.app.features.vault

import androidx.annotation.StringRes
import com.hyperdm.app.R

/**
 * Pure, non-Compose presentation model for `AutofillPromptSheet` (catalog 2.13.3).
 *
 * Keeping this mapping free of Compose lets JVM unit tests cover every prompt state (labels,
 * error text, toggle visibility, redaction) without Robolectric or Compose UI test artifacts.
 * It contains only display strings already safe to render: the username shown to the user, the
 * canonical origin/host, and the fixed password mask - never a credential secret.
 */
data class AutofillPromptPresentation(
    @StringRes val titleRes: Int,
    val origin: String,
    val host: String,
    val username: String,
    val showUsername: Boolean,
    val maskedPassword: String,
    @StringRes val primaryActionRes: Int,
    val primaryActionEnabled: Boolean,
    @StringRes val dismissActionRes: Int,
    val dismissActionEnabled: Boolean,
    val neverPromptToggleVisible: Boolean,
    val neverPromptToggleChecked: Boolean,
    val neverPromptToggleEnabled: Boolean,
    val neverPromptStandaloneVisible: Boolean,
    val neverPromptStandaloneEnabled: Boolean,
    @StringRes val errorRes: Int?,
    val submitting: Boolean,
    val existingTitle: String?,
    @StringRes val confirmationRes: Int?,
    val neverPromptSavedNote: Boolean,
    val showCloseAction: Boolean,
)

/** Primary button semantics for the visible prompt state. */
enum class AutofillPromptPrimaryAction {
    SAVE,
    UPDATE,
    RETRY_WRITE,
    RETRY_RESOLVE,
    DONE,
    NONE,
}

/**
 * Maps a [AutofillPromptState] to its sheet presentation, or `null` when nothing should be
 * rendered (`Idle` and `Dismissed` are host-visible signals, not sheets).
 */
fun autofillPromptPresentation(state: AutofillPromptState): AutofillPromptPresentation? =
    when (state) {
        AutofillPromptState.Idle,
        is AutofillPromptState.Dismissed,
        -> null

        is AutofillPromptState.Offer -> offerPresentation(
            offer = state,
            error = null,
            submitting = false,
        )

        is AutofillPromptState.Failed -> offerPresentation(
            offer = state.offer,
            error = state.error,
            submitting = false,
        )

        is AutofillPromptState.Submitting -> AutofillPromptPresentation(
            titleRes = titleFor(state.kind),
            origin = state.origin,
            host = state.host,
            username = state.username,
            showUsername = state.username.isNotEmpty(),
            maskedPassword = AUTOFILL_PROMPT_PASSWORD_MASK,
            primaryActionRes = primaryLabelFor(state.kind),
            primaryActionEnabled = false,
            dismissActionRes = R.string.autofill_prompt_action_dismiss,
            dismissActionEnabled = false,
            neverPromptToggleVisible = false,
            neverPromptToggleChecked = state.neverPromptSelected,
            neverPromptToggleEnabled = false,
            neverPromptStandaloneVisible = false,
            neverPromptStandaloneEnabled = false,
            errorRes = null,
            submitting = true,
            existingTitle = null,
            confirmationRes = null,
            neverPromptSavedNote = false,
            showCloseAction = false,
        )

        is AutofillPromptState.Confirmation -> AutofillPromptPresentation(
            titleRes = if (state.outcome == AutofillConfirmationOutcome.SAVED) {
                R.string.autofill_prompt_saved_title
            } else {
                R.string.autofill_prompt_updated_title
            },
            origin = state.origin,
            host = state.host,
            username = state.username,
            showUsername = state.username.isNotEmpty(),
            maskedPassword = AUTOFILL_PROMPT_PASSWORD_MASK,
            primaryActionRes = R.string.autofill_prompt_action_done,
            primaryActionEnabled = true,
            dismissActionRes = R.string.autofill_prompt_action_done,
            dismissActionEnabled = true,
            neverPromptToggleVisible = false,
            neverPromptToggleChecked = false,
            neverPromptToggleEnabled = false,
            neverPromptStandaloneVisible = false,
            neverPromptStandaloneEnabled = false,
            errorRes = null,
            submitting = false,
            existingTitle = null,
            confirmationRes = if (state.outcome == AutofillConfirmationOutcome.SAVED) {
                R.string.autofill_prompt_confirmation_saved
            } else {
                R.string.autofill_prompt_confirmation_updated
            },
            neverPromptSavedNote = state.neverPromptSaved,
            showCloseAction = true,
        )
    }

/** The button action semantics for [state]; [AutofillPromptPrimaryAction.NONE] when not renderable. */
fun autofillPromptPrimaryAction(state: AutofillPromptState): AutofillPromptPrimaryAction =
    when (state) {
        AutofillPromptState.Idle,
        is AutofillPromptState.Dismissed,
        -> AutofillPromptPrimaryAction.NONE

        is AutofillPromptState.Submitting -> AutofillPromptPrimaryAction.NONE

        is AutofillPromptState.Confirmation -> AutofillPromptPrimaryAction.DONE

        is AutofillPromptState.Offer -> when (state.kind) {
            AutofillOfferKind.SAVE -> AutofillPromptPrimaryAction.SAVE
            AutofillOfferKind.UPDATE -> AutofillPromptPrimaryAction.UPDATE
        }

        is AutofillPromptState.Failed -> when {
            state.error.isResolutionError() -> AutofillPromptPrimaryAction.RETRY_RESOLVE
            else -> AutofillPromptPrimaryAction.RETRY_WRITE
        }
    }

private fun offerPresentation(
    offer: AutofillPromptState.Offer,
    error: AutofillPromptError?,
    submitting: Boolean,
): AutofillPromptPresentation {
    return AutofillPromptPresentation(
        titleRes = titleFor(offer.kind),
        origin = offer.origin,
        host = offer.host,
        username = offer.username,
        showUsername = offer.username.isNotEmpty(),
        maskedPassword = AUTOFILL_PROMPT_PASSWORD_MASK,
        primaryActionRes = when {
            error != null && error != AutofillPromptError.SAVE_FAILED && error != AutofillPromptError.UPDATE_FAILED ->
                R.string.autofill_prompt_action_retry

            else -> primaryLabelFor(offer.kind)
        },
        primaryActionEnabled = !submitting,
        dismissActionRes = R.string.autofill_prompt_action_dismiss,
        dismissActionEnabled = !submitting,
        neverPromptToggleVisible = true,
        neverPromptToggleChecked = offer.neverPromptSelected,
        neverPromptToggleEnabled = !submitting,
        neverPromptStandaloneVisible = true,
        neverPromptStandaloneEnabled = !submitting,
        errorRes = error?.let { errorMessageFor(it) },
        submitting = submitting,
        existingTitle = offer.existingTitle,
        confirmationRes = null,
        neverPromptSavedNote = false,
        showCloseAction = false,
    )
}

private fun titleFor(kind: AutofillOfferKind): Int = when (kind) {
    AutofillOfferKind.SAVE -> R.string.autofill_prompt_title_save
    AutofillOfferKind.UPDATE -> R.string.autofill_prompt_title_update
}

private fun primaryLabelFor(kind: AutofillOfferKind): Int = when (kind) {
    AutofillOfferKind.SAVE -> R.string.autofill_prompt_action_save
    AutofillOfferKind.UPDATE -> R.string.autofill_prompt_action_update
}

private fun errorMessageFor(error: AutofillPromptError): Int = when (error) {
    AutofillPromptError.VAULT_LOCKED -> R.string.autofill_prompt_error_vault_locked
    AutofillPromptError.LOOKUP_FAILED -> R.string.autofill_prompt_error_lookup_failed
    AutofillPromptError.SAVE_FAILED -> R.string.autofill_prompt_error_save_failed
    AutofillPromptError.KEY_INVALIDATED -> R.string.autofill_prompt_error_key_invalidated
    AutofillPromptError.UPDATE_FAILED -> R.string.autofill_prompt_error_update_failed
    AutofillPromptError.ENTRY_NOT_FOUND -> R.string.autofill_prompt_error_entry_not_found
    AutofillPromptError.ORIGIN_NOT_ELIGIBLE -> R.string.autofill_prompt_error_origin_not_eligible
    AutofillPromptError.PREFERENCE_FAILED -> R.string.autofill_prompt_error_preference_failed
}
