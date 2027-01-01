package com.hyperdm.app.features.onboarding

import android.content.Context
import androidx.annotation.VisibleForTesting
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persists first-run onboarding progress and the strict-protection preference.
 *
 * The completed version is written with [android.content.SharedPreferences.Editor.commit] so the
 * value is durable before the process can be killed right after finishing onboarding.
 */
@Singleton
class OnboardingStore @Inject constructor(
    @ApplicationContext context: Context,
) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Version of the onboarding flow the user last completed, or 0 if never completed. */
    fun completedVersion(): Int = prefs.getInt(KEY_VERSION, 0)

    fun isCompleted(): Boolean = completedVersion() >= CURRENT_VERSION

    fun markCompleted() {
        prefs.edit().putInt(KEY_VERSION, CURRENT_VERSION).commit()
    }

    fun isStrictProtection(): Boolean = prefs.getBoolean(KEY_STRICT_PROTECTION, false)

    fun setStrictProtection(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_STRICT_PROTECTION, enabled).apply()
    }

    @VisibleForTesting
    internal fun resetForTesting() {
        prefs.edit().clear().commit()
    }

    companion object {
        const val CURRENT_VERSION = 1

        private const val PREFS_NAME = "hyperdm_onboarding"
        private const val KEY_VERSION = "completed_version"
        private const val KEY_STRICT_PROTECTION = "strict_protection"
    }
}
