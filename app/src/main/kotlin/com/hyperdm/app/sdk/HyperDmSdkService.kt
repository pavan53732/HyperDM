package com.hyperdm.app.sdk

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import com.hyperdm.core.network.UrlRedaction
import com.hyperdm.core.sdk.SdkContentProtection
import com.hyperdm.core.sdk.SdkDestination
import com.hyperdm.core.sdk.SdkDownloadRequest
import com.hyperdm.core.sdk.SdkDownloadState
import com.hyperdm.core.sdk.SdkDownloadStatus
import com.hyperdm.core.sdk.SdkProgressUpdate
import com.hyperdm.core.sdk.SdkRequestValidator
import com.hyperdm.core.sdk.SdkResponse
import com.hyperdm.core.sdk.SdkResultCode
import com.hyperdm.core.sdk.SdkTransferOptions
import dagger.hilt.InstallIn
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import java.util.Optional
import javax.inject.Inject

/**
 * Declares the [SdkDownloadGateway] binding as optional in the Hilt graph.
 *
 * `:app`'s DI module supplies the engine-backed implementation with a plain `@Provides`
 * (`SdkDownloadGateway`); while no binding exists the service receives
 * `java.util.Optional.empty()` and falls back to [UnavailableSdkDownloadGateway], which reports
 * [SdkResultCode.INTERNAL_ERROR] instead of pretending to download.
 */
@dagger.Module
@InstallIn(SingletonComponent::class)
internal abstract class SdkDownloadGatewayWiringModule {
    @dagger.BindsOptionalOf
    abstract fun optionalSdkDownloadGateway(): SdkDownloadGateway
}

/**
 * Wire contract of the HyperDM Downloader SDK bound service
 * (`1DM_COMPLETE_FEATURE_CAPTURE` 2.23.11, approved decision H7).
 *
 * A client binds with an explicit [ACTION_BIND_SDK] intent to
 * `com.hyperdm.app/.sdk.HyperDmSdkService` and must hold the signature-level
 * `com.hyperdm.app.permission.BIND_HYPERDM_SDK` permission declared by HyperDM. The platform
 * refuses the bind without that permission; [HyperDmSdkService] additionally re-checks the sender
 * uid recorded on every message.
 *
 * Transport: [Messenger] request/response over a [Bundle], so no AIDL interface has to be
 * published. Every request is a [Message] whose `what` is one of `MSG_START..MSG_OPEN_RESULT`, with
 * arguments in `data` and a reply [Messenger] in `replyTo`. Every reply is a [Message] with
 * `what = [MSG_RESPONSE]`; `data` always carries [KEY_OPERATION] (echo of the request `what`) and
 * [KEY_RESULT_CODE] (an [SdkResultCode.code]). Successful payloads add [KEY_STATUS], [KEY_STATUS_LIST]
 * or [KEY_RESULT_HANDLE]. Failures carry only the typed code: no free-form detail, URL or token.
 *
 * `MSG_OBSERVE_PROGRESS` is answered once with [MSG_RESPONSE] ([SdkResultCode.ACCEPTED] or a
 * rejection), then streams zero or more [MSG_PROGRESS] messages to the same reply messenger and
 * finishes with [MSG_PROGRESS_ENDED] carrying the terminal code. A subscription is bounded and is
 * dropped as soon as the caller dies or loses authorization.
 */
object SdkBinderProtocol {

    /** Explicit bind action; [HyperDmSdkService.onBind] returns `null` for any other action. */
    const val ACTION_BIND_SDK: String = "com.hyperdm.app.action.BIND_HYPERDM_SDK"

    // Request operations (client -> service).
    const val MSG_START: Int = 1
    const val MSG_PAUSE: Int = 2
    const val MSG_RESUME: Int = 3
    const val MSG_CANCEL: Int = 4
    const val MSG_QUERY_STATUS: Int = 5
    const val MSG_LIST_DOWNLOADS: Int = 6
    const val MSG_OBSERVE_PROGRESS: Int = 7
    const val MSG_OPEN_RESULT: Int = 8

    // Service -> client messages.
    const val MSG_RESPONSE: Int = 100
    const val MSG_PROGRESS: Int = 101
    const val MSG_PROGRESS_ENDED: Int = 102

    // Bundle keys shared by requests, responses and progress ticks.
    const val KEY_OPERATION: String = "hyperdm.sdk.operation"
    const val KEY_RESULT_CODE: String = "hyperdm.sdk.result_code"
    const val KEY_STATUS: String = "hyperdm.sdk.status"
    const val KEY_STATUS_LIST: String = "hyperdm.sdk.status_list"
    const val KEY_RESULT_HANDLE: String = "hyperdm.sdk.result_handle"
    const val KEY_DOWNLOAD_ID: String = "hyperdm.sdk.download_id"
    const val KEY_URL: String = "hyperdm.sdk.url"
    const val KEY_FILE_NAME: String = "hyperdm.sdk.file_name"
    const val KEY_DESTINATION_TYPE: String = "hyperdm.sdk.destination_type"
    const val KEY_DESTINATION_FOLDER: String = "hyperdm.sdk.destination_folder"
    const val KEY_WIFI_ONLY: String = "hyperdm.sdk.wifi_only"
    const val KEY_OVERWRITE_EXISTING: String = "hyperdm.sdk.overwrite_existing"
    const val KEY_CLIENT_REQUEST_ID: String = "hyperdm.sdk.client_request_id"
    const val KEY_PROTECTION: String = "hyperdm.sdk.protection"
    const val KEY_DELETE_PARTIAL_FILE: String = "hyperdm.sdk.delete_partial_file"
    const val KEY_INCLUDE_TERMINAL: String = "hyperdm.sdk.include_terminal"
    const val KEY_STATE: String = "hyperdm.sdk.state"
    const val KEY_DOWNLOADED_BYTES: String = "hyperdm.sdk.downloaded_bytes"
    const val KEY_TOTAL_BYTES: String = "hyperdm.sdk.total_bytes"
    const val KEY_HOST_LABEL: String = "hyperdm.sdk.host_label"
    const val KEY_CREATED_AT: String = "hyperdm.sdk.created_at"
    const val KEY_UPDATED_AT: String = "hyperdm.sdk.updated_at"
    const val KEY_CONTENT_URI: String = "hyperdm.sdk.content_uri"
    const val KEY_MIME_TYPE: String = "hyperdm.sdk.mime_type"
    const val KEY_SIZE_BYTES: String = "hyperdm.sdk.size_bytes"

