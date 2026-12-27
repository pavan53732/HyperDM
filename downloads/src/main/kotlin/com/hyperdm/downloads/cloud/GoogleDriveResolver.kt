package com.hyperdm.downloads.cloud

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.net.URLEncoder
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.coroutines.cancellation.CancellationException

/**
 * Google Drive resolver (catalog 2.11.1–2.11.3) implementing the W12-01 [CloudProviderResolver]
 * contract: Drive share links become a [CloudDownloadPlan.DirectDownload] (single file) or a
 * [CloudDownloadPlan.FolderExpansion] (recursive listing with pagination, caps and a cycle guard).
 *
 * Design notes
 * - All wire access goes through the injectable [GoogleDriveHttpPort]; all credential access goes
 *   through [GoogleDriveTokenSource] (the `:app` adapter over the W12-02 encrypted `CloudTokenStore`
 *   plus the W12-04 refresh flow). Tests use canned mock HTTP fixtures; no live Drive call is made
 *   or claimed (decision H4).
 * - Tokens never leave this class: requests carry `Authorization: Bearer <token>`, plans, nodes and
 *   errors carry none ([CloudTransferTarget.requiresBearerAuth] only), URLs are never logged and
 *   [GoogleDriveTokenResult.Available.toString] redacts the token.
 * - Errors are typed through [CloudErrorMapping]. Two honesty overrides are applied first:
 *   a Drive owner-disabled payload (`ownerNotActive` and friends) always maps to
 *   [CloudError.OwnerDisabledDownloads] (`promptsSignIn == false`, action `CONTACT_OWNER`) and never
 *   to a sign-in prompt, and a video whose `capabilities.canDownload` is false is reported as
 *   [CloudError.LockedVideo] / a `LOCKED_VIDEO`-restricted node rather than a download.
 * - Expired sessions refresh once through the token source (proactively when the auth snapshot is
 *   [CloudAuthState.Expired] with `canRefresh`, reactively on HTTP 401). A refreshed token that is
 *   rejected again maps to [CloudError.SignInRequired].
 * - A directly resolved binary file is verified with a one-byte ranged `alt=media` probe so an
 *   owner-disabled or locked file is reported before a transfer starts; folder children are never
 *   probed (that would cost one request per file) and their restrictions come from metadata only.
 * - Cancellation is cooperative: the coroutine context is checked before every request, page and
 *   folder, [CancellationException] is never converted into a [CloudError], and transport failures
 *   are ordinary [IOException]s mapped to [CloudError.TransientFailure].
 */
