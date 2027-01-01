package com.hyperdm.browser

import android.util.Log
import com.hyperdm.browser.manage.SiteProtectionLevelSource
import com.hyperdm.browser.navigation.popup.AdRuleMatcher
import com.hyperdm.browser.navigation.redirect.NavigationAdRuleMatcher
import com.hyperdm.browser.navigation.redirect.DefaultSiteKeyProvider
import com.hyperdm.browser.observation.DocumentObserver
import com.hyperdm.browser.observation.GeckoTabIdMap
import com.hyperdm.browser.observation.PageHashTabBinder
import com.hyperdm.browser.observation.javaHashCode
import com.hyperdm.core.network.UrlRedaction
import com.hyperdm.browser.autofill.AutofillBridge
import com.hyperdm.browser.autofill.AutofillGeckoPorts
import com.hyperdm.browser.autofill.AutofillPortTransport
import com.hyperdm.core.vault.PasswordVaultRepository
import com.hyperdm.browser.protection.SiteKey
import com.hyperdm.browser.protection.BrowserExtensionPort
import com.hyperdm.browser.protection.ProtectionLevel
import com.hyperdm.browser.translate.PageTranslationEngine
import com.hyperdm.browser.translate.TranslatePortBridge
import com.hyperdm.browser.translate.TranslationProviderRegistry
import com.hyperdm.browser.userscript.UserscriptEngine
import com.hyperdm.browser.userscript.UserscriptPortBridge
import com.hyperdm.browser.userscript.UserscriptRuntimeProtocol
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtension
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Owns the GeckoRuntime, the built-in media-observer extension, and the tab registry.
 *
 * The extension observes media and manifest responses through `webRequest` and forwards them over
 * the native message bridge. Only the message shape is trusted; page scripts get no native endpoint.
 */
