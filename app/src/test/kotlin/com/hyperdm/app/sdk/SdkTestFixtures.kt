package com.hyperdm.app.sdk

import com.hyperdm.core.sdk.SdkContentProtection
import com.hyperdm.core.sdk.SdkDownloadRequest
import com.hyperdm.core.sdk.SdkDownloadState
import com.hyperdm.core.sdk.SdkDownloadStatus
import com.hyperdm.core.sdk.SdkProgressUpdate
import com.hyperdm.core.sdk.SdkResponse
import com.hyperdm.core.sdk.SdkResultCode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

internal const val OWN_UID = 10_100
internal const val OWN_PACKAGE = "com.hyperdm.app"
internal const val PARTNER_UID = 10_250
internal const val PARTNER_PACKAGE = "com.partner.downloader"
internal const val STRANGER_UID = 10_300
internal const val STRANGER_PACKAGE = "com.stranger.app"

internal fun snapshot(
    uid: Int = PARTNER_UID,
    ownUid: Int = OWN_UID,
    ownPackage: String = OWN_PACKAGE,
    packages: List<String> = listOf(PARTNER_PACKAGE),
    permissionGranted: Boolean = true,
    signatureMatches: Boolean = true,
): SdkCallerSnapshot = SdkCallerSnapshot(
    uid = uid,
    ownUid = ownUid,
    ownPackage = ownPackage,
    packageNames = packages,
    permissionGranted = permissionGranted,
    signatureMatches = signatureMatches,
)

internal fun partnerSnapshot(uid: Int = PARTNER_UID): SdkCallerSnapshot = snapshot(
    uid = uid,
    packages = listOf(PARTNER_PACKAGE),
    permissionGranted = true,
    signatureMatches = true,
)

internal fun strangerSnapshot(uid: Int = STRANGER_UID): SdkCallerSnapshot = snapshot(
    uid = uid,
    packages = listOf(STRANGER_PACKAGE),
    permissionGranted = false,
    signatureMatches = false,
)

internal class ScriptedSdkCallerInspector(
    var current: SdkCallerSnapshot = partnerSnapshot(),
    var byUid: (Int) -> SdkCallerSnapshot = { partnerSnapshot() },
) : SdkCallerInspector {

    val requestedUids = mutableListOf<Int>()

    override fun currentCaller(): SdkCallerSnapshot = current

    override fun callerForUid(uid: Int): SdkCallerSnapshot {
        synchronized(requestedUids) { requestedUids.add(uid) }
        return byUid(uid)
    }
}

internal fun authorizedInspector(): ScriptedSdkCallerInspector =
    ScriptedSdkCallerInspector(
        current = partnerSnapshot(),
        byUid = { partnerSnapshot() },
    )

internal fun status(
    downloadId: String,
    state: SdkDownloadState = SdkDownloadState.QUEUED,
    downloadedBytes: Long = 0L,
    totalBytes: Long? = 100L,
    fileName: String? = "$downloadId.mp4",
    hostLabel: String = "cdn.example/…",
    resultCode: SdkResultCode = SdkResultCode.OK,
): SdkDownloadStatus = SdkDownloadStatus(
    downloadId = downloadId,
    state = state,
    downloadedBytes = downloadedBytes,
    totalBytes = totalBytes,
    fileName = fileName,
    hostLabel = hostLabel,
    resultCode = resultCode,
    createdAtMillis = 10L,
    updatedAtMillis = 20L,
)

internal data class StartCall(
    val request: SdkDownloadRequest,
    val protection: SdkContentProtection,
)

internal class FakeSdkDownloadGateway : SdkDownloadGateway {

    val startCalls = mutableListOf<StartCall>()
    val pauseCalls = mutableListOf<String>()
    val resumeCalls = mutableListOf<String>()
    val cancelCalls = mutableListOf<Pair<String, Boolean>>()
    val queryCalls = mutableListOf<String>()
    val listCalls = mutableListOf<Boolean>()
    val progressObservedIds = mutableListOf<String?>()
    val openCalls = mutableListOf<String>()

    var startBehavior: suspend (SdkDownloadRequest, SdkContentProtection) -> SdkResponse<SdkDownloadStatus> =
        { _, _ -> SdkResponse.Success(status("sdk-1"), SdkResultCode.ACCEPTED) }
    var pauseBehavior: suspend (String) -> SdkResponse<SdkDownloadStatus> =
        { id -> SdkResponse.Success(status(id, SdkDownloadState.PAUSED)) }
    var resumeBehavior: suspend (String) -> SdkResponse<SdkDownloadStatus> =
        { id -> SdkResponse.Success(status(id, SdkDownloadState.RUNNING)) }
    var cancelBehavior: suspend (String, Boolean) -> SdkResponse<SdkDownloadStatus> =
        { id, _ -> SdkResponse.Success(status(id, SdkDownloadState.CANCELLED)) }
    var queryBehavior: suspend (String) -> SdkResponse<SdkDownloadStatus> =
        { id -> SdkResponse.Success(status(id, SdkDownloadState.RUNNING)) }
    var listBehavior: suspend (Boolean) -> SdkResponse<List<SdkDownloadStatus>> =
        { SdkResponse.Success(listOf(status("sdk-1"), status("sdk-2"))) }
    var openBehavior: suspend (String) -> SdkResponse<SdkResultHandle> =
        { id ->
            SdkResponse.Success(
                SdkResultHandle(
                    downloadId = id,
                    contentUri = "content://com.hyperdm.app.fileprovider/sdk/$id",
                    fileName = "$id.mp4",
                    mimeType = "video/mp4",
                    sizeBytes = 100L,
                ),
            )
        }
    var progressFlow: Flow<SdkProgressUpdate> = emptyFlow()

    fun totalCalls(): Int =
        startCalls.size + pauseCalls.size + resumeCalls.size + cancelCalls.size +
            queryCalls.size + listCalls.size + openCalls.size + progressObservedIds.size

    override suspend fun start(
        request: SdkDownloadRequest,
        protection: SdkContentProtection,
    ): SdkResponse<SdkDownloadStatus> {
        startCalls.add(StartCall(request, protection))
        return startBehavior(request, protection)
    }

    override suspend fun pause(downloadId: String): SdkResponse<SdkDownloadStatus> {
        pauseCalls.add(downloadId)
        return pauseBehavior(downloadId)
    }

    override suspend fun resume(downloadId: String): SdkResponse<SdkDownloadStatus> {
        resumeCalls.add(downloadId)
        return resumeBehavior(downloadId)
    }

    override suspend fun cancel(
        downloadId: String,
        deletePartialFile: Boolean,
    ): SdkResponse<SdkDownloadStatus> {
        cancelCalls.add(downloadId to deletePartialFile)
        return cancelBehavior(downloadId, deletePartialFile)
    }

    override suspend fun queryStatus(downloadId: String): SdkResponse<SdkDownloadStatus> {
        queryCalls.add(downloadId)
        return queryBehavior(downloadId)
    }

    override suspend fun listDownloads(includeTerminal: Boolean): SdkResponse<List<SdkDownloadStatus>> {
        listCalls.add(includeTerminal)
        return listBehavior(includeTerminal)
    }

    override fun observeProgress(downloadId: String?): Flow<SdkProgressUpdate> {
        progressObservedIds.add(downloadId)
        return progressFlow
    }

    override suspend fun openCompletedResult(downloadId: String): SdkResponse<SdkResultHandle> {
        openCalls.add(downloadId)
        return openBehavior(downloadId)
    }
}