class GoogleDriveResolver(
    private val port: GoogleDriveHttpPort,
    private val tokens: GoogleDriveTokenSource,
    private val config: GoogleDriveConfig = GoogleDriveConfig(),
) : CloudProviderResolver {

    override val provider: CloudProvider = PROVIDER

    /** Reads the stored auth snapshot; never returns token material. */
    override suspend fun authState(): CloudAuthState = tokens.authState(PROVIDER)

    override suspend fun resolve(link: CloudLink, auth: CloudAuthState): CloudResult<CloudDownloadPlan> {
        currentCoroutineContext().ensureActive()
        if (link.provider != PROVIDER) {
            return CloudResult.Failure(CloudError.UnsupportedLink(link.provider))
        }
        val resourceId = link.resourceId.trim()
        if (!DRIVE_ID_REGEX.matches(resourceId)) {
            return CloudResult.Failure(
                CloudError.UnsupportedLink(PROVIDER, CloudUnsupportedReason.UNRECOGNIZED_PATH),
            )
        }
        val session = Session(auth)
        val file = when (val fetched = fetchFile(resourceId, link.shareKey, session)) {
            is CloudResult.Failure -> return fetched
            is CloudResult.Success -> fetched.value
        }
        if (file.trashed) {
            return CloudResult.Failure(
                CloudError.NotFound(provider = PROVIDER, httpStatus = null, providerCode = PROVIDER_CODE_TRASHED),
            )
        }
        return if (file.isFolder) resolveFolder(link, file, session) else resolveFile(link, file, session)
    }

    /**
     * Loads the direct children of [folder] (all pages, capped by [GoogleDriveConfig]).
     * Descendant folders are returned with `childrenLoaded = false` so a picker can load one level
     * at a time; [resolve] performs the full recursive expansion.
     */
    override suspend fun expandFolder(folder: CloudNode, auth: CloudAuthState): CloudResult<CloudNode> {
        currentCoroutineContext().ensureActive()
        if (folder.provider != PROVIDER || !folder.isFolder) {
            return CloudResult.Failure(
                CloudError.UnsupportedLink(PROVIDER, CloudUnsupportedReason.UNRECOGNIZED_PATH),
            )
        }
        val session = Session(auth)
        val listing = when (val listed = listFolder(folder.id, session)) {
            is CloudResult.Failure -> return listed
            is CloudResult.Success -> listed.value
        }
        var complete = listing.complete
        val seenIds = HashSet<String>()
        seenIds.add(folder.id)
        val usedSegments = HashSet<String>()
        val children = ArrayList<CloudNode>()
        val parentPath = folder.provenance.relativePath
        for (file in listing.files) {
            currentCoroutineContext().ensureActive()
            if (!seenIds.add(file.id)) {
                complete = false
                continue
            }
            val segment = uniqueSegment(sanitizeSegment(file.name, "file-${file.id}"), usedSegments)
            val path = CloudPathSafety.joinRelativePath(parentPath, segment) ?: segment
            children.add(
                nodeFor(
                    file = file,
                    source = CloudNodeSource.FOLDER_LISTING,
                    parentId = folder.id,
                    relativePath = path,
                    displayName = segment,
                ),
            )
        }
        return CloudResult.Success(
            folder.copy(children = children.sortedWith(CHILD_ORDER), childrenLoaded = complete),
        )
    }

    // region single file

    private suspend fun resolveFile(
        link: CloudLink,
        file: DriveFile,
        session: Session,
    ): CloudResult<CloudDownloadPlan> {
        val node = nodeFor(file, CloudNodeSource.SHARED_LINK, parentId = null, relativePath = null)
        val restriction = node.restriction
        if (restriction != null) {
            return CloudResult.Failure(errorForRestriction(restriction))
        }
        val target: CloudTransferTarget = if (file.isGoogleNative) {
            val export = file.nativeExport
                ?: return CloudResult.Failure(CloudError.RestrictedFile(PROVIDER))
            CloudTransferTarget(
                provider = PROVIDER,
                nodeId = node.id,
                fileName = exportFileName(node.name, export),
                url = exportUrl(file.id, export.mimeType),
                sizeBytes = null,
                mimeType = export.mimeType,
                relativePath = null,
                requiresBearerAuth = true,
            )
        } else {
            val mediaUrl = mediaUrl(file.id, link.shareKey)
            if (config.verifyFileDownloads) {
                val probe = authorizedGet(
                    url = mediaUrl,
                    session = session,
                    extraHeaders = mapOf(HEADER_RANGE to PROBE_RANGE),
                    acceptableStatusCodes = setOf(STATUS_RANGE_NOT_SATISFIABLE),
                )
                if (probe is GetOutcome.Failed) {
                    return CloudResult.Failure(probe.error)
                }
            }
            CloudTransferTarget(
                provider = PROVIDER,
                nodeId = node.id,
                fileName = node.name,
                url = mediaUrl,
                sizeBytes = node.sizeBytes,
                mimeType = file.mimeType,
                relativePath = null,
                requiresBearerAuth = true,
            )
        }
        return CloudResult.Success(CloudDownloadPlan.DirectDownload(link = link, node = node, target = target))
    }

    // endregion

    // region folder expansion

    private suspend fun resolveFolder(
        link: CloudLink,
        file: DriveFile,
        session: Session,
    ): CloudResult<CloudDownloadPlan> {
        val root = nodeFor(file, CloudNodeSource.SHARED_LINK, parentId = null, relativePath = null)
        val rootRestriction = root.restriction
        if (rootRestriction != null) {
            return CloudResult.Failure(errorForRestriction(rootRestriction))
        }
        val expanded = when (val result = TreeExpander(session).expand(root)) {
            is CloudResult.Failure -> return result
            is CloudResult.Success -> result.value
        }
        val targets = ArrayList<CloudTransferTarget>()
        val skipped = ArrayList<CloudSkippedItem>()
        fun collect(node: CloudNode) {
            for (child in node.children) {
                if (child.isFile) {
                    val restriction = child.restriction
                    if (restriction != null) {
                        skipped.add(CloudSkippedItem(child, restriction))
                    } else {
                        targets.add(targetForNode(child))
                    }
                }
                collect(child)
            }
        }
        collect(expanded)
        return CloudResult.Success(
            CloudDownloadPlan.FolderExpansion(
                link = link,
                folder = expanded,
                targets = targets,
                skipped = skipped,
            ),
        )
    }

    /**
     * Recursive listing with cycle, duplicate and cap guards. Each folder is listed at most once;
     * an item whose id was already seen is dropped and the enclosing folder is marked
     * `childrenLoaded = false` so no listing is ever presented as complete when it was truncated.
     */
    private inner class TreeExpander(private val session: Session) {
        private val visitedFolders = HashSet<String>()
        private val seenNodeIds = HashSet<String>()
        private var foldersListed = 0
        private var filesKept = 0

        suspend fun expand(root: CloudNode): CloudResult<CloudNode> {
            seenNodeIds.add(root.id)
            return expandFolder(root, depth = 0)
        }

        private suspend fun expandFolder(node: CloudNode, depth: Int): CloudResult<CloudNode> {
            currentCoroutineContext().ensureActive()
            if (!node.isFolder) return CloudResult.Success(node)
            if (!visitedFolders.add(node.id)) {
                // Already listed once in this resolution (cycle or duplicated folder): never again.
                return CloudResult.Success(node)
            }
            if (depth > config.maxDepth || foldersListed >= config.maxFolders) {
                return CloudResult.Success(node.copy(children = emptyList(), childrenLoaded = false))
            }
            foldersListed++
            val listing = when (val listed = listFolder(node.id, session)) {
                is CloudResult.Failure -> return listed
                is CloudResult.Success -> listed.value
            }
            var complete = listing.complete
            val children = ArrayList<CloudNode>()
            val usedSegments = HashSet<String>()
            val parentPath = node.provenance.relativePath
            for (file in listing.files) {
                currentCoroutineContext().ensureActive()
                if (!seenNodeIds.add(file.id)) {
                    complete = false
                    continue
                }
                if (!file.isFolder && filesKept >= config.maxFiles) {
                    complete = false
                    break
                }
                val segment = uniqueSegment(sanitizeSegment(file.name, "file-${file.id}"), usedSegments)
                val path = CloudPathSafety.joinRelativePath(parentPath, segment) ?: segment
                if (!file.isFolder) filesKept++
                children.add(
                    nodeFor(
                        file = file,
                        source = CloudNodeSource.FOLDER_LISTING,
                        parentId = node.id,
                        relativePath = path,
                        displayName = segment,
                    ),
                )
            }
            val expanded = ArrayList<CloudNode>(children.size)
            for (child in children) {
                if (child.isFolder) {
                    when (val result = expandFolder(child, depth + 1)) {
                        is CloudResult.Failure -> return result
                        is CloudResult.Success -> expanded.add(result.value)
                    }
                } else {
                    expanded.add(child)
                }
            }
            return CloudResult.Success(
                node.copy(children = expanded.sortedWith(CHILD_ORDER), childrenLoaded = complete),
            )
        }
    }

    private fun targetForNode(node: CloudNode): CloudTransferTarget {
        val export = if (node.mimeType != null && node.mimeType.startsWith(GOOGLE_NATIVE_PREFIX)) {
            nativeExportFor(node.mimeType)
        } else {
            null
        }
        return if (export != null) {
            CloudTransferTarget(
                provider = PROVIDER,
                nodeId = node.id,
                fileName = exportFileName(node.name, export),
                url = exportUrl(node.id, export.mimeType),
                sizeBytes = null,
                mimeType = export.mimeType,
                relativePath = exportedRelativePath(
                    node.provenance.relativePath,
                    exportFileName(node.name, export),
                ),
                requiresBearerAuth = true,
            )
        } else {
            CloudTransferTarget(
                provider = PROVIDER,
                nodeId = node.id,
                fileName = node.name,
                url = mediaUrl(node.id, shareKey = null),
                sizeBytes = node.sizeBytes,
                mimeType = node.mimeType,
                relativePath = node.provenance.relativePath,
                requiresBearerAuth = true,
            )
        }
    }

    // endregion

    // region metadata and listings

    private suspend fun fetchFile(fileId: String, shareKey: String?, session: Session): CloudResult<DriveFile> {
        val url = metadataUrl(fileId, shareKey)
        return when (val outcome = authorizedGet(url, session)) {
            is GetOutcome.Failed -> CloudResult.Failure(outcome.error)
            is GetOutcome.Success -> {
                val status = outcome.response.statusCode
                val obj = DriveJson.parseObject(outcome.response.body)
                    ?: return CloudResult.Failure(CloudError.MalformedResponse(PROVIDER, status))
                val file = parseDriveFile(obj, fallbackId = fileId)
                    ?: return CloudResult.Failure(CloudError.MalformedResponse(PROVIDER, status))
                CloudResult.Success(file)
            }
        }
    }

    private suspend fun listFolder(folderId: String, session: Session): CloudResult<FolderListing> {
        val items = ArrayList<DriveFile>()
        val seenTokens = HashSet<String>()
        var pageToken: String? = null
        var pages = 0
        var complete = true
        while (true) {
            currentCoroutineContext().ensureActive()
            if (pages >= config.maxPagesPerFolder) {
                complete = false
                break
            }
            val url = listUrl(folderId, pageToken)
            when (val outcome = authorizedGet(url, session)) {
                is GetOutcome.Failed -> return CloudResult.Failure(outcome.error)
                is GetOutcome.Success -> {
                    pages++
                    val status = outcome.response.statusCode
                    val root = DriveJson.parseObject(outcome.response.body)
                        ?: return CloudResult.Failure(CloudError.MalformedResponse(PROVIDER, status))
                    val files = root.array("files")
                        ?: return CloudResult.Failure(CloudError.MalformedResponse(PROVIDER, status))
                    for (value in files.values) {
                        val obj = value as? DriveJsonValue.Obj
                            ?: return CloudResult.Failure(CloudError.MalformedResponse(PROVIDER, status))
                        val file = parseDriveFile(obj, fallbackId = null)
                            ?: return CloudResult.Failure(CloudError.MalformedResponse(PROVIDER, status))
                        items.add(file)
                    }
                    if (root.bool("incompleteSearch") == true) complete = false
                    val next = root.string("nextPageToken")?.takeIf { it.isNotBlank() }
                    if (next == null) break
                    if (!seenTokens.add(next)) {
                        complete = false
                        break
                    }
                    pageToken = next
                }
            }
        }
        return CloudResult.Success(FolderListing(files = items, complete = complete))
    }

    private fun parseDriveFile(obj: DriveJsonValue.Obj, fallbackId: String?): DriveFile? {
        val id = obj.string("id")?.trim()?.takeIf { it.isNotEmpty() }
            ?: fallbackId?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        val name = obj.string("name")?.takeIf { it.isNotBlank() } ?: return null
        val mimeType = obj.string("mimeType")?.trim()?.takeIf { it.isNotEmpty() }
        val sizeBytes = obj.long("size")?.takeIf { it >= 0L }
        val modified = obj.string("modifiedTime")?.let(::parseInstantMillis)?.takeIf { it >= 0L }
        val capabilities = obj.obj("capabilities")
        val restrictions = obj.array("contentRestrictions")?.values
        val readOnlyRestriction = restrictions?.any { entry ->
            (entry as? DriveJsonValue.Obj)?.bool("readOnly") == true
        } ?: false
        return DriveFile(
            id = id,
            name = name,
            mimeType = mimeType,
            sizeBytes = sizeBytes,
            modifiedAtEpochMillis = modified,
            trashed = obj.bool("trashed") ?: false,
            isFolder = mimeType == FOLDER_MIME_TYPE,
            canDownload = capabilities?.bool("canDownload"),
            readOnlyContentRestriction = readOnlyRestriction,
        )
    }

    private fun nodeFor(
        file: DriveFile,
        source: CloudNodeSource,
        parentId: String?,
        relativePath: String?,
        displayName: String? = null,
    ): CloudNode = CloudNode(
        provider = PROVIDER,
        id = file.id,
        name = displayName ?: sanitizeSegment(file.name, "file-${file.id}"),
        kind = if (file.isFolder) CloudResourceKind.FOLDER else CloudResourceKind.FILE,
        sizeBytes = if (file.isFolder) null else file.sizeBytes,
        mimeType = file.mimeType,
        fileCategory = file.category,
        children = emptyList(),
        childrenLoaded = false,
        restriction = file.restriction,
        provenance = CloudProvenance(source = source, parentId = parentId, relativePath = relativePath),
        modifiedAtEpochMillis = file.modifiedAtEpochMillis,
    )

    // endregion

    // region authorized HTTP

    private sealed interface GetOutcome {
        data class Success(val response: GoogleDriveHttpResponse) : GetOutcome
        data class Failed(val error: CloudError) : GetOutcome
    }

    private sealed interface HttpAttempt {
        data class Response(val response: GoogleDriveHttpResponse) : HttpAttempt
        data object NetworkFailure : HttpAttempt
    }

    /**
     * Per-resolution credential session. A refresh happens at most once per [resolve] /
     * [expandFolder] call, so an expired auth snapshot never triggers one OAuth refresh per
     * request or per listing page. Token material never leaves the request headers.
     */
    private inner class Session(val authState: CloudAuthState) {
        private var cachedRefresh: GoogleDriveTokenResult? = null
        private var refreshedAccess: String? = null

        /** True once a refresh in this session produced a usable token. */
        val refreshed: Boolean get() = refreshedAccess != null

        suspend fun accessToken(): GoogleDriveTokenResult = when (authState) {
            is CloudAuthState.SignedOut ->
                GoogleDriveTokenResult.Unavailable(CloudError.SignInRequired(PROVIDER, httpStatus = null))
            is CloudAuthState.Blocked ->
                GoogleDriveTokenResult.Unavailable(CloudError.AccountBlocked(PROVIDER))
            is CloudAuthState.Expired ->
                if (authState.canRefresh) {
                    refreshOnce()
                } else {
                    GoogleDriveTokenResult.Unavailable(CloudError.SignInRequired(PROVIDER, httpStatus = null))
                }
            is CloudAuthState.TokenPresent -> refreshedAccess?.let { GoogleDriveTokenResult.Available(it) }
                ?: when (val current = tokens.accessToken()) {
                    is GoogleDriveTokenResult.Available -> current
                    is GoogleDriveTokenResult.Unavailable ->
                        if (current.error is CloudError.SessionExpired && current.error.refreshAvailable) {
                            refreshOnce()
                        } else {
                            current
                        }
                }
        }

        /** Reactive refresh after an HTTP 401. A token already refreshed here is not refreshed twice. */
        suspend fun refreshAfterUnauthorized(): GoogleDriveTokenResult {
            if (refreshed) {
                return GoogleDriveTokenResult.Unavailable(
                    CloudError.SignInRequired(PROVIDER, httpStatus = HTTP_UNAUTHORIZED),
                )
            }
            return refreshOnce()
        }

        private suspend fun refreshOnce(): GoogleDriveTokenResult {
            cachedRefresh?.let { return it }
            val result = tokens.refreshAccessToken()
            cachedRefresh = result
            if (result is GoogleDriveTokenResult.Available) refreshedAccess = result.accessToken
            return result
        }
    }

    /**
     * Performs an authorized GET, refreshing the session once on HTTP 401. Non-2xx statuses (and
     * anything outside [acceptableStatusCodes]) are mapped to typed [CloudError]s.
     */
    private suspend fun authorizedGet(
        url: String,
        session: Session,
        extraHeaders: Map<String, String> = emptyMap(),
        acceptableStatusCodes: Set<Int> = emptySet(),
    ): GetOutcome {
        currentCoroutineContext().ensureActive()
        val token = when (val tokenResult = session.accessToken()) {
            is GoogleDriveTokenResult.Unavailable -> return GetOutcome.Failed(tokenResult.error)
            is GoogleDriveTokenResult.Available ->
                if (tokenResult.accessToken.isBlank()) {
                    return GetOutcome.Failed(CloudError.SignInRequired(PROVIDER, httpStatus = null))
                } else {
                    tokenResult.accessToken
                }
        }
        val first = performGet(url, token, extraHeaders)
        val firstResponse = when (first) {
            is HttpAttempt.NetworkFailure ->
                return GetOutcome.Failed(CloudError.TransientFailure(PROVIDER, httpStatus = null))
            is HttpAttempt.Response -> first.response
        }
        val response: GoogleDriveHttpResponse = if (firstResponse.statusCode == HTTP_UNAUTHORIZED) {
            when (val refreshed = session.refreshAfterUnauthorized()) {
                is GoogleDriveTokenResult.Unavailable -> return GetOutcome.Failed(refreshed.error)
                is GoogleDriveTokenResult.Available -> {
                    if (refreshed.accessToken.isBlank()) {
                        return GetOutcome.Failed(CloudError.SignInRequired(PROVIDER, httpStatus = null))
                    }
                    val retry = performGet(url, refreshed.accessToken, extraHeaders)
                    val retryResponse = when (retry) {
                        is HttpAttempt.NetworkFailure ->
                            return GetOutcome.Failed(CloudError.TransientFailure(PROVIDER, httpStatus = null))
                        is HttpAttempt.Response -> retry.response
                    }
                    if (retryResponse.statusCode == HTTP_UNAUTHORIZED) {
                        // The freshly refreshed token was rejected too: the session is unusable
                        // and the user must sign in again (unless the payload says otherwise, e.g.
                        // an owner-disabled file, which [mapDriveError] checks first).
                        return GetOutcome.Failed(
                            mapDriveError(retryResponse, CloudAuthState.Expired(PROVIDER, canRefresh = false)),
                        )
                    }
                    retryResponse
                }
            }
        } else {
            firstResponse
        }
        // Once a refresh succeeded the session is authenticated again, so a 403 is access denied
        // rather than an expired session.
        val effectiveAuth = if (session.refreshed) CloudAuthState.TokenPresent(PROVIDER) else session.authState
        return if (response.statusCode in 200..299 || response.statusCode in acceptableStatusCodes) {
            GetOutcome.Success(response)
        } else {
            GetOutcome.Failed(mapDriveError(response, effectiveAuth))
        }
    }

    private suspend fun performGet(
        url: String,
        accessToken: String,
        extraHeaders: Map<String, String>,
    ): HttpAttempt {
        currentCoroutineContext().ensureActive()
        val headers = LinkedHashMap<String, String>()
        headers[HEADER_AUTHORIZATION] = "Bearer $accessToken"
        headers[HEADER_ACCEPT] = CONTENT_TYPE_JSON
        headers.putAll(extraHeaders)
        return try {
            HttpAttempt.Response(port.get(url, headers))
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            HttpAttempt.NetworkFailure
        }
    }

    // endregion

    // region URLs

    private fun metadataUrl(fileId: String, shareKey: String?): String {
        val builder = StringBuilder(config.apiBase)
            .append("/drive/v3/files/")
            .append(fileId)
            .append("?supportsAllDrives=true&fields=")
            .append(encode(METADATA_FIELDS))
        if (shareKey != null) builder.append("&resourceKey=").append(encode(shareKey))
        return builder.toString()
    }

    private fun listUrl(folderId: String, pageToken: String?): String {
        val query = "'" + folderId.filterNot { it == '\'' } + "' in parents and trashed = false"
        val builder = StringBuilder(config.apiBase)
            .append("/drive/v3/files")
            .append("?q=").append(encode(query))
            .append("&pageSize=").append(config.pageSize)
            .append("&fields=").append(encode(LIST_FIELDS))
            .append("&supportsAllDrives=true&includeItemsFromAllDrives=true")
        if (pageToken != null) builder.append("&pageToken=").append(encode(pageToken))
        return builder.toString()
    }

    private fun mediaUrl(fileId: String, shareKey: String?): String {
        val builder = StringBuilder(config.apiBase)
            .append("/drive/v3/files/")
            .append(fileId)
            .append("?alt=media")
        if (shareKey != null) builder.append("&resourceKey=").append(encode(shareKey))
        return builder.toString()
    }

    private fun exportUrl(fileId: String, mimeType: String): String =
        StringBuilder(config.apiBase)
            .append("/drive/v3/files/")
            .append(fileId)
            .append("/export?mimeType=")
            .append(encode(mimeType))
            .toString()

    // endregion
}

