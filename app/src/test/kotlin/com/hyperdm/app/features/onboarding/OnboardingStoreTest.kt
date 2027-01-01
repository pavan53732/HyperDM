package com.hyperdm.app.features.onboarding

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class OnboardingStoreTest {

    private lateinit var store: OnboardingStore

    @Before
    fun setUp() {
        store = OnboardingStore(ApplicationProvider.getApplicationContext<Context>())
        store.resetForTesting()
    }

    @Test
    fun freshInstall_isNotCompleted() {
        assertThat(store.completedVersion()).isEqualTo(0)
        assertThat(store.isCompleted()).isFalse()
    }

    @Test
    fun markCompleted_persistsCurrentVersion() {
        store.markCompleted()

        assertThat(store.completedVersion()).isEqualTo(OnboardingStore.CURRENT_VERSION)
        assertThat(store.isCompleted()).isTrue()
    }

    @Test
    fun markCompleted_survivesNewStoreInstance() {
        store.markCompleted()

        val reopened = OnboardingStore(ApplicationProvider.getApplicationContext<Context>())

        assertThat(reopened.isCompleted()).isTrue()
    }

    @Test
    fun strictProtection_defaultsToFalseAndPersists() {
        assertThat(store.isStrictProtection()).isFalse()

        store.setStrictProtection(true)

        assertThat(store.isStrictProtection()).isTrue()
    }

    @Test
    fun shouldShowOnboarding_firstNormalLaunch() {
        val shouldShow = OnboardingLaunchPolicy.shouldShowOnboarding(
            completedVersion = store.completedVersion(),
            isExternalDeepLink = false,
        )

        assertThat(shouldShow).isTrue()
    }

    @Test
    fun shouldShowOnboarding_afterCompletion() {
        store.markCompleted()

        val shouldShow = OnboardingLaunchPolicy.shouldShowOnboarding(
            completedVersion = store.completedVersion(),
            isExternalDeepLink = false,
        )

        assertThat(shouldShow).isFalse()
    }

    @Test
    fun shouldShowOnboarding_externalDeepLink() {
        val shouldShow = OnboardingLaunchPolicy.shouldShowOnboarding(
            completedVersion = store.completedVersion(),
            isExternalDeepLink = true,
        )

        assertThat(shouldShow).isFalse()
    }
}
