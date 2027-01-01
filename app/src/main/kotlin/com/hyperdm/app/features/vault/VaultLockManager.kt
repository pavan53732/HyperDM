package com.hyperdm.app.features.vault

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.max
import kotlin.math.min

/**
 * Vault PIN / biometric lock state machine (catalog 2.13.1, ticket W13-03).
 *
 * Pure Kotlin: the only injected collaborators are a persistence port ([VaultLockStore]), a PIN
 * verifier primitive ([VaultPinHasher], default PBKDF2-HMAC-SHA256), an optional
 * [BiometricAuthenticator] port, and a millisecond clock. No Android framework or Keystore API is
 * touched here, so plain JVM tests drive the whole machine. Consumers (W13-06 `VaultViewModel` /
 * screens, W13-08 autofill unlock) observe [state] and call the operations below.
 *
 * ## State machine
 *
 * ```
 * Uninitialized ──setPin / enableBiometric──▶ Locked
 * Locked ──unlockWithPin / unlockWithBiometric──▶ Unlocked
 * Unlocked ──lockNow / background timeout / changePin / removePin──▶ Locked
 * Locked ──removePin(no biometric) / disableBiometric(no PIN)──▶ Uninitialized
 * ```
 *
 * - The manager always starts [VaultLockState.Locked] when a PIN or biometric lock is persisted,
 *   even if the previous process was unlocked: unlocking is never restored across process death.
 * - Everything that changes the lock configuration requires an authenticated session, except
 *   [setPin] / [enableBiometric] on an [VaultLockState.Uninitialized] vault (onboarding). After a
 *   configuration change the session ends in [VaultLockState.Locked] so the new credential is
 *   proven by the next unlock.
 *
 * ## PIN
 *
 * - Policy ([pinPolicy]): 4-12 ASCII digits by default; trivial-PIN rejection (`1111`, `1234`,
 *   `4321`) is available behind [VaultPinPolicy.rejectTrivialPins] and is off by default.
 * - The PIN is never stored or logged. The store holds a per-install random salt and
 *   PBKDF2-HMAC-SHA256 hash (Base64), compared with `MessageDigest.isEqual`.
 * - [setPin] only applies when no PIN is configured; [changePin] and [removePin] verify the
 *   current PIN. [removePin] leaves a biometric-only lock if biometric unlock is enabled, else
 *   clears the store and returns to [VaultLockState.Uninitialized].
 *
 * ## Lockout / backoff
 *
 * After [maxFailedAttempts] consecutive wrong PINs (default 5) every unlock method — PIN **and**
 * biometric — is blocked until the backoff elapses. Backoffs are stepped by
 * [lockoutBackoffMillis] (default 30 s, 60 s, 5 min; the last value repeats as the cap) and advance
 * on each lockout; a successful unlock resets attempts and the stage. Lockout is persisted, so
 * killing the app cannot bypass it, and it survives backgrounding. Boundary: locked out while
 * `now < lockoutUntilEpochMillis`; at `now == lockoutUntilEpochMillis` the lockout has expired and
 * an unlock attempt is evaluated normally.
 *
 * ## Biometric
 *
 * - [enableBiometric] requires the device biometric to be available and a successful biometric
 *   prompt, and is only accepted on an unlocked vault (or onboarding from `Uninitialized`).
 * - When enabled, [unlockWithBiometric] offers a second path next to [unlockWithPin]. A failed,
 *   canceled, errored or unavailable prompt returns a typed result and leaves the vault locked
 *   without counting a PIN attempt; PIN entry remains available.
 * - Lockout blocks all methods including biometric: biometric success is re-checked against the
 *   lockout before and after the prompt. Rationale: a lockout exists to stop brute forcing the
 *   lock, and a concurrent biometric prompt must not be usable as a timing side channel.
 *
 * ## Auto-lock
 *
 * [onAppBackgrounded] stamps the background time inside [VaultLockState.Unlocked]; on
 * [onAppForegrounded], or any [onTimerTick]/[refresh] while backgrounded, the session locks as soon
 * as `now - backgroundedAt >= autoLockTimeoutMillis` (boundary: exactly equal locks). While the app
 * stays in the foreground the session does not time out. The default timeout is 60 s; `null` means
 * "Never" and is only used when explicitly requested via [setAutoLockTimeout] or the constructor
 * default. No coroutine timer runs inside the manager — callers drive time with the injected
 * clock by calling [onTimerTick] from lifecycle/frame ticks, keeping tests idle-free.
 *
 * ## Threading
 *
 * Mutations are serialized on the manager instance. The suspend biometric operations release the
 * monitor around [BiometricAuthenticator.authenticate] and re-validate state afterwards.
 */