// region model and pure helpers

private val PROVIDER: CloudProvider = CloudProvider.GOOGLE_DRIVE

private const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
private const val GOOGLE_NATIVE_PREFIX = "application/vnd.google-apps."
private const val HEADER_AUTHORIZATION = "Authorization"
private const val HEADER_ACCEPT = "Accept"
private const val HEADER_RANGE = "Range"
private const val PROBE_RANGE = "bytes=0-0"
private const val CONTENT_TYPE_JSON = "application/json"
private const val HTTP_UNAUTHORIZED = 401
private const val STATUS_RANGE_NOT_SATISFIABLE = 416
private const val PROVIDER_CODE_TRASHED = "trashed"
private const val MAX_SEGMENT_LENGTH = 200
private const val DEFAULT_NAME_LENGTH_LIMIT = 255

private val DRIVE_ID_REGEX = Regex("^[A-Za-z0-9_-]{1,256}$")

private const val METADATA_FIELDS =
    "id,name,mimeType,size,modifiedTime,trashed,parents," +
        "capabilities(canDownload,canCopy,canListChildren),contentRestrictions(readOnly)"

private const val LIST_FIELDS =
    "nextPageToken,incompleteSearch,files(id,name,mimeType,size,modifiedTime,trashed,parents," +
        "capabilities(canDownload,canCopy,canListChildren),contentRestrictions(readOnly))"

