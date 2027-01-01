package com.hyperdm.app.features.onboarding

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingLaunchPolicyTest {

    @Test
    fun `first normal launch shows onboarding`() {
        assertTrue(
            OnboardingLaunchPolicy.shouldShowOnboarding(
                completedVersion = 0,
                isExternalDeepLink = false,
            ),
        )
    }

    @Test
    fun `second launch after completion skips onboarding`() {
        assertFalse(
            OnboardingLaunchPolicy.shouldShowOnboarding(
                completedVersion = OnboardingStore.CURRENT_VERSION,
                isExternalDeepLink = false,
            ),
        )
    }

    @Test
    fun `first launch via external deep link bypasses onboarding`() {
        // ACTION_VIEW with data and ACTION_SEND both map to isExternalDeepLink = true.
        assertFalse(
            OnboardingLaunchPolicy.shouldShowOnboarding(
                completedVersion = 0,
                isExternalDeepLink = true,
            ),
        )
    }

    @Test
    fun `completed version from a newer flow still skips onboarding`() {
        assertFalse(
            OnboardingLaunchPolicy.shouldShowOnboarding(
                completedVersion = OnboardingStore.CURRENT_VERSION + 1,
                isExternalDeepLink = false,
            ),
        )
    }

    @Test
    fun `explicit current version is compared against the default`() {
        assertTrue(
            OnboardingLaunchPolicy.shouldShowOnboarding(
                completedVersion = OnboardingStore.CURRENT_VERSION - 1,
                currentVersion = OnboardingStore.CURRENT_VERSION,
                isExternalDeepLink = false,
            ),
        )
    }
}
