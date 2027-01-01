package com.hyperdm.app.features.onboarding

import com.hyperdm.app.features.settings.SearchEngineCatalog
import com.hyperdm.app.features.settings.ThemeMode

/** Ordered steps of the first-run onboarding flow. */
enum class OnboardingStep {
    WELCOME,
    STORAGE,
    PERMISSIONS,
    DEFAULTS,
}

/** Immutable snapshot of everything the onboarding UI renders. */
data class OnboardingUiState(
    val step: OnboardingStep = OnboardingStep.WELCOME,
    val destinationTreeUri: String? = null,
    val notificationGranted: Boolean = false,
    val batteryUnrestricted: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val searchEngineId: String = SearchEngineCatalog.DEFAULT_ENGINE_ID,
    val strictProtection: Boolean = false,
    val isCompleted: Boolean = false,
)

/** Decides whether the onboarding flow should be shown on app launch. */
object OnboardingLaunchPolicy {

    fun shouldShowOnboarding(
        completedVersion: Int,
        currentVersion: Int = OnboardingStore.CURRENT_VERSION,
        isExternalDeepLink: Boolean,
    ): Boolean = completedVersion < currentVersion && !isExternalDeepLink
}