    // Destination and content-protection wire values.
    const val DESTINATION_APP_DEFAULT: Int = 0
    const val DESTINATION_SUB_FOLDER: Int = 1
    const val PROTECTION_NONE: String = "none"
    const val PROTECTION_ENCRYPTED: String = "encrypted_stream"
    const val PROTECTION_DRM: String = "drm_protected"

    /** Maximum number of concurrent progress subscriptions the service will hold. */
    const val MAX_PROGRESS_SUBSCRIPTIONS: Int = 16

    /** True when [what] is an SDK request operation. */
    fun isOperation(what: Int): Boolean = what in MSG_START..MSG_OPEN_RESULT
}

/**
 * A completed download the SDK may hand to an authorized caller.
 *
 * [contentUri] is always a `content://` URI of the app-owned FileProvider
 * (`<packageName>.fileprovider`), never a media URL. The service refuses any other scheme or
 * authority with [SdkResultCode.INTERNAL_ERROR] instead of leaking it.
 */
data class SdkResultHandle(
    val downloadId: String,
    val contentUri: String,
    val fileName: String? = null,
    val mimeType: String? = null,
    val sizeBytes: Long? = null,
)

/**
 * Port the SDK bound service delegates real transfer work to (`1DM_COMPLETE_FEATURE_CAPTURE`
 * 2.23.11, H7).
 *
 * `:app` wires the production implementation in the Hilt graph; the service itself only enforces
 * caller identity, validates requests with [SdkRequestValidator] and maps every outcome to a typed
 * [SdkResultCode]. Methods return [SdkResponse] instead of throwing for expected failures; an
 * unexpected exception is mapped to [SdkResultCode.INTERNAL_ERROR] by the service.
 */
interface SdkDownloadGateway {

    /** Validates and enqueues an SDK download; [protection] is the probe/classification result. */
    suspend fun start(
        request: SdkDownloadRequest,
        protection: SdkContentProtection,
    ): SdkResponse<SdkDownloadStatus>

    /** Pauses a queued or running SDK download. */
    suspend fun pause(downloadId: String): SdkResponse<SdkDownloadStatus>

    /** Resumes a paused SDK download. */
    suspend fun resume(downloadId: String): SdkResponse<SdkDownloadStatus>

    /** Cancels a non-terminal SDK download, optionally deleting only its partial file. */
    suspend fun cancel(
        downloadId: String,
        deletePartialFile: Boolean,
    ): SdkResponse<SdkDownloadStatus>

    /** Returns the status snapshot of one SDK download. */
    suspend fun queryStatus(downloadId: String): SdkResponse<SdkDownloadStatus>

    /** Lists SDK downloads, newest first; terminal entries are omitted when [includeTerminal] is false. */
    suspend fun listDownloads(includeTerminal: Boolean): SdkResponse<List<SdkDownloadStatus>>

    /** Streams status-only progress ticks for one download, or all SDK downloads when `null`. */
    fun observeProgress(downloadId: String?): Flow<SdkProgressUpdate>

    /**
     * Opens the completed file of [downloadId] as a FileProvider content URI. Implementations
     * return [SdkResultCode.NOT_COMPLETED] while the download has not completed and
     * [SdkResultCode.NOT_FOUND] for an unknown id.
     */
    suspend fun openCompletedResult(downloadId: String): SdkResponse<SdkResultHandle>
}

/**
 * Default [SdkDownloadGateway] used until the app graph binds an engine-backed implementation.
 *
 * Every operation reports [SdkResultCode.INTERNAL_ERROR] and progress completes immediately with
 * no ticks, so an SDK caller never receives a forged success or a silent no-op that looks like a
 * queued download.
 */
class UnavailableSdkDownloadGateway : SdkDownloadGateway {

    override suspend fun start(
        request: SdkDownloadRequest,
        protection: SdkContentProtection,
    ): SdkResponse<SdkDownloadStatus> = SdkResponse.Failure(SdkResultCode.INTERNAL_ERROR)

    override suspend fun pause(downloadId: String): SdkResponse<SdkDownloadStatus> =
        SdkResponse.Failure(SdkResultCode.INTERNAL_ERROR)

    override suspend fun resume(downloadId: String): SdkResponse<SdkDownloadStatus> =
        SdkResponse.Failure(SdkResultCode.INTERNAL_ERROR)

    override suspend fun cancel(
        downloadId: String,
        deletePartialFile: Boolean,
    ): SdkResponse<SdkDownloadStatus> = SdkResponse.Failure(SdkResultCode.INTERNAL_ERROR)

    override suspend fun queryStatus(downloadId: String): SdkResponse<SdkDownloadStatus> =
        SdkResponse.Failure(SdkResultCode.INTERNAL_ERROR)