private val CHILD_ORDER: Comparator<CloudNode> =
    compareBy({ it.name.lowercase() }, { it.name }, { it.id })

/** A Drive file/folder as decoded from metadata or a listing entry. */
private data class DriveFile(
    val id: String,
    val name: String,
    val mimeType: String?,
    val sizeBytes: Long?,
    val modifiedAtEpochMillis: Long?,
    val trashed: Boolean,
    val isFolder: Boolean,
    val canDownload: Boolean?,
    val readOnlyContentRestriction: Boolean,
) {
    val isGoogleNative: Boolean
        get() = !isFolder && mimeType != null && mimeType.startsWith(GOOGLE_NATIVE_PREFIX)

    val nativeExport: NativeExport?
        get() = if (isGoogleNative) nativeExportFor(mimeType) else null

    val category: CloudFileCategory
        get() = categorize(mimeType)

    /**
     * Per-item restriction derived from metadata only:
     * - a Google-native document that cannot be exported is [CloudRestrictionReason.RESTRICTED_FILE];
     * - a video whose `capabilities.canDownload` is false (or that carries a read-only content
     *   restriction when capabilities are absent) is [CloudRestrictionReason.LOCKED_VIDEO];
     * - any other file with `capabilities.canDownload == false` is `RESTRICTED_FILE`.
     */
    val restriction: CloudRestrictionReason?
        get() = when {
            isFolder -> null
            isGoogleNative -> if (nativeExport == null) CloudRestrictionReason.RESTRICTED_FILE else null
            canDownload == false ->
                if (category == CloudFileCategory.VIDEO) {
                    CloudRestrictionReason.LOCKED_VIDEO
                } else {
                    CloudRestrictionReason.RESTRICTED_FILE
                }
            canDownload == null && category == CloudFileCategory.VIDEO && readOnlyContentRestriction ->
                CloudRestrictionReason.LOCKED_VIDEO
            else -> null
        }
}

