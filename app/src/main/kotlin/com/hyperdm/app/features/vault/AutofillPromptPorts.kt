package com.hyperdm.app.features.vault

import android.content.Context
import com.hyperdm.browser.autofill.AutofillOrigin
import com.hyperdm.browser.autofill.AutofillOriginPolicy
import com.hyperdm.core.security.SecretKeyAuthRequiredException
import com.hyperdm.core.security.SecretKeyInvalidatedException
import com.hyperdm.core.vault.PasswordVaultRepository
import com.hyperdm.core.vault.VaultEntry
import com.hyperdm.storage.vault.VaultCryptoException
import com.hyperdm.storage.vault.VaultCryptoFailureReason
import kotlinx.coroutines.CancellationException
import java.util.UUID

/**
 * Captain wiring for the W13-08 save/update prompt: adapters from the prompt's narrow ports to
 * the encrypted vault repository (W13-02) and the vault lock manager (W13-03).
 *
 * The adapter keeps the same exact-origin rule as the W13-07 autofill bridge: entries are read
 * and written only for the exact HTTPS origin the state machine validated. It never logs the
 * credential values passed to [createEntry] or [updateEntryPassword].
 *
 * When an auth-bound Keystore key's validity window has expired (`AUTH_REQUIRED` /
 * `SecretKeyAuthRequiredException`), the port triggers [VaultLockManager.reauthenticate] and
 * retries the operation **once** on success. Permanent key invalidation surfaces
 * [AutofillPromptError.KEY_INVALIDATED] so it is never silently reported as a generic failure.
 */
class VaultAutofillPromptVaultPort(
    private val repository: PasswordVaultRepository,
    private val lockManager: VaultLockManager,
) : AutofillPromptVaultPort {
    private val policy = AutofillOriginPolicy()

    /**
     * An uninitialized vault is gated like a locked one until the user completes vault setup:
     * nothing is read or written without an unlocked session.
     */
    override suspend fun isLocked(): Boolean =
        lockManager.state.value !is VaultLockState.Unlocked

    override suspend fun entriesForOrigin(origin: AutofillOrigin): List<VaultEntry> =
        withVaultAuthRetry(
            onAuthFail = { throw VaultCryptoException(VaultCryptoFailureReason.AUTH_REQUIRED) },
            onKeyInvalidated = { throw VaultCryptoException(VaultCryptoFailureReason.KEY_INVALIDATED) },
            onOtherError = { throw it },
        ) {
            repository.snapshot().entries.filter { entry -> policy.entryMatchesOrigin(entry.site, origin) }
        }

    override suspend fun createEntry(
        origin: AutofillOrigin,
        title: String,
        username: String,
        password: String,
        nowEpochMillis: Long,
    ): AutofillVaultWriteResult = withVaultAuthRetry(
        onAuthFail = { AutofillVaultWriteResult.Failure(AutofillPromptError.VAULT_LOCKED) },
        onKeyInvalidated = { AutofillVaultWriteResult.Failure(AutofillPromptError.KEY_INVALIDATED) },
        onOtherError = { AutofillVaultWriteResult.Failure(AutofillPromptError.SAVE_FAILED) },
    ) {
        val entry = VaultEntry(
            id = UUID.randomUUID().toString(),
            site = origin.toUrlString(),
            title = title.ifBlank { origin.host },
            username = username,
            password = password,
            createdAtEpochMillis = nowEpochMillis,
            updatedAtEpochMillis = nowEpochMillis,
        )
        AutofillVaultWriteResult.Success(repository.upsertEntry(entry).id)
    }

    override suspend fun updateEntryPassword(
        origin: AutofillOrigin,
        entryId: String,
        password: String,
        nowEpochMillis: Long,
    ): AutofillVaultWriteResult = withVaultAuthRetry(
        onAuthFail = { AutofillVaultWriteResult.Failure(AutofillPromptError.VAULT_LOCKED) },
        onKeyInvalidated = { AutofillVaultWriteResult.Failure(AutofillPromptError.KEY_INVALIDATED) },
        onOtherError = { AutofillVaultWriteResult.Failure(AutofillPromptError.UPDATE_FAILED) },
    ) {
        val existing = repository.entry(entryId)
            ?: return@withVaultAuthRetry AutofillVaultWriteResult.Failure(AutofillPromptError.ENTRY_NOT_FOUND)
        if (!policy.entryMatchesOrigin(existing.site, origin)) {
            return@withVaultAuthRetry AutofillVaultWriteResult.Failure(AutofillPromptError.ORIGIN_NOT_ELIGIBLE)
        }
        repository.upsertEntry(
            existing.copy(password = password, updatedAtEpochMillis = nowEpochMillis),
        )
        AutofillVaultWriteResult.Success(entryId)
    }

    private suspend fun <T> withVaultAuthRetry(
        onAuthFail: () -> T,
        onKeyInvalidated: () -> T,
        onOtherError: (Exception) -> T,
        block: suspend () -> T,
    ): T {
        var retried = false
        while (true) {
            try {
                return block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                when {
                    failure.isAuthRequired() -> {
                        if (retried) return onAuthFail()
                        retried = true
                        val reauth = lockManager.reauthenticate()
                        if (reauth !is VaultLockResult.Unlocked && reauth != VaultLockResult.Success) {
                            return onAuthFail()
                        }
                    }
                    failure.isKeyInvalidated() -> return onKeyInvalidated()
                    else -> return onOtherError(failure)
                }
            }
        }
    }

    private fun Throwable.isAuthRequired(): Boolean =
        this is SecretKeyAuthRequiredException ||
            (this is VaultCryptoException && reason == VaultCryptoFailureReason.AUTH_REQUIRED)

    private fun Throwable.isKeyInvalidated(): Boolean =
        this is SecretKeyInvalidatedException ||
            (this is VaultCryptoException && reason == VaultCryptoFailureReason.KEY_INVALIDATED)
}

/**
 * Private SharedPreferences store for "Never prompt for this site". Keys are canonical HTTPS
 * origins (`https://host[:port]`); no path, query, credential or page content is stored.
 */
class SharedPreferencesNeverPromptStore(context: Context) : AutofillNeverPromptStore {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override suspend fun isSuppressed(originKey: String): Boolean =
        prefs.getBoolean(originKey, false)

    override suspend fun setSuppressed(originKey: String, suppressed: Boolean) {
        prefs.edit().putBoolean(originKey, suppressed).apply()
    }

    companion object {
        const val PREFS_NAME: String = "hyperdm_autofill_prompt"
    }
}
