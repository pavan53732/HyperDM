package com.hyperdm.browser

import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension

/**
 * Owns the GeckoRuntime, the built-in media-observer extension, and the tab registry.
 *
 * The extension observes media and manifest responses through `webRequest` and forwards them over
 * the native message bridge. Only the message shape is trusted; page scripts get no native endpoint.
 */
class HyperDMBrowser(
    private val runtime: GeckoRuntime,
) {

    private val _observations = MutableSharedFlow<com.hyperdm.core.media.MediaObservation>(
        extraBufferCapacity = 128,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )
    val observations: SharedFlow<com.hyperdm.core.media.MediaObservation> = _observations.asSharedFlow()

    private val observerReady = CompletableDeferred<Unit>()
    private var installationStarted = false

    fun start() {
        if (installationStarted) return
        installationStarted = true
        val folderUri = "resource://android/assets/extensions/hyperdm/"
        runtime.getWebExtensionController().ensureBuiltIn(folderUri, EXTENSION_ID).accept(
            { ext ->
                if (ext == null) {
                    Log.w(TAG, "Failed to install media observer extension")
                    observerReady.complete(Unit)
                    return@accept
                }
                Log.d(TAG, "Media observer ready")
                ext.setMessageDelegate(object : WebExtension.MessageDelegate {
                    override fun onMessage(
                        nativeApp: String,
                        message: Any,
                        sender: WebExtension.MessageSender,
                    ): org.mozilla.geckoview.GeckoResult<Any>? {
                        (message as? JSONObject)?.let(::toObservation)?.let(_observations::tryEmit)
                        return null
                    }
                }, NATIVE_APP_ID)
                observerReady.complete(Unit)
            },
            { throwable ->
                Log.w(TAG, "Media observer install failed", throwable)
                observerReady.complete(Unit)
            },
        )
    }

    suspend fun awaitObserver() {
        observerReady.await()
    }

    fun createSession(id: String): GeckoBrowserSession {
        val session = GeckoSession()
        return GeckoBrowserSession(id, session).also { session.open(runtime) }
    }

    private fun toObservation(message: JSONObject): com.hyperdm.core.media.MediaObservation? {
        if (message.opt("kind") != "media") return null
        val url = message.opt("url") as? String ?: return null
        if (android.net.Uri.parse(url).scheme !in listOf("http", "https")) return null
        return com.hyperdm.core.media.MediaObservation(
            url = url,
            contentType = message.opt("contentType") as? String,
            statusCode = (message.opt("statusCode") as? Number)?.toInt() ?: return null,
            tabId = message.opt("tabId") as? String,
            documentId = message.opt("documentId") as? String,
            contentLength = (message.opt("contentLength") as? Number)?.toLong(),
            contentDisposition = message.opt("contentDisposition") as? String,
            resourceType = message.opt("resourceType") as? String,
        )
    }

    companion object {
        private const val TAG = "HyperDMBrowser"
        private const val NATIVE_APP_ID = "hyperdm"
        private const val EXTENSION_ID = "media-observer@hyperdm.local"
    }
}