class VaultLockManager(
    private val store: VaultLockStore,
    private val pinHasher: VaultPinHasher = Pbkdf2VaultPinHasher(),
    private val biometricAuthenticator: BiometricAuthenticator? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    val pinPolicy: VaultPinPolicy = VaultPinPolicy.DEFAULT,
    private val maxFailedAttempts: Int = DEFAULT_MAX_FAILED_ATTEMPTS,
    private val lockoutBackoffMillis: List<Long> = DEFAULT_LOCKOUT_BACKOFF_MILLIS,
    private val defaultAutoLockTimeoutMillis: Long? = DEFAULT_AUTO_LOCK_TIMEOUT_MILLIS,
) {
    init {
        require(maxFailedAttempts >= 1) { "maxFailedAttempts must be >= 1" }
        require(lockoutBackoffMillis.isNotEmpty()) { "lockoutBackoffMillis must not be empty" }
        require(lockoutBackoffMillis.all { it > 0L }) { "lockout backoff entries must be positive" }
        require(defaultAutoLockTimeoutMillis == null || defaultAutoLockTimeoutMillis >= 0L) {
            "auto-lock timeout must be null (Never) or non-negative"
        }
    }

    private data class Session(
        val method: VaultUnlockMethod,
        val unlockedAtEpochMillis: Long,
        val backgroundedAtEpochMillis: Long? = null,
    )

    private var config: VaultLockConfig? = null
    private var session: Session? = null
    private var fallbackAutoLockTimeoutMillis: Long? = defaultAutoLockTimeoutMillis

    private val mutableState = MutableStateFlow<VaultLockState>(VaultLockState.Uninitialized)

    /** Immutable, observable lock state. Never contains a PIN, salt, hash or biometric data. */
    val state: StateFlow<VaultLockState> = mutableState.asStateFlow()

    init {
        val loaded = store.load()
        if (loaded == null) {
            publish()
        } else {
            var effective = loaded.sanitized()
            val until = effective.lockoutUntilEpochMillis
            if (until != null && clock() >= until) {
                // Boundary: a lockout that elapsed while the process was dead is already over.
                effective = effective.copy(failedPinAttempts = 0, lockoutUntilEpochMillis = null)
            }
            if (!effective.hasAnyLock) {
                store.clear()
            } else {
                config = effective
                if (effective != loaded) store.save(effective)
            }
            publish()
        }
    }

    /** True when a PIN and/or biometric lock is configured. */
    val hasConfiguredLock: Boolean
        get() = synchronized(this) { config?.hasAnyLock == true }

    /** Auto-lock timeout currently in force (or the onboarding default before any lock exists). */
    val autoLockTimeoutMillis: Long?
        get() = synchronized(this) { config?.autoLockTimeoutMillis ?: fallbackAutoLockTimeoutMillis }

    /** True when a biometric authenticator is bound and the device reports biometrics usable. */
    fun isBiometricAvailable(): Boolean =
        biometricAuthenticator?.isAvailable() == true

    /**
     * Milliseconds left in the current lockout at [now], or `0` when not locked out.
     * Boundary: `0` at `now == lockoutUntilEpochMillis` (lockout expired).
     */
    fun remainingLockoutMillis(now: Long = clock()): Long = synchronized(this) {
        val until = config?.lockoutUntilEpochMillis ?: return@synchronized 0L
        max(0L, until - now)
    }

    /**
     * Re-evaluates time-based transitions at [now]: expires an elapsed lockout (persisting the
     * reset) and locks the session if the background auto-lock timeout has elapsed. Call from a
     * lifecycle/frame tick; safe to call at any time.
     */
    fun refresh(now: Long = clock()) {
        synchronized(this) { refreshLocked(now) }
    }

    /** Alias of [refresh] for callers that run a UI tick. */
    fun onTimerTick(now: Long = clock()) = refresh(now)

    /**
     * Locks the vault immediately, ending any unlocked session. With no configured lock the state
     * stays [VaultLockState.Uninitialized].
     */
    fun lockNow() {
        synchronized(this) {
            session = null
            publish()
        }
    }

    /**
     * Creates the vault PIN. Valid only when no PIN is configured and either the vault is
     * [VaultLockState.Uninitialized] (onboarding) or a session is unlocked (adding a PIN to a
     * biometric-only lock). Policy violations do not count as attempts. On success the vault is
     * [VaultLockState.Locked] and the PIN must be entered to unlock.
     */
    fun setPin(newPin: String): VaultLockResult = synchronized(this) {
        val now = clock()
        refreshLocked(now)
        val current = config
        if (current?.pinEnabled == true) return VaultLockResult.PinAlreadyConfigured
        if (current != null && session == null) return VaultLockResult.VaultUnlockedRequired
        val violation = pinPolicy.validate(newPin)
        if (violation != null) return VaultLockResult.PinPolicyViolation(violation)

        val salt = pinHasher.newSalt()
        val hash = pinHasher.hash(newPin, salt, pinHasher.iterations)
        val base = current ?: VaultLockConfig(autoLockTimeoutMillis = fallbackAutoLockTimeoutMillis)
        val updated = base.copy(
            pinEnabled = true,
            pinSaltBase64 = salt,
            pinHashBase64 = hash,
            pinHashIterations = pinHasher.iterations,
            failedPinAttempts = 0,
            lockoutUntilEpochMillis = null,
            lockoutStage = 0,
        )
        applyConfig(updated)
        session = null
        publish()
        VaultLockResult.Success
    }

    /**
     * Replaces the vault PIN. Requires a configured PIN and its current value; the current PIN is
     * verified with the same attempt counter and lockout rules as an unlock (wrong current PIN
     * increments attempts and may trigger lockout; a correct current PIN resets them). The new PIN
     * must satisfy [pinPolicy]. On success the vault becomes [VaultLockState.Locked].
     */
    fun changePin(currentPin: String, newPin: String): VaultLockResult = synchronized(this) {
        val now = clock()
        refreshLocked(now)
        val current = config ?: return VaultLockResult.NotInitialized
        if (!current.pinEnabled) return VaultLockResult.PinNotConfigured
        if (isLockedOutLocked(current, now)) {
            return VaultLockResult.LockedOut(current.lockoutUntilEpochMillis!!)
        }
        if (!verifyPinLocked(currentPin, current)) {
            return registerFailedPinLocked(now, current)
        }
        // Current PIN is correct: reset the attempt counters before applying the new policy.
        val cleared = current.copy(failedPinAttempts = 0, lockoutUntilEpochMillis = null, lockoutStage = 0)
        val violation = pinPolicy.validate(newPin)
        if (violation != null) {
            applyConfig(cleared)
            publish()
            return VaultLockResult.PinPolicyViolation(violation)
        }
        val salt = pinHasher.newSalt()
        val hash = pinHasher.hash(newPin, salt, pinHasher.iterations)
        applyConfig(
            cleared.copy(
                pinSaltBase64 = salt,
                pinHashBase64 = hash,
                pinHashIterations = pinHasher.iterations,
            ),
        )
        session = null
        publish()
        VaultLockResult.Success
    }

    /**
     * Removes the vault PIN. Requires a configured PIN and its current value (verified with the
     * same attempt/lockout rules as [changePin]). If biometric unlock is enabled the lock remains
     * with biometric only; otherwise the lock is removed entirely, the store is cleared and the
     * vault returns to [VaultLockState.Uninitialized]. On success the vault is
     * [VaultLockState.Locked] (or [VaultLockState.Uninitialized] when no lock remains).
     */
    fun removePin(currentPin: String): VaultLockResult = synchronized(this) {
        val now = clock()
        refreshLocked(now)
        val current = config ?: return VaultLockResult.NotInitialized
        if (!current.pinEnabled) return VaultLockResult.PinNotConfigured
        if (isLockedOutLocked(current, now)) {
            return VaultLockResult.LockedOut(current.lockoutUntilEpochMillis!!)
        }
        if (!verifyPinLocked(currentPin, current)) {
            return registerFailedPinLocked(now, current)
        }
        val updated = current.copy(
            pinEnabled = false,
            pinSaltBase64 = null,
            pinHashBase64 = null,
            failedPinAttempts = 0,
            lockoutUntilEpochMillis = null,
            lockoutStage = 0,
        )
        session = null
        if (updated.hasAnyLock) {
            applyConfig(updated)
        } else {
            config = null
            store.clear()
        }
        publish()
        VaultLockResult.Success
    }

    /**
     * Enables biometric unlock. Must not be locked out, the device biometric must be available,
     * and the vault must be unlocked or [VaultLockState.Uninitialized]. Shows the biometric prompt;
     * only [BiometricResult.Succeeded] enables the setting. With no PIN configured this creates a
     * biometric-only lock (vault becomes [VaultLockState.Locked] or stays unlocked if a session
     * already existed). Already enabled returns [VaultLockResult.Success].
     */
    suspend fun enableBiometric(): VaultLockResult {
        val authenticator = biometricAuthenticator
        synchronized(this) {
            val now = clock()
            refreshLocked(now)
            if (config?.biometricEnabled == true) return VaultLockResult.Success
            if (authenticator == null || !authenticator.isAvailable()) {
                return VaultLockResult.BiometricUnavailable
            }
            if (config != null && session == null) return VaultLockResult.VaultUnlockedRequired
        }
        val prompt = authenticator ?: return VaultLockResult.BiometricUnavailable
        val outcome = prompt.authenticate()
        when (outcome) {
            BiometricResult.Succeeded -> Unit
            BiometricResult.Failed, BiometricResult.Error -> return VaultLockResult.BiometricFailed
            BiometricResult.Canceled -> return VaultLockResult.BiometricCanceled
            BiometricResult.Unavailable -> return VaultLockResult.BiometricUnavailable
        }
        return synchronized(this) {
            val now = clock()
            refreshLocked(now)
            val current = config
            if (current?.biometricEnabled == true) return VaultLockResult.Success
            if (current != null && session == null) return VaultLockResult.VaultUnlockedRequired
            val base = current ?: VaultLockConfig(autoLockTimeoutMillis = fallbackAutoLockTimeoutMillis)
            applyConfig(base.copy(biometricEnabled = true))
            // An onboarding enable with no session locks the vault; an existing session stays.
            publish()
            VaultLockResult.Success
        }
    }

    /**
     * Disables biometric unlock. Requires an unlocked session (changing lock configuration is
     * never allowed from a locked vault). If no PIN is configured, removing the last method clears
     * the store and returns to [VaultLockState.Uninitialized]; otherwise the unlocked session
     * continues.
     */
    fun disableBiometric(): VaultLockResult = synchronized(this) {
        val now = clock()
        refreshLocked(now)
        val current = config ?: return VaultLockResult.NotInitialized
        if (!current.biometricEnabled) return VaultLockResult.BiometricNotEnabled
        if (session == null) return VaultLockResult.VaultUnlockedRequired
        if (!current.pinEnabled) {
            config = null
            store.clear()
            session = null
            publish()
            return VaultLockResult.Success
        }
        applyConfig(current.copy(biometricEnabled = false))
        publish()
        VaultLockResult.Success
    }

    /**
     * Sets the background auto-lock timeout. `null` means "Never" (explicitly chosen); otherwise
     * milliseconds the app may spend in the background before the session locks. Persisted with
     * the lock config; before any lock exists it becomes the default applied by [setPin] /
     * [enableBiometric].
     */
    fun setAutoLockTimeout(timeoutMillis: Long?): VaultLockResult {
        require(timeoutMillis == null || timeoutMillis >= 0L) {
            "auto-lock timeout must be null (Never) or non-negative"
        }
        return synchronized(this) {
            val now = clock()
            refreshLocked(now)
            val current = config
            if (current == null) {
                fallbackAutoLockTimeoutMillis = timeoutMillis
            } else {
                applyConfig(current.copy(autoLockTimeoutMillis = timeoutMillis))
            }
            refreshLocked(now)
            publish()
            VaultLockResult.Success
        }
    }

    /** Records that the app entered the background at [now]; starts the auto-lock countdown. */
    fun onAppBackgrounded(now: Long = clock()) {
        synchronized(this) {
            refreshLocked(now)
            val active = session ?: return
            val effectiveConfig = config ?: return
            if (effectiveConfig.autoLockTimeoutMillis == null) return
            session = active.copy(backgroundedAtEpochMillis = now)
            publish()
        }
    }

    /**
     * Records that the app returned to the foreground at [now]: locks the vault when the background
     * timeout has elapsed (or the lockout state changed), otherwise resumes the session and clears
     * the background stamp. Returns the state after the transition.
     */
    fun onAppForegrounded(now: Long = clock()): VaultLockState {
        synchronized(this) {
            refreshLocked(now)
            val active = session
            if (active != null && active.backgroundedAtEpochMillis != null) {
                session = active.copy(backgroundedAtEpochMillis = null)
                publish()
            }
            return mutableState.value
        }
    }

    /**
     * Attempts to unlock with [pin]. Wrong PINs increment the attempt counter and return
     * [VaultLockResult.IncorrectPin] with the remaining attempts, or [VaultLockResult.LockedOut]
     * when the threshold is reached. Attempts during an active lockout are rejected with
     * [VaultLockResult.LockedOut] without hashing the PIN or changing counters. A correct PIN
     * clears attempts and the lockout stage. Biometric is never consulted here.
     */
    fun unlockWithPin(pin: String): VaultLockResult = synchronized(this) {
        val now = clock()
        refreshLocked(now)
        val current = config ?: return VaultLockResult.NotInitialized
        if (!current.pinEnabled) return VaultLockResult.PinNotConfigured
        session?.let { return VaultLockResult.Unlocked(it.method, it.unlockedAtEpochMillis) }
        if (isLockedOutLocked(current, now)) {
            return VaultLockResult.LockedOut(current.lockoutUntilEpochMillis!!)
        }
        if (!verifyPinLocked(pin, current)) {
            return registerFailedPinLocked(now, current)
        }
        val reset = current.copy(failedPinAttempts = 0, lockoutUntilEpochMillis = null, lockoutStage = 0)
        applyConfig(reset)
        session = Session(method = VaultUnlockMethod.PIN, unlockedAtEpochMillis = now)
        publish()
        VaultLockResult.Unlocked(VaultUnlockMethod.PIN, now)
    }

    /**
     * Attempts to unlock via the biometric port. Requires biometric unlock enabled; availability,
     * lockout and enablement are re-checked before and after the system prompt so a concurrent
     * lockout or disable always wins. Failed/canceled/errored prompts do not count as a PIN attempt
     * and leave the vault locked with PIN still available. A lockout blocks biometric too and
     * returns [VaultLockResult.LockedOut].
     */
    suspend fun unlockWithBiometric(): VaultLockResult {
        val authenticator = biometricAuthenticator
        synchronized(this) {
            val now = clock()
            refreshLocked(now)
            val current = config ?: return VaultLockResult.NotInitialized
            if (!current.biometricEnabled) return VaultLockResult.BiometricNotEnabled
            session?.let { return VaultLockResult.Unlocked(it.method, it.unlockedAtEpochMillis) }
            if (isLockedOutLocked(current, now)) {
                return VaultLockResult.LockedOut(current.lockoutUntilEpochMillis!!)
            }
            if (authenticator == null || !authenticator.isAvailable()) {
                return VaultLockResult.BiometricUnavailable
            }
        }
        val prompt = authenticator ?: return VaultLockResult.BiometricUnavailable
        val outcome = prompt.authenticate()
        when (outcome) {
            BiometricResult.Succeeded -> Unit
            BiometricResult.Failed, BiometricResult.Error -> return VaultLockResult.BiometricFailed
            BiometricResult.Canceled -> return VaultLockResult.BiometricCanceled
            BiometricResult.Unavailable -> return VaultLockResult.BiometricUnavailable
        }
        return synchronized(this) {
            val now = clock()
            refreshLocked(now)
            val current = config ?: return VaultLockResult.NotInitialized
            if (!current.biometricEnabled) return VaultLockResult.BiometricNotEnabled
            session?.let { return VaultLockResult.Unlocked(it.method, it.unlockedAtEpochMillis) }
            if (isLockedOutLocked(current, now)) {
                return VaultLockResult.LockedOut(current.lockoutUntilEpochMillis!!)
            }
            val reset = current.copy(failedPinAttempts = 0, lockoutUntilEpochMillis = null, lockoutStage = 0)
            applyConfig(reset)
            session = Session(method = VaultUnlockMethod.BIOMETRIC, unlockedAtEpochMillis = now)
            publish()
            VaultLockResult.Unlocked(VaultUnlockMethod.BIOMETRIC, now)
        }
    }

    /**
     * Re-authenticates the user via the biometric prompt to refresh an expired Keystore
     * auth-bound key validity window (e.g. after `UserNotAuthenticatedException` / 300s expiry),
     * even if the app-level vault session is already [VaultLockState.Unlocked].
     *
     * Respects active lockout before and after the prompt. Never clears vault data.
     */
    suspend fun reauthenticate(): VaultLockResult {
        val authenticator = biometricAuthenticator
        synchronized(this) {
            val now = clock()
            refreshLocked(now)
            val current = config
            if (current != null && isLockedOutLocked(current, now)) {
                return VaultLockResult.LockedOut(current.lockoutUntilEpochMillis!!)
            }
            if (authenticator == null || !authenticator.isAvailable()) {
                return VaultLockResult.BiometricUnavailable
            }
        }
        val prompt = authenticator ?: return VaultLockResult.BiometricUnavailable
        return when (prompt.authenticate()) {
            BiometricResult.Succeeded -> synchronized(this) {
                val now = clock()
                refreshLocked(now)
                val current = config
                if (current != null && isLockedOutLocked(current, now)) {
                    return VaultLockResult.LockedOut(current.lockoutUntilEpochMillis!!)
                }
                if (current != null && session == null) {
                    val reset = current.copy(failedPinAttempts = 0, lockoutUntilEpochMillis = null, lockoutStage = 0)
                    applyConfig(reset)
                    session = Session(method = VaultUnlockMethod.BIOMETRIC, unlockedAtEpochMillis = now)
                    publish()
                }
                VaultLockResult.Unlocked(VaultUnlockMethod.BIOMETRIC, now)
            }
            BiometricResult.Failed, BiometricResult.Error -> VaultLockResult.BiometricFailed
            BiometricResult.Canceled -> VaultLockResult.BiometricCanceled
            BiometricResult.Unavailable -> VaultLockResult.BiometricUnavailable
        }
    }

    private fun verifyPinLocked(pin: String, current: VaultLockConfig): Boolean {
        val salt = current.pinSaltBase64 ?: return false
        val hash = current.pinHashBase64 ?: return false
        return pinHasher.verify(pin, salt, hash, current.pinHashIterations)
    }

    private fun isLockedOutLocked(current: VaultLockConfig, now: Long): Boolean {
        val until = current.lockoutUntilEpochMillis ?: return false
        return now < until
    }

    /**
     * Counts one wrong-PIN attempt. Reaching [maxFailedAttempts] starts the next backoff step,
     * resets the attempt counter for the next cycle and advances the lockout stage; the stage and
     * lockout end are persisted so process death cannot skip them.
     */
    private fun registerFailedPinLocked(now: Long, current: VaultLockConfig): VaultLockResult {
        val attempts = current.failedPinAttempts + 1
        if (attempts < maxFailedAttempts) {
            applyConfig(current.copy(failedPinAttempts = attempts))
            publish()
            return VaultLockResult.IncorrectPin(remainingAttempts = maxFailedAttempts - attempts)
        }
        val stageIndex = min(current.lockoutStage, lockoutBackoffMillis.lastIndex)
        val until = now + lockoutBackoffMillis[stageIndex]
        applyConfig(
            current.copy(
                failedPinAttempts = 0,
                lockoutUntilEpochMillis = until,
                lockoutStage = current.lockoutStage + 1,
            ),
        )
        publish()
        return VaultLockResult.LockedOut(untilEpochMillis = until)
    }

    /** Clears time-based state: expired lockout and elapsed background auto-lock. */
    private fun refreshLocked(now: Long) {
        val current = config
        if (current == null) {
            if (session != null) session = null
            publish()
            return
        }
        var effective = current
        val until = effective.lockoutUntilEpochMillis
        if (until != null && now >= until) {
            // Boundary: at exactly `until` the lockout has expired; attempts are valid again.
            effective = effective.copy(failedPinAttempts = 0, lockoutUntilEpochMillis = null)
            applyConfig(effective)
        }
        val active = session
        val timeout = effective.autoLockTimeoutMillis
        val backgroundedAt = active?.backgroundedAtEpochMillis
        if (active != null && timeout != null && backgroundedAt != null && now - backgroundedAt >= timeout) {
            // Boundary: elapsed == timeout locks.
            session = null
        }
        publish()
    }

    private fun applyConfig(updated: VaultLockConfig) {
        config = updated
        store.save(updated)
    }

    private fun publish() {
        val current = config
        val active = session
        mutableState.value = when {
            current == null -> VaultLockState.Uninitialized
            active != null -> VaultLockState.Unlocked(
                method = active.method,
                unlockedAtEpochMillis = active.unlockedAtEpochMillis,
                pinEnabled = current.pinEnabled,
                biometricEnabled = current.biometricEnabled,
                autoLockTimeoutMillis = current.autoLockTimeoutMillis,
                backgroundedAtEpochMillis = active.backgroundedAtEpochMillis,
            )
            else -> VaultLockState.Locked(
                pinEnabled = current.pinEnabled,
                biometricEnabled = current.biometricEnabled,
                failedAttempts = current.failedPinAttempts,
                lockoutUntilEpochMillis = current.lockoutUntilEpochMillis,
                autoLockTimeoutMillis = current.autoLockTimeoutMillis,
            )
        }
    }

    companion object {
        /** Consecutive wrong PINs before a lockout starts. */
        const val DEFAULT_MAX_FAILED_ATTEMPTS = 5

        /** First lockout 30 s, then 60 s, then 5 min, capped at 5 min by repeating the last entry. */
        val DEFAULT_LOCKOUT_BACKOFF_MILLIS: List<Long> = listOf(30_000L, 60_000L, 300_000L)

        /** Default background auto-lock: 60 s. Suggested options: 15 s, 30 s, 60 s, 5 min, Never. */
        const val DEFAULT_AUTO_LOCK_TIMEOUT_MILLIS: Long = 60_000L
    }
}
