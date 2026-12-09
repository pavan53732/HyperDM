package com.hyperdm.browser

import android.util.Log
import java.util.concurrent.ConcurrentHashMap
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

    private val tabIdsBySession = SessionTabIdMap<GeckoSession>()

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
                        val tabId = tabIdsBySession.tabIdFor(sender.session)
                        (message as? JSONObject)
                            ?.let { toObservation(it, tabId) }
                            ?.let(_observations::tryEmit)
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

    /**
     * Re-points media attribution for a pooled renderer to the tab currently leasing it
     * (or clears it). Pooled sessions outlive any one tab, so the mapping is per lease.
     */
    fun attributeSession(session: GeckoBrowserSession, tabId: String?) {
        if (tabId == null) {
            tabIdsBySession.unregister(session.geckoSessionRef)
        } else {
            tabIdsBySession.register(session.geckoSessionRef, tabId)
        }
    }

    fun createSession(id: String): GeckoBrowserSession {
        val session = GeckoSession()
        tabIdsBySession.register(session, id)
        val browserSession = GeckoBrowserSession(
            id = id,
            geckoSession = session,
            onClosed = { tabIdsBySession.unregister(session) },
        )
        try {
            session.open(runtime)
        } catch (throwable: Throwable) {
            tabIdsBySession.unregister(session)
            throw throwable
        }
        return browserSession
    }

    private fun toObservation(
        message: JSONObject,
        tabId: String?,
    ): com.hyperdm.core.media.MediaObservation? {
        if (message.opt("kind") != "media") return null
        val url = message.opt("url") as? String ?: return null
        if (android.net.Uri.parse(url).scheme !in listOf("http", "https")) return null
        return com.hyperdm.core.media.MediaObservation(
            url = url,
            contentType = message.opt("contentType") as? String,
            statusCode = (message.opt("statusCode") as? Number)?.toInt() ?: return null,
            tabId = tabId,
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

/**
 * Maps an engine session to the HyperDM tab id that owns it.
 *
 * The key is generic so the mapping stays testable on the JVM; production uses
 * [GeckoSession] identities. A missing or null session maps to null rather than to any
 * engine-internal tab number.
 */
internal class SessionTabIdMap<K : Any> {

    private val bySession = ConcurrentHashMap<K, String>()

    fun register(session: K, tabId: String) {
        bySession[session] = tabId
    }

    fun unregister(session: K) {
        bySession.remove(session)
    }

    fun tabIdFor(session: K?): String? = session?.let(bySession::get)
}
