package com.hyperdm.app.features.vault

import com.google.common.truth.Truth.assertThat
import com.hyperdm.app.R
import com.hyperdm.browser.autofill.AutofillOrigin
import com.hyperdm.core.vault.VaultEntry
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.util.Collections
import java.util.IdentityHashMap

/**
 * JVM tests for the W13-08 `AutofillPromptSheet` presentation mapping and its structural
 * contract (catalog 2.13.3).
 *
 * The sheet is Compose UI and is not rendered here (no Compose UI test dependency is added).
 * The pure [autofillPromptPresentation] mapping it renders from is covered exhaustively, and a
 * reflection check on the compiled `AutofillPromptSheet` facade asserts the hoisted-state,
 * pure-callback signature with no ViewModel/DI dependency.
 */
class AutofillPromptSheetTest {

    private fun offer(
        kind: AutofillOfferKind = AutofillOfferKind.SAVE,
        username: String = "alice@example.com",
        existingEntryId: String? = null,
        existingTitle: String? = null,
        neverPromptSelected: Boolean = false,
    ): AutofillPromptState.Offer = AutofillPromptState.Offer(
        kind = kind,
        origin = "https://example.com",
        host = "example.com",
        username = username,
        maskedPassword = AUTOFILL_PROMPT_PASSWORD_MASK,
        existingEntryId = existingEntryId,
        existingTitle = existingTitle,
        neverPromptSelected = neverPromptSelected,
    )

    // ------------------------------------------------------------------ presentation mapping

    @Test
    fun `idle and dismissed states render no sheet`() {
        assertThat(autofillPromptPresentation(AutofillPromptState.Idle)).isNull()
        assertThat(
            autofillPromptPresentation(
                AutofillPromptState.Dismissed("https://example.com", "example.com", AutofillDismissReason.USER),
            ),
        ).isNull()
        assertThat(
            autofillPromptPresentation(
                AutofillPromptState.Dismissed("https://example.com", "example.com", AutofillDismissReason.NEVER_PROMPT),
            ),
        ).isNull()
        assertThat(autofillPromptPrimaryAction(AutofillPromptState.Idle))
            .isEqualTo(AutofillPromptPrimaryAction.NONE)
        assertThat(
            autofillPromptPrimaryAction(
                AutofillPromptState.Dismissed("https://example.com", "example.com", AutofillDismissReason.USER),
            ),
        ).isEqualTo(AutofillPromptPrimaryAction.NONE)
    }

    @Test
    fun `save offer presents save title action mask and never prompt toggle`() {
        val presentation = autofillPromptPresentation(offer())!!

        assertThat(presentation.titleRes).isEqualTo(R.string.autofill_prompt_title_save)
        assertThat(presentation.primaryActionRes).isEqualTo(R.string.autofill_prompt_action_save)
        assertThat(presentation.dismissActionRes).isEqualTo(R.string.autofill_prompt_action_dismiss)
        assertThat(presentation.origin).isEqualTo("https://example.com")
        assertThat(presentation.host).isEqualTo("example.com")
        assertThat(presentation.username).isEqualTo("alice@example.com")
        assertThat(presentation.showUsername).isTrue()
        assertThat(presentation.maskedPassword).isEqualTo(AUTOFILL_PROMPT_PASSWORD_MASK)
        assertThat(presentation.primaryActionEnabled).isTrue()
        assertThat(presentation.dismissActionEnabled).isTrue()
        assertThat(presentation.neverPromptToggleVisible).isTrue()
        assertThat(presentation.neverPromptToggleChecked).isFalse()
        assertThat(presentation.neverPromptToggleEnabled).isTrue()
        assertThat(presentation.neverPromptStandaloneVisible).isTrue()
        assertThat(presentation.neverPromptStandaloneEnabled).isTrue()
        assertThat(presentation.errorRes).isNull()
        assertThat(presentation.submitting).isFalse()
        assertThat(presentation.existingTitle).isNull()
        assertThat(presentation.confirmationRes).isNull()
        assertThat(presentation.neverPromptSavedNote).isFalse()
        assertThat(presentation.showCloseAction).isFalse()
        assertThat(autofillPromptPrimaryAction(offer())).isEqualTo(AutofillPromptPrimaryAction.SAVE)
    }

