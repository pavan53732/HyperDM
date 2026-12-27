package com.hyperdm.app.features.vault

import android.content.Context
import com.hyperdm.browser.autofill.AutofillOrigin
import com.hyperdm.browser.autofill.AutofillOriginPolicy
import com.hyperdm.core.vault.PasswordVaultRepository
import com.hyperdm.core.vault.VaultEntry
import java.util.UUID

/**
 * Captain wiring for the W13-08 save/update prompt: adapters from the prompt's narrow ports to
 * the encrypted vault repository (W13-02) and the vault lock manager (W13-03).
 *
 * The adapter keeps the same exact-origin rule as the W13-07 autofill bridge: entries are read
 * and written only for the exact HTTPS origin the state machine validated. It never logs the
 * credential values passed to [createEntry] or [updateEntryPassword].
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
        repository.snapshot().entries.filter { entry -> policy.entryMatchesOrigin(entry.site, origin) }

    override suspend fun createEntry(
        origin: AutofillOrigin,
        title: String,
        username: String,
        password: String,
        nowEpochMillis: Long,
    ): AutofillVaultWriteResult = try {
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
    } catch (_: Exception) {
        AutofillVaultWriteResult.Failure(AutofillPromptError.SAVE_FAILED)
    }

    override suspend fun updateEntryPassword(
        origin: AutofillOrigin,
        entryId: String,
        password: String,
        nowEpochMillis: Long,
    ): AutofillVaultWriteResult = try {
        val existing = repository.entry(entryId)
            ?: return AutofillVaultWriteResult.Failure(AutofillPromptError.ENTRY_NOT_FOUND)
        if (!policy.entryMatchesOrigin(existing.site, origin)) {
            return AutofillVaultWriteResult.Failure(AutofillPromptError.ORIGIN_NOT_ELIGIBLE)
        }
        repository.upsertEntry(
            existing.copy(password = password, updatedAtEpochMillis = nowEpochMillis),
        )
        AutofillVaultWriteResult.Success(entryId)
    } catch (_: Exception) {
        AutofillVaultWriteResult.Failure(AutofillPromptError.UPDATE_FAILED)
    }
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
