package com.hyperdm.app.features.vault

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

private const val TEST_ITERATIONS = 1_000

private class TestClock(var now: Long = 1_700_000_000_000L) {
    fun advanceBy(millis: Long) {
        now += millis
    }
}

private class FakeBiometricAuthenticator(
    var available: Boolean = true,
    var result: BiometricResult = BiometricResult.Succeeded,
) : BiometricAuthenticator {
    var promptCount: Int = 0
        private set

    override fun isAvailable(): Boolean = available

    override suspend fun authenticate(): BiometricResult {
        promptCount++
        return result
    }
}

private class CountingPinHasher(
    private val delegate: VaultPinHasher = Pbkdf2VaultPinHasher(iterations = TEST_ITERATIONS),
) : VaultPinHasher by delegate {
    var verifications: Int = 0
        private set

    override fun verify(
        pin: String,
        saltBase64: String,
        expectedHashBase64: String,
        iterations: Int,
    ): Boolean {
        verifications++
        return delegate.verify(pin, saltBase64, expectedHashBase64, iterations)
    }
}

private class Harness(
    val store: InMemoryVaultLockStore = InMemoryVaultLockStore(),
    val clock: TestClock = TestClock(),
    val biometric: FakeBiometricAuthenticator = FakeBiometricAuthenticator(),
    val hasher: CountingPinHasher = CountingPinHasher(),
    private val pinPolicy: VaultPinPolicy = VaultPinPolicy(),
    private val maxFailedAttempts: Int = 5,
    private val backoff: List<Long> = listOf(30_000L, 60_000L, 300_000L),
    private val defaultTimeout: Long? = 60_000L,
) {
    val manager: VaultLockManager = VaultLockManager(
        store = store,
        pinHasher = hasher,
        biometricAuthenticator = biometric,
        clock = { clock.now },
        pinPolicy = pinPolicy,
        maxFailedAttempts = maxFailedAttempts,
        lockoutBackoffMillis = backoff,
        defaultAutoLockTimeoutMillis = defaultTimeout,
    )

    /** Simulates a fresh process: a new manager over the same persisted store and clock. */
    fun restartProcess(): VaultLockManager = VaultLockManager(
        store = store,
        pinHasher = hasher,
        biometricAuthenticator = biometric,
        clock = { clock.now },
        pinPolicy = pinPolicy,
        maxFailedAttempts = maxFailedAttempts,
        lockoutBackoffMillis = backoff,
        defaultAutoLockTimeoutMillis = defaultTimeout,
    )
}

class VaultLockManagerTest {

    // ---- initial state --------------------------------------------------------------------

    @Test
    fun startsUninitializedWhenNoLockPersisted() {
        val h = Harness()
        assertThat(h.manager.state.value).isEqualTo(VaultLockState.Uninitialized)
        assertThat(h.manager.hasConfiguredLock).isFalse()
        assertThat(h.manager.isBiometricAvailable()).isTrue()
        assertThat(h.manager.remainingLockoutMillis()).isEqualTo(0L)
    }

    @Test
    fun exposesDefaultTimeoutAndPolicy() {
        val h = Harness()
        assertThat(h.manager.autoLockTimeoutMillis).isEqualTo(60_000L)
        assertThat(h.manager.pinPolicy).isEqualTo(VaultPinPolicy(4, 12, false))
        assertThat(VaultLockManager.DEFAULT_AUTO_LOCK_TIMEOUT_MILLIS).isEqualTo(60_000L)
        assertThat(VaultLockManager.DEFAULT_MAX_FAILED_ATTEMPTS).isEqualTo(5)
        assertThat(VaultLockManager.DEFAULT_LOCKOUT_BACKOFF_MILLIS).containsExactly(30_000L, 60_000L, 300_000L).inOrder()
    }

    // ---- PIN setup ------------------------------------------------------------------------

    @Test
    fun setPinValidatesPolicyWithoutCountingAttempts() {
        val h = Harness()
        assertThat(h.manager.setPin("123"))
            .isEqualTo(VaultLockResult.PinPolicyViolation(VaultPinPolicyViolation.TOO_SHORT))
        assertThat(h.manager.setPin("12a4"))
            .isEqualTo(VaultLockResult.PinPolicyViolation(VaultPinPolicyViolation.NON_DIGIT))
        assertThat(h.manager.setPin("1234567890123"))
            .isEqualTo(VaultLockResult.PinPolicyViolation(VaultPinPolicyViolation.TOO_LONG))
        assertThat(h.manager.setPin(" 12"))
            .isEqualTo(VaultLockResult.PinPolicyViolation(VaultPinPolicyViolation.TOO_SHORT))
        assertThat(h.manager.setPin("12 4"))
            .isEqualTo(VaultLockResult.PinPolicyViolation(VaultPinPolicyViolation.NON_DIGIT))
        assertThat(h.manager.state.value).isEqualTo(VaultLockState.Uninitialized)
        assertThat(h.store.load()).isNull()
        assertThat(h.hasher.verifications).isEqualTo(0)
    }

    @Test
    fun setPinLocksVaultAndPersistsSaltedVerifier() {
        val h = Harness()
        assertThat(h.manager.setPin("4821")).isEqualTo(VaultLockResult.Success)
        assertThat(h.manager.state.value).isEqualTo(
            VaultLockState.Locked(
                pinEnabled = true,
                biometricEnabled = false,
                failedAttempts = 0,
                lockoutUntilEpochMillis = null,
                autoLockTimeoutMillis = 60_000L,
            ),
        )
        val stored = h.store.load()!!
        assertThat(stored.pinEnabled).isTrue()
        assertThat(stored.pinSaltBase64).isNotNull()
        assertThat(stored.pinHashBase64).isNotNull()
        assertThat(stored.pinHashIterations).isEqualTo(TEST_ITERATIONS)
        // The plain PIN must never appear anywhere in the persisted record.
        assertThat(stored.toString()).doesNotContain("4821")
        assertThat(stored.pinSaltBase64).doesNotContain("4821")
        assertThat(stored.pinHashBase64).doesNotContain("4821")
    }