class HyperDMBrowser(
    private val runtime: GeckoRuntime,
    private val adRules: AdRuleMatcher = AdRuleMatcher { false },
    private val navigationAdRules: NavigationAdRuleMatcher = NavigationAdRuleMatcher { false },
    private val popupExceptionAllowed: (sourceSite: String, destinationOrigin: String) -> Boolean =
        { _, _ -> false },
    private val protectionLevel: SiteProtectionLevelSource =
        SiteProtectionLevelSource { ProtectionLevel.STANDARD },
    private val desktopModeForUrl: (String) -> Boolean = { false },
    private val translationRegistry: TranslationProviderRegistry? = null,
    private val translationPreferences: com.hyperdm.browser.translate.SiteTranslationPreferences =
        com.hyperdm.browser.translate.InMemorySiteTranslationPreferences(),
    private val userscriptEngine: UserscriptEngine? = null,
    /** Live vault for the W13-07 autofill bridge; null keeps every autofill port closed. */
    private val passwordVaultRepository: PasswordVaultRepository? = null,
) {

    private val _observations = kotlinx.coroutines.flow.MutableSharedFlow<com.hyperdm.core.media.MediaObservation>(
        extraBufferCapacity = 128,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )
    val observations: SharedFlow<com.hyperdm.core.media.MediaObservation> = _observations.asSharedFlow()

    /**
     * Media declared by the page DOM (content script) rather than observed on the wire.
     *
     * These are always unconfirmed: the declaration carries no response status, content length or
     * disposition, so it can never count as browser-confirmed media on its own. The tab id is
     * attributed exactly like [observations]; the app decides how to merge them into the catalog.
     */
    private val _declaredMedia = MutableSharedFlow<com.hyperdm.core.media.MediaObservation>(
        extraBufferCapacity = 128,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )
    val declaredMedia: SharedFlow<com.hyperdm.core.media.MediaObservation> = _declaredMedia.asSharedFlow()

    private val browserSessions = ConcurrentHashMap<GeckoSession, GeckoBrowserSession>()
    private val tabIdsBySession = SessionTabIdMap<GeckoSession>()

    /**
     * Resolves Gecko's numeric tab id, forwarded by background-script native messages, to the
     * HyperDM tab id that owns the matching session. Never treats the Gecko number itself as a
     * HyperDM tab identity.
     */
    private val geckoTabIds = GeckoTabIdMap<GeckoSession>()
    private val tabBinder = PageHashTabBinder(
        sessionsForHash = { hash ->
            browserSessions.entries
                .filter { it.value.state.value.url.javaHashCode() == hash }
                .map { it.key }
        },
        tabIdsBySession = tabIdsBySession,
        geckoTabIds = geckoTabIds,
    )

    /**
     * Reconciles observations against each tab's current Gecko document id.
     *
     * The extension reports Gecko's own `documentId`; the app tab id stamped by
     * [SessionTabIdMap] is the tab identity. State is dropped when a session is unregistered so
     * a long-lived process with many tabs does not accumulate per-tab document ids.
     */
    private val documentObserver = DocumentObserver()

    private var builtInExtension: WebExtension? = null
    private val observerReady = CompletableDeferred<Unit>()
    private var skippedExtensions = emptySet<String>()
    private var skippedContentTypes = emptySet<String>()
    @Volatile
    private var captureEnabled: Boolean = true

    /** Native endpoint for the translate.js port, owned by [translationEngine]. */
    private val translateBridge = TranslatePortBridge()

    /** Native endpoint for the reader-host.js port (2.1.16). */
    val readerPortChannel = com.hyperdm.browser.reader.ReaderPortChannel()

    /** Native endpoint for the userscript-host.js port; a null engine closes every port. */
    private val userscriptBridge = UserscriptPortBridge().also { it.engine = userscriptEngine }

    /** In-page translation engine; null when the app supplied no provider registry. */
    val translationEngine: PageTranslationEngine? = translationRegistry?.let { registry ->
        PageTranslationEngine(registry, translateBridge, translationPreferences)
            .also { translateBridge.engine = it }
    }

    /** Applies user-selected extension and content-type skips before any native candidate is emitted. */
    fun setSnifferSkip(extensions: Set<String>, contentTypes: Set<String> = emptySet()) {
        skippedExtensions = extensions.map { it.lowercase().trim().removePrefix(".") }.filter { it.length in 1..40 }.toSet()
        skippedContentTypes = contentTypes.map { it.lowercase().trim().removeSuffix("*").removeSuffix("/") }.filter { it.length in 1..80 }.toSet()
        postCaptureConfig()
    }

    /** Enables or pauses audio/video sniffing across browser tabs. */
    fun setCaptureEnabled(enabled: Boolean) {
        captureEnabled = enabled
        postCaptureConfig()
    }

    /** Asks content scripts on active tabs to re-scan DOM media elements after capture is resumed. */
    fun rescanActiveMedia() {
        val port = synchronized(extensionLock) { extensionPort } ?: return
        val message = JSONObject().put("kind", "rescanMedia")
        runCatching { port.postMessage(message) }
    }

    private fun postCaptureConfig() {
        val port = synchronized(extensionLock) { extensionPort } ?: return
        val combinedSkips = org.json.JSONArray()
        (skippedExtensions + skippedContentTypes).forEach { combinedSkips.put(it) }
        val message = JSONObject()
            .put("kind", "captureConfig")
            .put("enabled", captureEnabled)
            .put("skipped", combinedSkips)
        runCatching { port.postMessage(message) }
    }

    private var installationStarted = false
    private val browserScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate,
    )

    /** Native endpoint for the autofill.js port (W13-07); null until the app supplies the vault. */
    private val autofillTransport = AutofillPortTransport()
    private val autofillBridge: AutofillBridge? = passwordVaultRepository?.let { vault ->
        AutofillBridge(vault = vault, transport = autofillTransport)
    }
    private val autofillPorts: AutofillGeckoPorts? = autofillBridge?.let { bridge ->
        AutofillGeckoPorts(
            bridge = bridge,
            transport = autofillTransport,
            tabIdFor = { session -> tabIdsBySession.tabIdFor(session) },
            scope = browserScope,
        )
    }

    /** Captured login-form credentials for the save/update prompt (W13-08); empty without a vault. */
    val autofillCaptures: kotlinx.coroutines.flow.Flow<com.hyperdm.browser.autofill.AutofillCapture>
        get() = autofillBridge?.captures ?: kotlinx.coroutines.flow.emptyFlow()

    /** Extension background port used to push per-tab mute commands to page scripts. */
    private val extensionLock = Any()
    private var extensionPort: WebExtension.Port? = null

    /**
     * URLs currently muted by a tab; re-sent when the extension background reconnects.
     *
     * Bounded to [MAX_MUTED_URLS]: a long session that mutes many pages must not grow this map
     * forever. An evicted entry only costs a re-assert after the extension background restarts.
     */
    private val mutedUrls = ConcurrentHashMap<String, Boolean>()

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
                builtInExtension = ext
                BrowserExtensionPort.onPortDisconnected = { disconnected ->
                    synchronized(extensionLock) { if (extensionPort === disconnected) extensionPort = null }
                }
                browserSessions.keys.forEach(::installSessionMessageDelegate)
                Log.d(TAG, "Media observer ready")
                ext.setMessageDelegate(object : WebExtension.MessageDelegate {
                    override fun onConnect(port: WebExtension.Port) {
                        // Non-media ports (translate, userscript, autofill) must never become the
                        // media control port: claiming it first would clobber the real one.
                        if (handleTranslatePort(port)) return
                        if (handleUserscriptPort(port)) return
                        if (autofillPorts?.isAutofillPort(port) == true) {
                            autofillPorts.onConnect(port)
                            return
                        }
                        synchronized(extensionLock) { extensionPort = port }
                        BrowserExtensionPort.onConnect(port, browserScope, ::connectionFor)
                        postCaptureConfig()
                        // Re-assert active mute state after an extension background restart.
                        mutedUrls.forEach { (url, muted) ->
                            if (muted) postMute(url, muted = true)
                        }
                    }

                    override fun onMessage(
                        nativeApp: String,
                        message: Any,
                        sender: WebExtension.MessageSender,
                    ): org.mozilla.geckoview.GeckoResult<Any>? {
                        (message as? JSONObject)?.let { json ->
                            val kind = json.opt("kind")
                            val tabId = tabIdsBySession.tabIdFor(sender.session)
                                ?: tabBinder.bind(
                                    json.optString("tabId").toIntOrNull(),
                                    json.optString("pageHash").takeIf { it.isNotEmpty() },
                                )
                            when (kind) {
                                "tabIdentity" -> Unit
                                "media" -> toObservation(json, tabId)
                                    ?.let(documentObserver::filter)
                                    ?.let(_observations::tryEmit)
                                "pageMedia" -> {
                                    Log.d(TAG, "pageMedia in tabId=$tabId gecko=${json.opt("tabId")}")
                                    val mapped = toDeclaredObservation(json, tabId)
                                    if (mapped == null) {
                                        Log.d(TAG, "pageMedia DROPPED at PageMediaMapper")
                                    } else {
                                        val filtered = documentObserver.filterDeclared(mapped)
                                        if (filtered == null) {
                                            Log.d(TAG, "pageMedia DROPPED at filterDeclared")
                                        } else if (!_declaredMedia.tryEmit(filtered)) {
                                            Log.d(TAG, "pageMedia DROPPED at tryEmit (buffer full)")
                                        } else {
                                            Log.d(TAG, "pageMedia EMITTED ${UrlRedaction.hostLabel(filtered.url)}")
                                        }
                                    }
                                }
                            }
                        }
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

    suspend fun awaitStorageClear(flags: Long) = suspendCancellableCoroutine<Unit> { continuation ->
        runtime.storageController.clearData(flags).accept(
            { if (continuation.isActive) continuation.resume(Unit) },
            { error -> if (continuation.isActive) continuation.resumeWithException(
                error ?: IllegalStateException("Gecko storage clear failed")) },
        )
    }

    fun closeAllSessionsForExit() {
        browserSessions.values.toList().forEach { session ->
            session.purgeHistory()
            session.close()
        }
        autofillPorts?.clear()
    }

    suspend fun awaitObserver() {
        observerReady.await()
    }

    /**
     * Re-points media attribution for a pooled renderer to the tab currently leasing it
     * (or clears it). Pooled sessions outlive any one tab, so the mapping is per lease.
     *
     * Clearing the mapping also drops the tab's tracked document ids: the tab no longer has a
     * session that can produce observations for them, and keeping them would leak one entry per
     * tab for the lifetime of the process.
     */
    fun attributeSession(session: GeckoBrowserSession, tabId: String?) {
        if (tabId == null) {
            tabIdsBySession.unregister(session.geckoSessionRef)
                ?.let(documentObserver::onTabUnregistered)
            geckoTabIds.unregister(session.geckoSessionRef)
        } else {
            session.protection.rebind(tabId)
            tabIdsBySession.register(session.geckoSessionRef, tabId)

        }
    }

    /**
     * Creates and opens a tab session.
     *
     * A private session is built with `GeckoSessionSettings.Builder.usePrivateMode(true)` so
     * Gecko uses its ephemeral private-browsing storage instead of the ordinary on-disk profile.
     * It also gets a unique session context id, which lets
     * [close][GeckoBrowserSession.close] clear exactly that session's data through
     * `StorageController.clearDataForSessionContext` without touching ordinary tabs. GeckoView
     * 130 has no `GeckoSession.clearSessionData`; the context-scoped clear is the available
     * per-session API. Closing the session is already sufficient for durability (private data is
     * never written to the profile); the clear is defense in depth for in-memory state.
     */
    fun createSession(id: String, isPrivate: Boolean = false): GeckoBrowserSession {
        val privateContextId =
            if (isPrivate) "hyperdm-private-${java.util.UUID.randomUUID()}" else null
        val session = if (privateContextId != null) {
            GeckoSession(
                GeckoSessionSettings.Builder()
                    .usePrivateMode(true)
                    .contextId(privateContextId)
                    .build(),
            )
        } else {
            GeckoSession()
        }
        tabIdsBySession.register(session, id)
        val browserSession = GeckoBrowserSession(
            id = id,
            geckoSession = session,
            isPrivate = isPrivate,
            onClosed = {
                tabIdsBySession.unregister(session)
                    ?.let(documentObserver::onTabUnregistered)
                geckoTabIds.unregister(session)
                browserSessions.remove(session)
                translationEngine?.forgetTab(id)
                translateBridge.dropTab(id)
                readerPortChannel.dropTab(id)
                userscriptBridge.dropTab(id)
                autofillBridge?.onTabClosed(id)
                privateContextId?.let { runtime.storageController.clearDataForSessionContext(it) }
            },
            adRules = adRules,
            navigationAdRules = navigationAdRules,
            popupExceptionAllowed = popupExceptionAllowed,
            protectionLevel = protectionLevel,
            desktopModeForUrl = desktopModeForUrl,
            onMuteChanged = { url, muted -> setUrlMuted(url, muted) },
            onPageLoaded = { userscriptBridge.onPageLoaded(id) },
            onNavigationStarted = { autofillBridge?.onNavigationStarted(id) },
        )
        browserSessions[session] = browserSession
        installSessionMessageDelegate(session)
        try {
            session.open(runtime)
        } catch (throwable: Throwable) {
            tabIdsBySession.unregister(session)
                ?.let(documentObserver::onTabUnregistered)
            geckoTabIds.unregister(session)
            browserSessions.remove(session)
            // A session that never opened still holds a Gecko object; close it so a failed
            // open cannot leak a renderer for the lifetime of the process.
            runCatching { session.close() }
            throw throwable
        }
        return browserSession
    }

    /**
     * Pushes a mute state for [url] to the page scripts through the extension background.
     *
     * Only the URL's Java hash code travels over the bridge; the page script computes the same
     * hash of its own location and applies the state, so no raw page URL crosses the boundary.
     */
    fun setUrlMuted(url: String, muted: Boolean) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return
        if (muted) {
            if (mutedUrls.size >= MAX_MUTED_URLS && !mutedUrls.containsKey(trimmed)) {
                // Evict one entry rather than growing without limit; eviction order is
                // unspecified because only the re-assert set matters.
                mutedUrls.keys.firstOrNull()?.let(mutedUrls::remove)
            }
            mutedUrls[trimmed] = true
        } else {
            mutedUrls.remove(trimmed)
        }
        postMute(trimmed, muted)
    }

    private fun postMute(url: String, muted: Boolean) {
        val port = synchronized(extensionLock) { extensionPort } ?: return
        val message = JSONObject()
            .put("kind", "setMuted")
            .put("key", url.hashCode().toString())
            .put("muted", muted)
        runCatching { port.postMessage(message) }
    }

    private fun connectionFor(port: WebExtension.Port): BrowserExtensionPort.PageConnection? {
        val senderSession = port.sender.session ?: return null
        val tabId = tabIdsBySession.tabIdFor(senderSession) ?: return null
        val session = browserSessions[senderSession] ?: return null
        if (session.protection.tabId != tabId) return null
        return BrowserExtensionPort.PageConnection(
            site = {
                runCatching { SiteKey(DefaultSiteKeyProvider.siteKey(session.state.value.url)) }
                    .getOrElse { SiteKey("") }
            }, controller = session.protection,
        )
    }

    private fun installSessionMessageDelegate(session: GeckoSession) {
        val extension = builtInExtension ?: return
        session.webExtensionController.setMessageDelegate(extension, object : WebExtension.MessageDelegate {
            override fun onConnect(port: WebExtension.Port) {
                if (handleTranslatePort(port)) return
                if (handleReaderPort(port)) return
                if (handleUserscriptPort(port)) return
                if (autofillPorts?.isAutofillPort(port) == true) {
                    autofillPorts.onConnect(port)
                    return
                }
                BrowserExtensionPort.onConnect(port, browserScope, ::connectionFor)
            }
        }, NATIVE_APP_ID)
    }

    /**
     * Claims the content script's translate port (name == translate).
     *
     * The port must belong to a live HyperDM tab; ports from unknown sessions are closed so no
     * page can talk to the translation engine without an owning tab.
     */
    private fun handleTranslatePort(port: WebExtension.Port): Boolean {
        if (port.name != "translate") return false
        val tabId = tabIdsBySession.tabIdFor(port.sender.session)
        if (tabId != null) {
            translateBridge.onConnect(port, tabId, browserScope)
        } else {
            runCatching { port.disconnect() }
        }
        return true
    }

    /**
     * Claims the content script's reader port (name == reader).
     *
     * Ports from unknown sessions are closed so no page can answer for another tab.
     */
    private fun handleReaderPort(port: WebExtension.Port): Boolean {
        if (port.name != "reader") return false
        val tabId = tabIdsBySession.tabIdFor(port.sender.session)
        if (tabId != null) {
            readerPortChannel.onConnect(port, tabId)
        } else {
            runCatching { port.disconnect() }
        }
        return true
    }

    /**
     * Claims the userscript content script's native port (name == userscript).
     *
     * The port must belong to a live HyperDM tab; ports from unknown sessions are closed so no
     * page can reach the userscript engine without an owning tab. With no engine supplied the
     * port is closed as well (the engine is never replaced by a stub).
     */
    private fun handleUserscriptPort(port: WebExtension.Port): Boolean {
        if (port.name != UserscriptRuntimeProtocol.PORT_NAME) return false
        val tabId = tabIdsBySession.tabIdFor(port.sender.session)
        if (tabId != null && userscriptEngine != null) {
            val senderSession = port.sender.session
            userscriptBridge.onConnect(port, tabId, browserScope) {
                runCatching { senderSession?.let { browserSessions[it]?.state?.value?.url } }.getOrNull()
            }
        } else {
            runCatching { port.disconnect() }
        }
        return true
    }

    private fun toObservation(
        message: JSONObject,
        tabId: String?,
    ): com.hyperdm.core.media.MediaObservation? {
        if (!captureEnabled) return null
        if (message.opt("kind") != "media") return null
        val url = message.opt("url") as? String ?: return null
        if (android.net.Uri.parse(url).scheme !in listOf("http", "https")) return null
        val contentType = message.opt("contentType") as? String
        val normalizedType = contentType?.substringBefore(';')?.trim()?.lowercase()
        if (normalizedType != null && skippedContentTypes.any { normalizedType == it || normalizedType.startsWith("$it/") }) {
            return null
        }
        if (!com.hyperdm.browser.observation.ResponseMetadata.isDownloadableVideo(
                url, contentType, skippedExtensions,
            )
        ) return null
        return com.hyperdm.browser.observation.MediaObservationMapper.map(
            kind = message.opt("kind") as? String,
            url = url,
            contentType = message.opt("contentType") as? String,
            statusCode = (message.opt("statusCode") as? Number)?.toInt(),
            tabId = tabId,
            documentId = message.opt("documentId") as? String,
            contentLength = (message.opt("contentLength") as? Number)?.toLong(),
            contentRange = message.opt("contentRange") as? String,
            totalLength = (message.opt("totalLength") as? Number)?.toLong(),
            isSegment = message.optBoolean("isSegment", false),
            contentDisposition = message.opt("contentDisposition") as? String,
            resourceType = message.opt("resourceType") as? String,
        )
    }

    /**
     * Parses a `pageMedia` message from the extension into an unconfirmed observation.
     *
     * [com.hyperdm.core.media.MediaObservation.statusCode] is [PageMediaMapper.NO_RESPONSE_STATUS]
     * because no response was seen; [resourceType] carries the declaring element.
     */
    private fun toDeclaredObservation(
        message: JSONObject,
        tabId: String?,
    ): com.hyperdm.core.media.MediaObservation? {
        if (!captureEnabled) return null
        val url = message.opt("url") as? String ?: return null
        val contentType = message.opt("contentType") as? String
        val normalizedType = contentType?.substringBefore(';')?.trim()?.lowercase()
        if (normalizedType != null && skippedContentTypes.any { normalizedType == it || normalizedType.startsWith("$it/") }) {
            return null
        }
        val path = runCatching { android.net.Uri.parse(url).path.orEmpty().lowercase() }.getOrDefault("")
        val ext = path.substringAfterLast('.', "").takeIf { '.' in path }
        if (ext != null && ext in skippedExtensions) return null
        return PageMediaMapper.map(
            url = url,
            contentType = contentType,
            element = message.opt("element") as? String,
            documentId = message.opt("documentId") as? String,
            tabId = tabId,
        )
    }

    companion object {
        private const val TAG = "HyperDMBrowser"
        private const val NATIVE_APP_ID = "hyperdm"
        private const val EXTENSION_ID = "media-observer@hyperdm.local"

        /** Upper bound on remembered per-URL mute states. */
        private const val MAX_MUTED_URLS = 256
    }
}

/**
 * Maps an engine session to the HyperDM tab id that owns it.
 *
 * The key is generic so the mapping stays testable on the JVM; production uses
 * [GeckoSession] identities. A missing or null session maps to null rather than to any
 * engine-internal tab number.
 */
internal fun <K : Any, C : Any> sessionPortConnection(
    senderSession: K?,
    sessions: SessionTabIdMap<K>,
    controllerForTab: (String) -> C?,
): C? = sessions.tabIdFor(senderSession)?.let(controllerForTab)

internal class SessionTabIdMap<K : Any> {

    private val bySession = ConcurrentHashMap<K, String>()

    fun register(session: K, tabId: String) {
        bySession[session] = tabId
    }

    fun unregister(session: K): String? = bySession.remove(session)

    fun tabIdFor(session: K?): String? = session?.let(bySession::get)
}

/**
 * Pure mapper for the extension's `pageMedia` message.
 *
 * It deliberately uses only JVM types (no `android.net.Uri`, no GeckoView) so the message shape
 * can be unit-tested. The content script resolves relative references against the document base
 * URL; this mapper therefore accepts only absolute http(s) URLs. It never carries page text or
 * headers: the URL is the media URL itself, [element] is the declaring tag name, and
 * [contentType] is the declared MIME type when the page provided one.
 */
internal object PageMediaMapper {

    /** No HTTP response was observed for declared media, so there is no status code. */
    const val NO_RESPONSE_STATUS = 0

    private const val MAX_URL_LENGTH = 2048
    private val HTTP_SCHEMES = setOf("http", "https")

    fun map(
        url: String?,
        contentType: String?,
        element: String?,
        documentId: String?,
        tabId: String?,
    ): com.hyperdm.core.media.MediaObservation? {
        val trimmed = url?.trim() ?: return null
        if (trimmed.isEmpty() || trimmed.length > MAX_URL_LENGTH) return null
        val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() !in HTTP_SCHEMES) return null
        if (uri.host.isNullOrBlank()) return null
        return com.hyperdm.core.media.MediaObservation(
            url = trimmed,
            contentType = contentType?.trim()?.takeIf { it.isNotEmpty() },
            statusCode = NO_RESPONSE_STATUS,
            tabId = tabId,
            documentId = documentId,
            contentLength = null,
            contentDisposition = null,
            resourceType = element?.trim()?.takeIf { it.isNotEmpty() },
        )
    }
}
