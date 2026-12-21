package com.hyperdm.app.browser

import com.google.common.truth.Truth.assertThat
import com.hyperdm.app.R
import com.hyperdm.app.ui.UiText
import com.hyperdm.browser.navigation.popup.ActivationId
import com.hyperdm.browser.navigation.popup.AdNoticeState
import com.hyperdm.browser.navigation.popup.ApprovalChipState
import com.hyperdm.browser.navigation.popup.RequestDisposition
import com.hyperdm.browser.navigation.popup.TimeoutSource
import org.junit.Test

/**
 * Plain JUnit tests for the pure [bannersFor] model. No Compose or Android runtime is
 * involved, so these run as ordinary JVM unit tests.
 */
class ProtectionBannerModelTest {

    private fun approval(
        host: String = "popup.example",
        destination: String = "https://$host/landing?token=secret",
    ) = ApprovalChipState(
        destination = destination,
        destinationHost = host,
        disposition = RequestDisposition.NEW_TAB,
        activationId = ActivationId("activation-1"),
        requestedAtEpochMs = 1_000L,
        expiresAtEpochMs = 9_000L,
        timeoutSource = TimeoutSource.BASE,
        baseTimeoutMillis = 8_000L,
    )

    private fun adNotice(
        host: String = "ads.example",
        destination: String = "https://$host/click?campaign=1",
    ) = AdNoticeState(
        destination = destination,
        destinationHost = host,
        disposition = RequestDisposition.NEW_TAB,
        activationId = ActivationId("activation-2"),
    )

    @Test
    fun `nothing pending produces no banners`() {
        val banners = bannersFor(
            popupApproval = null,
            adNotice = null,
            handoffHost = null,
            externalHost = null,
        )

        assertThat(banners).isEmpty()
    }

    @Test
    fun `banners keep the documented priority order`() {
        val banners = bannersFor(
            popupApproval = approval(),
            adNotice = null,
            handoffHost = "handoff.example",
            externalHost = "external.example",
        )

        assertThat(banners.map { it.kind }).containsExactly(
            Kind.POPUP_APPROVAL,
            Kind.HANDOFF,
            Kind.EXTERNAL_LAUNCH,
        ).inOrder()
    }

    @Test
    fun `ad notice sorts after an external launch confirmation`() {
        val banners = bannersFor(
            popupApproval = null,
            adNotice = adNotice(),
            handoffHost = null,
            externalHost = "external.example",
        )

        assertThat(banners.map { it.kind }).containsExactly(
            Kind.EXTERNAL_LAUNCH,
            Kind.AD_NOTICE,
        ).inOrder()
    }

    @Test
    fun `at most one banner per kind`() {
        val banners = bannersFor(
            popupApproval = approval(),
            adNotice = adNotice(),
            handoffHost = "handoff.example",
            externalHost = "external.example",
        )

        assertThat(banners.map { it.kind }.distinct()).hasSize(banners.size)
    }

    @Test
    fun `only redacted hosts are exposed never full destinations`() {
        val banners = bannersFor(
            popupApproval = approval(
                host = "popup.example",
                destination = "https://user:password@popup.example:8443/private/path?token=secret#frag",
            ),
            adNotice = null,
            handoffHost = "https://user:password@handoff.example:9443/next?q=secret",
            externalHost = null,
        )

        assertThat(banners.map { it.host }).containsExactly("popup.example", "handoff.example")
            .inOrder()
        for (banner in banners) {
            assertThat(banner.host).doesNotContain("/")
            assertThat(banner.host).doesNotContain("?")
            assertThat(banner.host).doesNotContain("@")
            assertThat(banner.host).doesNotContain("secret")
            assertThat(banner.host).doesNotContain("password")
            for (arg in banner.message.args) {
                assertThat(arg.toString()).doesNotContain("secret")
                assertThat(arg.toString()).doesNotContain("password")
            }
        }
    }

    @Test
    fun `ad notice is suppressed while a popup approval is pending`() {
        val banners = bannersFor(
            popupApproval = approval(),
            adNotice = adNotice(),
            handoffHost = null,
            externalHost = null,
        )

        assertThat(banners.map { it.kind }).containsExactly(Kind.POPUP_APPROVAL)
    }

    @Test
    fun `ad notice is suppressed while a handoff approval is pending`() {
        val banners = bannersFor(
            popupApproval = null,
            adNotice = adNotice(),
            handoffHost = "handoff.example",
            externalHost = null,
        )

        assertThat(banners.map { it.kind }).containsExactly(Kind.HANDOFF)
    }

    @Test
    fun `ad notice is shown alone when nothing else is pending`() {
        val banners = bannersFor(
            popupApproval = null,
            adNotice = adNotice(host = "ads.example"),
            handoffHost = null,
            externalHost = null,
        )

        assertThat(banners).hasSize(1)
        val banner = banners.single()
        assertThat(banner.kind).isEqualTo(Kind.AD_NOTICE)
        assertThat(banner.host).isEqualTo("ads.example")
        assertThat(banner.primaryLabel).isEqualTo(UiText.of(R.string.protection_proceed))
    }

    @Test
    fun `blank hosts are ignored`() {
        val banners = bannersFor(
            popupApproval = approval(host = "  "),
            adNotice = null,
            handoffHost = "",
            externalHost = "   ",
        )

        assertThat(banners).isEmpty()
    }
}
