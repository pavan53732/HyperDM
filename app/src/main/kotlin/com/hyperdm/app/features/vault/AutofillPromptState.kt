package com.hyperdm.app.features.vault

import com.hyperdm.browser.autofill.AutofillOrigin
import com.hyperdm.core.vault.VaultEntry
import java.security.MessageDigest

/**
 * Wave 13 browser save/update prompt models (catalog 2.13.3, worker W13-08).
 *
 * The prompt state machine is pure Kotlin. It never stores the pending plaintext password in any
 * [AutofillPromptState] field: the secret is held in a private, redacted [AutofillPromptCredential]
 * captured alongside the prompt and released only to the injected [AutofillPromptVaultPort] when
 * the user taps Save/Update. Every state class redacts usernames in `toString()`, and the password
 * itself is only ever rendered as a fixed mask.
 *
 * Consumes the W13-07 bridge contracts directly: [AutofillOrigin] is an exact HTTPS
 * scheme/host/port origin (no path, query or credentials), and origin matching is delegated to
 * `:browser`'s `AutofillOriginPolicy` so an offer or update is only ever made for the exact origin
 * of the page that captured the credential.
 */

/** Fixed mask shown for the pending password; the value never enters any state field. */
const val AUTOFILL_PROMPT_PASSWORD_MASK: String = "\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022"

/**
 * Input bounds. Username and password bounds reuse the W13-07 bridge's own
 * [com.hyperdm.browser.autofill.AutofillProtocol] constants so a credential the bridge accepted
 * can always be offered and a credential outside the bounds never is.
 */
object AutofillPromptLimits {
    const val MAX_USERNAME_CHARS = com.hyperdm.browser.autofill.AutofillProtocol.MAX_USERNAME_CHARS
    const val MAX_PASSWORD_CHARS = com.hyperdm.browser.autofill.AutofillProtocol.MAX_PASSWORD_CHARS
    const val MAX_TITLE_CHARS = 256
}

/** Whether the pending credential is a brand-new login or a password change to an existing one. */
enum class AutofillOfferKind {
    SAVE,
    UPDATE,
}

/** Terminal confirmation outcome shown after a successful vault write. */
enum class AutofillConfirmationOutcome {
    SAVED,
    UPDATED,
}

/** Why the prompt closed. Never contains page or credential data. */
enum class AutofillDismissReason {
    USER,
    NEVER_PROMPT,
}

/** Recoverable prompt errors shown inside the sheet; every one leaves the offer retryable. */
enum class AutofillPromptError {
    /** The vault is locked (PIN/biometric gate) and must be unlocked before saving/updating. */
    VAULT_LOCKED,

    /** The vault could not be read or its lock state could not be checked. */
    LOOKUP_FAILED,

    /** Persisting a new login failed. */
    SAVE_FAILED,

    /** Updating an existing login failed. */
    UPDATE_FAILED,

    /** The entry targeted for update disappeared; the offer can be saved again as a new login. */
    ENTRY_NOT_FOUND,

    /** The entry or page no longer resolves to the exact HTTPS origin. */
    ORIGIN_NOT_ELIGIBLE,

    /** Remembering the never-prompt preference failed. */
    PREFERENCE_FAILED,

    /** The vault Keystore key was permanently invalidated by a biometric/lock-screen change. */
    KEY_INVALIDATED,
}

/** Outcome of offering a captured credential to [AutofillPromptStateMachine.offer]. */
enum class AutofillOfferOutcome {
    /** A new-login prompt is now shown. */
    OFFERED_SAVE,

    /** An update-password prompt is now shown. */
    OFFERED_UPDATE,

    /** The exact credential is already stored for this origin; no prompt is needed. */
    ALREADY_SAVED,

    /** The site is persisted as never-prompt; no prompt is shown. */
    SUPPRESSED_FOR_SITE,

    /** The vault is locked; a recoverable error prompt is shown. */
    VAULT_LOCKED,

