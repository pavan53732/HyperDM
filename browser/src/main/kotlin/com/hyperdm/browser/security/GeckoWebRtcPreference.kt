package com.hyperdm.browser.security

import org.mozilla.geckoview.GeckoPreferenceController

internal fun acceptedWebRtcReadback(requested: Boolean, result: Result<Boolean>): Result<Boolean> =
    if (result.getOrNull() == requested) result
    else Result.failure(IllegalStateException("Gecko rejected the WebRTC preference"))

/** Global Gecko WebRTC preference. A claimed state is only accepted after Gecko reads it back. */
class GeckoWebRtcPreference {
    fun read(callback: (Result<Boolean>) -> Unit) {
        runCatching {
            GeckoPreferenceController.getGeckoPref(PREF).accept({ preference ->
                val enabled = preference?.value as? Boolean
                if (enabled == null) callback(Result.failure(IllegalStateException("WebRTC preference is unavailable")))
                else callback(Result.success(!enabled))
            }, { callback(Result.failure(it ?: IllegalStateException("WebRTC preference read failed"))) })
        }.onFailure { callback(Result.failure(it)) }
    }

    fun setBlocked(blocked: Boolean, callback: (Result<Boolean>) -> Unit) {
        runCatching {
            GeckoPreferenceController.setGeckoPref(PREF, !blocked, GeckoPreferenceController.PREF_BRANCH_USER)
                .accept({
                    read { result ->
                        callback(acceptedWebRtcReadback(blocked, result))
                    }
                }, { callback(Result.failure(it ?: IllegalStateException("WebRTC preference write failed"))) })
        }.onFailure { callback(Result.failure(it)) }
    }

    private companion object {
        const val PREF = "media.peerconnection.enabled"
    }
}
