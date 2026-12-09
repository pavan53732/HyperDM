package com.hyperdm.browser.permissions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.MediaCallback
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.MediaSource

class HyperDmPermissionDelegateTest {

    private fun alwaysAllow(): ContentPermissionPolicy =
        ContentPermissionPolicy { _, _ -> PermissionDecision.ALLOW }

    // ------------------------------------------------------------------ default policy

    @Test
    fun `default policy allows autoplay`() {
        val policy = DefaultContentPermissionPolicy
        assertEquals(
            PermissionDecision.ALLOW,
            policy.decide(PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE, "https://example.com"),
        )
        assertEquals(
            PermissionDecision.ALLOW,
            policy.decide(PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE, "https://example.com"),
        )
    }

    @Test
    fun `default policy denies sensitive permissions`() {
        val policy = DefaultContentPermissionPolicy
        val sensitive = listOf(
            PermissionDelegate.PERMISSION_GEOLOCATION,
            PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION,
            PermissionDelegate.PERMISSION_PERSISTENT_STORAGE,
            PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS,
            PermissionDelegate.PERMISSION_TRACKING,
            PermissionDelegate.PERMISSION_STORAGE_ACCESS,
            PermissionDelegate.PERMISSION_XR,
            PERMISSION_MEDIA_CAPTURE,
        )
        for (permission in sensitive) {
            assertEquals(
                "permission $permission",
                PermissionDecision.DENY,
                policy.decide(permission, "https://example.com"),
            )
        }
    }

    // -------------------------------------------------------------------- prompt state

    @Test
    fun `prompt exposes only the host and never the full url`() {
        val delegate = HyperDmPermissionDelegate()
        delegate.requestContentPermission(
            PermissionDelegate.PERMISSION_GEOLOCATION,
            "https://user:pass@example.com:8443/private/path?token=secret#frag",
        )

        val prompt = delegate.lastRequest.value!!
        assertEquals("example.com", prompt.host)
        assertEquals(PermissionKind.GEOLOCATION, prompt.kind)
        assertFalse(prompt.toString().contains("secret"))
        assertFalse(prompt.toString().contains("/private"))
        assertFalse(prompt.toString().contains("user:pass"))
    }

    @Test
    fun `unparseable uri redacts to unknown host`() {
        val delegate = HyperDmPermissionDelegate()
        delegate.requestContentPermission(PermissionDelegate.PERMISSION_GEOLOCATION, "not a url")
        assertEquals("unknown", delegate.lastRequest.value!!.host)
    }

    @Test
    fun `autoplay is granted immediately and cannot be answered later`() {
        val delegate = HyperDmPermissionDelegate()
        val later = mutableListOf<PermissionDecision>()

        val decision = delegate.requestContentPermission(
            PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE,
            "https://example.com",
            later::add,
        )

        assertEquals(PermissionDecision.ALLOW, decision)
        assertTrue(later.isEmpty())
        assertFalse(delegate.answer(delegate.lastRequest.value!!.id, allow = false))
        assertTrue(later.isEmpty())
    }

    @Test
    fun `held request is answered once`() {
        val delegate = HyperDmPermissionDelegate(alwaysAllow())
        val later = mutableListOf<PermissionDecision>()

        assertNull(
            delegate.requestContentPermission(
                PermissionDelegate.PERMISSION_GEOLOCATION,
                "https://example.com",
                later::add,
            ),
        )
        val id = delegate.lastRequest.value!!.id

        assertTrue(delegate.answer(id, allow = true))
        assertEquals(listOf(PermissionDecision.ALLOW), later)
        assertFalse(delegate.answer(id, allow = true))
        assertFalse(delegate.answer(id, allow = false))
        assertEquals(listOf(PermissionDecision.ALLOW), later)
    }

    @Test
    fun `dismiss denies the held request`() {
        val delegate = HyperDmPermissionDelegate(alwaysAllow())
        val later = mutableListOf<PermissionDecision>()

        delegate.requestContentPermission(
            PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION,
            "https://example.com",
            later::add,
        )
        val id = delegate.lastRequest.value!!.id

        assertTrue(delegate.dismiss(id))
        assertEquals(listOf(PermissionDecision.DENY), later)
        assertFalse(delegate.answer(id, allow = true))
        assertEquals(listOf(PermissionDecision.DENY), later)
    }

    @Test
    fun `policy denied request can never be answered allow`() {
        val delegate = HyperDmPermissionDelegate()
        val later = mutableListOf<PermissionDecision>()

        val decision = delegate.requestContentPermission(
            PermissionDelegate.PERMISSION_GEOLOCATION,
            "https://example.com",
            later::add,
        )

        assertEquals(PermissionDecision.DENY, decision)
        assertTrue(later.isEmpty())
        assertFalse(delegate.answer(delegate.lastRequest.value!!.id, allow = true))
        assertTrue(later.isEmpty())
    }

    @Test
    fun `newer request supersedes the held request`() {
        val delegate = HyperDmPermissionDelegate(alwaysAllow())
        val firstLater = mutableListOf<PermissionDecision>()

        delegate.requestContentPermission(
            PermissionDelegate.PERMISSION_GEOLOCATION,
            "https://a.example",
            firstLater::add,
        )
        val firstId = delegate.lastRequest.value!!.id

        delegate.requestContentPermission(
            PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION,
            "https://b.example",
        )

        assertEquals(listOf(PermissionDecision.DENY), firstLater)
        assertFalse(delegate.answer(firstId, allow = true))
    }

    // ------------------------------------------------------------------ media capture

    @Test
    fun `media capture is rejected when the policy denies`() {
        val delegate = HyperDmPermissionDelegate()
        val callback = RecordingMediaCallback()

        delegate.requestMediaPermission(
            "https://example.com",
            emptyArray(),
            emptyArray(),
            callback,
        )

        assertTrue(callback.rejected)
        assertFalse(callback.granted)
    }

    @Test
    fun `media capture is rejected when no source is requested`() {
        val delegate = HyperDmPermissionDelegate(alwaysAllow())
        val callback = RecordingMediaCallback()

        delegate.requestMediaPermission(
            "https://example.com",
            emptyArray(),
            emptyArray(),
            callback,
        )

        assertTrue(callback.rejected)
        assertFalse(callback.granted)
    }

    @Test
    fun `media capture grants when policy allows and a source is requested`() {
        val delegate = HyperDmPermissionDelegate(alwaysAllow())
        val callback = RecordingMediaCallback()
        val camera = FakeMediaSource()

        delegate.requestMediaPermission(
            "https://example.com",
            arrayOf<MediaSource>(camera),
            emptyArray(),
            callback,
        )

        assertFalse(callback.rejected)
        assertTrue(callback.granted)
        assertSame(camera, callback.grantedVideo)
        assertNull(callback.grantedAudio)
    }

    // ------------------------------------------------------------------------- fixtures

    private class FakeMediaSource : MediaSource()

    private class RecordingMediaCallback : MediaCallback {
        var granted = false
        var rejected = false
        var grantedVideo: MediaSource? = null
        var grantedAudio: MediaSource? = null

        override fun grant(video: MediaSource?, audio: MediaSource?) {
            granted = true
            grantedVideo = video
            grantedAudio = audio
        }

        override fun reject() {
            rejected = true
        }
    }
}