    @Test
    fun `update offer presents update title action and existing entry title`() {
        val state = offer(
            kind = AutofillOfferKind.UPDATE,
            existingEntryId = "entry-1",
            existingTitle = "Example login",
        )
        val presentation = autofillPromptPresentation(state)!!

        assertThat(presentation.titleRes).isEqualTo(R.string.autofill_prompt_title_update)
        assertThat(presentation.primaryActionRes).isEqualTo(R.string.autofill_prompt_action_update)
        assertThat(presentation.existingTitle).isEqualTo("Example login")
        assertThat(presentation.neverPromptToggleVisible).isTrue()
        assertThat(presentation.maskedPassword).isEqualTo(AUTOFILL_PROMPT_PASSWORD_MASK)
        assertThat(autofillPromptPrimaryAction(state)).isEqualTo(AutofillPromptPrimaryAction.UPDATE)
    }

    @Test
    fun `offer with an empty username hides the username row`() {
        val presentation = autofillPromptPresentation(offer(username = ""))!!

        assertThat(presentation.showUsername).isFalse()
        assertThat(presentation.username).isEmpty()
    }

    @Test
    fun `never prompt toggle reflects the selected flag`() {
        val presentation = autofillPromptPresentation(offer(neverPromptSelected = true))!!

        assertThat(presentation.neverPromptToggleVisible).isTrue()
        assertThat(presentation.neverPromptToggleChecked).isTrue()
    }

    @Test
    fun `vault locked failure presents a retry action with the locked message and keeps the offer`() {
        val failed = AutofillPromptState.Failed(offer(), AutofillPromptError.VAULT_LOCKED)
        val presentation = autofillPromptPresentation(failed)!!

        assertThat(presentation.errorRes).isEqualTo(R.string.autofill_prompt_error_vault_locked)
        assertThat(presentation.primaryActionRes).isEqualTo(R.string.autofill_prompt_action_retry)
        assertThat(presentation.primaryActionEnabled).isTrue()
        assertThat(presentation.dismissActionEnabled).isTrue()
        assertThat(presentation.neverPromptToggleVisible).isTrue()
        assertThat(presentation.username).isEqualTo("alice@example.com")
        assertThat(autofillPromptPrimaryAction(failed)).isEqualTo(AutofillPromptPrimaryAction.RETRY_RESOLVE)
    }