    @Test
    fun setPinRejectedWhenPinAlreadyConfigured() {
        val h = Harness()
        assertThat(h.manager.setPin("4821")).isEqualTo(VaultLockResult.Success)
        assertThat(h.manager.setPin("9999")).isEqualTo(VaultLockResult.PinAlreadyConfigured)
        assertThat(h.manager.unlockWithPin("4821"))
            .isEqualTo(VaultLockResult.Unlocked(VaultUnlockMethod.PIN, h.clock.now))
    }

    @Test
    fun setPinOnUnlockedBiometricOnlyVaultAddsPinAndRelocks() = runTest {
        val h = Harness()
        assertThat(h.manager.enableBiometric()).isEqualTo(VaultLockResult.Success)
        assertThat(h.manager.state.value).isEqualTo(
            VaultLockState.Locked(
                pinEnabled = false,
                biometricEnabled = true,
                failedAttempts = 0,
                lockoutUntilEpochMillis = null,
                autoLockTimeoutMillis = 60_000L,
            ),
        )
        assertThat(h.manager.setPin("4821")).isEqualTo(VaultLockResult.VaultUnlockedRequired)
        assertThat(h.manager.unlockWithBiometric())
            .isEqualTo(VaultLockResult.Unlocked(VaultUnlockMethod.BIOMETRIC, h.clock.now))
        assertThat(h.manager.setPin("4821")).isEqualTo(VaultLockResult.Success)
        assertThat(h.manager.state.value).isInstanceOf(VaultLockState.Locked::class.java)
        assertThat(h.manager.unlockWithPin("4821")).isInstanceOf(VaultLockResult.Unlocked::class.java)
    }

    @Test
    fun trivialPinsRejectedOnlyWhenPolicyEnabled() {
        val permissive = Harness()
        assertThat(permissive.manager.setPin("1234")).isEqualTo(VaultLockResult.Success)

        val strict = Harness(pinPolicy = VaultPinPolicy(rejectTrivialPins = true))
        assertThat(strict.manager.setPin("1111"))
            .isEqualTo(VaultLockResult.PinPolicyViolation(VaultPinPolicyViolation.TRIVIAL))
        assertThat(strict.manager.setPin("1234"))
            .isEqualTo(VaultLockResult.PinPolicyViolation(VaultPinPolicyViolation.TRIVIAL))
        assertThat(strict.manager.setPin("4321"))
            .isEqualTo(VaultLockResult.PinPolicyViolation(VaultPinPolicyViolation.TRIVIAL))
        assertThat(strict.manager.setPin("1357")).isEqualTo(VaultLockResult.Success)
    }

    @Test
    fun setPinUsesConfiguredDefaultTimeout() {
        val h = Harness(defaultTimeout = 15_000L)
        assertThat(h.manager.setAutoLockTimeout(30_000L)).isEqualTo(VaultLockResult.Success)
        assertThat(h.manager.autoLockTimeoutMillis).isEqualTo(30_000L)
        assertThat(h.manager.setPin("4821")).isEqualTo(VaultLockResult.Success)
        assertThat(h.store.load()!!.autoLockTimeoutMillis).isEqualTo(30_000L)
    }

    // ---- PIN unlock and counting ----------------------------------------------------------

    @Test
    fun unlockWithCorrectPinStartsSession() {
        val h = Harness()
        h.manager.setPin("4821")
        val result = h.manager.unlockWithPin("4821")
        assertThat(result).isEqualTo(VaultLockResult.Unlocked(VaultUnlockMethod.PIN, h.clock.now))
        val state = h.manager.state.value as VaultLockState.Unlocked
        assertThat(state.method).isEqualTo(VaultUnlockMethod.PIN)
        assertThat(state.unlockedAtEpochMillis).isEqualTo(h.clock.now)
        assertThat(state.pinEnabled).isTrue()
        assertThat(state.biometricEnabled).isFalse()
        assertThat(state.backgroundedAtEpochMillis).isNull()
        // Already unlocked: repeating unlock returns the existing session.
        assertThat(h.manager.unlockWithPin("0000"))
            .isEqualTo(VaultLockResult.Unlocked(VaultUnlockMethod.PIN, h.clock.now))
    }

    @Test
    fun unlockWithPinRequiresConfiguredPin() = runTest {
        val h = Harness()
        assertThat(h.manager.unlockWithPin("4821")).isEqualTo(VaultLockResult.NotInitialized)
        h.manager.enableBiometric()
        assertThat(h.manager.unlockWithPin("4821")).isEqualTo(VaultLockResult.PinNotConfigured)
    }

    @Test
    fun wrongPinCountsDownRemainingAttempts() {
        val h = Harness()
        h.manager.setPin("4821")
        assertThat(h.manager.unlockWithPin("0000"))
            .isEqualTo(VaultLockResult.IncorrectPin(remainingAttempts = 4))
        assertThat(h.manager.unlockWithPin("1111"))
            .isEqualTo(VaultLockResult.IncorrectPin(remainingAttempts = 3))
        assertThat(h.manager.state.value).isEqualTo(
            VaultLockState.Locked(
                pinEnabled = true,
                biometricEnabled = false,
                failedAttempts = 2,
                lockoutUntilEpochMillis = null,
                autoLockTimeoutMillis = 60_000L,
            ),
        )
        assertThat(h.store.load()!!.failedPinAttempts).isEqualTo(2)
        // Correct PIN resets the counter.
        assertThat(h.manager.unlockWithPin("4821")).isInstanceOf(VaultLockResult.Unlocked::class.java)
        h.manager.lockNow()
        assertThat((h.manager.state.value as VaultLockState.Locked).failedAttempts).isEqualTo(0)
        assertThat(h.manager.unlockWithPin("0000"))
            .isEqualTo(VaultLockResult.IncorrectPin(remainingAttempts = 4))
    }

