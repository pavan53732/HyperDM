package com.hyperdm.browser.permissions

import com.hyperdm.browser.navigation.popup.Urls
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.MediaCallback
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.MediaSource

/**
 * HyperDM-local permission id for camera / microphone / screen capture.
 *
 * GeckoView reports capture through [PermissionDelegate.onMediaPermissionRequest], which
 * carries [MediaSource]s instead of one of the engine's `PERMISSION_*` integers, so the
 * policy gets a stable id of our own for that request.
 */
const val PERMISSION_MEDIA_CAPTURE: Int = 100

/** A capability a page asked for, as surfaced to the permission UI. */
enum class PermissionKind {
    AUTOPLAY_AUDIBLE,
    AUTOPLAY_INAUDIBLE,
    GEOLOCATION,
    NOTIFICATIONS,
    PERSISTENT_STORAGE,
    MEDIA_KEY_SYSTEM_ACCESS,
    TRACKING,
    STORAGE_ACCESS,
    XR,
    CAMERA,
    MICROPHONE,
    SCREEN_CAPTURE,
    AUDIO_CAPTURE,
    MEDIA_CAPTURE,
    UNKNOWN;

    /**
     * Autoplay is the only kind granted silently: it is not a privacy-sensitive
     * capability and gating it would break ordinary media playback.
     */
    val isAutoplay: Boolean
        get() = this == AUTOPLAY_AUDIBLE || this == AUTOPLAY_INAUDIBLE

    companion object {
        /** Maps a GeckoView (or HyperDM-local) permission id to its UI kind. */
        fun fromPermission(permission: Int): PermissionKind = when (permission) {
            PermissionDelegate.PERMISSION_GEOLOCATION -> GEOLOCATION
            PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION -> NOTIFICATIONS
            PermissionDelegate.PERMISSION_PERSISTENT_STORAGE -> PERSISTENT_STORAGE
            PermissionDelegate.PERMISSION_XR -> XR
            PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE -> AUTOPLAY_INAUDIBLE
            PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE -> AUTOPLAY_AUDIBLE
            PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS -> MEDIA_KEY_SYSTEM_ACCESS
            PermissionDelegate.PERMISSION_TRACKING -> TRACKING
            PermissionDelegate.PERMISSION_STORAGE_ACCESS -> STORAGE_ACCESS
            PERMISSION_MEDIA_CAPTURE -> MEDIA_CAPTURE
            else -> UNKNOWN
        }
    }
}

/** The outcome of a permission request. */
enum class PermissionDecision { ALLOW, DENY }

/**
 * Pure decision function for permission requests.
 *
 * Implementations must be side-effect free and must not log [uri]: it is the full page
 * URL and may contain credentials, tokens, or signed parameters. Only the host is ever
 * copied into [PermissionPrompt].
 */
fun interface ContentPermissionPolicy {
    fun decide(permission: Int, uri: String?): PermissionDecision
}

/**
 * Privacy-first default: autoplay is allowed so media keeps playing; every other
 * capability (geolocation, notifications, persistent storage, capture, DRM key access,
 * tracking, storage access, XR) is denied until a policy explicitly allows it.
 */
object DefaultContentPermissionPolicy : ContentPermissionPolicy {
    override fun decide(permission: Int, uri: String?): PermissionDecision = when (permission) {
        PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE,
        PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE,
        -> PermissionDecision.ALLOW

        else -> PermissionDecision.DENY
    }
}

/**
 * The last permission request observed by [HyperDmPermissionDelegate].
 *
 * [host] is the redacted host (never the full URL), [kind] is what was requested, and
 * [id] identifies this exact request for [HyperDmPermissionDelegate.answer].
 */
data class PermissionPrompt(
    val host: String,
    val kind: PermissionKind,
    val id: Long,
)

