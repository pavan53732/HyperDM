package com.hyperdm.app.features.vault

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.biometric.AuthenticationRequest
import androidx.biometric.AuthenticationResult
import androidx.biometric.AuthenticationResultCallback
import androidx.biometric.AuthenticationResultLauncher
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.biometric.registerForAuthenticationResult
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * W13-03 adapter: `androidx.biometric` 1.4.0 -> [BiometricAuthenticator].
 *
 * [MainActivity] attaches itself in `onCreate` and detaches in `onDestroy`; the prompt needs the
 * current `ComponentActivity` to host the system biometric UI. While no activity is attached (or
 * the device has no enrolled strong biometric) [authenticate] reports
 * [BiometricResult.Unavailable] and the vault stays on the PIN path.
 */
@Singleton
class AndroidBiometricAuthenticator @Inject constructor(
    @ApplicationContext private val context: Context,
) : BiometricAuthenticator {
    @Volatile
    private var activity: ComponentActivity? = null

    @Volatile
    private var executor: Executor? = null

    fun attach(activity: ComponentActivity) {
        this.activity = activity
        this.executor = ContextCompat.getMainExecutor(activity)
    }

    fun detach(activity: ComponentActivity) {
        if (this.activity === activity) {
            this.activity = null
            this.executor = null
        }
    }

    override fun isAvailable(): Boolean =
        BiometricManager.from(context).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG,
        ) == BiometricManager.BIOMETRIC_SUCCESS

    override suspend fun authenticate(): BiometricResult {
        val host = activity ?: return BiometricResult.Unavailable
        val runOn = executor ?: return BiometricResult.Unavailable
        if (!isAvailable()) return BiometricResult.Unavailable
        return suspendCancellableCoroutine { continuation ->
            val callback = object : AuthenticationResultCallback {
                override fun onAuthResult(result: AuthenticationResult) {
                    if (!continuation.isActive) return
                    continuation.resume(mapResult(result))
                }
            }
            val launcher: AuthenticationResultLauncher =
                host.registerForAuthenticationResult(runOn, callback)
            continuation.invokeOnCancellation { launcher.cancel() }
            launcher.launch(
                AuthenticationRequest.biometricRequest("Unlock HyperDM vault") {
                    // Default builder: strong biometric only, no device-credential fallback (the
                    // vault keeps its own PIN path when biometrics are unavailable).
                },
            )
        }
    }

    private fun mapResult(result: AuthenticationResult): BiometricResult = when {
        result.isSuccess() -> BiometricResult.Succeeded
        result.isError() && result.error()?.errorCode in setOf(
            BiometricPrompt.ERROR_CANCELED,
            BiometricPrompt.ERROR_NEGATIVE_BUTTON,
            BiometricPrompt.ERROR_USER_CANCELED,
        ) -> BiometricResult.Canceled
        result.isError() && result.error()?.errorCode in setOf(
            BiometricPrompt.ERROR_HW_UNAVAILABLE,
            BiometricPrompt.ERROR_NO_BIOMETRICS,
            BiometricPrompt.ERROR_HW_NOT_PRESENT,
        ) -> BiometricResult.Unavailable
        else -> BiometricResult.Error
    }
}