    @Test
    fun lockoutStartsAfterMaxFailedAttemptsAndBlocksCorrectPin() {
        val h = Harness(maxFailedAttempts = 3)
        h.manager.setPin("4821")
        assertThat(h.manager.unlockWithPin("0000"))
            .isEqualTo(VaultLockResult.IncorrectPin(remainingAttempts = 2))
        assertThat(h.manager.unlockWithPin("0000"))
            .isEqualTo(VaultLockResult.IncorrectPin(remainingAttempts = 1))
        val lockedOutAt = h.clock.now + 30_000L
        assertThat(h.manager.unlockWithPin("0000"))
            .isEqualTo(VaultLockResult.LockedOut(untilEpochMillis = lockedOutAt))
        val locked = h.manager.state.value as VaultLockState.Locked
        assertThat(locked.lockoutUntilEpochMillis).isEqualTo(lockedOutAt)
        assertThat(locked.failedAttempts).isEqualTo(0)
        assertThat(h.manager.remainingLockoutMillis()).isEqualTo(30_000L)

        // Correct PIN is rejected for the whole lockout window, without hashing it.
        val verificationsBefore = h.hasher.verifications
        assertThat(h.manager.unlockWithPin("4821"))
            .isEqualTo(VaultLockResult.LockedOut(untilEpochMillis = lockedOutAt))
        assertThat(h.hasher.verifications).isEqualTo(verificationsBefore)
        assertThat(h.manager.state.value).isInstanceOf(VaultLockState.Locked::class.java)

        // Boundary: 1 ms before the end is still locked out.
        h.clock.advanceBy(29_999L)
        assertThat(h.manager.remainingLockoutMillis()).isEqualTo(1L)
        assertThat(h.manager.unlockWithPin("4821"))
            .isEqualTo(VaultLockResult.LockedOut(untilEpochMillis = lockedOutAt))
        assertThat(h.hasher.verifications).isEqualTo(verificationsBefore)

        // Boundary: exactly at the end the lockout has expired.
        h.clock.advanceBy(1L)
        assertThat(h.manager.remainingLockoutMillis()).isEqualTo(0L)
        assertThat(h.manager.unlockWithPin("4821"))
            .isEqualTo(VaultLockResult.Unlocked(VaultUnlockMethod.PIN, h.clock.now))
        val stored = h.store.load()!!
        assertThat(stored.lockoutUntilEpochMillis).isNull()
        assertThat(stored.failedPinAttempts).isEqualTo(0)
    }

    @Test
    fun wrongPinDuringLockoutDoesNotIncrementOrHash() {
        val h = Harness(maxFailedAttempts = 2)
        h.manager.setPin("4821")
        h.manager.unlockWithPin("0000")
        val until = h.clock.now + 30_000L
        assertThat(h.manager.unlockWithPin("0000"))
            .isEqualTo(VaultLockResult.LockedOut(untilEpochMillis = until))
        val verificationsBefore = h.hasher.verifications
        repeat(10) {
            assertThat(h.manager.unlockWithPin("9999"))
                .isEqualTo(VaultLockResult.LockedOut(untilEpochMillis = until))
        }
        assertThat(h.hasher.verifications).isEqualTo(verificationsBefore)
        assertThat(h.store.load()!!.lockoutUntilEpochMillis).isEqualTo(until)
        assertThat(h.store.load()!!.lockoutStage).isEqualTo(1)
    }

    @Test
    fun backoffEscalatesAndCapsAtLastStep() {
        val h = Harness(maxFailedAttempts = 2, backoff = listOf(30_000L, 60_000L, 300_000L))
        h.manager.setPin("4821")

        fun triggerLockout(): Long {
            h.manager.unlockWithPin("0000")
            val result = h.manager.unlockWithPin("0000")
            return (result as VaultLockResult.LockedOut).untilEpochMillis
        }

        var until = triggerLockout()
        assertThat(until - h.clock.now).isEqualTo(30_000L)
        h.clock.advanceBy(30_000L)

        until = triggerLockout()
        assertThat(until - h.clock.now).isEqualTo(60_000L)
        h.clock.advanceBy(60_000L)

        until = triggerLockout()
        assertThat(until - h.clock.now).isEqualTo(300_000L)
        assertThat(h.store.load()!!.lockoutStage).isEqualTo(3)
        h.clock.advanceBy(300_000L)

        // Cap: the last entry repeats indefinitely.
        until = triggerLockout()
        assertThat(until - h.clock.now).isEqualTo(300_000L)
        assertThat(h.store.load()!!.lockoutStage).isEqualTo(4)
        h.clock.advanceBy(300_000L)

        // A successful unlock resets attempts and the escalation stage.
        assertThat(h.manager.unlockWithPin("4821")).isInstanceOf(VaultLockResult.Unlocked::class.java)
        val stored = h.store.load()!!
        assertThat(stored.lockoutStage).isEqualTo(0)
        assertThat(stored.failedPinAttempts).isEqualTo(0)

        h.manager.lockNow()
        until = triggerLockout()
        assertThat(until - h.clock.now).isEqualTo(30_000L)
    }