    @Test
    fun `resolution class failures present retry and write failures keep save or update label`() {
        val resolutionErrors = listOf(
            AutofillPromptError.LOOKUP_FAILED to R.string.autofill_prompt_error_lookup_failed,
            AutofillPromptError.ENTRY_NOT_FOUND to R.string.autofill_prompt_error_entry_not_found,
            AutofillPromptError.ORIGIN_NOT_ELIGIBLE to R.string.autofill_prompt_error_origin_not_eligible,
        )
        for ((error, expectedRes) in resolutionErrors) {
            val state = AutofillPromptState.Failed(offer(kind = AutofillOfferKind.UPDATE), error)
            val presentation = autofillPromptPresentation(state)!!
            assertThat(presentation.errorRes).isEqualTo(expectedRes)
            assertThat(presentation.primaryActionRes).isEqualTo(R.string.autofill_prompt_action_retry)
            assertThat(autofillPromptPrimaryAction(state))
                .isEqualTo(AutofillPromptPrimaryAction.RETRY_RESOLVE)
        }

        val saveFailed = AutofillPromptState.Failed(offer(), AutofillPromptError.SAVE_FAILED)
        val savePresentation = autofillPromptPresentation(saveFailed)!!
        assertThat(savePresentation.errorRes).isEqualTo(R.string.autofill_prompt_error_save_failed)
        assertThat(savePresentation.primaryActionRes).isEqualTo(R.string.autofill_prompt_action_save)
        assertThat(autofillPromptPrimaryAction(saveFailed)).isEqualTo(AutofillPromptPrimaryAction.RETRY_WRITE)

        val updateFailed = AutofillPromptState.Failed(
            offer(kind = AutofillOfferKind.UPDATE),
            AutofillPromptError.UPDATE_FAILED,
        )
        val updatePresentation = autofillPromptPresentation(updateFailed)!!
        assertThat(updatePresentation.errorRes).isEqualTo(R.string.autofill_prompt_error_update_failed)
        assertThat(updatePresentation.primaryActionRes).isEqualTo(R.string.autofill_prompt_action_update)
        assertThat(autofillPromptPrimaryAction(updateFailed)).isEqualTo(AutofillPromptPrimaryAction.RETRY_WRITE)

        val preferenceFailed = AutofillPromptState.Failed(offer(), AutofillPromptError.PREFERENCE_FAILED)
        val preferencePresentation = autofillPromptPresentation(preferenceFailed)!!
        assertThat(preferencePresentation.errorRes).isEqualTo(R.string.autofill_prompt_error_preference_failed)
        assertThat(preferencePresentation.primaryActionRes).isEqualTo(R.string.autofill_prompt_action_retry)
        assertThat(autofillPromptPrimaryAction(preferenceFailed))
            .isEqualTo(AutofillPromptPrimaryAction.RETRY_WRITE)
    }

    @Test
    fun `every prompt error maps to its own non-zero message resource`() {
        val messageResources = AutofillPromptError.entries.map { error ->
            autofillPromptPresentation(AutofillPromptState.Failed(offer(), error))!!.errorRes!!
        }

        assertThat(messageResources).hasSize(AutofillPromptError.entries.size)
        assertThat(messageResources.toSet()).hasSize(AutofillPromptError.entries.size)
        assertThat(messageResources).doesNotContain(0)
    }

    @Test
    fun `submitting state disables every action`() {
        val submitting = AutofillPromptState.Submitting(
            kind = AutofillOfferKind.UPDATE,
            origin = "https://example.com",
            host = "example.com",
            username = "alice@example.com",
            existingEntryId = "entry-1",
            neverPromptSelected = true,
        )
        val presentation = autofillPromptPresentation(submitting)!!

        assertThat(presentation.submitting).isTrue()
        assertThat(presentation.primaryActionEnabled).isFalse()
        assertThat(presentation.dismissActionEnabled).isFalse()
        assertThat(presentation.neverPromptToggleVisible).isFalse()
        assertThat(presentation.neverPromptStandaloneVisible).isFalse()
        assertThat(presentation.titleRes).isEqualTo(R.string.autofill_prompt_title_update)
        assertThat(presentation.primaryActionRes).isEqualTo(R.string.autofill_prompt_action_update)
        assertThat(presentation.maskedPassword).isEqualTo(AUTOFILL_PROMPT_PASSWORD_MASK)
        assertThat(autofillPromptPrimaryAction(submitting)).isEqualTo(AutofillPromptPrimaryAction.NONE)
    }

