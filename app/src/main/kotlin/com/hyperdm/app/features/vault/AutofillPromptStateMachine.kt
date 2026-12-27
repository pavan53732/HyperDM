package com.hyperdm.app.features.vault

import com.hyperdm.browser.autofill.AutofillOrigin
import com.hyperdm.browser.autofill.AutofillOriginPolicy
import com.hyperdm.browser.autofill.AutofillResult
import com.hyperdm.core.vault.VaultEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pure prompt state machine for the browser save/update password prompt (catalog 2.13.3,
 * worker W13-08).
 *
 * ## Security invariants
 *
 *  - The plaintext password never enters any [AutofillPromptState]: the pending
 *    [AutofillPromptCredential] is held in a private field and is only read when the injected
 *    [AutofillPromptVaultPort] is called, or dropped when the prompt closes.
 *  - Only an exact, normalized HTTPS origin (same scheme/host/port as the page that captured
 *    the credential, per the W13-07 [AutofillOriginPolicy]) can be offered, saved, updated or
 *    added to the never-prompt store. An insecure or irregular origin is refused before any
 *    store or vault call.
 *  - Nothing is logged; every state's `toString()` redacts the username and only ever renders
 *    the fixed [AUTOFILL_PROMPT_PASSWORD_MASK].
 *
 * ## Flow
 *
 * ```
 * Idle ── offer() ──► Offer(SAVE | UPDATE) ── confirm() ──► Submitting ──► Confirmation
 *                          │  ▲                                  │
 *                          │  └──────── retry() / confirm() ◄── Failed (write error)
 *                          ├── neverPromptForSite() ──► Dismissed(NEVER_PROMPT)
 *                          └── dismiss() ────────────► Dismissed(USER)
 * Offer ── confirm() while vault locked / lookup broken ──► Failed(VAULT_LOCKED | LOOKUP_FAILED)
 * Failed(resolution error) ── confirm()/retry() ──► re-resolves (Offer, ALREADY_SAVED, ...)
 * ```
 *
 * Methods are `suspend` and not internally synchronized: call them from a single confined
 * scope (for example the host ViewModel's `viewModelScope`) so offers, toggles and confirmations
 * never interleave.
 */
class AutofillPromptStateMachine(
    private val vault: AutofillPromptVaultPort,
    private val neverPromptStore: AutofillNeverPromptStore,
    private val originPolicy: AutofillOriginPolicy = AutofillOriginPolicy(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val mutableState = MutableStateFlow<AutofillPromptState>(AutofillPromptState.Idle)

    /** Observable prompt state for the host to render with `AutofillPromptSheet`. */
    val state: StateFlow<AutofillPromptState> = mutableState.asStateFlow()

    /** The single pending credential; never exposed in state, logs or `toString()`. */
    private var pending: AutofillPromptCredential? = null

    /**
     * Offers a credential captured from a submitted form on [AutofillPromptCredential.origin].
     *
     * Suppression, vault lock, exact-origin matching and the save-vs-update decision are all
     * resolved here. While a write is in flight (`Submitting`) the offer is ignored with
     * [AutofillOfferOutcome.BUSY]. An insecure origin returns [AutofillOfferOutcome.INSECURE_ORIGIN]
     * and leaves the current state untouched; nothing is persisted.
     */
    suspend fun offer(credential: AutofillPromptCredential): AutofillOfferOutcome {
        if (mutableState.value is AutofillPromptState.Submitting) return AutofillOfferOutcome.BUSY
        if (!isValidCredential(credential)) return AutofillOfferOutcome.INVALID_CREDENTIAL
        val origin = eligibleOrigin(credential.origin) ?: return AutofillOfferOutcome.INSECURE_ORIGIN
        pending = credential
        return resolveOffer(credential, origin)
    }

    /**
     * Toggles the "Never prompt for this site" choice on the current offer. The choice is
     * local until [confirm] persists it together with the saved credential, or
     * [neverPromptForSite] persists it immediately without saving. No-op outside an offer.
     */
    fun setNeverPromptSelected(selected: Boolean): AutofillPromptState {
        val current = mutableState.value
        val next = when (current) {
            is AutofillPromptState.Offer -> current.copy(neverPromptSelected = selected)
            is AutofillPromptState.Failed -> current.copy(offer = current.offer.copy(neverPromptSelected = selected))
            else -> current
        }
        mutableState.value = next
        return next
    }

    /**
     * Performs the pending offer's primary action: Save (new credential) for a [AutofillOfferKind.SAVE]
     * offer, Update (replace the existing credential's password) for [AutofillOfferKind.UPDATE].
     *
     * When the current state is a [AutofillPromptState.Failed] with a resolution-class error
     * (vault locked, lookup failed, entry disappeared, origin ineligible) this first re-resolves
     * the pending credential against the vault, exactly like [retry]. Write-class failures
     * (save failed, update failed) are retried with the same offer.
     *
     * If the offer's never-prompt toggle is checked, the site suppression is persisted after the
     * credential write succeeds; a suppression-store failure does not lose the saved credential
     * and is reported as `Confirmation.neverPromptSaved == false`.
     */
    suspend fun confirm(): AutofillPromptState {
        val current = mutableState.value
        val offer = when (current) {
            is AutofillPromptState.Offer -> current
            is AutofillPromptState.Failed -> {
                if (current.error.isResolutionError()) return retry()
                current.offer
            }
            else -> return current
        }
        val credential = pending ?: run {
            val failed = AutofillPromptState.Failed(offer, AutofillPromptError.LOOKUP_FAILED)
            mutableState.value = failed
            return failed
        }
        val origin = eligibleOrigin(credential.origin) ?: run {
            val failed = AutofillPromptState.Failed(offer, AutofillPromptError.ORIGIN_NOT_ELIGIBLE)
            mutableState.value = failed
            return failed
        }
        mutableState.value = AutofillPromptState.Submitting(
            kind = offer.kind,
            origin = offer.origin,
            host = offer.host,
            username = offer.username,
            maskedPassword = AUTOFILL_PROMPT_PASSWORD_MASK,
            existingEntryId = offer.existingEntryId,
            neverPromptSelected = offer.neverPromptSelected,
        )
        return performWrite(offer, credential, origin)
    }

    /**
     * Persists the never-prompt-for-site preference for the pending offer's exact origin and
     * closes the prompt without saving the credential ([AutofillDismissReason.NEVER_PROMPT]).
     * A store failure keeps the offer recoverable as [AutofillPromptError.PREFERENCE_FAILED].
     */
    suspend fun neverPromptForSite(): AutofillPromptState {
        val current = mutableState.value
        val offer = when (current) {
            is AutofillPromptState.Offer -> current
            is AutofillPromptState.Failed -> current.offer
            else -> return current
        }
        val credential = pending ?: return current
        val origin = eligibleOrigin(credential.origin) ?: run {
            val failed = AutofillPromptState.Failed(offer, AutofillPromptError.ORIGIN_NOT_ELIGIBLE)
            mutableState.value = failed
            return failed
        }
        val persisted = persistSuppression(origin)
        return if (persisted) {
            pending = null
            val dismissed = AutofillPromptState.Dismissed(
                origin = origin.toUrlString(),
                host = origin.host,
                reason = AutofillDismissReason.NEVER_PROMPT,
            )
            mutableState.value = dismissed
            dismissed
        } else {
            val failed = AutofillPromptState.Failed(
                offer.copy(neverPromptSelected = true),
                AutofillPromptError.PREFERENCE_FAILED,
            )
            mutableState.value = failed
            failed
        }
    }

    /**
     * Retries the failed step that produced the current [AutofillPromptState.Failed].
     * Resolution-class errors re-resolve the pending credential (lock state, suppression,
     * existing entries) through [offer]; save/update failures re-run [confirm]; a preference
     * failure re-runs [neverPromptForSite]. No-op in any other state.
     */
    suspend fun retry(): AutofillPromptState {
        val current = mutableState.value
        if (current !is AutofillPromptState.Failed) return current
        return when (current.error) {
            AutofillPromptError.VAULT_LOCKED,
            AutofillPromptError.LOOKUP_FAILED,
            AutofillPromptError.ENTRY_NOT_FOUND,
            AutofillPromptError.ORIGIN_NOT_ELIGIBLE,
            -> {
                val credential = pending ?: run {
                    pending = null
                    mutableState.value = AutofillPromptState.Idle
                    return AutofillPromptState.Idle
                }
                offer(credential)
                mutableState.value
            }

            AutofillPromptError.SAVE_FAILED,
            AutofillPromptError.UPDATE_FAILED,
            -> confirm()

            AutofillPromptError.PREFERENCE_FAILED -> neverPromptForSite()
        }
    }

    /**
     * Closes the prompt without saving: an open offer (or its failed state) becomes
     * [AutofillPromptState.Dismissed] with [AutofillDismissReason.USER], and a pending
     * confirmation or dismissal is acknowledged back to [AutofillPromptState.Idle]. Ignored while
     * a write is in flight so the in-flight result is never lost.
     */
    fun dismiss(): AutofillPromptState {
        val current = mutableState.value
        val next = when (current) {
            is AutofillPromptState.Offer ->
                AutofillPromptState.Dismissed(current.origin, current.host, AutofillDismissReason.USER)

            is AutofillPromptState.Failed ->
                AutofillPromptState.Dismissed(current.offer.origin, current.offer.host, AutofillDismissReason.USER)

            is AutofillPromptState.Confirmation,
            is AutofillPromptState.Dismissed,
            -> AutofillPromptState.Idle

            is AutofillPromptState.Idle,
            is AutofillPromptState.Submitting,
            -> current
        }
        if (next !== current && next is AutofillPromptState.Idle) pending = null
        if (next is AutofillPromptState.Dismissed) pending = null
        mutableState.value = next
        return next
    }

    /**
     * Host-driven reset (for example on tab close or navigation): drops the pending credential
     * and returns to [AutofillPromptState.Idle]. Ignored while a write is in flight; call it
     * again after the confirmation arrives.
     */
    fun reset(): AutofillPromptState {
        if (mutableState.value is AutofillPromptState.Submitting) return mutableState.value
        pending = null
        mutableState.value = AutofillPromptState.Idle
        return AutofillPromptState.Idle
    }

    // ---------------------------------------------------------------- internals

    private fun isValidCredential(credential: AutofillPromptCredential): Boolean {
        val username = credential.username
        if (username.length > AutofillPromptLimits.MAX_USERNAME_CHARS) return false
        if (username.any { it.isISOControl() }) return false
        val password = credential.revealPassword()
        if (password.isEmpty()) return false
        if (password.length > AutofillPromptLimits.MAX_PASSWORD_CHARS) return false
        val title = credential.title
        if (title.length > AutofillPromptLimits.MAX_TITLE_CHARS) return false
        if (title.any { it.isISOControl() }) return false
        return credential.tabId.length <= MAX_TAB_ID_CHARS
    }

    /**
     * Re-validates the origin through the W13-07 policy: the origin must be HTTPS and must
     * round-trip through [AutofillOriginPolicy.pageOrigin] with the same host and port. Returns
     * the canonical origin, or `null` when the origin is not eligible.
     */
    private fun eligibleOrigin(origin: AutofillOrigin): AutofillOrigin? {
        if (!origin.isSecure || origin.scheme != "https") return null
        if (origin.host.isEmpty() || origin.port !in 1..65535) return null
        val parsed = when (val result = originPolicy.pageOrigin(origin.toUrlString())) {
            is AutofillResult.Success -> result.value
            is AutofillResult.Failure -> return null
        }
        if (parsed.scheme != "https" || parsed.host != origin.host || parsed.port != origin.port) return null
        return parsed
    }

    private suspend fun resolveOffer(
        credential: AutofillPromptCredential,
        origin: AutofillOrigin,
    ): AutofillOfferOutcome {
        // 1. Never-prompt-for-site suppression. A failing store fails closed: no prompt is shown.
        val suppressed = try {
            neverPromptStore.isSuppressed(origin.toUrlString())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            pending = null
            mutableState.value = AutofillPromptState.Idle
            return AutofillOfferOutcome.LOOKUP_FAILED
        }
        if (suppressed) {
            pending = null
            mutableState.value = AutofillPromptState.Idle
            return AutofillOfferOutcome.SUPPRESSED_FOR_SITE
        }

        // 2. Lock gate: never read or offer entries from a locked vault.
        val locked = try {
            vault.isLocked()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failed = AutofillPromptState.Failed(
                baseOffer(AutofillOfferKind.SAVE, origin, credential),
                AutofillPromptError.LOOKUP_FAILED,
            )
            mutableState.value = failed
            return AutofillOfferOutcome.LOOKUP_FAILED
        }
        if (locked) {
            // The save-vs-update kind is unknowable while locked; retry()/confirm() re-resolve.
            mutableState.value = AutofillPromptState.Failed(
                baseOffer(AutofillOfferKind.SAVE, origin, credential),
                AutofillPromptError.VAULT_LOCKED,
            )
            return AutofillOfferOutcome.VAULT_LOCKED
        }

        // 3. Exact-origin entries only: the port filters, and the policy is re-applied here.
        val entries = try {
            vault.entriesForOrigin(origin)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            mutableState.value = AutofillPromptState.Failed(
                baseOffer(AutofillOfferKind.SAVE, origin, credential),
                AutofillPromptError.LOOKUP_FAILED,
            )
            return AutofillOfferOutcome.LOOKUP_FAILED
        }
        val exactEntries = entries.filter { originPolicy.entryMatchesOrigin(it.site, origin) }
        val existing = exactEntries
            .filter { it.username.trim() == credential.username.trim() }
            .sortedWith(compareByDescending<VaultEntry> { it.updatedAtEpochMillis }.thenBy { it.id })
            .firstOrNull()

        if (existing == null) {
            mutableState.value = baseOffer(AutofillOfferKind.SAVE, origin, credential)
            return AutofillOfferOutcome.OFFERED_SAVE
        }
        if (credential.passwordMatches(existing.password)) {
            // Same origin, same username, same password: already saved, nothing to ask.
            pending = null
            mutableState.value = AutofillPromptState.Idle
            return AutofillOfferOutcome.ALREADY_SAVED
        }
        mutableState.value = baseOffer(
            kind = AutofillOfferKind.UPDATE,
            origin = origin,
            credential = credential,
            existingEntryId = existing.id,
            existingTitle = existing.title,
        )
        return AutofillOfferOutcome.OFFERED_UPDATE
    }

    private suspend fun performWrite(
        offer: AutofillPromptState.Offer,
        credential: AutofillPromptCredential,
        origin: AutofillOrigin,
    ): AutofillPromptState {
        val locked = try {
            vault.isLocked()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Unknown lock state: do not write; the error is resolution-class so retry re-checks.
            val failed = AutofillPromptState.Failed(offer, AutofillPromptError.LOOKUP_FAILED)
            mutableState.value = failed
            return failed
        }
        if (locked) {
            val failed = AutofillPromptState.Failed(offer, AutofillPromptError.VAULT_LOCKED)
            mutableState.value = failed
            return failed
        }
        val writeResult: AutofillVaultWriteResult = try {
            when (offer.kind) {
                AutofillOfferKind.SAVE -> vault.createEntry(
                    origin = origin,
                    title = credential.title.trim().ifEmpty { origin.host },
                    username = credential.username,
                    password = credential.revealPassword(),
                    nowEpochMillis = clock(),
                )

                AutofillOfferKind.UPDATE -> {
                    val entryId = offer.existingEntryId
                    if (entryId.isNullOrBlank()) {
                        val failed = AutofillPromptState.Failed(offer, AutofillPromptError.ENTRY_NOT_FOUND)
                        mutableState.value = failed
                        return failed
                    }
                    vault.updateEntryPassword(
                        origin = origin,
                        entryId = entryId,
                        password = credential.revealPassword(),
                        nowEpochMillis = clock(),
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AutofillVaultWriteResult.Failure(
                if (offer.kind == AutofillOfferKind.SAVE) AutofillPromptError.SAVE_FAILED
                else AutofillPromptError.UPDATE_FAILED,
            )
        }
        return when (writeResult) {
            is AutofillVaultWriteResult.Failure -> {
                val failed = AutofillPromptState.Failed(offer, normalizeWriteError(offer.kind, writeResult.error))
                mutableState.value = failed
                failed
            }

            is AutofillVaultWriteResult.Success -> {
                val neverPromptSaved = if (offer.neverPromptSelected) persistSuppression(origin) else false
                pending = null
                val confirmation = AutofillPromptState.Confirmation(
                    outcome = if (offer.kind == AutofillOfferKind.SAVE) AutofillConfirmationOutcome.SAVED
                    else AutofillConfirmationOutcome.UPDATED,
                    origin = origin.toUrlString(),
                    host = origin.host,
                    username = offer.username,
                    neverPromptSaved = neverPromptSaved,
                )
                mutableState.value = confirmation
                confirmation
            }
        }
    }

    private fun normalizeWriteError(kind: AutofillOfferKind, error: AutofillPromptError): AutofillPromptError {
        if (error == AutofillPromptError.VAULT_LOCKED || error == AutofillPromptError.ORIGIN_NOT_ELIGIBLE) return error
        if (kind == AutofillOfferKind.UPDATE && error == AutofillPromptError.ENTRY_NOT_FOUND) return error
        return if (kind == AutofillOfferKind.SAVE) AutofillPromptError.SAVE_FAILED else AutofillPromptError.UPDATE_FAILED
    }

    private suspend fun persistSuppression(origin: AutofillOrigin): Boolean = try {
        neverPromptStore.setSuppressed(origin.toUrlString(), true)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    private fun baseOffer(
        kind: AutofillOfferKind,
        origin: AutofillOrigin,
        credential: AutofillPromptCredential,
        existingEntryId: String? = null,
        existingTitle: String? = null,
    ): AutofillPromptState.Offer = AutofillPromptState.Offer(
        kind = kind,
        origin = origin.toUrlString(),
        host = origin.host,
        username = credential.username,
        maskedPassword = AUTOFILL_PROMPT_PASSWORD_MASK,
        existingEntryId = existingEntryId,
        existingTitle = existingTitle,
        neverPromptSelected = false,
    )

    private companion object {
        const val MAX_TAB_ID_CHARS = 128
    }
}