    @Test
    fun refreshExpiresLockoutAndPersistsReset() {
        val h = Harness(maxFailedAttempts = 1)
        h.manager.setPin("4821")
        val result = h.manager.unlockWithPin("0000") as VaultLockResult.LockedOut
        assertThat((h.manager.state.value as VaultLockState.Locked).lockoutUntilEpochMillis)
            .isEqualTo(result.untilEpochMillis)

        h.clock.advanceBy(30_000L)
        h.manager.onTimerTick()
        val state = h.manager.state.value as VaultLockState.Locked
        assertThat(state.lockoutUntilEpochMillis).isNull()
        assertThat(state.failedAttempts).isEqualTo(0)
        assertThat(h.store.load()!!.lockoutUntilEpochMillis).isNull()
        assertThat(h.store.load()!!.lockoutStage).isEqualTo(1)
    }

    // ---- biometric -------------------------------------------------------------------------

    @Test
    fun biometricUnlockAfterEnable() = runTest {
        val h = Harness()
        h.manager.setPin("4821")
        // Enabling from a locked vault requires an authenticated session.
        assertThat(h.manager.enableBiometric()).isEqualTo(VaultLockResult.VaultUnlockedRequired)
        assertThat(h.biometric.promptCount).isEqualTo(0)

        h.manager.unlockWithPin("4821")
        assertThat(h.manager.enableBiometric()).isEqualTo(VaultLockResult.Success)
        assertThat(h.biometric.promptCount).isEqualTo(1)
        val stored = h.store.load()!!
        assertThat(stored.biometricEnabled).isTrue()
        assertThat((h.manager.state.value as VaultLockState.Unlocked).biometricEnabled).isTrue()

        // Idempotent when already enabled.
        assertThat(h.manager.enableBiometric()).isEqualTo(VaultLockResult.Success)
        assertThat(h.biometric.promptCount).isEqualTo(1)

        h.manager.lockNow()
        assertThat((h.manager.state.value as VaultLockState.Locked).biometricEnabled).isTrue()
        assertThat(h.manager.unlockWithBiometric())
            .isEqualTo(VaultLockResult.Unlocked(VaultUnlockMethod.BIOMETRIC, h.clock.now))
        assertThat((h.manager.state.value as VaultLockState.Unlocked).method)
            .isEqualTo(VaultUnlockMethod.BIOMETRIC)
    }

    @Test
    fun biometricFailuresFallBackToPinWithoutCountingAttempts() = runTest {
        val h = Harness()
        h.manager.setPin("4821")
        h.manager.unlockWithPin("4821")
        h.manager.enableBiometric()
        h.manager.lockNow()

        h.biometric.result = BiometricResult.Failed
        assertThat(h.manager.unlockWithBiometric()).isEqualTo(VaultLockResult.BiometricFailed)
        assertThat((h.manager.state.value as VaultLockState.Locked).failedAttempts).isEqualTo(0)

        h.biometric.result = BiometricResult.Canceled
        assertThat(h.manager.unlockWithBiometric()).isEqualTo(VaultLockResult.BiometricCanceled)

        h.biometric.result = BiometricResult.Error
        assertThat(h.manager.unlockWithBiometric()).isEqualTo(VaultLockResult.BiometricFailed)

        h.biometric.result = BiometricResult.Unavailable
        assertThat(h.manager.unlockWithBiometric()).isEqualTo(VaultLockResult.BiometricUnavailable)

        h.biometric.available = false
        assertThat(h.manager.unlockWithBiometric()).isEqualTo(VaultLockResult.BiometricUnavailable)

        h.biometric.available = true
        h.biometric.result = BiometricResult.Succeeded
        assertThat((h.manager.state.value as VaultLockState.Locked).failedAttempts).isEqualTo(0)
        assertThat(h.manager.unlockWithPin("4821"))
            .isEqualTo(VaultLockResult.Unlocked(VaultUnlockMethod.PIN, h.clock.now))
    }

    @Test
    fun biometricNotEnabledAndUnavailableResults() = runTest {
        val h = Harness()
        h.manager.setPin("4821")
        h.manager.unlockWithPin("4821")
        h.manager.lockNow()
        assertThat(h.manager.unlockWithBiometric()).isEqualTo(VaultLockResult.BiometricNotEnabled)
        assertThat(h.biometric.promptCount).isEqualTo(0)

        // No authenticator bound: enabling reports unavailable.
        val unboundStore = InMemoryVaultLockStore()
        val unbound = VaultLockManager(
            store = unboundStore,
            pinHasher = CountingPinHasher(),
            biometricAuthenticator = null,
            clock = { h.clock.now },
        )
        assertThat(unbound.setPin("4821")).isEqualTo(VaultLockResult.Success)
        assertThat(unbound.enableBiometric()).isEqualTo(VaultLockResult.BiometricUnavailable)

        h.manager.unlockWithPin("4821")
        h.biometric.available = false
        assertThat(h.manager.enableBiometric()).isEqualTo(VaultLockResult.BiometricUnavailable)
        assertThat(h.store.load()!!.biometricEnabled).isFalse()
    }

    @Test
    fun enableBiometricCanceledOrFailedDoesNotEnable() = runTest {
        val h = Harness()
        h.manager.setPin("4821")
        h.manager.unlockWithPin("4821")

        h.biometric.result = BiometricResult.Canceled
        assertThat(h.manager.enableBiometric()).isEqualTo(VaultLockResult.BiometricCanceled)
        h.biometric.result = BiometricResult.Failed
        assertThat(h.manager.enableBiometric()).isEqualTo(VaultLockResult.BiometricFailed)
        h.biometric.result = BiometricResult.Error
        assertThat(h.manager.enableBiometric()).isEqualTo(VaultLockResult.BiometricFailed)
        h.biometric.result = BiometricResult.Unavailable
        assertThat(h.manager.enableBiometric()).isEqualTo(VaultLockResult.BiometricUnavailable)
        assertThat(h.store.load()!!.biometricEnabled).isFalse()
        assertThat((h.manager.state.value as VaultLockState.Unlocked).biometricEnabled).isFalse()
    }