private data class FolderListing(val files: List<DriveFile>, val complete: Boolean)

private data class NativeExport(val mimeType: String, val extension: String)

private fun nativeExportFor(mimeType: String?): NativeExport? = when (mimeType) {
    "application/vnd.google-apps.document" ->
        NativeExport("application/vnd.openxmlformats-officedocument.wordprocessingml.document", ".docx")
    "application/vnd.google-apps.spreadsheet" ->
        NativeExport("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", ".xlsx")
    "application/vnd.google-apps.presentation" ->
        NativeExport("application/vnd.openxmlformats-officedocument.presentationml.presentation", ".pptx")
    "application/vnd.google-apps.drawing" -> NativeExport("image/png", ".png")
    else -> null
}

private fun exportFileName(nodeName: String, export: NativeExport): String {
    val base = nodeName.trim()
    val withExtension = if (base.lowercase().endsWith(export.extension)) base else (base + export.extension)
    return withExtension.take(DEFAULT_NAME_LENGTH_LIMIT)
}

/**
 * Swaps the file-name segment of a folder-relative path for the exported file name so a
 * Google-native document inside a folder keeps the export extension in its relative path.
 * The directory prefix is preserved untouched. Returns null when there is no relative path.
 */
private fun exportedRelativePath(relativePath: String?, exportFileName: String): String? {
    val path = relativePath?.trim().orEmpty()
    if (path.isEmpty()) return null
    val separator = path.lastIndexOf('/')
    return if (separator < 0) exportFileName else path.substring(0, separator + 1) + exportFileName
}