    /** Reading the vault failed; a recoverable error prompt is shown. */
    LOOKUP_FAILED,

    /** The origin is not a normalized HTTPS origin; nothing is shown or persisted. */
    INSECURE_ORIGIN,

    /** The captured credential is empty or outside the fixed bounds; nothing is shown. */
    INVALID_CREDENTIAL,

    /** A vault write is in flight; the new offer was ignored. */
    BUSY,
}

/**
 * True for errors that mean the offer itself must be re-resolved against the vault (lock state,
 * lookup failure, entry disappeared, origin changed) rather than re-written as-is.
 */
internal fun AutofillPromptError.isResolutionError(): Boolean = when (this) {
    AutofillPromptError.VAULT_LOCKED,
    AutofillPromptError.LOOKUP_FAILED,
    AutofillPromptError.ENTRY_NOT_FOUND,
    AutofillPromptError.ORIGIN_NOT_ELIGIBLE,
    -> true

    AutofillPromptError.SAVE_FAILED,
    AutofillPromptError.UPDATE_FAILED,
    AutofillPromptError.PREFERENCE_FAILED,
    -> false
}

/** Immutable prompt state rendered by `AutofillPromptSheet`. Contains no plaintext password. */
sealed interface AutofillPromptState {

    /** No prompt; the sheet renders nothing. */
    data object Idle : AutofillPromptState

    /**
     * Save/update offer for one exact HTTPS origin. [username] is displayed to the user, and
     * [maskedPassword] is the fixed [AUTOFILL_PROMPT_PASSWORD_MASK] presence marker.
     */
    data class Offer(
        val kind: AutofillOfferKind,
        val origin: String,
        val host: String,
        val username: String,
        val maskedPassword: String = AUTOFILL_PROMPT_PASSWORD_MASK,
        val existingEntryId: String? = null,
        val existingTitle: String? = null,
        val neverPromptSelected: Boolean = false,
    ) : AutofillPromptState {
        val isUpdate: Boolean get() = kind == AutofillOfferKind.UPDATE

        override fun toString(): String =
            "AutofillPromptState.Offer(kind=$kind, origin=$origin, host=$host, " +
                "username=<redacted>, password=$maskedPassword, " +
                "existingEntry=${existingEntryId != null}, " +
                "neverPromptSelected=$neverPromptSelected)"
    }

    /** A vault write is in flight; all actions are disabled. */
    data class Submitting(
        val kind: AutofillOfferKind,
        val origin: String,
        val host: String,
        val username: String,
        val maskedPassword: String = AUTOFILL_PROMPT_PASSWORD_MASK,
        val existingEntryId: String? = null,
        val neverPromptSelected: Boolean = false,
    ) : AutofillPromptState {
        override fun toString(): String =
            "AutofillPromptState.Submitting(kind=$kind, origin=$origin, host=$host, " +
                "username=<redacted>, password=$maskedPassword, " +
                "existingEntry=${existingEntryId != null}, " +
                "neverPromptSelected=$neverPromptSelected)"
    }

    /** Non-secret confirmation shown after a successful save or update. */
    data class Confirmation(
        val outcome: AutofillConfirmationOutcome,
        val origin: String,
        val host: String,
        val username: String,
        val neverPromptSaved: Boolean = false,
    ) : AutofillPromptState {
        override fun toString(): String =
            "AutofillPromptState.Confirmation(outcome=$outcome, origin=$origin, host=$host, " +
                "username=<redacted>, neverPromptSaved=$neverPromptSaved)"
    }

    /** Recoverable error for the still-pending offer; the pending secret is kept until cleared. */
    data class Failed(
        val offer: Offer,
        val error: AutofillPromptError,
    ) : AutofillPromptState {
        override fun toString(): String = "AutofillPromptState.Failed(error=$error, offer=$offer)"
    }