    @Test
    fun lockoutBlocksBiometricUntilExpiry() = runTest {
        val h = Harness(maxFailedAttempts = 2)
        h.manager.setPin("4821")
        h.manager.unlockWithPin("4821")
        h.manager.enableBiometric()
        h.manager.lockNow()

        h.manager.unlockWithPin("0000")
        val until = (h.manager.unlockWithPin("0000") as VaultLockResult.LockedOut).untilEpochMillis

        val promptsBefore = h.biometric.promptCount
        assertThat(h.manager.unlockWithBiometric())
            .isEqualTo(VaultLockResult.LockedOut(untilEpochMillis = until))
        assertThat(h.biometric.promptCount).isEqualTo(promptsBefore)

        // Still blocked 1 ms before expiry, allowed at exactly until.
        h.clock.advanceBy(29_999L)
        assertThat(h.manager.unlockWithBiometric())
            .isEqualTo(VaultLockResult.LockedOut(untilEpochMillis = until))
        h.clock.advanceBy(1L)
        assertThat(h.manager.unlockWithBiometric())
            .isEqualTo(VaultLockResult.Unlocked(VaultUnlockMethod.BIOMETRIC, h.clock.now))
        assertThat(h.biometric.promptCount).isEqualTo(promptsBefore + 1)
        assertThat(h.store.load()!!.lockoutUntilEpochMillis).isNull()
        assertThat(h.store.load()!!.lockoutStage).isEqualTo(0)
    }

    @Test
    fun lockoutBeginningDuringBiometricPromptWins() = runTest {
        val clock = TestClock()
        val hasher = CountingPinHasher()
        lateinit var manager: VaultLockManager
        val racingBiometric = object : BiometricAuthenticator {
            override fun isAvailable(): Boolean = true
            override suspend fun authenticate(): BiometricResult {
                // Simulate another caller triggering the PIN lockout while the prompt is open.
                manager.unlockWithPin("0000")
                manager.unlockWithPin("0000")
                return BiometricResult.Succeeded
            }
        }
        manager = VaultLockManager(
            store = InMemoryVaultLockStore(),
            pinHasher = hasher,
            biometricAuthenticator = racingBiometric,
            clock = { clock.now },
            maxFailedAttempts = 2,
        )
        manager.setPin("4821")
        manager.unlockWithPin("4821")
        assertThat(manager.enableBiometric()).isEqualTo(VaultLockResult.Success)
        manager.lockNow()

        // The first attempt inside the prompt triggers the lockout (two attempts); the pending
        // biometric success is re-checked against the lockout and must not unlock.
        val result = manager.unlockWithBiometric()
        assertThat(result).isInstanceOf(VaultLockResult.LockedOut::class.java)
        assertThat(manager.state.value).isInstanceOf(VaultLockState.Locked::class.java)
    }

    @Test
    fun disableBiometricRequiresUnlockedSessionAndKeepsOrDropsLock() = runTest {
        val h = Harness()
        assertThat(h.manager.disableBiometric()).isEqualTo(VaultLockResult.NotInitialized)
        h.manager.setPin("4821")
        assertThat(h.manager.disableBiometric()).isEqualTo(VaultLockResult.BiometricNotEnabled)

        h.manager.unlockWithPin("4821")
        h.manager.enableBiometric()
        h.manager.lockNow()
        assertThat(h.manager.disableBiometric()).isEqualTo(VaultLockResult.VaultUnlockedRequired)

        h.manager.unlockWithPin("4821")
        assertThat(h.manager.disableBiometric()).isEqualTo(VaultLockResult.Success)
        assertThat(h.store.load()!!.biometricEnabled).isFalse()
        assertThat(h.manager.state.value).isInstanceOf(VaultLockState.Unlocked::class.java)

        // Biometric-only lock: disabling the last method clears the store.
        val bio = Harness()
        bio.manager.enableBiometric()
        bio.manager.unlockWithBiometric()
        assertThat(bio.manager.disableBiometric()).isEqualTo(VaultLockResult.Success)
        assertThat(bio.manager.state.value).isEqualTo(VaultLockState.Uninitialized)
        assertThat(bio.store.load()).isNull()
        assertThat(bio.manager.hasConfiguredLock).isFalse()
    }

    // ---- auto-lock -------------------------------------------------------------------------

    @Test
    fun autoLockTimeoutOnBackgroundToForegroundBoundaries() {
        val h = Harness(defaultTimeout = 60_000L)
        h.manager.setPin("4821")
        h.manager.unlockWithPin("4821")

        h.manager.onAppBackgrounded()
        assertThat((h.manager.state.value as VaultLockState.Unlocked).backgroundedAtEpochMillis)
            .isEqualTo(h.clock.now)

        // 1 ms before the timeout the session survives and the background stamp is cleared.
        h.clock.advanceBy(59_999L)
        val returned = h.manager.onAppForegrounded()
        assertThat(returned).isInstanceOf(VaultLockState.Unlocked::class.java)
        assertThat((returned as VaultLockState.Unlocked).backgroundedAtEpochMillis).isNull()

        // Boundary: exactly the timeout locks on foreground.
        h.manager.onAppBackgrounded()
        h.clock.advanceBy(60_000L)
        val locked = h.manager.onAppForegrounded()
        assertThat(locked).isInstanceOf(VaultLockState.Locked::class.java)
        assertThat(h.manager.state.value).isInstanceOf(VaultLockState.Locked::class.java)
    }