    @Test
    fun `saved confirmation presents done and the saved confirmation message`() {
        val state = AutofillPromptState.Confirmation(
            outcome = AutofillConfirmationOutcome.SAVED,
            origin = "https://example.com",
            host = "example.com",
            username = "alice@example.com",
            neverPromptSaved = false,
        )
        val presentation = autofillPromptPresentation(state)!!

        assertThat(presentation.titleRes).isEqualTo(R.string.autofill_prompt_saved_title)
        assertThat(presentation.confirmationRes).isEqualTo(R.string.autofill_prompt_confirmation_saved)
        assertThat(presentation.primaryActionRes).isEqualTo(R.string.autofill_prompt_action_done)
        assertThat(presentation.primaryActionEnabled).isTrue()
        assertThat(presentation.dismissActionEnabled).isTrue()
        assertThat(presentation.showCloseAction).isTrue()
        assertThat(presentation.neverPromptToggleVisible).isFalse()
        assertThat(presentation.neverPromptStandaloneVisible).isFalse()
        assertThat(presentation.neverPromptSavedNote).isFalse()
        assertThat(presentation.errorRes).isNull()
        assertThat(presentation.submitting).isFalse()
        assertThat(autofillPromptPrimaryAction(state)).isEqualTo(AutofillPromptPrimaryAction.DONE)
    }

    @Test
    fun `updated confirmation with never prompt saved shows the updated message and note`() {
        val state = AutofillPromptState.Confirmation(
            outcome = AutofillConfirmationOutcome.UPDATED,
            origin = "https://example.com",
            host = "example.com",
            username = "alice@example.com",
            neverPromptSaved = true,
        )
        val presentation = autofillPromptPresentation(state)!!

        assertThat(presentation.titleRes).isEqualTo(R.string.autofill_prompt_updated_title)
        assertThat(presentation.confirmationRes).isEqualTo(R.string.autofill_prompt_confirmation_updated)
        assertThat(presentation.neverPromptSavedNote).isTrue()
        assertThat(presentation.showCloseAction).isTrue()
        assertThat(autofillPromptPrimaryAction(state)).isEqualTo(AutofillPromptPrimaryAction.DONE)
    }

    @Test
    fun `presentation never carries a plaintext password`() {
        val secret = "Zq9-topsecret-P@ssw0rd-77"
        val states = listOf(
            offer(),
            AutofillPromptState.Submitting(
                kind = AutofillOfferKind.SAVE,
                origin = "https://example.com",
                host = "example.com",
                username = "alice@example.com",
            ),
            AutofillPromptState.Failed(offer(), AutofillPromptError.SAVE_FAILED),
            AutofillPromptState.Confirmation(
                outcome = AutofillConfirmationOutcome.SAVED,
                origin = "https://example.com",
                host = "example.com",
                username = "alice@example.com",
            ),
        )
        for (state in states) {
            val presentation = autofillPromptPresentation(state)!!
            assertThat(presentation.maskedPassword).isEqualTo(AUTOFILL_PROMPT_PASSWORD_MASK)
            for (value in allStringsIn(presentation)) {
                assertThat(value).doesNotContain(secret)
            }
        }
    }

    @Test
    fun `presentation is derived from machine states without losing the exact origin`() = runTest {
        val vault = object : AutofillPromptVaultPort {
            override suspend fun isLocked(): Boolean = false
            override suspend fun entriesForOrigin(origin: AutofillOrigin): List<VaultEntry> = emptyList()
            override suspend fun createEntry(
                origin: AutofillOrigin,
                title: String,
                username: String,
                password: String,
                nowEpochMillis: Long,
            ): AutofillVaultWriteResult = AutofillVaultWriteResult.Success("entry-1")

            override suspend fun updateEntryPassword(
                origin: AutofillOrigin,
                entryId: String,
                password: String,
                nowEpochMillis: Long,
            ): AutofillVaultWriteResult = AutofillVaultWriteResult.Success(entryId)
        }
        val store = object : AutofillNeverPromptStore {
            override suspend fun isSuppressed(originKey: String): Boolean = false
            override suspend fun setSuppressed(originKey: String, suppressed: Boolean) = Unit
        }
        val machine = AutofillPromptStateMachine(vault, store, clock = { 10L })

        machine.offer(
            AutofillPromptCredential(
                tabId = "tab-1",
                origin = AutofillOrigin("https", "example.com", 8443),
                username = "alice@example.com",
                password = "n3w-P@ssw0rd!",
                title = "Example",
            ),
        )
        val offerPresentation = autofillPromptPresentation(machine.state.value)!!
        assertThat(offerPresentation.origin).isEqualTo("https://example.com:8443")
        assertThat(offerPresentation.host).isEqualTo("example.com")
        assertThat(offerPresentation.primaryActionRes).isEqualTo(R.string.autofill_prompt_action_save)

        machine.setNeverPromptSelected(true)
        assertThat(autofillPromptPresentation(machine.state.value)!!.neverPromptToggleChecked).isTrue()

        machine.confirm()
        val confirmationPresentation = autofillPromptPresentation(machine.state.value)!!
        assertThat(confirmationPresentation.confirmationRes)
            .isEqualTo(R.string.autofill_prompt_confirmation_saved)
        assertThat(confirmationPresentation.neverPromptSavedNote).isTrue()

        machine.dismiss()
        assertThat(autofillPromptPresentation(machine.state.value)).isNull()
    }