private fun categorize(mimeType: String?): CloudFileCategory {
    val mime = mimeType?.trim()?.lowercase() ?: return CloudFileCategory.OTHER
    return when {
        mime.startsWith("video/") -> CloudFileCategory.VIDEO
        mime.startsWith("audio/") -> CloudFileCategory.AUDIO
        mime.startsWith("image/") -> CloudFileCategory.IMAGE
        mime == "application/pdf" || mime.startsWith("text/") || mime.startsWith(GOOGLE_NATIVE_PREFIX) ->
            CloudFileCategory.DOCUMENT
        mime.contains("zip") || mime.contains("rar") || mime.contains("7z") ||
            mime.contains("tar") || mime.contains("gzip") || mime.contains("compressed") ->
            CloudFileCategory.ARCHIVE
        else -> CloudFileCategory.OTHER
    }
}

private fun errorForRestriction(restriction: CloudRestrictionReason): CloudError = when (restriction) {
    CloudRestrictionReason.LOCKED_VIDEO -> CloudError.LockedVideo(PROVIDER)
    CloudRestrictionReason.RESTRICTED_FILE -> CloudError.RestrictedFile(PROVIDER)
    CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS -> CloudError.OwnerDisabledDownloads(PROVIDER)
    CloudRestrictionReason.ACCESS_DENIED -> CloudError.AccessDenied(PROVIDER)
    CloudRestrictionReason.NOT_FOUND -> CloudError.NotFound(PROVIDER)
    CloudRestrictionReason.RATE_LIMITED -> CloudError.RateLimited(PROVIDER)
    CloudRestrictionReason.QUOTA_EXCEEDED -> CloudError.QuotaExceeded(PROVIDER)
    CloudRestrictionReason.ACCOUNT_BLOCKED -> CloudError.AccountBlocked(PROVIDER)
    CloudRestrictionReason.SIGN_IN_REQUIRED -> CloudError.SignInRequired(PROVIDER)
    CloudRestrictionReason.SESSION_EXPIRED -> CloudError.SessionExpired(PROVIDER)
    CloudRestrictionReason.TRANSIENT_FAILURE -> CloudError.TransientFailure(PROVIDER)
    CloudRestrictionReason.MALFORMED_RESPONSE -> CloudError.MalformedResponse(PROVIDER)
    else -> CloudError.Unknown(PROVIDER)
}