    override suspend fun listDownloads(includeTerminal: Boolean): SdkResponse<List<SdkDownloadStatus>> =
        SdkResponse.Failure(SdkResultCode.INTERNAL_ERROR)

    override fun observeProgress(downloadId: String?): Flow<SdkProgressUpdate> = emptyFlow()

    override suspend fun openCompletedResult(downloadId: String): SdkResponse<SdkResultHandle> =
        SdkResponse.Failure(SdkResultCode.INTERNAL_ERROR)
}

/**
 * Request validation and response normalization between the wire protocol and an
 * [SdkDownloadGateway].
 *
 * Every operation validates its arguments with [SdkRequestValidator] before the gateway is called,
 * so an invalid, YouTube or DRM-protected request can never reach the queue. Gateway exceptions
 * become [SdkResultCode.INTERNAL_ERROR]; gateway statuses have [SdkDownloadStatus.hostLabel]
 * re-redacted if it ever looks like a raw URL; a completed-file handle must point at the app's own
 * FileProvider authority.
 */
internal class SdkOperationDispatcher(
    private val gateway: SdkDownloadGateway,
    private val resultContentAuthority: String,
) {

    suspend fun start(
        request: SdkDownloadRequest,
        protection: SdkContentProtection,
    ): SdkResponse<SdkDownloadStatus> {
        val validation = SdkRequestValidator.validate(request, protection)
        if (validation != SdkResultCode.OK) return SdkResponse.Failure(validation)
        return when (val response = guarded { gateway.start(request, protection) }) {
            is SdkResponse.Success -> SdkResponse.Success(sanitizeStatus(response.value), response.code)
            is SdkResponse.Failure -> response
        }
    }

    suspend fun pause(downloadId: String): SdkResponse<SdkDownloadStatus> {
        val validation = SdkRequestValidator.validateDownloadId(downloadId)
        if (validation != SdkResultCode.OK) return SdkResponse.Failure(validation)
        return sanitized(guarded { gateway.pause(downloadId) })
    }

    suspend fun resume(downloadId: String): SdkResponse<SdkDownloadStatus> {
        val validation = SdkRequestValidator.validateDownloadId(downloadId)
        if (validation != SdkResultCode.OK) return SdkResponse.Failure(validation)
        return sanitized(guarded { gateway.resume(downloadId) })
    }

    suspend fun cancel(
        downloadId: String,
        deletePartialFile: Boolean,
    ): SdkResponse<SdkDownloadStatus> {
        val validation = SdkRequestValidator.validateDownloadId(downloadId)
        if (validation != SdkResultCode.OK) return SdkResponse.Failure(validation)
        return sanitized(guarded { gateway.cancel(downloadId, deletePartialFile) })
    }

    suspend fun queryStatus(downloadId: String): SdkResponse<SdkDownloadStatus> {
        val validation = SdkRequestValidator.validateDownloadId(downloadId)
        if (validation != SdkResultCode.OK) return SdkResponse.Failure(validation)
        return sanitized(guarded { gateway.queryStatus(downloadId) })
    }

    suspend fun listDownloads(includeTerminal: Boolean): SdkResponse<List<SdkDownloadStatus>> =
        when (val response = guarded { gateway.listDownloads(includeTerminal) }) {
            is SdkResponse.Success ->
                SdkResponse.Success(response.value.map(::sanitizeStatus), response.code)
            is SdkResponse.Failure -> response
        }

    fun observeProgress(downloadId: String?): Flow<SdkProgressUpdate> = gateway.observeProgress(downloadId)

    /**
     * Permission-gated open of a completed result. The service itself re-checks the download state
     * and the handle before returning anything, so a gateway bug cannot expose an unfinished or
     * foreign file.
     */
    suspend fun openResult(downloadId: String): SdkResponse<SdkResultHandle> {
        val validation = SdkRequestValidator.validateDownloadId(downloadId)
        if (validation != SdkResultCode.OK) return SdkResponse.Failure(validation)
        when (val status = guarded { gateway.queryStatus(downloadId) }) {
            is SdkResponse.Failure -> return status
            is SdkResponse.Success -> {
                if (status.value.state != SdkDownloadState.COMPLETED) {
                    return SdkResponse.Failure(SdkResultCode.NOT_COMPLETED)
                }
            }
        }
        return when (val response = guarded { gateway.openCompletedResult(downloadId) }) {
            is SdkResponse.Success -> {
                val handle = sanitizeHandle(response.value, downloadId)
                    ?: return SdkResponse.Failure(SdkResultCode.INTERNAL_ERROR)
                SdkResponse.Success(handle, response.code)
            }
            is SdkResponse.Failure -> response
        }
    }

    private fun sanitized(response: SdkResponse<SdkDownloadStatus>): SdkResponse<SdkDownloadStatus> =
        when (response) {
            is SdkResponse.Success -> SdkResponse.Success(sanitizeStatus(response.value), response.code)
            is SdkResponse.Failure -> response
        }

    private fun sanitizeStatus(status: SdkDownloadStatus): SdkDownloadStatus {
        val hostLabel = status.hostLabel
        if (!hostLabel.contains("://")) return status
        return status.copy(hostLabel = UrlRedaction.hostLabel(hostLabel))
    }

    private fun sanitizeHandle(handle: SdkResultHandle, expectedDownloadId: String): SdkResultHandle? {
        if (handle.downloadId != expectedDownloadId) return null
        val uri = handle.contentUri
        if (!uri.startsWith("content://$resultContentAuthority/")) return null
        if (uri.any { it.isISOControl() || it.isWhitespace() }) return null
        val size = handle.sizeBytes
        if (size != null && size < 0L) return null
        val fileName = handle.fileName
        if (fileName != null && fileName.any { it.isISOControl() || it == '/' || it == '\\' }) {
            return null
        }
        val mimeType = handle.mimeType
        if (mimeType != null && mimeType.any { it.isISOControl() || it.isWhitespace() }) return null
        return handle
    }

    private suspend fun <T> guarded(block: suspend () -> SdkResponse<T>): SdkResponse<T> =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            SdkResponse.Failure(SdkResultCode.INTERNAL_ERROR)
        }
}