    @Test
    fun timerTickLocksWhileStillBackgrounded() {
        val h = Harness(defaultTimeout = 30_000L)
        h.manager.setPin("4821")
        h.manager.unlockWithPin("4821")
        h.manager.onAppBackgrounded()
        h.clock.advanceBy(29_999L)
        h.manager.onTimerTick()
        assertThat(h.manager.state.value).isInstanceOf(VaultLockState.Unlocked::class.java)
        h.clock.advanceBy(1L)
        h.manager.onTimerTick()
        assertThat(h.manager.state.value).isInstanceOf(VaultLockState.Locked::class.java)
    }

    @Test
    fun foregroundNeverTimesOut() {
        val h = Harness(defaultTimeout = 15_000L)
        h.manager.setPin("4821")
        h.manager.unlockWithPin("4821")
        h.clock.advanceBy(24 * 60 * 60 * 1000L)
        h.manager.onTimerTick()
        h.manager.refresh()
        assertThat(h.manager.state.value).isInstanceOf(VaultLockState.Unlocked::class.java)
    }

    @Test
    fun timeoutNeverOnlyWhenExplicitlyChosen() {
        val h = Harness(defaultTimeout = 60_000L)
        h.manager.setAutoLockTimeout(null)
        assertThat(h.manager.autoLockTimeoutMillis).isNull()
        h.manager.setPin("4821")
        assertThat(h.store.load()!!.autoLockTimeoutMillis).isNull()
        h.manager.unlockWithPin("4821")
        h.manager.onAppBackgrounded()
        assertThat((h.manager.state.value as VaultLockState.Unlocked).backgroundedAtEpochMillis).isNull()
        h.clock.advanceBy(7 * 24 * 60 * 60 * 1000L)
        h.manager.onTimerTick()
        assertThat(h.manager.onAppForegrounded()).isInstanceOf(VaultLockState.Unlocked::class.java)
        // "Never" disables the timeout only; an explicit lock still locks.
        h.manager.lockNow()
        assertThat(h.manager.state.value).isInstanceOf(VaultLockState.Locked::class.java)
    }

    @Test
    fun setAutoLockTimeoutPersistsAndLocksImmediatelyWhenAlreadyExpired() {
        val h = Harness(defaultTimeout = 60_000L)
        h.manager.setPin("4821")
        h.manager.unlockWithPin("4821")
        h.manager.onAppBackgrounded()
        h.clock.advanceBy(10_000L)
        assertThat(h.manager.setAutoLockTimeout(5_000L)).isEqualTo(VaultLockResult.Success)
        assertThat(h.manager.state.value).isInstanceOf(VaultLockState.Locked::class.java)
        assertThat(h.store.load()!!.autoLockTimeoutMillis).isEqualTo(5_000L)
    }

    @Test
    fun lockNowEndsSessionAndUninitializedStaysUninitialized() {
        val h = Harness()
        h.manager.lockNow()
        assertThat(h.manager.state.value).isEqualTo(VaultLockState.Uninitialized)
        h.manager.setPin("4821")
        h.manager.unlockWithPin("4821")
        h.manager.lockNow()
        assertThat(h.manager.state.value).isEqualTo(
            VaultLockState.Locked(
                pinEnabled = true,
                biometricEnabled = false,
                failedAttempts = 0,
                lockoutUntilEpochMillis = null,
                autoLockTimeoutMillis = 60_000L,
            ),
        )
    }

    // ---- change / remove PIN ---------------------------------------------------------------

    @Test
    fun changePinRequiresCurrentPinAndPolicy() {
        val h = Harness()
        assertThat(h.manager.changePin("4821", "9999")).isEqualTo(VaultLockResult.NotInitialized)
        h.manager.setPin("4821")
        assertThat(h.manager.changePin("0000", "9999"))
            .isEqualTo(VaultLockResult.IncorrectPin(remainingAttempts = 4))
        assertThat(h.store.load()!!.failedPinAttempts).isEqualTo(1)

        // Correct current PIN resets attempts even when the new PIN violates policy.
        assertThat(h.manager.changePin("4821", "12"))
            .isEqualTo(VaultLockResult.PinPolicyViolation(VaultPinPolicyViolation.TOO_SHORT))
        assertThat(h.store.load()!!.failedPinAttempts).isEqualTo(0)
        assertThat(h.manager.unlockWithPin("4821"))
            .isEqualTo(VaultLockResult.Unlocked(VaultUnlockMethod.PIN, h.clock.now))

        // Successful change relocks and replaces the verifier.
        val oldSalt = h.store.load()!!.pinSaltBase64
        val oldHash = h.store.load()!!.pinHashBase64
        assertThat(h.manager.changePin("4821", "7355608")).isEqualTo(VaultLockResult.Success)
        assertThat(h.manager.state.value).isInstanceOf(VaultLockState.Locked::class.java)
        val reloaded = h.store.load()!!
        assertThat(reloaded.pinSaltBase64).isNotEqualTo(oldSalt)
        assertThat(reloaded.pinHashBase64).isNotEqualTo(oldHash)
        assertThat(h.manager.unlockWithPin("4821"))
            .isEqualTo(VaultLockResult.IncorrectPin(remainingAttempts = 4))
        assertThat(h.manager.unlockWithPin("7355608"))
            .isEqualTo(VaultLockResult.Unlocked(VaultUnlockMethod.PIN, h.clock.now))
    }