/**
 * GeckoView [PermissionDelegate] for HyperDM.
 *
 * ## Decisions
 * A [ContentPermissionPolicy] decides every request. [DefaultContentPermissionPolicy]
 * allows autoplay and denies everything else.
 *
 * ## Prompt lifecycle
 * Every request is published to [lastRequest] with a fresh id. A request is then either
 * resolved immediately or held for the UI:
 * - a policy [PermissionDecision.DENY] is final and resolved immediately;
 * - autoplay (a policy [PermissionDecision.ALLOW]) is granted immediately;
 * - any other policy [PermissionDecision.ALLOW] is held until [answer] (or [dismiss]).
 *
 * [answer] only ever succeeds once per request, for the currently held request. A held
 * request that is superseded by a newer request is denied and can no longer be answered.
 * A request is never granted unless the policy allowed it.
 *
 * ## Media capture
 * [PermissionDelegate.onMediaPermissionRequest] is routed to the policy with
 * [PERMISSION_MEDIA_CAPTURE]. The callback is rejected when the policy denies, or when no
 * source is requested; it is granted only when the policy explicitly allows and at least
 * one source is requested.
 *
 * ## Threading
 * Main-thread confined, like the rest of the GeckoView integration: engine callbacks and
 * UI answers run on the main thread, and the pending slot is not internally synchronized.
 * [lastRequest] is a [StateFlow] and can be observed from any thread.
 *
 * ## Privacy
 * Nothing here logs. Full URLs stay inside the policy call; [PermissionPrompt] carries
 * only the host returned by [Urls.hostOf].
 */