/**
 * Permission-gated bound service exposing the HyperDM Downloader SDK
 * (`1DM_COMPLETE_FEATURE_CAPTURE` 2.23.11, approved decision H7).
 *
 * The service is bound only (started mode is refused), only with the explicit
 * [SdkBinderProtocol.ACTION_BIND_SDK] action, and only to callers authorized by
 * [SdkPermissionGate]: the manifest declares the service with the signature-level
 * `com.hyperdm.app.permission.BIND_HYPERDM_SDK` permission and every request and progress delivery
 * re-verifies the caller uid. Requests are validated with [SdkRequestValidator] before the
 * [SdkDownloadGateway] is called, run on a coroutine scope so no binder thread blocks, and always
 * answer with a typed [SdkResultCode]; no raw URL, token or page content is logged or returned.
 *
 * Wiring: `@AndroidEntryPoint`. The Hilt graph may bind an engine-backed [SdkDownloadGateway];
 * the binding is optional, so without one the service falls back to [UnavailableSdkDownloadGateway]
 * (also used under plain JVM/manual instantiation) and reports [SdkResultCode.INTERNAL_ERROR]
 * rather than pretending to download.
 */
@AndroidEntryPoint
class HyperDmSdkService : Service() {

    @Inject
    lateinit var gatewayBinding: Optional<SdkDownloadGateway>

    /** Replaces the runtime caller gate before [onCreate]; used by JVM service tests. */
    internal var permissionGateOverride: SdkPermissionGate? = null

    private lateinit var gate: SdkPermissionGate
    private lateinit var dispatcher: SdkOperationDispatcher
    private lateinit var handlerThread: HandlerThread
    private lateinit var messenger: Messenger
    private var serviceScope: CoroutineScope? = null

    private val subscriptionLock = Any()
    private val subscriptions = LinkedHashMap<Long, ProgressSubscription>()
    private var nextSubscriptionId = 1L

    private class ProgressSubscription(
        val id: Long,
        val callerUid: Int,
        val messenger: Messenger,
    ) {
        var job: Job? = null
        var deathRecipient: IBinder.DeathRecipient? = null
    }

    /** Marker that stops a progress collector without a trace; never leaves the service. */
    private class ProgressDeliveryStopped : Exception()

