package com.hyperdm.app.features.linkgrabber

import com.hyperdm.downloads.cloud.CloudAuthState
import com.hyperdm.downloads.cloud.CloudDownloadPlan
import com.hyperdm.downloads.cloud.CloudError
import com.hyperdm.downloads.cloud.CloudFileCategory
import com.hyperdm.downloads.cloud.CloudLink
import com.hyperdm.downloads.cloud.CloudNode
import com.hyperdm.downloads.cloud.CloudNodeSource
import com.hyperdm.downloads.cloud.CloudProvider
import com.hyperdm.downloads.cloud.CloudProviderResolver
import com.hyperdm.downloads.cloud.CloudProvenance
import com.hyperdm.downloads.cloud.CloudResourceKind
import com.hyperdm.downloads.cloud.CloudRestrictionReason
import com.hyperdm.downloads.cloud.CloudResult
import com.hyperdm.downloads.cloud.CloudTransferTarget

/**
 * Synthetic, offline fixtures for the W12-08 Link Grabber cloud hook tests (decision H4).
 *
 * All URLs, ids, keys and resolved targets below are invented test values. No live Drive,
 * Dropbox or MEGA endpoint is ever contacted and no real token or share key appears here.
 */

internal const val DRIVE_FILE_URL = "https://drive.google.com/file/d/DriveFile001/view?usp=sharing"
internal const val DRIVE_FOLDER_URL = "https://drive.google.com/drive/folders/DriveFolder02?usp=sharing"
internal const val DRIVE_OPEN_URL = "https://drive.google.com/open?id=DriveOpen003"
internal const val DROPBOX_FILE_URL =
    "https://www.dropbox.com/scl/fi/dbxNode0001/Clip%20One.mp4?rlkey=rlkeySynthetic01&dl=0"
internal const val DROPBOX_FOLDER_URL =
    "https://www.dropbox.com/scl/fo/dbxFolder001/Archive?rlkey=rlkeySynthetic02&dl=0"
internal const val MEGA_FILE_URL = "https://mega.nz/file/MegaHandle01#MegaSyntheticKey01"
internal const val MEGA_FOLDER_URL = "https://mega.nz/folder/MegaFolder01#MegaFolderKey002"
internal const val DRIVE_DOCS_URL = "https://docs.google.com/document/d/DocSynthetic01/edit"
internal const val DROPBOX_SHORT_URL = "https://www.dropbox.com/l/AbCdEf123"
internal const val PLAIN_MEDIA_URL = "https://media.example.test/videos/sample-01.mp4"

/** Synthetic resolved targets. The query strings stand in for signed parameters so leaks are detectable. */
internal const val RESOLVED_DROPBOX_URL =
    "https://dl.dropboxusercontent.com/cdn/dbxNode0001/Clip%20One.mp4?token=signed-synthetic-token-001"
internal const val RESOLVED_MEGA_URL =
    "https://mega.example.test/proxy/MegaHandle01?dl=signed-synthetic-token-002"
internal const val RESOLVED_ZIP_URL =
    "https://dl.dropboxusercontent.com/cdn/dbxFolder001/Archive.zip?token=signed-synthetic-token-003"
internal const val RESOLVED_DRIVE_URL =
    "https://drive.google.com/uc?id=DriveFile001&export=download&signed=synthetic-token-004"

internal const val SYNTHETIC_SHARE_KEY = "rlkeySynthetic01"
internal const val SIGNED_TOKEN_MARKER = "signed-synthetic-token"

/** Fake provider resolver with an injectable outcome; records what the hook asked it to do. */
internal class FakeCloudResolver(
    override val provider: CloudProvider,
    private val auth: CloudAuthState = CloudAuthState.SignedOut(provider),
    private val authFailure: Throwable? = null,
    private val handler: suspend (CloudLink, CloudAuthState) -> CloudResult<CloudDownloadPlan>,
) : CloudProviderResolver {
    val requestedLinks = mutableListOf<CloudLink>()
    var authReads: Int = 0
        private set
    var observedAuth: CloudAuthState? = null
        private set

    override suspend fun authState(): CloudAuthState {
        authReads++
        authFailure?.let { throw it }
        return auth
    }

    override suspend fun resolve(link: CloudLink, auth: CloudAuthState): CloudResult<CloudDownloadPlan> {
        requestedLinks += link
        observedAuth = auth
        return handler(link, auth)
    }

    override suspend fun expandFolder(folder: CloudNode, auth: CloudAuthState): CloudResult<CloudNode> =
        CloudResult.Failure(CloudError.UnsupportedLink(provider))
}

internal fun providerMap(vararg resolvers: CloudProviderResolver): CloudGrabberResolverProvider {
    val byProvider = resolvers.associateBy { it.provider }
    return CloudGrabberResolverProvider { byProvider[it] }
}

internal fun cloudRow(
    url: String,
    fileName: String = LinkFileNameResolver.fromUrl(url),
    pageTitle: String? = "Synthetic page",
    sourcePageUrl: String? = "https://example.test/page",
    depth: Int = 0,
): GrabbedLink = GrabbedLink(
    url = url,
    fileName = fileName,
    kind = LinkKindClassifier.fromExtensionOrMime(GrabbedLink.extractExtension(fileName)),
    sourcePageUrl = sourcePageUrl,
    pageTitle = pageTitle,
    depth = depth,
)

internal fun fileNode(
    provider: CloudProvider,
    id: String,
    name: String,
    sizeBytes: Long? = 1_500_000L,
    mimeType: String? = null,
    restriction: CloudRestrictionReason? = null,
    relativePath: String? = null,
    modifiedAtEpochMillis: Long? = 1_700_000_000_000L,
): CloudNode = CloudNode(
    provider = provider,
    id = id,
    name = name,
    kind = CloudResourceKind.FILE,
    sizeBytes = sizeBytes,
    mimeType = mimeType,
    fileCategory = CloudFileCategory.OTHER,
    restriction = restriction,
    provenance = CloudProvenance(CloudNodeSource.FOLDER_LISTING, relativePath = relativePath),
    modifiedAtEpochMillis = modifiedAtEpochMillis,
)

internal fun folderNode(
    provider: CloudProvider,
    id: String,
    name: String,
    children: List<CloudNode> = emptyList(),
    childrenLoaded: Boolean = children.isNotEmpty(),
    restriction: CloudRestrictionReason? = null,
    relativePath: String? = null,
): CloudNode = CloudNode(
    provider = provider,
    id = id,
    name = name,
    kind = CloudResourceKind.FOLDER,
    sizeBytes = null,
    mimeType = null,
    fileCategory = CloudFileCategory.OTHER,
    children = children,
    childrenLoaded = childrenLoaded,
    restriction = restriction,
    provenance = CloudProvenance(CloudNodeSource.FOLDER_LISTING, relativePath = relativePath),
)

internal fun target(
    provider: CloudProvider,
    nodeId: String,
    fileName: String,
    url: String,
    sizeBytes: Long? = null,
    mimeType: String? = null,
    relativePath: String? = null,
    requiresBearerAuth: Boolean = false,
    shareKey: String? = null,
): CloudTransferTarget = CloudTransferTarget(
    provider = provider,
    nodeId = nodeId,
    fileName = fileName,
    url = url,
    sizeBytes = sizeBytes,
    mimeType = mimeType,
    relativePath = relativePath,
    requiresBearerAuth = requiresBearerAuth,
    shareKey = shareKey,
)

internal fun failure(error: CloudError): CloudResult<CloudDownloadPlan> = CloudResult.Failure(error)
