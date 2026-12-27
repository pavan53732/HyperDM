package com.hyperdm.app.features.vault

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SharedPreferencesVaultLockStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val preferencesName = "vault_lock_store_test"

    @Test
    fun roundTripsConfigIncludingNullTimeoutAndLockout() {
        val store = SharedPreferencesVaultLockStore(context, preferencesName)
        store.clear()
        assertThat(store.load()).isNull()

        val config = VaultLockConfig(
            pinEnabled = true,
            pinSaltBase64 = "c2FsdC0xNi1ieXRlcw==",
            pinHashBase64 = "aGFzaC12YWx1ZQ==",
            pinHashIterations = 120_000,
            biometricEnabled = true,
            failedPinAttempts = 2,
            lockoutUntilEpochMillis = 1_700_000_000_000L,
            lockoutStage = 3,
            autoLockTimeoutMillis = null,
        )
        store.save(config)
        assertThat(store.load()).isEqualTo(config)

        val withTimeout = config.copy(
            lockoutUntilEpochMillis = null,
            failedPinAttempts = 0,
            autoLockTimeoutMillis = 300_000L,
        )
        store.save(withTimeout)
        assertThat(store.load()).isEqualTo(withTimeout)

        store.clear()
        assertThat(store.load()).isNull()
    }

    @Test
    fun sanitizesCorruptVerifierAndDefaultsIterations() {
        val store = SharedPreferencesVaultLockStore(context, preferencesName)
        store.clear()
        store.save(
            VaultLockConfig(
                pinEnabled = true,
                pinSaltBase64 = null,
                pinHashBase64 = null,
                biometricEnabled = true,
                autoLockTimeoutMillis = 15_000L,
            ),
        )
        val loaded = store.load()!!
        assertThat(loaded.pinEnabled).isFalse()
        assertThat(loaded.biometricEnabled).isTrue()
        assertThat(loaded.autoLockTimeoutMillis).isEqualTo(15_000L)
    }

    @Test
    fun managerRestoresLockoutFromSharedPreferencesAfterProcessDeath() {
        val clock = TestClock()
        val hasher = Pbkdf2VaultPinHasher(iterations = 1_000)
        val first = VaultLockManager(
            store = SharedPreferencesVaultLockStore(context, preferencesName).also { it.clear() },
            pinHasher = hasher,
            clock = { clock.now },
            maxFailedAttempts = 2,
        )
        assertThat(first.setPin("4821")).isEqualTo(VaultLockResult.Success)
        first.unlockWithPin("0000")
        val until = (first.unlockWithPin("0000") as VaultLockResult.LockedOut).untilEpochMillis

        val restarted = VaultLockManager(
            store = SharedPreferencesVaultLockStore(context, preferencesName),
            pinHasher = hasher,
            clock = { clock.now },
            maxFailedAttempts = 2,
        )
        assertThat(restarted.state.value).isInstanceOf(VaultLockState.Locked::class.java)
        assertThat(restarted.unlockWithPin("4821"))
            .isEqualTo(VaultLockResult.LockedOut(untilEpochMillis = until))
        clock.advanceBy(30_000L)
        assertThat(restarted.unlockWithPin("4821"))
            .isEqualTo(VaultLockResult.Unlocked(VaultUnlockMethod.PIN, clock.now))
    }

    private class TestClock(var now: Long = 1_700_000_000_000L) {
        fun advanceBy(millis: Long) {
            now += millis
        }
    }
}
