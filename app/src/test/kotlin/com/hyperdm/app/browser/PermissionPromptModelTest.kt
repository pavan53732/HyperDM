package com.hyperdm.app.browser

import com.google.common.truth.Truth.assertThat
import com.hyperdm.app.R
import com.hyperdm.app.ui.UiText
import com.hyperdm.browser.permissions.PermissionKind
import org.junit.Test

/**
 * Plain JUnit tests for the pure [promptText] / [isSensitive] model. No Compose or
 * Android runtime is involved, so these run as ordinary JVM unit tests.
 */
class PermissionPromptModelTest {

    private val host = "example.com"

    @Test
    fun `every kind has a question naming the host`() {
        for (kind in PermissionKind.entries) {
            val text = promptText(kind, host)
            assertThat(text.res).isNotEqualTo(0)
            assertThat(text.args).contains(host)
        }
    }

    @Test
    fun `each kind reads differently`() {
        val texts = PermissionKind.entries.map { promptText(it, host).res }
        assertThat(texts.distinct()).hasSize(texts.size)
    }

    @Test
    fun `capture and location are sensitive`() {
        assertThat(isSensitive(PermissionKind.GEOLOCATION)).isTrue()
        assertThat(isSensitive(PermissionKind.CAMERA)).isTrue()
        assertThat(isSensitive(PermissionKind.MICROPHONE)).isTrue()
        assertThat(isSensitive(PermissionKind.SCREEN_CAPTURE)).isTrue()
        assertThat(isSensitive(PermissionKind.AUDIO_CAPTURE)).isTrue()
        assertThat(isSensitive(PermissionKind.MEDIA_CAPTURE)).isTrue()
    }

    @Test
    fun `autoplay is not sensitive`() {
        assertThat(isSensitive(PermissionKind.AUTOPLAY_AUDIBLE)).isFalse()
        assertThat(isSensitive(PermissionKind.AUTOPLAY_INAUDIBLE)).isFalse()
    }

    @Test
    fun `non-capture capabilities are not sensitive`() {
        assertThat(isSensitive(PermissionKind.NOTIFICATIONS)).isFalse()
        assertThat(isSensitive(PermissionKind.PERSISTENT_STORAGE)).isFalse()
        assertThat(isSensitive(PermissionKind.MEDIA_KEY_SYSTEM_ACCESS)).isFalse()
        assertThat(isSensitive(PermissionKind.TRACKING)).isFalse()
        assertThat(isSensitive(PermissionKind.STORAGE_ACCESS)).isFalse()
        assertThat(isSensitive(PermissionKind.XR)).isFalse()
        assertThat(isSensitive(PermissionKind.UNKNOWN)).isFalse()
    }

    @Test
    fun `a full url is reduced to its host`() {
        val text = promptText(
            PermissionKind.GEOLOCATION,
            "https://user:password@example.com:8443/private/path?token=secret#frag",
        )

        assertThat(text.args).contains("example.com")
        for (arg in text.args) {
            assertThat(arg.toString()).doesNotContain("https")
            assertThat(arg.toString()).doesNotContain("/")
            assertThat(arg.toString()).doesNotContain("token")
            assertThat(arg.toString()).doesNotContain("#")
            assertThat(arg.toString()).doesNotContain("@")
            assertThat(arg.toString()).doesNotContain("password")
            assertThat(arg.toString()).doesNotContain("secret")
            assertThat(arg.toString()).doesNotContain("8443")
        }
    }

    @Test
    fun `host with path but no scheme is reduced to the host`() {
        val text = promptText(PermissionKind.CAMERA, "example.com/watch?video=1")

        assertThat(text).isEqualTo(
            UiText.of(R.string.permission_prompt_camera, "example.com"),
        )
    }

    @Test
    fun `bracketed ipv6 host keeps its literal and drops the port`() {
        val text = promptText(PermissionKind.MICROPHONE, "[2001:db8::1]:8080/path")

        assertThat(text.args).contains("[2001:db8::1]")
        assertThat(text.args).doesNotContain("8080")
    }

    @Test
    fun `blank host reads as this site`() {
        assertThat(promptText(PermissionKind.NOTIFICATIONS, "   "))
            .isEqualTo(
                UiText.of(
                    R.string.permission_prompt_notifications,
                    UiText.of(R.string.permission_this_site),
                ),
            )
    }
}