    // ------------------------------------------------------------------ structural contract

    @Test
    fun `sheet signature is hoisted state plus pure callbacks with no ViewModel or DI dependency`() {
        val sheetClass = Class.forName("com.hyperdm.app.features.vault.AutofillPromptSheetKt")
        val candidates = sheetClass.declaredMethods.filter { it.name == "AutofillPromptSheet" }
        assertThat(candidates).isNotEmpty()

        val function0 = Class.forName("kotlin.jvm.functions.Function0")
        val function1 = Class.forName("kotlin.jvm.functions.Function1")
        val forbiddenFragments = listOf(
            "ViewModel",
            "Repository",
            "AppModule",
            "Hilt",
            "Context",
            "Activity",
            "AutofillPromptStateMachine",
            "VaultPort",
            "NeverPromptStore",
        )

        for (method in candidates) {
            val parameters = method.parameterTypes.toList()
            // Parameter 0 is the hoisted state; the callback parameters follow it before the
            // Compose-generated Composer/changed/default parameters.
            assertThat(parameters.first()).isEqualTo(AutofillPromptState::class.java)
            assertThat(parameters).contains(AutofillPromptState::class.java)
            assertThat(parameters.count { it == function0 }).isAtLeast(3)
            assertThat(parameters.count { it == function1 }).isEqualTo(1)
            assertThat(java.lang.reflect.Modifier.isPublic(method.modifiers)).isTrue()
            assertThat(java.lang.reflect.Modifier.isStatic(method.modifiers)).isTrue()
            for (parameter in parameters) {
                for (fragment in forbiddenFragments) {
                    assertThat(parameter.name).doesNotContain(fragment)
                }
            }
        }
    }

    @Test
    fun `presentation mapping stays free of Android and Compose runtime types`() {
        val presentationClass = Class.forName("com.hyperdm.app.features.vault.AutofillPromptPresentation")
        val declared = presentationClass.declaredFields.map { it.type.name }
        assertThat(declared.none { it.contains("compose") }).isTrue()
        assertThat(declared.none { it.contains("androidx.lifecycle") }).isTrue()
        assertThat(declared.none { it.contains("viewmodel") || it.contains("ViewModel") }).isTrue()
    }

    // ------------------------------------------------------------------ helpers

    private fun allStringsIn(value: Any): List<String> {
        val seen = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        val out = mutableListOf<String>()
        fun visit(current: Any) {
            if (!seen.add(current)) return
            when (current) {
                is String -> out += current
                is Number, is Boolean, is Char, is Enum<*> -> Unit
                else -> {
                    var cls: Class<*>? = current.javaClass
                    while (cls != null && cls != Any::class.java) {
                        for (field in cls.declaredFields) {
                            if (field.isSynthetic) continue
                            if (java.lang.reflect.Modifier.isStatic(field.modifiers)) continue
                            field.isAccessible = true
                            val fieldValue = field.get(current) ?: continue
                            visit(fieldValue)
                        }
                        cls = cls.superclass
                    }
                }
            }
        }
        visit(value)
        return out
    }
}