    @Test
    fun changePinBlockedDuringLockoutAndWithoutPin() = runTest {
        val h = Harness(maxFailedAttempts = 1)
        h.manager.setPin("4821")
        val until = (h.manager.unlockWithPin("0000") as VaultLockResult.LockedOut).untilEpochMillis
        assertThat(h.manager.changePin("4821", "9999"))
            .isEqualTo(VaultLockResult.LockedOut(untilEpochMillis = until))
        h.clock.advanceBy(30_000L)
        assertThat(h.manager.changePin("4821", "9999")).isEqualTo(VaultLockResult.Success)

        val bio = Harness()
        bio.manager.enableBiometric()
        assertThat(bio.manager.changePin("0000", "9999")).isEqualTo(VaultLockResult.PinNotConfigured)
    }

    @Test
    fun removePinRequiresCurrentPinAndDropsOrKeepsLock() = runTest {
        val h = Harness()
        assertThat(h.manager.removePin("4821")).isEqualTo(VaultLockResult.NotInitialized)
        h.manager.setPin("4821")
        assertThat(h.manager.removePin("0000"))
            .isEqualTo(VaultLockResult.IncorrectPin(remainingAttempts = 4))
        assertThat(h.store.load()!!.pinEnabled).isTrue()

        // PIN-only lock: removal disables the lock entirely.
        assertThat(h.manager.removePin("4821")).isEqualTo(VaultLockResult.Success)
        assertThat(h.manager.state.value).isEqualTo(VaultLockState.Uninitialized)
        assertThat(h.store.load()).isNull()
        assertThat(h.manager.hasConfiguredLock).isFalse()

        // PIN + biometric: removal keeps the biometric-only lock.
        val both = Harness()
        both.manager.setPin("4821")
        both.manager.unlockWithPin("4821")
        both.manager.enableBiometric()
        assertThat(both.manager.removePin("4821")).isEqualTo(VaultLockResult.Success)
        assertThat(both.manager.state.value).isEqualTo(
            VaultLockState.Locked(
                pinEnabled = false,
                biometricEnabled = true,
                failedAttempts = 0,
                lockoutUntilEpochMillis = null,
                autoLockTimeoutMillis = 60_000L,
            ),
        )
        assertThat(both.store.load()!!.pinHashBase64).isNull()
        assertThat(both.store.load()!!.pinSaltBase64).isNull()
        assertThat(both.manager.unlockWithPin("4821")).isEqualTo(VaultLockResult.PinNotConfigured)
        assertThat(both.manager.unlockWithBiometric())
            .isEqualTo(VaultLockResult.Unlocked(VaultUnlockMethod.BIOMETRIC, both.clock.now))
    }

    // ---- persistence & process death -------------------------------------------------------

    @Test
    fun processDeathStartsLockedNeverUnlocked() {
        val h = Harness()
        h.manager.setPin("4821")
        h.manager.unlockWithPin("4821")
        assertThat(h.manager.state.value).isInstanceOf(VaultLockState.Unlocked::class.java)

        val restarted = h.restartProcess()
        assertThat(restarted.state.value).isEqualTo(
            VaultLockState.Locked(
                pinEnabled = true,
                biometricEnabled = false,
                failedAttempts = 0,
                lockoutUntilEpochMillis = null,
                autoLockTimeoutMillis = 60_000L,
            ),
        )
        assertThat(restarted.unlockWithPin("4821"))
            .isEqualTo(VaultLockResult.Unlocked(VaultUnlockMethod.PIN, h.clock.now))
    }

    @Test
    fun processDeathRestoresPersistedLockoutAndAttempts() {
        val h = Harness(maxFailedAttempts = 3)
        h.manager.setPin("4821")
        h.manager.unlockWithPin("0000")
        h.manager.unlockWithPin("0000")

        val restartedWithAttempts = h.restartProcess()
        assertThat((restartedWithAttempts.state.value as VaultLockState.Locked).failedAttempts).isEqualTo(2)
        assertThat(restartedWithAttempts.unlockWithPin("0000"))
            .isEqualTo(VaultLockResult.LockedOut(untilEpochMillis = h.clock.now + 30_000L))

        // Restart while locked out: lockout is still enforced and cannot be bypassed with the PIN.
        val restartedWhileLockedOut = h.restartProcess()
        val lockedState = restartedWhileLockedOut.state.value as VaultLockState.Locked
        assertThat(lockedState.lockoutUntilEpochMillis).isEqualTo(h.clock.now + 30_000L)
        assertThat(restartedWhileLockedOut.unlockWithPin("4821"))
            .isEqualTo(VaultLockResult.LockedOut(untilEpochMillis = h.clock.now + 30_000L))

        h.clock.advanceBy(30_000L)
        val restartedAfterExpiry = h.restartProcess()
        assertThat((restartedAfterExpiry.state.value as VaultLockState.Locked).lockoutUntilEpochMillis)
            .isNull()
        assertThat(restartedAfterExpiry.unlockWithPin("4821"))
            .isEqualTo(VaultLockResult.Unlocked(VaultUnlockMethod.PIN, h.clock.now))
    }

    @Test
    fun processDeathDuringBackgroundAfterTimeoutStartsLocked() {
        val h = Harness(defaultTimeout = 15_000L)
        h.manager.setPin("4821")
        h.manager.unlockWithPin("4821")
        h.manager.onAppBackgrounded()
        h.clock.advanceBy(15_000L)
        val restarted = h.restartProcess()
        assertThat(restarted.state.value).isInstanceOf(VaultLockState.Locked::class.java)
    }