private fun parseInstantMillis(value: String): Long? {
    val text = value.trim()
    if (text.isEmpty()) return null
    return try {
        Instant.parse(text).toEpochMilli()
    } catch (_: Exception) {
        try {
            OffsetDateTime.parse(text).toInstant().toEpochMilli()
        } catch (_: Exception) {
            null
        }
    }
}

private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

private val RESERVED_WINDOWS_NAMES = setOf(
    "con", "prn", "aux", "nul",
    "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
    "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9",
)

/**
 * Makes a Drive item name usable as a single path segment: separators, control characters and
 * leading/trailing dots are neutralised, the result is bounded and never blank or `.`/`..`.
 */
private fun sanitizeSegment(raw: String, fallback: String): String {
    val trimmed = raw.trim()
    val builder = StringBuilder(trimmed.length)
    for (character in trimmed) {
        val safe = character != '/' && character != '\\' && character != '\u0000' && !character.isISOControl()
        builder.append(if (safe) character else '_')
    }
    var candidate = builder.toString().trim().trim('.').trim()
    if (candidate.length > MAX_SEGMENT_LENGTH) {
        candidate = candidate.substring(0, MAX_SEGMENT_LENGTH).trim().trim('.').trim()
    }
    val stem = candidate.substringBefore('.').lowercase()
    if (candidate.isEmpty() || candidate == "." || candidate == ".." || stem in RESERVED_WINDOWS_NAMES) {
        candidate = fallback
    }
    val safeFallback = candidate.filter { it != '/' && it != '\\' && !it.isISOControl() }.trim()
    return if (safeFallback.isEmpty()) "file" else safeFallback.take(MAX_SEGMENT_LENGTH)
}

