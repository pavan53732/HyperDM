package com.hyperdm.app.features.vault

import com.google.common.truth.Truth.assertThat
import com.hyperdm.browser.autofill.AutofillOrigin
import com.hyperdm.core.vault.VaultEntry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.util.Collections
import java.util.IdentityHashMap
import kotlinx.coroutines.ExperimentalCoroutinesApi

/**
 * JVM tests for the W13-08 browser save/update prompt state machine (catalog 2.13.3).
 *
 * All vault and never-prompt persistence is faked; the real W13-07 `AutofillOriginPolicy` is
 * used, so the origin-strict rules under test are the shipped ones.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AutofillPromptStateMachineTest {

    // ------------------------------------------------------------------ fakes

    private data class CreatedCall(
        val origin: AutofillOrigin,
        val title: String,
        val username: String,
        val password: String,
        val nowEpochMillis: Long,
    )

    private data class UpdatedCall(
        val origin: AutofillOrigin,
        val entryId: String,
        val password: String,
        val nowEpochMillis: Long,
    )

    private class FakeVaultPort : AutofillPromptVaultPort {
        var locked: Boolean = false
        var lockCheckThrows: Boolean = false
        var entriesThrows: Boolean = false
        var createThrows: Boolean = false
        var updateThrows: Boolean = false
        var createFailure: AutofillPromptError? = null
        var updateFailure: AutofillPromptError? = null
        var createGate: CompletableDeferred<Unit>? = null
        val entries = mutableListOf<VaultEntry>()
        val created = mutableListOf<CreatedCall>()
        val updated = mutableListOf<UpdatedCall>()
        var entryReads: Int = 0

        override suspend fun isLocked(): Boolean {
            if (lockCheckThrows) throw IllegalStateException("lock check failed")
            return locked
        }

        override suspend fun entriesForOrigin(origin: AutofillOrigin): List<VaultEntry> {
            entryReads++
            if (entriesThrows) throw IllegalStateException("lookup failed")
            return entries.toList()
        }

        override suspend fun createEntry(
            origin: AutofillOrigin,
            title: String,
            username: String,
            password: String,
            nowEpochMillis: Long,
        ): AutofillVaultWriteResult {
            createGate?.await()
            if (createThrows) throw IllegalStateException("write failed")
            created += CreatedCall(origin, title, username, password, nowEpochMillis)
            createFailure?.let { return AutofillVaultWriteResult.Failure(it) }
            val id = "new-${created.size}"
            entries += VaultEntry(
                id = id,
                site = origin.toUrlString(),
                title = title,
                username = username,
                password = password,
                createdAtEpochMillis = nowEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
            )
            return AutofillVaultWriteResult.Success(id)
        }

        override suspend fun updateEntryPassword(
            origin: AutofillOrigin,
            entryId: String,
            password: String,
            nowEpochMillis: Long,
        ): AutofillVaultWriteResult {
            if (updateThrows) throw IllegalStateException("write failed")
            updated += UpdatedCall(origin, entryId, password, nowEpochMillis)
            updateFailure?.let { return AutofillVaultWriteResult.Failure(it) }
            val index = entries.indexOfFirst { it.id == entryId }
            if (index < 0) return AutofillVaultWriteResult.Failure(AutofillPromptError.ENTRY_NOT_FOUND)
            entries[index] = entries[index].copy(password = password, updatedAtEpochMillis = nowEpochMillis)
            return AutofillVaultWriteResult.Success(entryId)
        }
    }

    private class FakeNeverPromptStore : AutofillNeverPromptStore {
        val suppressedKeys = mutableSetOf<String>()
        var readThrows: Boolean = false
        var writeThrows: Boolean = false
        var writes: Int = 0

        override suspend fun isSuppressed(originKey: String): Boolean {
            if (readThrows) throw IllegalStateException("read failed")
            return originKey in suppressedKeys
        }

        override suspend fun setSuppressed(originKey: String, suppressed: Boolean) {
            if (writeThrows) throw IllegalStateException("write failed")
            writes++
            if (suppressed) suppressedKeys += originKey else suppressedKeys -= originKey
        }
    }

    private class Fixture(
        val vault: FakeVaultPort = FakeVaultPort(),
        val store: FakeNeverPromptStore = FakeNeverPromptStore(),
        var now: Long = 1_000L,
    ) {
        val machine = AutofillPromptStateMachine(
            vault = vault,
            neverPromptStore = store,
            clock = { now },
        )
    }

    private fun fixture(): Fixture = Fixture()

    private fun origin(
        host: String = "example.com",
        port: Int = 443,
        scheme: String = "https",
    ): AutofillOrigin = AutofillOrigin(scheme, host, port)

    private fun credential(
        origin: AutofillOrigin = origin(),
        username: String = USERNAME,
        password: String = PASSWORD,
        title: String = "",
        tabId: String = "tab-1",
    ): AutofillPromptCredential = AutofillPromptCredential(
        tabId = tabId,
        origin = origin,
        username = username,
        password = password,
        title = title,
    )

    private fun entry(
        id: String = "entry-1",
        site: String = "https://example.com",
        username: String = USERNAME,
        password: String = OLD_PASSWORD,
        title: String = "Example",
        updatedAt: Long = 500L,
    ): VaultEntry = VaultEntry(
        id = id,
        site = site,
        title = title,
        username = username,
        password = password,
        createdAtEpochMillis = 100L,
        updatedAtEpochMillis = updatedAt,
    )

    // ------------------------------------------------------------------ offer

    @Test
    fun `offer for an unknown login shows a save offer bound to the exact origin`() = runTest {
        val f = fixture()

        val outcome = f.machine.offer(credential())

        assertThat(outcome).isEqualTo(AutofillOfferOutcome.OFFERED_SAVE)
        val offer = f.machine.state.value as AutofillPromptState.Offer
        assertThat(offer.kind).isEqualTo(AutofillOfferKind.SAVE)
        assertThat(offer.isUpdate).isFalse()
        assertThat(offer.origin).isEqualTo("https://example.com")
        assertThat(offer.host).isEqualTo("example.com")
        assertThat(offer.username).isEqualTo(USERNAME)
        assertThat(offer.maskedPassword).isEqualTo(AUTOFILL_PROMPT_PASSWORD_MASK)
        assertThat(offer.existingEntryId).isNull()
        assertThat(offer.existingTitle).isNull()
        assertThat(offer.neverPromptSelected).isFalse()
    }

    @Test
    fun `offer for an existing username with a changed password shows an update offer`() = runTest {
        val f = fixture()
        f.vault.entries += entry(id = "entry-7", title = "Example login")

        val outcome = f.machine.offer(credential())

        assertThat(outcome).isEqualTo(AutofillOfferOutcome.OFFERED_UPDATE)
        val offer = f.machine.state.value as AutofillPromptState.Offer
        assertThat(offer.kind).isEqualTo(AutofillOfferKind.UPDATE)
        assertThat(offer.isUpdate).isTrue()
        assertThat(offer.existingEntryId).isEqualTo("entry-7")
        assertThat(offer.existingTitle).isEqualTo("Example login")
    }

    @Test
    fun `offer with the exact stored credential is already saved and shows no prompt`() = runTest {
        val f = fixture()
        f.vault.entries += entry(password = PASSWORD)

        val outcome = f.machine.offer(credential())

        assertThat(outcome).isEqualTo(AutofillOfferOutcome.ALREADY_SAVED)
        assertThat(f.machine.state.value).isEqualTo(AutofillPromptState.Idle)
        // A second identical offer stays suppressed as already saved and never prompts.
        assertThat(f.machine.offer(credential())).isEqualTo(AutofillOfferOutcome.ALREADY_SAVED)
    }

    @Test
    fun `offer for a second username on the same origin is a new login not an update`() = runTest {
        val f = fixture()
        f.vault.entries += entry(username = "bob@example.com", password = "other-pass")

        val outcome = f.machine.offer(credential(username = "alice@example.com"))

        assertThat(outcome).isEqualTo(AutofillOfferOutcome.OFFERED_SAVE)
        val offer = f.machine.state.value as AutofillPromptState.Offer
        assertThat(offer.kind).isEqualTo(AutofillOfferKind.SAVE)
        assertThat(offer.existingEntryId).isNull()
    }

    @Test
    fun `offer with an empty username (password-only form) matches only empty-username entries`() = runTest {
        val f = fixture()
        f.vault.entries += entry(username = "alice@example.com", password = OLD_PASSWORD)
        f.vault.entries += entry(id = "entry-empty", username = "", password = OLD_PASSWORD)

        val outcome = f.machine.offer(credential(username = ""))

        assertThat(outcome).isEqualTo(AutofillOfferOutcome.OFFERED_UPDATE)
        val offer = f.machine.state.value as AutofillPromptState.Offer
        assertThat(offer.existingEntryId).isEqualTo("entry-empty")
        assertThat(offer.username).isEmpty()
    }

    @Test
    fun `usernames are matched after trimming surrounding whitespace`() = runTest {
        val f = fixture()
        f.vault.entries += entry(username = USERNAME)

        val outcome = f.machine.offer(credential(username = "  $USERNAME  "))

        assertThat(outcome).isEqualTo(AutofillOfferOutcome.OFFERED_UPDATE)
    }

    @Test
    fun `most recently updated entry wins when several share the username`() = runTest {
        val f = fixture()
        f.vault.entries += entry(id = "older", password = "p1", updatedAt = 100L)
        f.vault.entries += entry(id = "newer", password = "p2", updatedAt = 900L)
        f.vault.entries += entry(id = "middle", password = "p3", updatedAt = 500L)

        val outcome = f.machine.offer(credential())

        assertThat(outcome).isEqualTo(AutofillOfferOutcome.OFFERED_UPDATE)
        assertThat((f.machine.state.value as AutofillPromptState.Offer).existingEntryId).isEqualTo("newer")
    }

    @Test
    fun `entries that are not the exact origin are rejected even if the port returns them`() = runTest {
        val f = fixture()
        // Same registrable domain, different host, different port, plain http, different site.
        f.vault.entries += entry(id = "sub", site = "https://sub.example.com")
        f.vault.entries += entry(id = "port", site = "https://example.com:8443")
        f.vault.entries += entry(id = "http", site = "http://example.com")
        f.vault.entries += entry(id = "other", site = "https://example.org")

        val outcome = f.machine.offer(credential(origin = origin(port = 443)))

        assertThat(outcome).isEqualTo(AutofillOfferOutcome.OFFERED_SAVE)
        assertThat((f.machine.state.value as AutofillPromptState.Offer).existingEntryId).isNull()
    }

    @Test
    fun `bare-host stored site resolves to the same https default-port origin`() = runTest {
        val f = fixture()
        f.vault.entries += entry(site = "example.com", password = OLD_PASSWORD)

        val outcome = f.machine.offer(credential(origin = origin()))

        assertThat(outcome).isEqualTo(AutofillOfferOutcome.OFFERED_UPDATE)
    }

    @Test
    fun `non-default port origin offers only against the same explicit port`() = runTest {
        val f = fixture()
        f.vault.entries += entry(site = "https://example.com:8443", password = OLD_PASSWORD)

        val outcome = f.machine.offer(credential(origin = origin(port = 8443)))

        assertThat(outcome).isEqualTo(AutofillOfferOutcome.OFFERED_UPDATE)
        val offer = f.machine.state.value as AutofillPromptState.Offer
        assertThat(offer.origin).isEqualTo("https://example.com:8443")
        assertThat(offer.host).isEqualTo("example.com")
    }

    // ------------------------------------------------------------------ insecure / invalid input

    @Test
    fun `plain http origin is refused without touching the vault or the store`() = runTest {
        val f = fixture()
        f.vault.entries += entry(password = OLD_PASSWORD)

        val outcome = f.machine.offer(credential(origin = origin(scheme = "http", port = 80)))

        assertThat(outcome).isEqualTo(AutofillOfferOutcome.INSECURE_ORIGIN)
        assertThat(f.machine.state.value).isEqualTo(AutofillPromptState.Idle)
        assertThat(f.vault.entryReads).isEqualTo(0)
        assertThat(f.vault.created).isEmpty()
        assertThat(f.vault.updated).isEmpty()
        assertThat(f.store.writes).isEqualTo(0)
        assertThat(f.store.suppressedKeys).isEmpty()
    }

    @Test
    fun `insecure origins with invalid host or port are refused`() = runTest {
        val f = fixture()
        val bad = listOf(
            AutofillOrigin("https", "", 443),
            AutofillOrigin("https", "example.com", 0),
            AutofillOrigin("https", "example.com", 70000),
            AutofillOrigin("javascript", "example.com", 443),
            AutofillOrigin("https", "user@example.com", 443),
        )
        for (origin in bad) {
            assertThat(f.machine.offer(credential(origin = origin)))
                .isEqualTo(AutofillOfferOutcome.INSECURE_ORIGIN)
        }
        assertThat(f.machine.state.value).isEqualTo(AutofillPromptState.Idle)
        assertThat(f.vault.entryReads).isEqualTo(0)
        assertThat(f.vault.created).isEmpty()
        assertThat(f.store.writes).isEqualTo(0)
    }

    @Test
    fun `insecure offer leaves an already open prompt untouched`() = runTest {
        val f = fixture()
        f.machine.offer(credential())
        val before = f.machine.state.value

        val outcome = f.machine.offer(credential(origin = origin(scheme = "http", port = 80), password = "other"))

        assertThat(outcome).isEqualTo(AutofillOfferOutcome.INSECURE_ORIGIN)
        assertThat(f.machine.state.value).isEqualTo(before)
    }

    @Test
    fun `invalid credentials are refused before any vault or store access`() = runTest {
        val f = fixture()
        val invalid = listOf(
            credential(password = ""),
            credential(username = "a".repeat(AutofillPromptLimits.MAX_USERNAME_CHARS + 1)),
            credential(password = "p".repeat(AutofillPromptLimits.MAX_PASSWORD_CHARS + 1)),
            credential(title = "t".repeat(AutofillPromptLimits.MAX_TITLE_CHARS + 1)),
            credential(username = "alice\nforged"),
            credential(title = "Ex\u0000ample"),
            credential(tabId = "t".repeat(129)),
        )
        for (cred in invalid) {
            assertThat(f.machine.offer(cred)).isEqualTo(AutofillOfferOutcome.INVALID_CREDENTIAL)
        }
        assertThat(f.machine.state.value).isEqualTo(AutofillPromptState.Idle)
        assertThat(f.vault.entryReads).isEqualTo(0)
        assertThat(f.store.writes).isEqualTo(0)
        assertThat(f.vault.created).isEmpty()
    }

    @Test
    fun `credential at the exact size bounds is accepted`() = runTest {
        val f = fixture()
        val cred = credential(
            username = "u".repeat(AutofillPromptLimits.MAX_USERNAME_CHARS),
            password = "p".repeat(AutofillPromptLimits.MAX_PASSWORD_CHARS),
            title = "t".repeat(AutofillPromptLimits.MAX_TITLE_CHARS),
        )

        assertThat(f.machine.offer(cred)).isEqualTo(AutofillOfferOutcome.OFFERED_SAVE)
    }

    // ------------------------------------------------------------------ save / update

    @Test
    fun `confirm on a save offer creates a new entry bound to the exact origin`() = runTest {
        val f = fixture()
        f.now = 4_242L
        f.machine.offer(credential(title = "Example login"))

        val state = f.machine.confirm()

        val confirmation = state as AutofillPromptState.Confirmation
        assertThat(confirmation.outcome).isEqualTo(AutofillConfirmationOutcome.SAVED)
        assertThat(confirmation.origin).isEqualTo("https://example.com")
        assertThat(confirmation.host).isEqualTo("example.com")
        assertThat(confirmation.username).isEqualTo(USERNAME)
        assertThat(confirmation.neverPromptSaved).isFalse()
        assertThat(f.vault.created).hasSize(1)
        val call = f.vault.created.single()
        assertThat(call.origin).isEqualTo(origin())
        assertThat(call.title).isEqualTo("Example login")
        assertThat(call.username).isEqualTo(USERNAME)
        assertThat(call.password).isEqualTo(PASSWORD)
        assertThat(call.nowEpochMillis).isEqualTo(4_242L)
        assertThat(f.vault.entries).hasSize(1)
        assertThat(f.vault.updated).isEmpty()
        assertThat(f.store.writes).isEqualTo(0)
    }

    @Test
    fun `save without a title falls back to the origin host as the entry title`() = runTest {
        val f = fixture()
        f.machine.offer(credential(title = "   "))

        f.machine.confirm()

        assertThat(f.vault.created.single().title).isEqualTo("example.com")
    }

    @Test
    fun `confirm on an update offer replaces the existing entry password only`() = runTest {
        val f = fixture()
        f.now = 7_777L
        f.vault.entries += entry(id = "entry-7", password = OLD_PASSWORD)
        f.vault.entries += entry(id = "entry-other", username = "bob@example.com", password = "bob-pass")
        f.machine.offer(credential())

        val state = f.machine.confirm()

        val confirmation = state as AutofillPromptState.Confirmation
        assertThat(confirmation.outcome).isEqualTo(AutofillConfirmationOutcome.UPDATED)
        assertThat(confirmation.neverPromptSaved).isFalse()
        assertThat(f.vault.created).isEmpty()
        val call = f.vault.updated.single()
        assertThat(call.origin).isEqualTo(origin())
        assertThat(call.entryId).isEqualTo("entry-7")
        assertThat(call.password).isEqualTo(PASSWORD)
        assertThat(call.nowEpochMillis).isEqualTo(7_777L)
        assertThat(f.vault.entries.first { it.id == "entry-7" }.password).isEqualTo(PASSWORD)
        assertThat(f.vault.entries.first { it.id == "entry-other" }.password).isEqualTo("bob-pass")
    }

    // ------------------------------------------------------------------ never prompt

    @Test
    fun `never prompt toggle is persisted with a successful save`() = runTest {
        val f = fixture()
        f.machine.offer(credential())
        val toggled = f.machine.setNeverPromptSelected(true) as AutofillPromptState.Offer
        assertThat(toggled.neverPromptSelected).isTrue()

        val state = f.machine.confirm()

        val confirmation = state as AutofillPromptState.Confirmation
        assertThat(confirmation.outcome).isEqualTo(AutofillConfirmationOutcome.SAVED)
        assertThat(confirmation.neverPromptSaved).isTrue()
        assertThat(f.store.suppressedKeys).containsExactly("https://example.com")
        // The suppression is honoured on the next offer for the same origin.
        val next = f.machine.offer(credential(password = "another-password"))
        assertThat(next).isEqualTo(AutofillOfferOutcome.SUPPRESSED_FOR_SITE)
        assertThat(f.machine.state.value).isEqualTo(AutofillPromptState.Idle)
    }

    @Test
    fun `never prompt toggle off does not persist suppression`() = runTest {
        val f = fixture()
        f.machine.offer(credential())
        f.machine.setNeverPromptSelected(true)
        f.machine.setNeverPromptSelected(false)

        val state = f.machine.confirm()

        assertThat((state as AutofillPromptState.Confirmation).neverPromptSaved).isFalse()
        assertThat(f.store.writes).isEqualTo(0)
        assertThat(f.store.suppressedKeys).isEmpty()
        // Still prompted next time (third login for the site); the stored credential has a
        // different password now, so the recovery offer is an update rather than a new save.
        assertThat(f.machine.offer(credential(password = "third-password")))
            .isEqualTo(AutofillOfferOutcome.OFFERED_UPDATE)
    }

    @Test
    fun `never prompt for site dismisses without saving and suppresses later offers`() = runTest {
        val f = fixture()
        f.machine.offer(credential())

        val state = f.machine.neverPromptForSite()

        val dismissed = state as AutofillPromptState.Dismissed
        assertThat(dismissed.reason).isEqualTo(AutofillDismissReason.NEVER_PROMPT)
        assertThat(dismissed.origin).isEqualTo("https://example.com")
        assertThat(dismissed.host).isEqualTo("example.com")
        assertThat(f.vault.created).isEmpty()
        assertThat(f.vault.updated).isEmpty()
        assertThat(f.store.suppressedKeys).containsExactly("https://example.com")

        val readsBefore = f.vault.entryReads
        val next = f.machine.offer(credential(password = "another-password"))
        assertThat(next).isEqualTo(AutofillOfferOutcome.SUPPRESSED_FOR_SITE)
        assertThat(f.machine.state.value).isEqualTo(AutofillPromptState.Idle)
        assertThat(f.vault.entryReads).isEqualTo(readsBefore)
    }

    @Test
    fun `suppression is keyed by exact origin including non-default port and scheme`() = runTest {
        val f = fixture()
        f.machine.offer(credential(origin = origin(port = 8443)))
        f.machine.neverPromptForSite()

        assertThat(f.store.suppressedKeys).containsExactly("https://example.com:8443")
        // The default-port origin is a different site and still prompts.
        assertThat(f.machine.offer(credential(origin = origin(port = 443))))
            .isEqualTo(AutofillOfferOutcome.OFFERED_SAVE)
        // And the suppressed 8443 origin stays suppressed.
        assertThat(f.machine.offer(credential(origin = origin(port = 8443), password = "x")))
            .isEqualTo(AutofillOfferOutcome.SUPPRESSED_FOR_SITE)
    }

    @Test
    fun `suppression store read failure fails closed and never prompts`() = runTest {
        val f = fixture()
        f.store.readThrows = true

        val outcome = f.machine.offer(credential())

        assertThat(outcome).isEqualTo(AutofillOfferOutcome.LOOKUP_FAILED)
        assertThat(f.machine.state.value).isEqualTo(AutofillPromptState.Idle)
        assertThat(f.vault.entryReads).isEqualTo(0)
        assertThat(f.vault.created).isEmpty()
    }

    @Test
    fun `suppression write failure on never prompt for site keeps the prompt recoverable`() = runTest {
        val f = fixture()
        f.machine.offer(credential())
        f.store.writeThrows = true

        val failedState = f.machine.neverPromptForSite()

        val failed = failedState as AutofillPromptState.Failed
        assertThat(failed.error).isEqualTo(AutofillPromptError.PREFERENCE_FAILED)
        assertThat(failed.offer.kind).isEqualTo(AutofillOfferKind.SAVE)
        assertThat(failed.offer.neverPromptSelected).isTrue()
        assertThat(f.store.suppressedKeys).isEmpty()
        assertThat(f.vault.created).isEmpty()

        f.store.writeThrows = false
        val retried = f.machine.retry()

        val dismissed = retried as AutofillPromptState.Dismissed
        assertThat(dismissed.reason).isEqualTo(AutofillDismissReason.NEVER_PROMPT)
        assertThat(f.store.suppressedKeys).containsExactly("https://example.com")
        assertThat(f.vault.created).isEmpty()
    }

    @Test
    fun `suppression write failure after a successful save keeps the saved credential`() = runTest {
        val f = fixture()
        f.machine.offer(credential())
        f.machine.setNeverPromptSelected(true)
        f.store.writeThrows = true

        val state = f.machine.confirm()

        val confirmation = state as AutofillPromptState.Confirmation
        assertThat(confirmation.outcome).isEqualTo(AutofillConfirmationOutcome.SAVED)
        assertThat(confirmation.neverPromptSaved).isFalse()
        assertThat(f.vault.created).hasSize(1)
        assertThat(f.store.suppressedKeys).isEmpty()
    }

    @Test
    fun `toggle has no effect outside an open offer`() = runTest {
        val f = fixture()
        assertThat(f.machine.setNeverPromptSelected(true)).isEqualTo(AutofillPromptState.Idle)

        f.machine.offer(credential())
        f.machine.confirm()
        val confirmed = f.machine.state.value
        assertThat(f.machine.setNeverPromptSelected(true)).isEqualTo(confirmed)
    }

    @Test
    fun `toggle on a failed offer keeps the error and updates the offer flag`() = runTest {
        val f = fixture()
        f.machine.offer(credential())
        f.vault.createFailure = AutofillPromptError.SAVE_FAILED
        f.machine.confirm()

        val toggled = f.machine.setNeverPromptSelected(true) as AutofillPromptState.Failed

        assertThat(toggled.error).isEqualTo(AutofillPromptError.SAVE_FAILED)
        assertThat(toggled.offer.neverPromptSelected).isTrue()
    }

    // ------------------------------------------------------------------ dismiss / reset

    @Test
    fun `dismiss from an offer records a user dismissal without writing or persisting`() = runTest {
        val f = fixture()
        f.machine.offer(credential())

        val state = f.machine.dismiss()

        val dismissed = state as AutofillPromptState.Dismissed
        assertThat(dismissed.reason).isEqualTo(AutofillDismissReason.USER)
        assertThat(dismissed.origin).isEqualTo("https://example.com")
        assertThat(f.vault.created).isEmpty()
        assertThat(f.vault.updated).isEmpty()
        assertThat(f.store.writes).isEqualTo(0)
        // The site still prompts on a later offer.
        assertThat(f.machine.offer(credential())).isEqualTo(AutofillOfferOutcome.OFFERED_SAVE)
    }

    @Test
    fun `dismiss from a failed offer records a user dismissal`() = runTest {
        val f = fixture()
        f.machine.offer(credential())
        f.vault.createFailure = AutofillPromptError.SAVE_FAILED
        f.machine.confirm()

        val dismissed = f.machine.dismiss() as AutofillPromptState.Dismissed

        assertThat(dismissed.reason).isEqualTo(AutofillDismissReason.USER)
        assertThat(dismissed.origin).isEqualTo("https://example.com")
    }

    @Test
    fun `dismiss acknowledges a confirmation or dismissal back to idle`() = runTest {
        val f = fixture()
        f.machine.offer(credential())
        f.machine.confirm()

        assertThat(f.machine.dismiss()).isEqualTo(AutofillPromptState.Idle)
        assertThat(f.machine.dismiss()).isEqualTo(AutofillPromptState.Idle)
        assertThat(f.vault.created).hasSize(1)
    }

    @Test
    fun `reset drops the pending prompt and makes a late confirm a no-op`() = runTest {
        val f = fixture()
        f.machine.offer(credential())

        assertThat(f.machine.reset()).isEqualTo(AutofillPromptState.Idle)
        assertThat(f.machine.confirm()).isEqualTo(AutofillPromptState.Idle)
        assertThat(f.vault.created).isEmpty()
        assertThat(f.vault.updated).isEmpty()
        assertThat(f.machine.offer(credential())).isEqualTo(AutofillOfferOutcome.OFFERED_SAVE)
    }

    @Test
    fun `new offer replaces a confirmation and an open prompt`() = runTest {
        val f = fixture()
        f.machine.offer(credential())
        f.machine.confirm()
        assertThat(f.machine.state.value).isInstanceOf(AutofillPromptState.Confirmation::class.java)

        val outcome = f.machine.offer(credential(username = "bob@example.com", password = "bob-pass"))

        assertThat(outcome).isEqualTo(AutofillOfferOutcome.OFFERED_SAVE)
        val offer = f.machine.state.value as AutofillPromptState.Offer
        assertThat(offer.username).isEqualTo("bob@example.com")
    }

    // ------------------------------------------------------------------ in-flight write

    @Test
    fun `submitting blocks new offers and dismiss until the write finishes`() = runTest {
        val f = fixture()
        val gate = CompletableDeferred<Unit>()
        f.vault.createGate = gate
        f.machine.offer(credential())

        val job = launch { f.machine.confirm() }
        runCurrent()

        val submitting = f.machine.state.value as AutofillPromptState.Submitting
        assertThat(submitting.kind).isEqualTo(AutofillOfferKind.SAVE)
        assertThat(submitting.origin).isEqualTo("https://example.com")
        assertThat(submitting.maskedPassword).isEqualTo(AUTOFILL_PROMPT_PASSWORD_MASK)
        assertThat(f.machine.offer(credential(origin = origin(host = "other.example"))))
            .isEqualTo(AutofillOfferOutcome.BUSY)
        assertThat(f.machine.dismiss()).isEqualTo(submitting)
        assertThat(f.machine.reset()).isEqualTo(submitting)
        assertThat(f.machine.setNeverPromptSelected(true)).isEqualTo(submitting)
        assertThat(f.machine.confirm()).isEqualTo(submitting)

        gate.complete(Unit)
        job.join()

        assertThat(f.machine.state.value).isInstanceOf(AutofillPromptState.Confirmation::class.java)
        assertThat(f.vault.created).hasSize(1)
    }

    // ------------------------------------------------------------------ vault lock recovery

    @Test
    fun `locked vault shows a recoverable error and retry re-resolves save or update after unlock`() = runTest {
        val f = fixture()
        f.vault.locked = true

        val outcome = f.machine.offer(credential())

        assertThat(outcome).isEqualTo(AutofillOfferOutcome.VAULT_LOCKED)
        val locked = f.machine.state.value as AutofillPromptState.Failed
        assertThat(locked.error).isEqualTo(AutofillPromptError.VAULT_LOCKED)
        assertThat(locked.offer.username).isEqualTo(USERNAME)
        assertThat(f.vault.entryReads).isEqualTo(0)

        // Confirming while still locked keeps the recoverable locked state.
        val stillLocked = f.machine.confirm() as AutofillPromptState.Failed
        assertThat(stillLocked.error).isEqualTo(AutofillPromptError.VAULT_LOCKED)
        assertThat(f.vault.created).isEmpty()

        // Unlock; the credential now matches an existing entry, so retry resolves to UPDATE.
        f.vault.locked = false
        f.vault.entries += entry(id = "entry-9", password = OLD_PASSWORD)

        val resolved = f.machine.retry()

        val offer = resolved as AutofillPromptState.Offer
        assertThat(offer.kind).isEqualTo(AutofillOfferKind.UPDATE)
        assertThat(offer.existingEntryId).isEqualTo("entry-9")
        assertThat(offer.neverPromptSelected).isFalse()

        val confirmed = f.machine.confirm() as AutofillPromptState.Confirmation
        assertThat(confirmed.outcome).isEqualTo(AutofillConfirmationOutcome.UPDATED)
        assertThat(f.vault.updated.single().entryId).isEqualTo("entry-9")
        assertThat(f.vault.created).isEmpty()
    }

    @Test
    fun `locked vault after retry with no existing entry resolves to a fresh save offer`() = runTest {
        val f = fixture()
        f.vault.locked = true
        f.machine.offer(credential())

        f.vault.locked = false
        val resolved = f.machine.confirm()

        val offer = resolved as AutofillPromptState.Offer
        assertThat(offer.kind).isEqualTo(AutofillOfferKind.SAVE)
        assertThat(f.vault.created).isEmpty()
        assertThat(f.machine.confirm()).isInstanceOf(AutofillPromptState.Confirmation::class.java)
        assertThat(f.vault.created).hasSize(1)
    }

    @Test
    fun `vault locked at confirm time keeps the offer retryable`() = runTest {
        val f = fixture()
        f.machine.offer(credential())
        f.vault.locked = true

        val failed = f.machine.confirm() as AutofillPromptState.Failed
        assertThat(failed.error).isEqualTo(AutofillPromptError.VAULT_LOCKED)
        assertThat(failed.offer.kind).isEqualTo(AutofillOfferKind.SAVE)
        assertThat(f.vault.created).isEmpty()

        f.vault.locked = false
        // confirm on a resolution-class failure re-resolves first ...
        val resolved = f.machine.confirm()
        assertThat(resolved).isInstanceOf(AutofillPromptState.Offer::class.java)
        // ... and the next confirm writes.
        val confirmed = f.machine.confirm()
        assertThat((confirmed as AutofillPromptState.Confirmation).outcome)
            .isEqualTo(AutofillConfirmationOutcome.SAVED)
    }

    @Test
    fun `lock check failure at offer is recoverable through retry`() = runTest {
        val f = fixture()
        f.vault.lockCheckThrows = true

        assertThat(f.machine.offer(credential())).isEqualTo(AutofillOfferOutcome.LOOKUP_FAILED)
        val failed = f.machine.state.value as AutofillPromptState.Failed
        assertThat(failed.error).isEqualTo(AutofillPromptError.LOOKUP_FAILED)

        f.vault.lockCheckThrows = false
        assertThat(f.machine.retry()).isInstanceOf(AutofillPromptState.Offer::class.java)
    }

    @Test
    fun `lock check failure at confirm keeps the offer retryable and writes nothing`() = runTest {
        val f = fixture()
        f.machine.offer(credential())
        f.vault.lockCheckThrows = true

        val failed = f.machine.confirm() as AutofillPromptState.Failed

        assertThat(failed.error).isEqualTo(AutofillPromptError.LOOKUP_FAILED)
        assertThat(f.vault.created).isEmpty()
        assertThat(f.vault.updated).isEmpty()
    }

    // ------------------------------------------------------------------ lookup failure recovery

    @Test
    fun `entry lookup failure at offer is recoverable through retry`() = runTest {
        val f = fixture()
        f.vault.entriesThrows = true

        assertThat(f.machine.offer(credential())).isEqualTo(AutofillOfferOutcome.LOOKUP_FAILED)
        val failed = f.machine.state.value as AutofillPromptState.Failed
        assertThat(failed.error).isEqualTo(AutofillPromptError.LOOKUP_FAILED)
        assertThat(failed.offer.username).isEqualTo(USERNAME)

        f.vault.entriesThrows = false
        f.vault.entries += entry(password = OLD_PASSWORD)
        val resolved = f.machine.retry()
        assertThat(resolved).isInstanceOf(AutofillPromptState.Offer::class.java)
        assertThat((resolved as AutofillPromptState.Offer).kind).isEqualTo(AutofillOfferKind.UPDATE)
    }

    // ------------------------------------------------------------------ write failure recovery

    @Test
    fun `save failure keeps the prompt recoverable and retry writes once`() = runTest {
        val f = fixture()
        f.machine.offer(credential())
        f.vault.createFailure = AutofillPromptError.SAVE_FAILED

        val failed = f.machine.confirm() as AutofillPromptState.Failed

        assertThat(failed.error).isEqualTo(AutofillPromptError.SAVE_FAILED)
        assertThat(failed.offer.kind).isEqualTo(AutofillOfferKind.SAVE)
        assertThat(failed.offer.origin).isEqualTo("https://example.com")
        assertThat(failed.offer.username).isEqualTo(USERNAME)
        assertThat(f.vault.entries).isEmpty()

        f.vault.createFailure = null
        val retried = f.machine.retry()

        val confirmation = retried as AutofillPromptState.Confirmation
        assertThat(confirmation.outcome).isEqualTo(AutofillConfirmationOutcome.SAVED)
        assertThat(f.vault.created).hasSize(2) // one failed attempt recorded, one successful
        assertThat(f.vault.entries).hasSize(1)
    }

    @Test
    fun `thrown save failure becomes a recoverable save error`() = runTest {
        val f = fixture()
        f.machine.offer(credential())
        f.vault.createThrows = true

        val failed = f.machine.confirm() as AutofillPromptState.Failed

        assertThat(failed.error).isEqualTo(AutofillPromptError.SAVE_FAILED)
        assertThat(f.vault.entries).isEmpty()
    }

    @Test
    fun `update failure keeps the prompt recoverable and retry updates`() = runTest {
        val f = fixture()
        f.vault.entries += entry(id = "entry-1", password = OLD_PASSWORD)
        f.machine.offer(credential())
        f.vault.updateFailure = AutofillPromptError.UPDATE_FAILED

        val failed = f.machine.confirm() as AutofillPromptState.Failed

        assertThat(failed.error).isEqualTo(AutofillPromptError.UPDATE_FAILED)
        assertThat(failed.offer.kind).isEqualTo(AutofillOfferKind.UPDATE)
        assertThat(failed.offer.existingEntryId).isEqualTo("entry-1")
        assertThat(f.vault.entries.single().password).isEqualTo(OLD_PASSWORD)

        f.vault.updateFailure = null
        val retried = f.machine.retry()

        assertThat((retried as AutofillPromptState.Confirmation).outcome)
            .isEqualTo(AutofillConfirmationOutcome.UPDATED)
        assertThat(f.vault.entries.single().password).isEqualTo(PASSWORD)
    }

    @Test
    fun `thrown update failure becomes a recoverable update error`() = runTest {
        val f = fixture()
        f.vault.entries += entry(password = OLD_PASSWORD)
        f.machine.offer(credential())
        f.vault.updateThrows = true

        val failed = f.machine.confirm() as AutofillPromptState.Failed

        assertThat(failed.error).isEqualTo(AutofillPromptError.UPDATE_FAILED)
        assertThat(f.vault.entries.single().password).isEqualTo(OLD_PASSWORD)
    }

    @Test
    fun `missing update entry becomes retryable and retry resolves to a new save`() = runTest {
        val f = fixture()
        f.vault.entries += entry(id = "entry-deleted", password = OLD_PASSWORD)
        f.machine.offer(credential())
        f.vault.entries.clear()
        f.vault.updateFailure = AutofillPromptError.ENTRY_NOT_FOUND

        val failed = f.machine.confirm() as AutofillPromptState.Failed

        assertThat(failed.error).isEqualTo(AutofillPromptError.ENTRY_NOT_FOUND)
        assertThat(failed.offer.kind).isEqualTo(AutofillOfferKind.UPDATE)

        f.vault.updateFailure = null
        val resolved = f.machine.retry()

        val offer = resolved as AutofillPromptState.Offer
        assertThat(offer.kind).isEqualTo(AutofillOfferKind.SAVE)
        assertThat(offer.existingEntryId).isNull()
        val confirmed = f.machine.confirm() as AutofillPromptState.Confirmation
        assertThat(confirmed.outcome).isEqualTo(AutofillConfirmationOutcome.SAVED)
    }

    @Test
    fun `port failure tokens are normalised to the kind's own error`() = runTest {
        val f = fixture()
        f.machine.offer(credential())
        f.vault.createFailure = AutofillPromptError.UPDATE_FAILED

        val failed = f.machine.confirm() as AutofillPromptState.Failed

        assertThat(failed.error).isEqualTo(AutofillPromptError.SAVE_FAILED)
    }

    @Test
    fun `origin ineligibility reported by the write port stays retryable`() = runTest {
        val f = fixture()
        f.machine.offer(credential())
        f.vault.createFailure = AutofillPromptError.ORIGIN_NOT_ELIGIBLE

        val failed = f.machine.confirm() as AutofillPromptState.Failed

        assertThat(failed.error).isEqualTo(AutofillPromptError.ORIGIN_NOT_ELIGIBLE)
        val resolved = f.machine.confirm()
        assertThat(resolved).isInstanceOf(AutofillPromptState.Offer::class.java)
    }

    @Test
    fun `retry on a non-failed state is a no-op`() = runTest {
        val f = fixture()
        assertThat(f.machine.retry()).isEqualTo(AutofillPromptState.Idle)

        f.machine.offer(credential())
        val offer = f.machine.state.value
        assertThat(f.machine.retry()).isEqualTo(offer)
        assertThat(f.vault.created).isEmpty()
    }

    // ------------------------------------------------------------------ redaction

    @Test
    fun `no prompt state snapshot ever contains the plaintext password`() = runTest {
        val f = fixture()
        val secretPassword = "Zq9-topsecret-P@ssw0rd-77"
        val states = mutableListOf<AutofillPromptState>()

        fun record() {
            states += f.machine.state.value
        }

        f.machine.offer(credential(password = secretPassword))
        record()

        f.vault.createFailure = AutofillPromptError.SAVE_FAILED
        f.machine.confirm()
        record()

        f.vault.createFailure = null
        f.machine.setNeverPromptSelected(true)
        f.machine.confirm()
        record()

        f.machine.offer(credential(password = secretPassword, username = "bob@example.com"))
        record()
        f.machine.neverPromptForSite()
        record()

        assertThat(states).isNotEmpty()
        for (state in states) {
            assertThat(state.toString()).doesNotContain(secretPassword)
            assertThat(allStringsIn(state)).doesNotContain(secretPassword)
        }
        // The password reached the vault port only.
        assertThat(f.vault.created.first().password).isEqualTo(secretPassword)
    }

    @Test
    fun `offer submitting and failed toString redact the username`() = runTest {
        val f = fixture()
        val username = "alice.secret@example.com"
        f.machine.offer(credential(username = username))
        val offer = f.machine.state.value
        assertThat(offer.toString()).doesNotContain(username)
        assertThat(offer.toString()).contains("<redacted>")
        assertThat(offer.toString()).doesNotContain(PASSWORD)

        f.vault.createFailure = AutofillPromptError.SAVE_FAILED
        val failed = f.machine.confirm()
        assertThat(failed.toString()).doesNotContain(username)
        assertThat(failed.toString()).doesNotContain(PASSWORD)

        f.vault.createFailure = null
        val confirmation = f.machine.retry() as AutofillPromptState.Confirmation
        assertThat(confirmation.toString()).doesNotContain(username)
        assertThat(confirmation.toString()).doesNotContain(PASSWORD)

        val submitting = AutofillPromptState.Submitting(
            kind = AutofillOfferKind.SAVE,
            origin = "https://example.com",
            host = "example.com",
            username = username,
        )
        assertThat(submitting.toString()).doesNotContain(username)
        assertThat(submitting.toString()).contains("<redacted>")
    }

    @Test
    fun `credential toString redacts username password and title`() {
        val cred = credential(title = "Secret Recovery Title")

        val rendered = cred.toString()

        assertThat(rendered).doesNotContain(USERNAME)
        assertThat(rendered).doesNotContain(PASSWORD)
        assertThat(rendered).doesNotContain("Secret Recovery Title")
        assertThat(rendered).contains("<redacted>")
        assertThat(cred.maskedPassword).isEqualTo(AUTOFILL_PROMPT_PASSWORD_MASK)
        assertThat(cred.maskedPassword).doesNotContain(PASSWORD)
    }

    @Test
    fun `credential equality and hashing never expose the password but compare it safely`() {
        val first = credential(password = "first-secret")
        val same = credential(password = "first-secret")
        val other = credential(password = "other-secret")

        assertThat(first).isEqualTo(same)
        assertThat(first.hashCode()).isEqualTo(same.hashCode())
        assertThat(first).isNotEqualTo(other)
        assertThat(first.hasPassword).isTrue()
        assertThat(credential(password = "").hasPassword).isFalse()
    }

    @Test
    fun `state classes carry no password field and only the fixed mask`() = runTest {
        val f = fixture()
        f.machine.offer(credential())
        val offer = f.machine.state.value as AutofillPromptState.Offer
        assertThat(offer.maskedPassword).isEqualTo(AUTOFILL_PROMPT_PASSWORD_MASK)
        assertThat(allStringsIn(offer)).contains(AUTOFILL_PROMPT_PASSWORD_MASK)
        assertThat(allStringsIn(offer)).doesNotContain(PASSWORD)
    }

    // ------------------------------------------------------------------ helpers

    /** Recursively collects every String reachable from [value]'s instance fields. */
    private fun allStringsIn(value: Any): List<String> {
        val seen = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        val out = mutableListOf<String>()
        fun visit(current: Any) {
            if (!seen.add(current)) return
            when (current) {
                is String -> out += current
                is Number, is Boolean, is Char, is Enum<*> -> Unit
                is Iterable<*> -> current.forEach { item -> item?.let(::visit) }
                is Map<*, *> -> current.forEach { (k, v) ->
                    k?.let(::visit)
                    v?.let(::visit)
                }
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

    private companion object {
        const val USERNAME = "alice@example.com"
        const val PASSWORD = "n3w-P@ssw0rd!-xyz"
        const val OLD_PASSWORD = "0ld-P@ssw0rd!-abc"
    }
}