    override fun onCreate() {
        super.onCreate()
        gate = permissionGateOverride
            ?: SdkPermissionGate(AndroidSdkCallerInspector(applicationContext ?: this))
        val resolvedGateway = if (::gatewayBinding.isInitialized) {
            gatewayBinding.orElseGet { UnavailableSdkDownloadGateway() }
        } else {
            UnavailableSdkDownloadGateway()
        }
        dispatcher = SdkOperationDispatcher(
            gateway = resolvedGateway,
            resultContentAuthority = "$packageName.fileprovider",
        )
        handlerThread = HandlerThread("hyperdm-sdk-binder").apply { start() }
        messenger = Messenger(
            Handler(
                handlerThread.looper,
                Handler.Callback { message ->
                    onInboundMessage(message)
                    true
                },
            ),
        )
        serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    /**
     * Hands out the SDK binder only for the explicit [SdkBinderProtocol.ACTION_BIND_SDK] action and
     * an authorized caller. ActivityManager has already enforced the manifest `android:permission`
     * for external binders; a direct application caller must pass the runtime gate as well.
     */
    override fun onBind(intent: Intent?): IBinder? {
        if (intent?.action != SdkBinderProtocol.ACTION_BIND_SDK) return null
        val decision = gate.authorizeBindEntry()
        if (!decision.isAuthorized) return null
        return messenger.binder
    }

    /**
     * Started mode is never served: the SDK works only through the permission-gated binder, so a
     * `startService` call is refused before any intent extra is read.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        val active = synchronized(subscriptionLock) {
            val copy = subscriptions.values.toList()
            subscriptions.clear()
            copy
        }
        active.forEach(::cancelSubscription)
        serviceScope?.cancel()
        serviceScope = null
        if (::handlerThread.isInitialized) handlerThread.quitSafely()
        super.onDestroy()
    }

    private fun onInboundMessage(message: Message) {
        val replyTo = message.replyTo ?: return
        val operation = message.what
        try {
            val callerUid = message.sendingUid
            if (callerUid < 0) {
                sendResponse(replyTo, failureBundle(operation, SdkResultCode.CALLER_NOT_AUTHORIZED))
                return
            }
            val decision = gate.authorizeUid(callerUid)
            if (!decision.isAuthorized) {
                sendResponse(replyTo, failureBundle(operation, decision.code))
                return
            }
            if (!SdkBinderProtocol.isOperation(operation)) {
                sendResponse(replyTo, failureBundle(operation, SdkResultCode.INVALID_REQUEST))
                return
            }
            if (operation == SdkBinderProtocol.MSG_OBSERVE_PROGRESS) {
                subscribeProgress(message.data, replyTo, callerUid)
                return
            }
            val scope = serviceScope
            if (scope == null) {
                sendResponse(replyTo, failureBundle(operation, SdkResultCode.INTERNAL_ERROR))
                return
            }
            val payload = message.data?.let { Bundle(it) }
            scope.launch {
                val response = try {
                    executeOperation(operation, payload)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    failureBundle(operation, SdkResultCode.INTERNAL_ERROR)
                }
                sendResponse(replyTo, response)
            }
        } catch (failure: Exception) {
            sendResponse(replyTo, failureBundle(operation, SdkResultCode.INTERNAL_ERROR))
        }
    }

    private suspend fun executeOperation(operation: Int, data: Bundle?): Bundle = when (operation) {
        SdkBinderProtocol.MSG_START -> {
            val decoded = SdkWireCodec.decodeStartRequest(data)
            if (decoded == null) {
                failureBundle(operation, SdkResultCode.INVALID_REQUEST)
            } else {
                statusResponse(operation, dispatcher.start(decoded.request, decoded.protection))
            }
        }
        SdkBinderProtocol.MSG_PAUSE -> {
            val downloadId = SdkWireCodec.decodeDownloadId(data)
            if (downloadId == null) {
                failureBundle(operation, SdkResultCode.INVALID_REQUEST)
            } else {
                statusResponse(operation, dispatcher.pause(downloadId))
            }
        }
        SdkBinderProtocol.MSG_RESUME -> {
            val downloadId = SdkWireCodec.decodeDownloadId(data)
            if (downloadId == null) {
                failureBundle(operation, SdkResultCode.INVALID_REQUEST)
            } else {
                statusResponse(operation, dispatcher.resume(downloadId))
            }
        }
        SdkBinderProtocol.MSG_CANCEL -> {
            val downloadId = SdkWireCodec.decodeDownloadId(data)
            if (downloadId == null) {
                failureBundle(operation, SdkResultCode.INVALID_REQUEST)
            } else {
                val deletePartialFile = SdkWireCodec.decodeDeletePartialFile(data)
                statusResponse(operation, dispatcher.cancel(downloadId, deletePartialFile))
            }
        }
        SdkBinderProtocol.MSG_QUERY_STATUS -> {
            val downloadId = SdkWireCodec.decodeDownloadId(data)
            if (downloadId == null) {
                failureBundle(operation, SdkResultCode.INVALID_REQUEST)
            } else {
                statusResponse(operation, dispatcher.queryStatus(downloadId))
            }
        }
        SdkBinderProtocol.MSG_LIST_DOWNLOADS -> {
            val includeTerminal = SdkWireCodec.decodeIncludeTerminal(data)
            statusListResponse(operation, dispatcher.listDownloads(includeTerminal))
        }
        SdkBinderProtocol.MSG_OPEN_RESULT -> {
            val downloadId = SdkWireCodec.decodeDownloadId(data)
            if (downloadId == null) {
                failureBundle(operation, SdkResultCode.INVALID_REQUEST)
            } else {
                handleResponse(operation, dispatcher.openResult(downloadId))
            }
        }
        else -> failureBundle(operation, SdkResultCode.INVALID_REQUEST)
    }

    private fun statusResponse(
        operation: Int,
        response: SdkResponse<SdkDownloadStatus>,
    ): Bundle = when (response) {
        is SdkResponse.Success -> baseBundle(operation, response.code).apply {
            putBundle(SdkBinderProtocol.KEY_STATUS, SdkWireCodec.encodeStatus(response.value))
        }
        is SdkResponse.Failure -> baseBundle(operation, response.code)
    }

    @Suppress("DEPRECATION")
    private fun statusListResponse(
        operation: Int,
        response: SdkResponse<List<SdkDownloadStatus>>,
    ): Bundle = when (response) {
        is SdkResponse.Success -> baseBundle(operation, response.code).apply {
            val encoded = ArrayList<Bundle>(response.value.size)
            response.value.forEach { encoded.add(SdkWireCodec.encodeStatus(it)) }
            putParcelableArrayList(SdkBinderProtocol.KEY_STATUS_LIST, encoded)
        }
        is SdkResponse.Failure -> baseBundle(operation, response.code)
    }

    private fun handleResponse(
        operation: Int,
        response: SdkResponse<SdkResultHandle>,
    ): Bundle = when (response) {
        is SdkResponse.Success -> baseBundle(operation, response.code).apply {
            putBundle(SdkBinderProtocol.KEY_RESULT_HANDLE, SdkWireCodec.encodeResultHandle(response.value))
        }
        is SdkResponse.Failure -> baseBundle(operation, response.code)
    }

    private fun baseBundle(operation: Int, code: SdkResultCode): Bundle = Bundle().apply {
        putInt(SdkBinderProtocol.KEY_OPERATION, operation)
        putInt(SdkBinderProtocol.KEY_RESULT_CODE, code.code)
    }

    private fun failureBundle(operation: Int, code: SdkResultCode): Bundle = baseBundle(operation, code)

    private fun sendResponse(replyTo: Messenger, bundle: Bundle) {
        val message = Message.obtain()
        message.what = SdkBinderProtocol.MSG_RESPONSE
        message.data = bundle
        runCatching { replyTo.send(message) }
    }

    private fun subscribeProgress(data: Bundle?, replyTo: Messenger, callerUid: Int) {
        val scope = serviceScope
        if (scope == null) {
            sendResponse(replyTo, failureBundle(SdkBinderProtocol.MSG_OBSERVE_PROGRESS, SdkResultCode.INTERNAL_ERROR))
            return
        }
        val downloadId = when (val parsed = SdkWireCodec.parseOptionalDownloadId(data)) {
            SdkWireCodec.OptionalDownloadId.All -> null
            is SdkWireCodec.OptionalDownloadId.Specific -> parsed.downloadId
            is SdkWireCodec.OptionalDownloadId.Invalid -> {
                sendResponse(replyTo, failureBundle(SdkBinderProtocol.MSG_OBSERVE_PROGRESS, parsed.code))
                return
            }
        }
        val superseded = synchronized(subscriptionLock) {
            val existing = subscriptions.values.filter { it.messenger.binder == replyTo.binder }
            existing.forEach { subscriptions.remove(it.id) }
            existing
        }
        superseded.forEach(::cancelSubscription)
        if (synchronized(subscriptionLock) { subscriptions.size } >= SdkBinderProtocol.MAX_PROGRESS_SUBSCRIPTIONS) {
            sendResponse(replyTo, failureBundle(SdkBinderProtocol.MSG_OBSERVE_PROGRESS, SdkResultCode.BUSY))
            return
        }
        val subscriptionId = synchronized(subscriptionLock) { nextSubscriptionId++ }
        val subscription = ProgressSubscription(subscriptionId, callerUid, replyTo)
        val deathRecipient = IBinder.DeathRecipient {
            val removed = synchronized(subscriptionLock) { subscriptions.remove(subscriptionId) }
            removed?.job?.cancel()
        }
        if (runCatching { replyTo.binder.linkToDeath(deathRecipient, 0) }.isFailure) {
            sendResponse(replyTo, failureBundle(SdkBinderProtocol.MSG_OBSERVE_PROGRESS, SdkResultCode.CALLER_NOT_AUTHORIZED))
            return
        }
        subscription.deathRecipient = deathRecipient
        val admitted = synchronized(subscriptionLock) {
            if (subscriptions.size >= SdkBinderProtocol.MAX_PROGRESS_SUBSCRIPTIONS) {
                false
            } else {
                subscriptions[subscriptionId] = subscription
                true
            }
        }
        if (!admitted) {
            runCatching { replyTo.binder.unlinkToDeath(deathRecipient, 0) }
            sendResponse(replyTo, failureBundle(SdkBinderProtocol.MSG_OBSERVE_PROGRESS, SdkResultCode.BUSY))
            return
        }
        sendResponse(replyTo, baseBundle(SdkBinderProtocol.MSG_OBSERVE_PROGRESS, SdkResultCode.ACCEPTED))
        launchProgressCollection(scope, subscription, downloadId)
    }

    private fun launchProgressCollection(
        scope: CoroutineScope,
        subscription: ProgressSubscription,
        downloadId: String?,
    ) {
        val job = scope.launch {
            var endCode = SdkResultCode.OK
            var notifyEnd = true
            try {
                dispatcher.observeProgress(downloadId).collect { update ->
                    val decision = gate.authorizeUid(subscription.callerUid)
                    if (!decision.isAuthorized) {
                        endCode = decision.code
                        throw ProgressDeliveryStopped()
                    }
                    if (!sendProgress(subscription.messenger, update)) {
                        notifyEnd = false
                        throw ProgressDeliveryStopped()
                    }
                }
            } catch (cancelled: CancellationException) {
                notifyEnd = false
                throw cancelled
            } catch (stopped: ProgressDeliveryStopped) {
                // The terminal code was set where collection was stopped.
            } catch (failure: Exception) {
                endCode = SdkResultCode.INTERNAL_ERROR
            } finally {
                if (notifyEnd) {
                    sendProgressEnded(subscription.messenger, endCode)
                }
                releaseSubscription(subscription.id)
            }
        }
        subscription.job = job
    }

    private fun sendProgressEnded(messenger: Messenger, code: SdkResultCode) {
        val message = Message.obtain()
        message.what = SdkBinderProtocol.MSG_PROGRESS_ENDED
        message.data = baseBundle(SdkBinderProtocol.MSG_OBSERVE_PROGRESS, code)
        runCatching { messenger.send(message) }
    }

    private fun sendProgress(messenger: Messenger, update: SdkProgressUpdate): Boolean = runCatching {
        val message = Message.obtain()
        message.what = SdkBinderProtocol.MSG_PROGRESS
        message.data = SdkWireCodec.encodeProgress(update)
        messenger.send(message)
    }.isSuccess

    private fun cancelSubscription(subscription: ProgressSubscription) {
        subscription.job?.cancel()
        subscription.deathRecipient?.let { recipient ->
            runCatching { subscription.messenger.binder.unlinkToDeath(recipient, 0) }
        }
    }

    private fun releaseSubscription(subscriptionId: Long) {
        val removed = synchronized(subscriptionLock) { subscriptions.remove(subscriptionId) }
        removed?.deathRecipient?.let { recipient ->
            runCatching { removed.messenger.binder.unlinkToDeath(recipient, 0) }
        }
    }
}

/**
 * Bundle codec for [SdkBinderProtocol]. Encoding only writes typed primitives and nested bundles;
 * decoding treats every request bundle as untrusted input and returns `null` (mapped to
 * [SdkResultCode.INVALID_REQUEST]) on any missing or mistyped field.
 */
internal object SdkWireCodec {

    data class DecodedStart(
        val request: SdkDownloadRequest,
        val protection: SdkContentProtection,
    )

    sealed interface OptionalDownloadId {
        data object All : OptionalDownloadId
        data class Specific(val downloadId: String) : OptionalDownloadId
        data class Invalid(val code: SdkResultCode) : OptionalDownloadId
    }

    fun encodeStatus(status: SdkDownloadStatus): Bundle = Bundle().apply {
        putString(SdkBinderProtocol.KEY_DOWNLOAD_ID, status.downloadId)
        putString(SdkBinderProtocol.KEY_STATE, status.state.name)
        putLong(SdkBinderProtocol.KEY_DOWNLOADED_BYTES, status.downloadedBytes)
        status.totalBytes?.let { putLong(SdkBinderProtocol.KEY_TOTAL_BYTES, it) }
        status.fileName?.let { putString(SdkBinderProtocol.KEY_FILE_NAME, it) }
        putString(SdkBinderProtocol.KEY_HOST_LABEL, status.hostLabel)
        putInt(SdkBinderProtocol.KEY_RESULT_CODE, status.resultCode.code)
        putLong(SdkBinderProtocol.KEY_CREATED_AT, status.createdAtMillis)
        putLong(SdkBinderProtocol.KEY_UPDATED_AT, status.updatedAtMillis)
    }

    fun decodeStatus(bundle: Bundle?): SdkDownloadStatus? {
        if (bundle == null) return null
        return try {
            val downloadId = bundle.getString(SdkBinderProtocol.KEY_DOWNLOAD_ID) ?: return null
            val stateName = bundle.getString(SdkBinderProtocol.KEY_STATE) ?: return null
            val state = SdkDownloadState.entries.firstOrNull { it.name == stateName } ?: return null
            val resultCode = SdkResultCode.fromCode(bundle.getInt(SdkBinderProtocol.KEY_RESULT_CODE, -1))
                ?: return null
            val downloaded = bundle.getLong(SdkBinderProtocol.KEY_DOWNLOADED_BYTES, -1L)
            if (downloaded < 0L) return null
            val total = if (bundle.containsKey(SdkBinderProtocol.KEY_TOTAL_BYTES)) {
                bundle.getLong(SdkBinderProtocol.KEY_TOTAL_BYTES, -1L)
            } else {
                null
            }
            if (total != null && total < 0L) return null
            val hostLabel = bundle.getString(SdkBinderProtocol.KEY_HOST_LABEL) ?: return null
            SdkDownloadStatus(
                downloadId = downloadId,
                state = state,
                downloadedBytes = downloaded,
                totalBytes = total,
                fileName = bundle.getString(SdkBinderProtocol.KEY_FILE_NAME),
                hostLabel = hostLabel,
                resultCode = resultCode,
                createdAtMillis = bundle.getLong(SdkBinderProtocol.KEY_CREATED_AT, 0L),
                updatedAtMillis = bundle.getLong(SdkBinderProtocol.KEY_UPDATED_AT, 0L),
            )
        } catch (failure: RuntimeException) {
            null
        }
    }

    @Suppress("DEPRECATION")
    fun decodeStatusList(data: Bundle?): List<SdkDownloadStatus>? {
        if (data == null || !data.containsKey(SdkBinderProtocol.KEY_STATUS_LIST)) return null
        return try {
            val list = data.getParcelableArrayList<Bundle>(SdkBinderProtocol.KEY_STATUS_LIST) ?: return null
            val decoded = ArrayList<SdkDownloadStatus>(list.size)
            for (item in list) {
                decoded.add(decodeStatus(item) ?: return null)
            }
            decoded
        } catch (failure: RuntimeException) {
            null
        }
    }

    fun encodeProgress(update: SdkProgressUpdate): Bundle = Bundle().apply {
        putString(SdkBinderProtocol.KEY_DOWNLOAD_ID, update.downloadId)
        putString(SdkBinderProtocol.KEY_STATE, update.state.name)
        putLong(SdkBinderProtocol.KEY_DOWNLOADED_BYTES, update.downloadedBytes)
        update.totalBytes?.let { putLong(SdkBinderProtocol.KEY_TOTAL_BYTES, it) }
        putInt(SdkBinderProtocol.KEY_RESULT_CODE, update.resultCode.code)
        putLong(SdkBinderProtocol.KEY_UPDATED_AT, update.updatedAtMillis)
    }

    fun decodeProgress(bundle: Bundle?): SdkProgressUpdate? {
        if (bundle == null) return null
        return try {
            val downloadId = bundle.getString(SdkBinderProtocol.KEY_DOWNLOAD_ID) ?: return null
            val stateName = bundle.getString(SdkBinderProtocol.KEY_STATE) ?: return null
            val state = SdkDownloadState.entries.firstOrNull { it.name == stateName } ?: return null
            val resultCode = SdkResultCode.fromCode(bundle.getInt(SdkBinderProtocol.KEY_RESULT_CODE, -1))
                ?: return null
            val downloaded = bundle.getLong(SdkBinderProtocol.KEY_DOWNLOADED_BYTES, -1L)
            if (downloaded < 0L) return null
            val total = if (bundle.containsKey(SdkBinderProtocol.KEY_TOTAL_BYTES)) {
                bundle.getLong(SdkBinderProtocol.KEY_TOTAL_BYTES, -1L)
            } else {
                null
            }
            if (total != null && total < 0L) return null
            SdkProgressUpdate(
                downloadId = downloadId,
                state = state,
                downloadedBytes = downloaded,
                totalBytes = total,
                resultCode = resultCode,
                updatedAtMillis = bundle.getLong(SdkBinderProtocol.KEY_UPDATED_AT, 0L),
            )
        } catch (failure: RuntimeException) {
            null
        }
    }

    fun encodeResultHandle(handle: SdkResultHandle): Bundle = Bundle().apply {
        putString(SdkBinderProtocol.KEY_DOWNLOAD_ID, handle.downloadId)
        putString(SdkBinderProtocol.KEY_CONTENT_URI, handle.contentUri)
        handle.fileName?.let { putString(SdkBinderProtocol.KEY_FILE_NAME, it) }
        handle.mimeType?.let { putString(SdkBinderProtocol.KEY_MIME_TYPE, it) }
        handle.sizeBytes?.let { putLong(SdkBinderProtocol.KEY_SIZE_BYTES, it) }
    }

    fun decodeResultHandle(bundle: Bundle?): SdkResultHandle? {
        if (bundle == null) return null
        return try {
            val downloadId = bundle.getString(SdkBinderProtocol.KEY_DOWNLOAD_ID) ?: return null
            val contentUri = bundle.getString(SdkBinderProtocol.KEY_CONTENT_URI) ?: return null
            val size = if (bundle.containsKey(SdkBinderProtocol.KEY_SIZE_BYTES)) {
                bundle.getLong(SdkBinderProtocol.KEY_SIZE_BYTES, -1L)
            } else {
                null
            }
            SdkResultHandle(
                downloadId = downloadId,
                contentUri = contentUri,
                fileName = bundle.getString(SdkBinderProtocol.KEY_FILE_NAME),
                mimeType = bundle.getString(SdkBinderProtocol.KEY_MIME_TYPE),
                sizeBytes = size,
            )
        } catch (failure: RuntimeException) {
            null
        }
    }

    fun decodeResponseCode(data: Bundle?): SdkResultCode? {
        if (data == null) return null
        return try {
            SdkResultCode.fromCode(data.getInt(SdkBinderProtocol.KEY_RESULT_CODE, -1))
        } catch (failure: RuntimeException) {
            null
        }
    }

    fun decodeResponseOperation(data: Bundle?): Int? {
        if (data == null || !data.containsKey(SdkBinderProtocol.KEY_OPERATION)) return null
        return try {
            data.getInt(SdkBinderProtocol.KEY_OPERATION)
        } catch (failure: RuntimeException) {
            null
        }
    }

    fun decodeStartRequest(data: Bundle?): DecodedStart? {
        if (data == null) return null
        return try {
            val url = data.getString(SdkBinderProtocol.KEY_URL) ?: return null
            val fileName = if (data.containsKey(SdkBinderProtocol.KEY_FILE_NAME)) {
                data.getString(SdkBinderProtocol.KEY_FILE_NAME) ?: return null
            } else {
                null
            }
            val destination = when (
                data.getInt(SdkBinderProtocol.KEY_DESTINATION_TYPE, SdkBinderProtocol.DESTINATION_APP_DEFAULT)
            ) {
                SdkBinderProtocol.DESTINATION_APP_DEFAULT -> SdkDestination.AppDefault
                SdkBinderProtocol.DESTINATION_SUB_FOLDER -> {
                    val folder = data.getString(SdkBinderProtocol.KEY_DESTINATION_FOLDER) ?: return null
                    SdkDestination.SubFolder(folder)
                }
                else -> return null
            }
            val options = SdkTransferOptions(
                wifiOnly = data.getBoolean(SdkBinderProtocol.KEY_WIFI_ONLY, false),
                overwriteExisting = data.getBoolean(SdkBinderProtocol.KEY_OVERWRITE_EXISTING, false),
            )
            val clientRequestId = if (data.containsKey(SdkBinderProtocol.KEY_CLIENT_REQUEST_ID)) {
                data.getString(SdkBinderProtocol.KEY_CLIENT_REQUEST_ID) ?: return null
            } else {
                null
            }
            val protection = when (data.getString(SdkBinderProtocol.KEY_PROTECTION)) {
                null, SdkBinderProtocol.PROTECTION_NONE -> SdkContentProtection.NONE
                SdkBinderProtocol.PROTECTION_ENCRYPTED -> SdkContentProtection.ENCRYPTED_STREAM
                SdkBinderProtocol.PROTECTION_DRM -> SdkContentProtection.DRM_PROTECTED
                else -> return null
            }
            DecodedStart(
                request = SdkDownloadRequest(
                    url = url,
                    fileName = fileName,
                    destination = destination,
                    options = options,
                    clientRequestId = clientRequestId,
                ),
                protection = protection,
            )
        } catch (failure: RuntimeException) {
            null
        }
    }

    fun decodeDownloadId(data: Bundle?): String? {
        if (data == null || !data.containsKey(SdkBinderProtocol.KEY_DOWNLOAD_ID)) return null
        return try {
            data.getString(SdkBinderProtocol.KEY_DOWNLOAD_ID)
        } catch (failure: RuntimeException) {
            null
        }
    }

    fun parseOptionalDownloadId(data: Bundle?): OptionalDownloadId {
        if (data == null || !data.containsKey(SdkBinderProtocol.KEY_DOWNLOAD_ID)) {
            return OptionalDownloadId.All
        }
        val value = try {
            data.getString(SdkBinderProtocol.KEY_DOWNLOAD_ID)
        } catch (failure: RuntimeException) {
            null
        } ?: return OptionalDownloadId.Invalid(SdkResultCode.INVALID_REQUEST)
        val code = SdkRequestValidator.validateDownloadId(value)
        return if (code == SdkResultCode.OK) {
            OptionalDownloadId.Specific(value)
        } else {
            OptionalDownloadId.Invalid(code)
        }
    }

    fun decodeDeletePartialFile(data: Bundle?): Boolean = try {
        data?.getBoolean(SdkBinderProtocol.KEY_DELETE_PARTIAL_FILE, false) ?: false
    } catch (failure: RuntimeException) {
        false
    }

    fun decodeIncludeTerminal(data: Bundle?): Boolean = try {
        data?.getBoolean(SdkBinderProtocol.KEY_INCLUDE_TERMINAL, true) ?: true
    } catch (failure: RuntimeException) {
        true
    }
}
