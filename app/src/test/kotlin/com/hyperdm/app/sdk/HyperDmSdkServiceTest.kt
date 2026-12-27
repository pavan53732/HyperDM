package com.hyperdm.app.sdk

import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import com.hyperdm.core.sdk.SdkContentProtection
import com.hyperdm.core.sdk.SdkDownloadRequest
import com.hyperdm.core.sdk.SdkDownloadState
import com.hyperdm.core.sdk.SdkProgressUpdate
import com.hyperdm.core.sdk.SdkResponse
import com.hyperdm.core.sdk.SdkResultCode
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.util.ArrayDeque
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Robolectric bound-service tests for [HyperDmSdkService] on API 35 (the highest SDK that
 * Robolectric 4.14.1 supports).
 *
 * What is real: the production service (`onCreate`, `onBind`, `onStartCommand`, inbound message
 * handling, the [SdkPermissionGate] decision logic, [SdkOperationDispatcher] validation, the
 * [SdkBinderProtocol] wire codec and progress subscriptions).
 *
 * What is simulated: the binder caller identity is supplied through a scripted
 * [SdkCallerInspector], and the queue is a [FakeSdkDownloadGateway]. Hilt injection is bypassed
 * by setting the generated base class's `injected` flag, as in
 * `DownloadForegroundServiceTest`, because `hilt-android-testing` is not in the offline cache.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class HyperDmSdkServiceTest {

    private lateinit var gateway: FakeSdkDownloadGateway
    private var controller: ServiceController<HyperDmSdkService>? = null

    private val received = ArrayDeque<Message>()
    private val messageLock = Any()
    private val observedUids = CopyOnWriteArrayList<Int>()
    private lateinit var replyMessenger: Messenger

    @Before
    fun setUp() {
        gateway = FakeSdkDownloadGateway()
        val handler = Handler(Looper.getMainLooper()) { message ->
            synchronized(messageLock) { received.addLast(Message.obtain(message)) }
            true
        }
        replyMessenger = Messenger(handler)
        synchronized(messageLock) { received.clear() }
    }

    @After
    fun tearDown() {
        controller?.destroy()
        controller = null
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun startService(inspector: SdkCallerInspector): HyperDmSdkService {
        val created = Robolectric.buildService(HyperDmSdkService::class.java)
        val service = created.get()
        service.gatewayBinding = java.util.Optional.of<SdkDownloadGateway>(gateway)
        service.permissionGateOverride = SdkPermissionGate(inspector)
        skipHiltInjection(service)
        created.create()
        controller = created
        return service
    }

    private fun authorizedInspector(): SdkCallerInspector =
        object : SdkCallerInspector {
            override fun currentCaller(): SdkCallerSnapshot = partnerSnapshot()

            override fun callerForUid(uid: Int): SdkCallerSnapshot {
                observedUids.add(uid)
                // Treat the Robolectric binder uid as a real partner-app uid for the gate.
                return if (uid == OWN_UID) {
                    partnerSnapshot(uid)
                } else {
                    SdkCallerSnapshot(
                        uid = uid,
                        ownUid = uid,
                        ownPackage = OWN_PACKAGE,
                        packageNames = listOf(PARTNER_PACKAGE),
                        permissionGranted = true,
                        signatureMatches = true,
                    )
                }
            }
        }

    private fun strangerInspector(): SdkCallerInspector =
        object : SdkCallerInspector {
            override fun currentCaller(): SdkCallerSnapshot = strangerSnapshot()

            override fun callerForUid(uid: Int): SdkCallerSnapshot {
                observedUids.add(uid)
                return SdkCallerSnapshot(
                    uid = uid,
                    ownUid = OWN_UID,
                    ownPackage = OWN_PACKAGE,
                    packageNames = listOf(STRANGER_PACKAGE),
                    permissionGranted = false,
                    signatureMatches = false,
                )
            }
        }

    private fun bindIntent(action: String? = SdkBinderProtocol.ACTION_BIND_SDK): Intent =
        if (action == null) Intent() else Intent(action)

    private fun send(service: HyperDmSdkService, what: Int, data: Bundle? = null): Messenger {
        val binder = service.onBind(bindIntent())
        assertNotNull("authorized caller must receive the SDK binder", binder)
        val messenger = Messenger(binder)
        val message = Message.obtain(null, what).apply {
            if (data != null) this.data = Bundle(data)
            replyTo = replyMessenger
        }
        messenger.send(message)
        return messenger
    }

    private fun awaitMessage(timeoutMs: Long = 8_000L): Message {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            val next = synchronized(messageLock) { received.pollFirst() }
            if (next != null) return next
            Thread.sleep(10)
        }
        error("no reply arrived within ${timeoutMs}ms")
    }

    private fun assertNoMessage(windowMs: Long = 200L) {
        val deadline = System.currentTimeMillis() + windowMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            val next = synchronized(messageLock) { received.pollFirst() }
            assertNull("unexpected message ${next?.what}", next)
            Thread.sleep(10)
        }
    }

    private fun startData(request: SdkDownloadRequest, protection: String? = null): Bundle =
        Bundle().apply {
            putString(SdkBinderProtocol.KEY_URL, request.url)
            request.fileName?.let { putString(SdkBinderProtocol.KEY_FILE_NAME, it) }
            if (request.clientRequestId != null) {
                putString(SdkBinderProtocol.KEY_CLIENT_REQUEST_ID, request.clientRequestId)
            }
            if (protection != null) putString(SdkBinderProtocol.KEY_PROTECTION, protection)
        }

    private fun idData(downloadId: String): Bundle =
        Bundle().apply { putString(SdkBinderProtocol.KEY_DOWNLOAD_ID, downloadId) }

    private val validRequest = SdkDownloadRequest(
        url = "https://cdn.example/video.mp4?token=secret",
        fileName = "clip.mp4",
    )

    // --- Bind gate and entry points ---

    @Test
    fun `onBind refuses missing or foreign actions and unauthorized callers`() {
        val service = startService(authorizedInspector())

        assertNull(service.onBind(null))
        assertNull(service.onBind(bindIntent(action = null)))
        assertNull(service.onBind(bindIntent(action = "com.other.action")))
        assertNotNull(service.onBind(bindIntent()))

        val strangerService = startService(strangerInspector())
        assertNull(strangerService.onBind(bindIntent()))
    }

    @Test
    fun `onBind accepts the platform ActivityManager proxy uid`() {
        val inspector = object : SdkCallerInspector {
            override fun currentCaller(): SdkCallerSnapshot = SdkCallerSnapshot(
                uid = SdkPermissionGate.SYSTEM_UID,
                ownUid = OWN_UID,
                ownPackage = OWN_PACKAGE,
                packageNames = listOf("android"),
                permissionGranted = false,
                signatureMatches = false,
            )

            override fun callerForUid(uid: Int): SdkCallerSnapshot = strangerSnapshot()
        }
        val service = startService(inspector)
        assertNotNull(service.onBind(bindIntent()))
    }

    @Test
    fun `onStartCommand never serves started mode`() {
        val service = startService(authorizedInspector())
        val result = service.onStartCommand(Intent(SdkBinderProtocol.ACTION_BIND_SDK), 0, 7)
        assertEquals(android.app.Service.START_NOT_STICKY, result)
        assertTrue(gateway.startCalls.isEmpty())
    }

    // --- Start / validation / policy ---

    @Test
    fun `authorized start is validated and enqueued once`() {
        val service = startService(authorizedInspector())
        send(service, SdkBinderProtocol.MSG_START, startData(validRequest))

        val reply = awaitMessage()
        assertEquals(SdkBinderProtocol.MSG_RESPONSE, reply.what)
        assertEquals(SdkBinderProtocol.MSG_START, SdkWireCodec.decodeResponseOperation(reply.data))
        assertEquals(SdkResultCode.ACCEPTED, SdkWireCodec.decodeResponseCode(reply.data))
        val status = SdkWireCodec.decodeStatus(reply.data?.getBundle(SdkBinderProtocol.KEY_STATUS))
        assertNotNull(status)
        assertEquals("sdk-1", status?.downloadId)
        assertEquals(SdkDownloadState.QUEUED, status?.state)
        assertEquals(1, gateway.startCalls.size)
        assertEquals(validRequest, gateway.startCalls.single().request)
        assertEquals(SdkContentProtection.NONE, gateway.startCalls.single().protection)
        assertNoMessage(150L)
    }

    @Test
    fun `unauthorized caller is refused and nothing is enqueued`() {
        val service = startService(strangerInspector())
        // Direct entry (no bind) is refused.
        assertNull(service.onBind(bindIntent()))

        // Even if a binder had been handed out, every message is re-checked by sendingUid.
        val messenger = serviceMessenger(service)
        val message = Message.obtain(null, SdkBinderProtocol.MSG_START).apply {
            data = startData(validRequest)
            replyTo = replyMessenger
        }
        messenger.send(message)

        val reply = awaitMessage()
        assertEquals(SdkBinderProtocol.MSG_RESPONSE, reply.what)
        val code = SdkWireCodec.decodeResponseCode(reply.data)
        assertNotNull(code)
        assertFalse(code!!.isSuccess)
        assertTrue(
            "refusal must be a typed authorization code but was $code",
            code == SdkResultCode.PERMISSION_DENIED || code == SdkResultCode.CALLER_NOT_AUTHORIZED,
        )
        assertTrue(gateway.startCalls.isEmpty())
        assertTrue(gateway.totalCalls() == 0)
    }

    /** Reaches the service messenger directly so the per-message uid check is exercised even without a bind. */
    private fun serviceMessenger(service: HyperDmSdkService): Messenger =
        Messenger(serviceMessengerBinder(service))

    private fun serviceMessengerBinder(service: HyperDmSdkService): android.os.IBinder {
        val field = HyperDmSdkService::class.java.getDeclaredField("messenger")
        field.isAccessible = true
        return (field.get(service) as Messenger).binder
    }

    @Test
    fun `missing url is rejected as INVALID_REQUEST before the gateway`() {
        val service = startService(authorizedInspector())
        send(service, SdkBinderProtocol.MSG_START, Bundle().apply { putString(SdkBinderProtocol.KEY_URL, null) })

        val reply = awaitMessage()
        assertEquals(SdkResultCode.INVALID_REQUEST, SdkWireCodec.decodeResponseCode(reply.data))
        assertTrue(gateway.startCalls.isEmpty())
    }

    @Test
    fun `YouTube request is rejected and never enqueued`() {
        val service = startService(authorizedInspector())
        send(
            service,
            SdkBinderProtocol.MSG_START,
            startData(validRequest.copy(url = "https://music.youtube.com/watch?v=abc")),
        )

        val reply = awaitMessage()
        assertEquals(SdkResultCode.YOUTUBE_NOT_SUPPORTED, SdkWireCodec.decodeResponseCode(reply.data))
        assertTrue(gateway.startCalls.isEmpty())
    }

    @Test
    fun `DRM request is rejected and never enqueued`() {
        val service = startService(authorizedInspector())
        send(
            service,
            SdkBinderProtocol.MSG_START,
            startData(validRequest.copy(url = "https://cdn.example/movie.ism")),
        )
        assertEquals(
            SdkResultCode.DRM_PROTECTED,
            SdkWireCodec.decodeResponseCode(awaitMessage().data),
        )

        send(service, SdkBinderProtocol.MSG_START, startData(validRequest, protection = SdkBinderProtocol.PROTECTION_DRM))
        assertEquals(
            SdkResultCode.DRM_PROTECTED,
            SdkWireCodec.decodeResponseCode(awaitMessage().data),
        )

        send(
            service,
            SdkBinderProtocol.MSG_START,
            startData(validRequest, protection = SdkBinderProtocol.PROTECTION_ENCRYPTED),
        )
        assertEquals(
            SdkResultCode.ENCRYPTED_STREAM_NOT_SUPPORTED,
            SdkWireCodec.decodeResponseCode(awaitMessage().data),
        )
        assertTrue(gateway.startCalls.isEmpty())
    }

    @Test
    fun `unknown operation is answered with INVALID_REQUEST`() {
        val service = startService(authorizedInspector())
        send(service, what = 99, data = Bundle())
        val reply = awaitMessage()
        assertEquals(SdkBinderProtocol.MSG_RESPONSE, reply.what)
        assertEquals(SdkResultCode.INVALID_REQUEST, SdkWireCodec.decodeResponseCode(reply.data))
    }

    // --- Query / control ---

    @Test
    fun `pause resume cancel and query map to the gateway and typed replies`() {
        gateway.pauseBehavior = { id -> SdkResponse.Success(status(id, SdkDownloadState.PAUSED)) }
        gateway.resumeBehavior = { id -> SdkResponse.Success(status(id, SdkDownloadState.RUNNING)) }
        gateway.cancelBehavior = { id, _ -> SdkResponse.Success(status(id, SdkDownloadState.CANCELLED)) }
        gateway.queryBehavior = { id -> SdkResponse.Failure(SdkResultCode.NOT_FOUND) }

        val service = startService(authorizedInspector())

        send(service, SdkBinderProtocol.MSG_PAUSE, idData("sdk-7"))
        var reply = awaitMessage()
        assertEquals(SdkResultCode.OK, SdkWireCodec.decodeResponseCode(reply.data))
        assertEquals(SdkDownloadState.PAUSED, SdkWireCodec.decodeStatus(reply.data?.getBundle(SdkBinderProtocol.KEY_STATUS))?.state)

        send(service, SdkBinderProtocol.MSG_RESUME, idData("sdk-7"))
        reply = awaitMessage()
        assertEquals(SdkDownloadState.RUNNING, SdkWireCodec.decodeStatus(reply.data?.getBundle(SdkBinderProtocol.KEY_STATUS))?.state)

        send(
            service,
            SdkBinderProtocol.MSG_CANCEL,
            idData("sdk-7").apply { putBoolean(SdkBinderProtocol.KEY_DELETE_PARTIAL_FILE, true) },
        )
        reply = awaitMessage()
        assertEquals(SdkResultCode.OK, SdkWireCodec.decodeResponseCode(reply.data))
        assertEquals(
            SdkDownloadState.CANCELLED,
            SdkWireCodec.decodeStatus(reply.data?.getBundle(SdkBinderProtocol.KEY_STATUS))?.state,
        )
        assertEquals(listOf("sdk-7" to true), gateway.cancelCalls)

        send(service, SdkBinderProtocol.MSG_QUERY_STATUS, idData("missing"))
        reply = awaitMessage()
        assertEquals(SdkResultCode.NOT_FOUND, SdkWireCodec.decodeResponseCode(reply.data))

        assertEquals(listOf("sdk-7"), gateway.pauseCalls)
        assertEquals(listOf("sdk-7"), gateway.resumeCalls)
        assertEquals(listOf("missing"), gateway.queryCalls)
    }

    @Test
    fun `list downloads returns encoded statuses`() {
        val service = startService(authorizedInspector())
        send(
            service,
            SdkBinderProtocol.MSG_LIST_DOWNLOADS,
            Bundle().apply { putBoolean(SdkBinderProtocol.KEY_INCLUDE_TERMINAL, false) },
        )
        val reply = awaitMessage()
        assertEquals(SdkResultCode.OK, SdkWireCodec.decodeResponseCode(reply.data))
        val list = SdkWireCodec.decodeStatusList(reply.data)
        assertEquals(listOf("sdk-1", "sdk-2"), list?.map { it.downloadId })
        assertEquals(listOf(false), gateway.listCalls)
    }

    // --- Permission-gated open ---

    @Test
    fun `open result is refused until the download completed`() {
        gateway.queryBehavior = { id -> SdkResponse.Success(status(id, SdkDownloadState.RUNNING)) }
        val service = startService(authorizedInspector())

        send(service, SdkBinderProtocol.MSG_OPEN_RESULT, idData("sdk-1"))
        val refused = awaitMessage()
        assertEquals(SdkResultCode.NOT_COMPLETED, SdkWireCodec.decodeResponseCode(refused.data))
        assertTrue(gateway.openCalls.isEmpty())
        assertNull(refused.data?.getBundle(SdkBinderProtocol.KEY_RESULT_HANDLE))
    }

    @Test
    fun `open result returns the FileProvider handle for an authorized caller`() {
        gateway.queryBehavior = { id -> SdkResponse.Success(status(id, SdkDownloadState.COMPLETED)) }
        val service = startService(authorizedInspector())

        send(service, SdkBinderProtocol.MSG_OPEN_RESULT, idData("sdk-1"))
        val reply = awaitMessage()
        assertEquals(SdkResultCode.OK, SdkWireCodec.decodeResponseCode(reply.data))
        val handle = SdkWireCodec.decodeResultHandle(reply.data?.getBundle(SdkBinderProtocol.KEY_RESULT_HANDLE))
        assertNotNull(handle)
        assertEquals("sdk-1", handle?.downloadId)
        assertTrue(handle!!.contentUri.startsWith("content://com.hyperdm.app.fileprovider/"))
        assertEquals(listOf("sdk-1"), gateway.openCalls)
    }

    @Test
    fun `open result refuses a foreign content uri from the gateway`() {
        gateway.queryBehavior = { id -> SdkResponse.Success(status(id, SdkDownloadState.COMPLETED)) }
        gateway.openBehavior = { id ->
            SdkResponse.Success(
                SdkResultHandle(
                    downloadId = id,
                    contentUri = "content://com.other.app.fileprovider/secret",
                    fileName = "clip.mp4",
                ),
            )
        }
        val service = startService(authorizedInspector())
        send(service, SdkBinderProtocol.MSG_OPEN_RESULT, idData("sdk-1"))
        val reply = awaitMessage()
        assertEquals(SdkResultCode.INTERNAL_ERROR, SdkWireCodec.decodeResponseCode(reply.data))
        assertNull(reply.data?.getBundle(SdkBinderProtocol.KEY_RESULT_HANDLE))
    }

    // --- Progress subscription ---

    @Test
    fun `progress subscription streams ticks and a terminal code`() {
        gateway.progressFlow = flowOf(
            SdkProgressUpdate("sdk-1", SdkDownloadState.RUNNING, 25L, 100L),
            SdkProgressUpdate("sdk-1", SdkDownloadState.COMPLETED, 100L, 100L),
        )
        val service = startService(authorizedInspector())
        send(service, SdkBinderProtocol.MSG_OBSERVE_PROGRESS, idData("sdk-1"))

        val accepted = awaitMessage()
        assertEquals(SdkBinderProtocol.MSG_RESPONSE, accepted.what)
        assertEquals(SdkResultCode.ACCEPTED, SdkWireCodec.decodeResponseCode(accepted.data))

        val first = awaitMessage()
        assertEquals(SdkBinderProtocol.MSG_PROGRESS, first.what)
        assertEquals(25L, first.data?.getLong(SdkBinderProtocol.KEY_DOWNLOADED_BYTES))

        val second = awaitMessage()
        assertEquals(SdkBinderProtocol.MSG_PROGRESS, second.what)
        assertEquals(SdkDownloadState.COMPLETED.name, second.data?.getString(SdkBinderProtocol.KEY_STATE))

        val ended = awaitMessage()
        assertEquals(SdkBinderProtocol.MSG_PROGRESS_ENDED, ended.what)
        assertEquals(SdkResultCode.OK, SdkWireCodec.decodeResponseCode(ended.data))
        assertEquals(listOf("sdk-1"), gateway.progressObservedIds)
    }

    @Test
    fun `progress subscription for invalid download id is rejected`() {
        val service = startService(authorizedInspector())
        send(service, SdkBinderProtocol.MSG_OBSERVE_PROGRESS, idData("bad/id"))
        val reply = awaitMessage()
        assertEquals(SdkBinderProtocol.MSG_RESPONSE, reply.what)
        assertEquals(SdkResultCode.INVALID_REQUEST, SdkWireCodec.decodeResponseCode(reply.data))
        assertTrue(gateway.progressObservedIds.isEmpty())
    }

    @Test
    fun `gateway exception is mapped to INTERNAL_ERROR`() {
        gateway.queryBehavior = { throw IllegalStateException("boom") }
        val service = startService(authorizedInspector())
        send(service, SdkBinderProtocol.MSG_QUERY_STATUS, idData("sdk-1"))
        val reply = awaitMessage()
        assertEquals(SdkResultCode.INTERNAL_ERROR, SdkWireCodec.decodeResponseCode(reply.data))
    }

    // --- Wire codec safety ---

    @Test
    fun `wire codec round trips statuses and refuses malformed bundles`() {
        val status = status("sdk-1", SdkDownloadState.RUNNING, downloadedBytes = 42L, totalBytes = 100L)
        val encoded = SdkWireCodec.encodeStatus(status)
        assertEquals(status, SdkWireCodec.decodeStatus(encoded))

        val progress = SdkProgressUpdate("sdk-1", SdkDownloadState.RUNNING, 42L, 100L)
        assertEquals(progress, SdkWireCodec.decodeProgress(SdkWireCodec.encodeProgress(progress)))

        val handle = SdkResultHandle("sdk-1", "content://com.hyperdm.app.fileprovider/sdk/sdk-1", "a.mp4", "video/mp4", 10L)
        assertEquals(handle, SdkWireCodec.decodeResultHandle(SdkWireCodec.encodeResultHandle(handle)))

        assertNull(SdkWireCodec.decodeStatus(null))
        assertNull(SdkWireCodec.decodeStatus(Bundle().apply { putString(SdkBinderProtocol.KEY_DOWNLOAD_ID, "x") }))
        assertNull(SdkWireCodec.decodeStatus(encoded.apply { putString(SdkBinderProtocol.KEY_STATE, "BOGUS") }))
        assertNull(SdkWireCodec.decodeStatus(encoded.apply { putLong(SdkBinderProtocol.KEY_DOWNLOADED_BYTES, -1L) }))
        assertNull(SdkWireCodec.decodeResponseCode(Bundle()))
        assertEquals(SdkWireCodec.OptionalDownloadId.All, SdkWireCodec.parseOptionalDownloadId(Bundle()))
        assertEquals(
            SdkWireCodec.OptionalDownloadId.Invalid(SdkResultCode.INVALID_REQUEST),
            SdkWireCodec.parseOptionalDownloadId(idData("a b")),
        )
    }

    @Test
    fun `default gateway reports unavailable instead of pretending to download`() {
        val created = Robolectric.buildService(HyperDmSdkService::class.java)
        val service = created.get()
        service.permissionGateOverride = SdkPermissionGate(authorizedInspector())
        skipHiltInjection(service)
        created.create()
        controller = created

        send(service, SdkBinderProtocol.MSG_START, startData(validRequest))
        val reply = awaitMessage()
        assertEquals(SdkResultCode.INTERNAL_ERROR, SdkWireCodec.decodeResponseCode(reply.data))
    }

    @Test
    fun `diagnostics keep raw urls out of status and request toString`() {
        val request = SdkDownloadRequest("https://cdn.example/video.mp4?token=supersecret")
        val requestText = request.toString()
        assertFalse(requestText.contains("supersecret"))
        assertFalse(requestText.contains("https://"))

        val statusText = status("sdk-1", hostLabel = "cdn.example/…").toString()
        assertFalse(statusText.contains("token"))
    }

    companion object {
        private fun skipHiltInjection(service: android.app.Service) {
            var type: Class<*>? = service.javaClass
            while (type != null) {
                val injected = type.declaredFields.firstOrNull {
                    it.name == "injected" && it.type == Boolean::class.javaPrimitiveType
                }
                if (injected != null) {
                    injected.isAccessible = true
                    injected.setBoolean(service, true)
                    return
                }
                type = type.superclass
            }
            error("No Hilt `injected` flag found on ${service.javaClass.name}")
        }
    }
}
