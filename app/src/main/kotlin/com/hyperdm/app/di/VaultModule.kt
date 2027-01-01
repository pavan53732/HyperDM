package com.hyperdm.app.di

import android.content.Context
import com.hyperdm.app.features.vault.AndroidBiometricAuthenticator
import com.hyperdm.app.features.vault.AutofillNeverPromptStore
import com.hyperdm.app.features.vault.AutofillPromptVaultPort
import com.hyperdm.app.features.vault.BiometricAuthenticator
import com.hyperdm.app.features.vault.Pbkdf2VaultPinHasher
import com.hyperdm.app.features.vault.SharedPreferencesNeverPromptStore
import com.hyperdm.app.features.vault.SharedPreferencesVaultLockStore
import com.hyperdm.app.features.vault.VaultAutofillPromptVaultPort
import com.hyperdm.app.features.vault.VaultLockManager
import com.hyperdm.app.features.vault.VaultLockStore
import com.hyperdm.app.features.vault.VaultPinHasher
import com.hyperdm.core.vault.PasswordVaultRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object VaultModule {

    /**
     * Wave 13 vault lock (W13-03): PIN verifier in private SharedPreferences, biometric prompt
     * through the activity-attached [AndroidBiometricAuthenticator].
     */
    @Provides
    @Singleton
    fun vaultLockStore(@ApplicationContext context: Context): VaultLockStore =
        SharedPreferencesVaultLockStore(context)

    @Provides
    @Singleton
    fun vaultPinHasher(): VaultPinHasher = Pbkdf2VaultPinHasher()

    @Provides
    @Singleton
    fun biometricAuthenticator(
        impl: AndroidBiometricAuthenticator,
    ): BiometricAuthenticator = impl

    @Provides
    @Singleton
    fun vaultLockManager(
        store: VaultLockStore,
        hasher: VaultPinHasher,
        biometric: BiometricAuthenticator,
    ): VaultLockManager = VaultLockManager(
        store = store,
        pinHasher = hasher,
        biometricAuthenticator = biometric,
    )

    /** Wave 13 save/update prompt ports (W13-08): exact-origin vault writes + suppression store. */
    @Provides
    @Singleton
    fun autofillPromptVaultPort(
        repository: PasswordVaultRepository,
        lockManager: VaultLockManager,
    ): AutofillPromptVaultPort = VaultAutofillPromptVaultPort(repository, lockManager)

    @Provides
    @Singleton
    fun autofillNeverPromptStore(@ApplicationContext context: Context): AutofillNeverPromptStore =
        SharedPreferencesNeverPromptStore(context)
}