class HyperDmPermissionDelegate(
    private val policy: ContentPermissionPolicy = DefaultContentPermissionPolicy,
) : GeckoSession.PermissionDelegate {

    private var nextRequestId: Long = 1L

    private val _lastRequest = MutableStateFlow<PermissionPrompt?>(null)

    /** The most recent permission request, redacted to its host; null before the first. */
    val lastRequest: StateFlow<PermissionPrompt?> = _lastRequest.asStateFlow()

    private val _heldRequest = MutableStateFlow<PermissionPrompt?>(null)

    /**
     * The request currently waiting for a UI answer, or null when nothing is held.
     *
     * Unlike [lastRequest] this never shows an already-resolved request, so a prompt UI can
     * observe it directly.
     */
    val heldRequest: StateFlow<PermissionPrompt?> = _heldRequest.asStateFlow()

    /** Applies saved defaults without changing the one-shot prompt/answer contract. */
    fun configure(
        defaults: com.hyperdm.browser.security.SitePermissionDefaults,
        sites: com.hyperdm.browser.manage.SiteControlStore?,
    ) {
        (policy as? BrowserPermissionDelegate)?.configure(defaults, sites)
    }

    private var pending: PendingPermission? = null

    // ------------------------------------------------------------- content permissions

    /**
     * Decides a content permission request without touching GeckoView types.
     *
     * Returns the immediate decision, or null when the request was held. When held,
     * [onLaterDecision] is invoked exactly once with [PermissionDecision.ALLOW] or
     * [PermissionDecision.DENY] when [answer] resolves it or a newer request supersedes
     * it. It is never invoked when the request is resolved immediately.
     */
    fun requestContentPermission(
        permission: Int,
        uri: String?,
        onLaterDecision: (PermissionDecision) -> Unit = {},
    ): PermissionDecision? {
        val kind = PermissionKind.fromPermission(permission)
        val prompt = publish(kind, uri)
        val decision = policy.decide(permission, uri)
        if (decision == PermissionDecision.DENY || kind.isAutoplay) {
            return decision
        }
        pending = PendingPermission(prompt, decision, onLaterDecision)
        _heldRequest.value = prompt
        return null
    }

    override fun onContentPermissionRequest(
        session: GeckoSession,
        perm: ContentPermission,
    ): GeckoResult<Int> {
        var heldResult: GeckoResult<Int>? = null
        val immediate = requestContentPermission(perm.permission, perm.uri) { decision ->
            heldResult?.complete(decision.toGeckoValue())
        }
        return if (immediate != null) {
            GeckoResult.fromValue(immediate.toGeckoValue())
        } else {
            GeckoResult<Int>().also { heldResult = it }
        }
    }

    // --------------------------------------------------------------- media permissions

    /**
     * Handles a capture request without a [GeckoSession].
     *
     * The callback is rejected unless the policy allows [PERMISSION_MEDIA_CAPTURE] and
     * the page requested at least one source. Granted requests pass the first requested
     * video and audio source (either may be null) to [MediaCallback.grant].
     */
    fun requestMediaPermission(
        uri: String?,
        video: Array<out MediaSource>,
        audio: Array<out MediaSource>,
        callback: MediaCallback,
    ) {
        publish(mediaKind(video, audio), uri)
        val allowed = policy.decide(PERMISSION_MEDIA_CAPTURE, uri) == PermissionDecision.ALLOW
        if (!allowed || (video.isEmpty() && audio.isEmpty())) {
            callback.reject()
            return
        }
        callback.grant(video.firstOrNull(), audio.firstOrNull())
    }

    override fun onMediaPermissionRequest(
        session: GeckoSession,
        uri: String,
        video: Array<out MediaSource>?,
        audio: Array<out MediaSource>?,
        callback: MediaCallback,
    ) {
        requestMediaPermission(uri, video.orEmpty(), audio.orEmpty(), callback)
    }

    // --------------------------------------------------------------------- UI answers

    /**
     * Answers the held request [id].
     *
     * Returns true only when [id] is the currently held request; it is then resolved once
     * and can never be answered again. Passing `allow = false` dismisses it (dismissal is
     * denial), and even `allow = true` denies a request whose policy decision was not
     * [PermissionDecision.ALLOW].
     */
    fun answer(id: Long, allow: Boolean): Boolean {
        val request = pending ?: return false
        if (request.prompt.id != id) return false
        pending = null
        _heldRequest.value = null
        val decision = if (allow && request.policyDecision == PermissionDecision.ALLOW) {
            PermissionDecision.ALLOW
        } else {
            PermissionDecision.DENY
        }
        request.onDecision(decision)
        return true
    }

    /** Dismisses the held request [id]; dismissing is denying. */
    fun dismiss(id: Long): Boolean = answer(id, allow = false)

    // ------------------------------------------------------------------------ helpers

    /** Publishes a new prompt, first denying any request it supersedes. */
    private fun publish(kind: PermissionKind, uri: String?): PermissionPrompt {
        supersedePending()
        val prompt = PermissionPrompt(
            host = Urls.hostOf(uri ?: ""),
            kind = kind,
            id = nextRequestId++,
        )
        _lastRequest.value = prompt
        return prompt
    }

    private fun supersedePending() {
        val stale = pending ?: return
        pending = null
        _heldRequest.value = null
        stale.onDecision(PermissionDecision.DENY)
    }

    private fun mediaKind(
        video: Array<out MediaSource>,
        audio: Array<out MediaSource>,
    ): PermissionKind = when {
        video.any { it.source == MediaSource.SOURCE_SCREEN } -> PermissionKind.SCREEN_CAPTURE
        video.isNotEmpty() -> PermissionKind.CAMERA
        audio.any { it.source == MediaSource.SOURCE_MICROPHONE } -> PermissionKind.MICROPHONE
        audio.any { it.source == MediaSource.SOURCE_AUDIOCAPTURE } -> PermissionKind.AUDIO_CAPTURE
        else -> PermissionKind.MEDIA_CAPTURE
    }

    private fun PermissionDecision.toGeckoValue(): Int = when (this) {
        PermissionDecision.ALLOW -> ContentPermission.VALUE_ALLOW
        PermissionDecision.DENY -> ContentPermission.VALUE_DENY
    }

    private class PendingPermission(
        val prompt: PermissionPrompt,
        val policyDecision: PermissionDecision,
        val onDecision: (PermissionDecision) -> Unit,
    )
}