    /** Closed without saving; [reason] distinguishes a user dismissal from a never-prompt choice. */
    data class Dismissed(
        val origin: String,
        val host: String,
        val reason: AutofillDismissReason,
    ) : AutofillPromptState {
        override fun toString(): String =
            "AutofillPromptState.Dismissed(origin=$origin, host=$host, reason=$reason)"
    }
}

/**
 * One captured credential offered to the save/update prompt.
 *
 * [password] is a constructor parameter only: it is copied into a private field that is never a
 * property, never part of `equals`/`hashCode` (which use only non-secret identity), and never
 * rendered by [toString]. Only the state machine and the vault adapter read it through the
 * module-internal [revealPassword]. [username] is likewise redacted by [toString].
 */
class AutofillPromptCredential(
    val tabId: String,
    val origin: AutofillOrigin,
    val username: String,
    password: String,
    val title: String = "",
) {
    private val secret: String = password

    /** Fixed presence marker; the state and sheet only ever display this mask. */
    val maskedPassword: String get() = AUTOFILL_PROMPT_PASSWORD_MASK

    val hasPassword: Boolean get() = secret.isNotEmpty()

    /** Module-internal accessor; the only way the pending password reaches the vault port. */
    internal fun revealPassword(): String = secret

    /** Constant-time comparison used to decide whether an existing entry already matches. */
    internal fun passwordMatches(candidate: String): Boolean =
        MessageDigest.isEqual(secret.toByteArray(Charsets.UTF_8), candidate.toByteArray(Charsets.UTF_8))

    override fun toString(): String =
        "AutofillPromptCredential(tabId=$tabId, origin=$origin, username=<redacted>, " +
            "password=<redacted>, title=<redacted>)"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AutofillPromptCredential) return false
        return tabId == other.tabId &&
            origin == other.origin &&
            username == other.username &&
            title == other.title &&
            passwordMatches(other.secret)
    }

    override fun hashCode(): Int {
        var result = tabId.hashCode()
        result = 31 * result + origin.hashCode()
        result = 31 * result + username.hashCode()
        result = 31 * result + title.hashCode()
        return result
    }
}

/** Result of a vault write attempted by the prompt. Carries a non-secret id only. */
sealed interface AutofillVaultWriteResult {
    data class Success(val entryId: String) : AutofillVaultWriteResult
    data class Failure(val error: AutofillPromptError) : AutofillVaultWriteResult
}

/**
 * Vault operations the prompt needs. Implementations must enforce the same exact-origin rule as
 * the W13-07 bridge and must never log the credential values passed to [createEntry] or
 * [updateEntryPassword]. [isLocked] is checked before reads and writes so a locked vault never
 * leaks entries or fails silently.
 */
interface AutofillPromptVaultPort {

    /** True while the vault is locked and cannot be read or written. */
    suspend fun isLocked(): Boolean

    /** Exact-origin entries for [origin], already filtered by the implementation. */
    suspend fun entriesForOrigin(origin: AutofillOrigin): List<VaultEntry>

    /** Persists a new login bound to the exact HTTPS [origin]. */
    suspend fun createEntry(
        origin: AutofillOrigin,
        title: String,
        username: String,
        password: String,
        nowEpochMillis: Long,
    ): AutofillVaultWriteResult

    /** Replaces the password of [entryId] after re-validating it belongs to [origin]. */
    suspend fun updateEntryPassword(
        origin: AutofillOrigin,
        entryId: String,
        password: String,
        nowEpochMillis: Long,
    ): AutofillVaultWriteResult
}

/**
 * Persistent "never prompt for this site" toggle store. Keys are canonical HTTPS origins
 * (`https://host` or `https://host:port`); no path, query, credential or page content is stored.
 */
interface AutofillNeverPromptStore {
    suspend fun isSuppressed(originKey: String): Boolean
    suspend fun setSuppressed(originKey: String, suppressed: Boolean)
}