    @Test
    fun persistenceRoundTripsNonSecretConfigAndVerifier() = runTest {
        val h = Harness()
        h.manager.setPin("4821")
        h.manager.unlockWithPin("4821")
        h.manager.enableBiometric()
        h.manager.setAutoLockTimeout(300_000L)
        h.manager.lockNow()
        h.manager.unlockWithPin("0000")

        val persisted = h.store.load()!!
        val restarted = h.restartProcess()
        val state = restarted.state.value as VaultLockState.Locked
        assertThat(state.pinEnabled).isTrue()
        assertThat(state.biometricEnabled).isTrue()
        assertThat(state.failedAttempts).isEqualTo(1)
        assertThat(state.autoLockTimeoutMillis).isEqualTo(300_000L)
        assertThat(persisted.pinHashIterations).isEqualTo(TEST_ITERATIONS)
        assertThat(restarted.unlockWithPin("4821"))
            .isEqualTo(VaultLockResult.Unlocked(VaultUnlockMethod.PIN, h.clock.now))
    }

    @Test
    fun corruptConfigWithoutLockFallsBackToUninitializedAndClearsStore() {
        val store = InMemoryVaultLockStore(
            VaultLockConfig(pinEnabled = false, biometricEnabled = false),
        )
        val manager = VaultLockManager(
            store = store,
            pinHasher = Pbkdf2VaultPinHasher(iterations = TEST_ITERATIONS),
            clock = { 1_000L },
        )
        assertThat(manager.state.value).isEqualTo(VaultLockState.Uninitialized)
        assertThat(store.load()).isNull()
    }

    @Test
    fun oppositeLockIsRemovedWhenPersistenceExists() {
        // First manager persisted a PIN; a new manager over the same store loads it.
        val h = Harness()
        h.manager.setPin("4821")
        val secondStore = h.store
        val second = VaultLockManager(
            store = secondStore,
            pinHasher = h.hasher,
            clock = { h.clock.now },
        )
        assertThat(second.state.value).isInstanceOf(VaultLockState.Locked::class.java)
        assertThat(second.unlockWithPin("4821")).isInstanceOf(VaultLockResult.Unlocked::class.java)
    }

    // ---- verifier & secret hygiene ----------------------------------------------------------

    @Test
    fun productionVerifierIsSaltedPbkdf2() {
        assertThat(Pbkdf2VaultPinHasher.DEFAULT_ITERATIONS).isEqualTo(120_000)
        assertThat(Pbkdf2VaultPinHasher().iterations).isEqualTo(120_000)
        // Fast instance for the behaviour checks below.
        val hasher = Pbkdf2VaultPinHasher(iterations = TEST_ITERATIONS)
        val saltA = hasher.newSalt()
        val saltB = hasher.newSalt()
        assertThat(saltA).isNotEqualTo(saltB)
        assertThat(java.util.Base64.getDecoder().decode(saltA)).hasLength(16)
        val hashA = hasher.hash("4821", saltA, TEST_ITERATIONS)
        val hashB = hasher.hash("4821", saltB, TEST_ITERATIONS)
        assertThat(hashA).isNotEqualTo(hashB)
        assertThat(hasher.verify("4821", saltA, hashA, TEST_ITERATIONS)).isTrue()
        assertThat(hasher.verify("4821", saltB, hashA, TEST_ITERATIONS)).isFalse()
        assertThat(hasher.verify("4822", saltA, hashA, TEST_ITERATIONS)).isFalse()
        assertThat(hashA).doesNotContain("4821")
        // Corrupt verifier input returns false rather than throwing.
        assertThat(hasher.verify("4821", "not base64!", hashA, TEST_ITERATIONS)).isFalse()
        assertThat(hasher.verify("4821", saltA, "not base64!", TEST_ITERATIONS)).isFalse()
        assertThat(hasher.verify("4821", saltA, hashA, 0)).isFalse()
    }

    @Test
    fun secretHygieneOfStatesAndResults() {
        val h = Harness()
        h.manager.setPin("4821")
        val stored = h.store.load()!!
        val salt = stored.pinSaltBase64!!
        val hash = stored.pinHashBase64!!
        val printed = listOf(
            h.manager.state.value.toString(),
            stored.toString(),
            VaultLockResult.Success.toString(),
            VaultLockResult.IncorrectPin(4).toString(),
            VaultLockResult.LockedOut(h.clock.now).toString(),
            VaultLockResult.Unlocked(VaultUnlockMethod.PIN, h.clock.now).toString(),
        ).joinToString("\n")
        assertThat(printed).doesNotContain("4821")
        assertThat(printed).doesNotContain(salt)
        assertThat(printed).doesNotContain(hash)
        assertThat(stored.toString()).contains("verifier=[redacted]")

        h.manager.unlockWithPin("4821")
        val unlockedPrinted = h.manager.state.value.toString()
        assertThat(unlockedPrinted).doesNotContain("4821")
        assertThat(unlockedPrinted).doesNotContain(hash)
    }

    @Test
    fun stateFlowReflectsTransitions() = runTest {
        val h = Harness()
        assertThat(h.manager.state.value).isEqualTo(VaultLockState.Uninitialized)
        h.manager.setPin("4821")
        assertThat(h.manager.state.value).isInstanceOf(VaultLockState.Locked::class.java)
        h.manager.unlockWithPin("4821")
        assertThat(h.manager.state.value).isInstanceOf(VaultLockState.Unlocked::class.java)
        h.manager.lockNow()
        assertThat(h.manager.state.value).isInstanceOf(VaultLockState.Locked::class.java)
        h.manager.unlockWithPin("4821")
        h.manager.removePin("4821")
        assertThat(h.manager.state.value).isEqualTo(VaultLockState.Uninitialized)
    }
}