/** Returns a segment that is unique (case-insensitively) within its folder, appending ` (2)`, ` (3)`, ... */
private fun uniqueSegment(desired: String, used: MutableSet<String>): String {
    var candidate = desired
    var index = 2
    while (!used.add(candidate.lowercase())) {
        candidate = numberedSegment(desired, index)
        index++
    }
    return candidate
}

private fun numberedSegment(name: String, index: Int): String {
    val dot = name.lastIndexOf('.')
    val (base, extension) = if (dot > 0) name.substring(0, dot) to name.substring(dot) else name to ""
    val suffix = " ($index)$extension"
    val room = (DEFAULT_NAME_LENGTH_LIMIT - suffix.length).coerceAtLeast(1)
    return base.take(room) + suffix
}

// endregion

// region error mapping

private fun mapDriveError(response: GoogleDriveHttpResponse, auth: CloudAuthState): CloudError =
    mapGoogleDriveError(response.statusCode, response.body, response.headers, auth)

/**
 * Maps a Drive error response to a typed W12-01 [CloudError].
 *
 * A Drive owner-disabled payload is checked first, before any status or auth handling, so it can
 * never become [CloudError.SignInRequired] or [CloudError.SessionExpired] no matter which auth
 * snapshot or HTTP status (401/403) accompanied it. Everything else is delegated to
 * [CloudErrorMapping].
 */
private fun mapGoogleDriveError(
    statusCode: Int,
    body: String,
    headers: Map<String, String>,
    auth: CloudAuthState?,
): CloudError {
    val ownerDisabled = DriveOwnerDisabled.detect(body)
    if (ownerDisabled != null) {
        return CloudError.OwnerDisabledDownloads(PROVIDER, statusCode, ownerDisabled.providerCode)
    }
    return CloudErrorMapping.map(
        provider = PROVIDER,
        statusCode = statusCode,
        body = body,
        headers = headers,
        authState = auth,
    )
}

/**
 * Recognises Drive's owner-disabled payload. The W12-09 fixture uses the synthetic reason
 * `ownerNotActive` with the message "The owner of this file has been disabled."; real Drive
 * deployments report the same condition with wording like "owner of this file has been disabled"
 * or `fileOwnerDisabled` (which [CloudErrorMapping] already handles). All comparisons are on
 * normalized tokens, never on the raw body.
 */
private object DriveOwnerDisabled {
    private const val MAX_SCAN_CHARS = 65_536
    private val KEYS = listOf(
        "ownernotactive",
        "ownernotavailable",
        "ownerhasbeendisabled",
        "ownerofthisfilehasbeendisabled",
        "owneraccountdisabled",
        "ownerisdisabled",
        "downloadsdisabledbyowner",
        "fileownerdisabled",
    )

    data class Detection(val providerCode: String?)

    fun detect(body: String): Detection? {
        if (body.isBlank()) return null
        val payload = CloudErrorMapping.parsePayload(body)
        // A machine-readable reason/error-code field is a safe short provider token.
        for (token in payload.errorCodes) {
            if (matches(token)) return Detection(sanitizeCode(token))
        }
        // Human text can only say *that* the owner disabled downloads; it is never copied into
        // providerCode (an error must not carry prose or a body dump).
        for (token in payload.messages) {
            if (matches(token)) return Detection(null)
        }
        if (matches(body.take(MAX_SCAN_CHARS))) return Detection(null)
        return null
    }

    private fun matches(value: String): Boolean {
        val normalized = normalize(value)
        return normalized.isNotEmpty() && KEYS.any { normalized.contains(it) }
    }

    private fun normalize(value: String): String {
        val lower = value.lowercase()
        val builder = StringBuilder(lower.length)
        for (character in lower) {
            if (character in 'a'..'z' || character in '0'..'9') builder.append(character)
        }
        return builder.toString()
    }

    private fun sanitizeCode(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val bounded = raw.trim().take(64)
        val cleaned = buildString {
            for (character in bounded) {
                val allowed = character in 'a'..'z' || character in 'A'..'Z' ||
                    character in '0'..'9' || character == '_' || character == '-' ||
                    character == ':' || character == '.' || character == '/'
                if (allowed) append(character)
            }
        }
        return cleaned.trim('/', '.', ':').ifEmpty { null }
    }
}

// endregion
