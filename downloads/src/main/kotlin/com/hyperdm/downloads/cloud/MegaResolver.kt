package com.hyperdm.downloads.cloud

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/**
 * MEGA public-link resolver (catalog 2.11.5 "Expand MEGA file/folder links, including nested
 * folders"; 2.11.8 "Show folder size totals"; decision H4 mock-only).
 *
 * ## Wire contract (synthetic, decision H4)
 * The resolver speaks only to [MegaHttpPort] (production [MegaHttpClientPort] over `:core`
 * `HttpClient`; tests the synthetic router from `CloudMockFixtures.Mega`). Requests are POSTs to
 * `{apiBase}/cs` with a JSON action body built by [MegaWire]:
 * - public file link: `{"a":"g","g":1,"n":<handle>}` -> `{"g": <direct url>, "s": <bytes>}`;
 * - public folder link and folder expansion: `{"a":"f","c":<handle>,"r":1}` -> `{"f":[nodes...]}`
 *   where every node carries `h` (handle), `p` (parent handle, `""` for the root), `t` (0/3 file,
 *   1/2 folder), `a.n` (name), `a.s` (file size) and `ts` (epoch seconds);
 * - sign-in: `{"a":"us","user":...,"password":...}` -> `{"sessid":...}`; the session is handed to
 *   [MegaSessionSaver] (production: the W12-02 encrypted `CloudTokenStore`) and never returned.
 *
 * MEGA reports API failures inside HTTP 200 bodies as `[{"e": -N}]`; both non-2xx responses and
 * `e` envelopes are mapped exclusively through [CloudErrorMapping] with the caller's auth snapshot,
 * so MEGA numeric codes keep the W12-01 typing (`-15`/ESID session, `-16` EBLOCKED account,
 * `-17` quota, `-4` rate limit, ...). Provider bodies are never copied into errors or messages.
 *
 * ## Auth
 * Public MEGA links resolve anonymously when the caller is signed out. When the caller holds a
 * stored token ([CloudAuthState.TokenPresent]) the encrypted-session seam [MegaSessionTokenSource]
 * supplies the session id, which travels only in the `?sid=` query parameter; a rejected session
 * becomes [CloudError.SessionExpired] (refreshable) or [CloudError.SignInRequired] according to the
 * auth state and the W12-01 mapping. `Expired`, an expired stored token, or a `Blocked` account
 * fail before any HTTP call.
 *
 * ## Folder expansion and size totals (2.11.5, 2.11.8)
 * A shared folder link returns a [CloudDownloadPlan.FolderExpansion] whose folder tree is built
 * from the `f` listing: nested folders are attached under their parent handle, listing cycles and
 * duplicate handles are skipped, and [MegaResolverConfig.maxFolderNodes] / [maxFolderDepth] bound
 * the tree. A capped listing is honest: the folder (and its ancestors) report
 * `childrenLoaded = false` and `sizeBytes = null` instead of a partial total.
 * Each folder's `sizeBytes` is the computed aggregate of its listed children when the listing is
 * complete and every child size is known (an empty loaded folder totals `0`), so
 * [CloudNode.totalSizeBytes] reports the folder total for dialogs and selection summaries; the
 * aggregate is `null` when any descendant size is unknown or the listing is incomplete.
 * Every downloadable file in the tree gets its direct URL from `g`; a file whose `g` call fails
 * with an item-level restriction (restricted file, owner-disabled downloads, access denied,
 * invalid key, locked video, not found, expired link) is not silently dropped: the tree carries a
 * restricted copy of that node and the plan lists it in
 * [CloudDownloadPlan.FolderExpansion.skipped] with the honest reason (never a sign-in prompt).
 * Session/transport failures fail the whole expansion so it can be retried.
 *
 * ## Privacy
 * Never logs. Session ids, passwords, download URLs (`g`), download tokens (`at`), share keys and
 * response bodies never appear in nodes, plans, errors, thrown messages or `toString` output; a
 * file node reached through a public file link is named after its handle because the synthetic
 * wire contract does not expose a plaintext name.
 *
 * Live MEGA behaviour is unverified (decision H4); every flow is exercised only against the
 * synthetic fixtures in `CloudMockFixtures.Mega`.
 */
class MegaResolver(
    private val http: MegaHttpPort,
    private val tokens: CloudTokenProvider? = null,
    private val sessionTokens: MegaSessionTokenSource? = null,
    private val sessionSaver: MegaSessionSaver? = null,
    private val config: MegaResolverConfig = MegaResolverConfig(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) : CloudProviderResolver {

    override val provider: CloudProvider = CloudProvider.MEGA

    /** Stored auth snapshot when a [CloudTokenProvider] was supplied; otherwise signed out. */
    override suspend fun authState(): CloudAuthState =
        tokens?.authState(CloudProvider.MEGA) ?: CloudAuthState.SignedOut(CloudProvider.MEGA)

    override fun supports(link: CloudLink): Boolean = link.provider == CloudProvider.MEGA

    // region CloudProviderResolver

    override suspend fun resolve(link: CloudLink, auth: CloudAuthState): CloudResult<CloudDownloadPlan> {
        if (link.provider != CloudProvider.MEGA) {
            return CloudResult.Failure(CloudError.UnsupportedLink(provider))
        }
        val kind = MegaLinkRules.kindOf(link.form)
            ?: return CloudResult.Failure(CloudError.UnsupportedLink(provider))
        linkValidationError(link, kind)?.let { return CloudResult.Failure(it) }
        preflightError(auth)?.let { return CloudResult.Failure(it) }
        val session = when (val opened = openSession(auth)) {
            is CloudResult.Failure -> return opened
            is CloudResult.Success -> opened.value
        }
        return when (kind) {
            MegaLinkKind.FILE -> filePlan(link, session)
            MegaLinkKind.FOLDER -> folderPlan(link, session)
        }
    }

    override suspend fun expandFolder(folder: CloudNode, auth: CloudAuthState): CloudResult<CloudNode> {
        if (folder.provider != CloudProvider.MEGA) {
            return CloudResult.Failure(CloudError.UnsupportedLink(provider))
        }
        if (folder.kind != CloudResourceKind.FOLDER) {
            return CloudResult.Failure(CloudError.Unknown(provider = provider))
        }
        if (!MegaLinkRules.isValidHandle(folder.id)) {
            return CloudResult.Failure(CloudError.NotFound(provider = provider, providerCode = "handle"))
        }
        preflightError(auth)?.let { return CloudResult.Failure(it) }
        val session = when (val opened = openSession(auth)) {
            is CloudResult.Failure -> return opened
            is CloudResult.Success -> opened.value
        }
        val fresh = folder.copy(children = emptyList(), childrenLoaded = false, sizeBytes = null)
        return listFolder(
            session = session,
            rootHandle = folder.id,
            rootFallbackName = folder.name,
            rootProvenance = fresh.provenance,
            rootModifiedAtEpochMillis = fresh.modifiedAtEpochMillis,
        )
    }

    // endregion

    // region sign-in (session save)

    /**
     * Signs in with the synthetic `us` flow and persists the resulting MEGA session through
     * [MegaSessionSaver] (production: W12-02 encrypted `CloudTokenStore`).
     *
     * The returned [MegaSessionSummary] carries no session id, token or password. The session id
     * only ever reaches the saver; a missing saver or a storage failure is reported as an honest
     * [CloudError.Unknown] (`session_store_unavailable` / `session_store_failed`), never as a
     * sign-in prompt. An [MegaHttpResponse] is never returned to the caller.
     */
    suspend fun signIn(email: String, password: String): CloudResult<MegaSessionSummary> {
        val label = email.trim()
        if (label.isEmpty() || password.isEmpty()) {
            return CloudResult.Failure(
                CloudError.SignInRequired(provider = provider, httpStatus = null, providerCode = "missing_credentials"),
            )
        }
        val session = ApiSession(CloudAuthState.SignedOut(provider), sessionId = null)
        val first = when (val result = session.call(MegaWire.loginBody(label, password))) {
            is CloudResult.Failure -> return result
            is CloudResult.Success -> result.value
        }
        val sessionId = first.stringOrNull("sessid")?.takeIf { it.isNotBlank() }
            ?: return CloudResult.Failure(CloudError.MalformedResponse(provider = provider))
        val userHandle = first.stringOrNull("u")?.takeIf { it.isNotBlank() }
        val obtainedAt = clock().coerceAtLeast(0L)
        val expiresAt = try {
            Math.addExact(obtainedAt, config.sessionLifetimeMillis)
        } catch (_: ArithmeticException) {
            return CloudResult.Failure(CloudError.Unknown(provider = provider, providerCode = "session_lifetime_overflow"))
        }
        val record = MegaSessionRecord(
            sessionId = sessionId,
            obtainedAtEpochMillis = obtainedAt,
            expiresAtEpochMillis = expiresAt,
            accountLabel = label,
            userHandle = userHandle,
        )
        val saver = sessionSaver
            ?: return CloudResult.Failure(CloudError.Unknown(provider = provider, providerCode = "session_store_unavailable"))
        try {
            saver.save(record)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return CloudResult.Failure(CloudError.Unknown(provider = provider, providerCode = "session_store_failed"))
        }
        return CloudResult.Success(
            MegaSessionSummary(
                accountLabel = label,
                userHandle = userHandle,
                obtainedAtEpochMillis = obtainedAt,
                expiresAtEpochMillis = expiresAt,
            ),
        )
    }

    // endregion

    // region plans

    private suspend fun filePlan(link: CloudLink, session: ApiSession): CloudResult<CloudDownloadPlan> {
        val handle = link.resourceId
        val download = when (val result = fetchDownloadLink(session, handle)) {
            is CloudResult.Failure -> return result
            is CloudResult.Success -> result.value
        }
        // The synthetic `g` response carries no plaintext file name, so the node is named after
        // its (safe) handle rather than inventing a display name.
        val node = CloudNode(
            provider = provider,
            id = handle,
            name = handle,
            kind = CloudResourceKind.FILE,
            sizeBytes = download.sizeBytes,
            mimeType = null,
            fileCategory = CloudFileCategory.OTHER,
            restriction = null,
            provenance = CloudProvenance(source = CloudNodeSource.SHARED_LINK),
            modifiedAtEpochMillis = null,
        )
        val target = CloudTransferTarget(
            provider = provider,
            nodeId = node.id,
            fileName = node.name,
            url = download.url,
            sizeBytes = download.sizeBytes,
            mimeType = null,
            relativePath = null,
            requiresBearerAuth = false,
            shareKey = link.shareKey,
        )
        return CloudResult.Success(CloudDownloadPlan.DirectDownload(link = link, node = node, target = target))
    }

    private suspend fun folderPlan(link: CloudLink, session: ApiSession): CloudResult<CloudDownloadPlan> {
        val tree = when (
            val listed = listFolder(
                session = session,
                rootHandle = link.resourceId,
                rootFallbackName = link.resourceId,
                rootProvenance = CloudProvenance(source = CloudNodeSource.SHARED_LINK),
                rootModifiedAtEpochMillis = null,
            )
        ) {
            is CloudResult.Failure -> return CloudResult.Failure(listed.error)
            is CloudResult.Success -> listed.value
        }

        val restrictedById = LinkedHashMap<String, CloudRestrictionReason>()
        val downloadable = ArrayList<Pair<CloudNode, MegaDownloadLink>>()
        for (file in tree.flatten().filter { it.isFile }) {
            when (val result = fetchDownloadLink(session, file.id)) {
                is CloudResult.Failure -> {
                    if (isItemRestriction(result.error)) {
                        restrictedById[file.id] = result.error.restriction
                    } else {
                        return CloudResult.Failure(result.error)
                    }
                }
                is CloudResult.Success -> downloadable.add(file to result.value)
            }
        }

        val finalTree = if (restrictedById.isEmpty()) tree else markRestricted(tree, restrictedById)
        val skipped = finalTree.flatten()
            .mapNotNull { node ->
                val reason = node.restriction
                if (node.isFile && reason != null) CloudSkippedItem(node = node, reason = reason) else null
            }
            .sortedBy { it.node.id }

        val usedPaths = HashSet<String>()
        val targets = downloadable
            .map { (file, download) ->
                val basePath = file.provenance.relativePath ?: megaSafeSegment(file.name)
                val relativePath = uniqueRelativePath(basePath, usedPaths)
                file.id to CloudTransferTarget(
                    provider = provider,
                    nodeId = file.id,
                    fileName = megaSafeSegment(file.name),
                    url = download.url,
                    sizeBytes = file.sizeBytes ?: download.sizeBytes,
                    mimeType = file.mimeType,
                    relativePath = relativePath,
                    requiresBearerAuth = false,
                    shareKey = link.shareKey,
                )
            }
            .sortedWith(compareBy({ it.second.relativePath ?: "" }, { it.first }))
            .map { it.second }

        return CloudResult.Success(
            CloudDownloadPlan.FolderExpansion(
                link = link,
                folder = finalTree,
                targets = targets,
                skipped = skipped,
            ),
        )
    }

    private fun isItemRestriction(error: CloudError): Boolean = when (error) {
        is CloudError.RestrictedFile,
        is CloudError.OwnerDisabledDownloads,
        is CloudError.AccessDenied,
        is CloudError.InvalidShareKey,
        is CloudError.LockedVideo,
        is CloudError.NotFound,
        is CloudError.LinkExpired,
        -> true
        else -> false
    }

    private fun markRestricted(node: CloudNode, restricted: Map<String, CloudRestrictionReason>): CloudNode {
        if (node.isFile) {
            val reason = restricted[node.id] ?: return node
            return node.copy(restriction = reason)
        }
        val children = if (node.children.isEmpty()) node.children else node.children.map { markRestricted(it, restricted) }
        return node.copy(children = children)
    }

    // endregion

    // region listing

    private suspend fun fetchDownloadLink(session: ApiSession, handle: String): CloudResult<MegaDownloadLink> {
        val first = when (val result = session.call(MegaWire.downloadLinkBody(handle))) {
            is CloudResult.Failure -> return result
            is CloudResult.Success -> result.value
        }
        val url = first.stringOrNull("g")?.takeIf { it.isNotBlank() }
            ?: return CloudResult.Failure(CloudError.MalformedResponse(provider = provider))
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            return CloudResult.Failure(CloudError.MalformedResponse(provider = provider))
        }
        val sizeBytes = if (first.has("s")) {
            val parsed = first.longOrNull("s")
                ?: return CloudResult.Failure(CloudError.MalformedResponse(provider = provider))
            if (parsed < 0L) return CloudResult.Failure(CloudError.MalformedResponse(provider = provider))
            parsed
        } else {
            null
        }
        // The download token (`at`) is deliberately ignored: it is never stored, logged or echoed.
        return CloudResult.Success(MegaDownloadLink(url = url, sizeBytes = sizeBytes))
    }

    private suspend fun listFolder(
        session: ApiSession,
        rootHandle: String,
        rootFallbackName: String,
        rootProvenance: CloudProvenance,
        rootModifiedAtEpochMillis: Long?,
    ): CloudResult<CloudNode> {
        val first = when (val result = session.call(MegaWire.fetchNodesBody(rootHandle))) {
            is CloudResult.Failure -> return result
            is CloudResult.Success -> result.value
        }
        val nodes = when (val parsed = parseListing(first)) {
            is CloudResult.Failure -> return parsed
            is CloudResult.Success -> parsed.value
        }
        return buildFolderTree(
            nodes = nodes,
            rootHandle = rootHandle,
            rootFallbackName = rootFallbackName,
            rootProvenance = rootProvenance,
            rootModifiedAtEpochMillis = rootModifiedAtEpochMillis,
        )
    }

    private fun parseListing(first: MegaJsonValue.Obj): CloudResult<List<MegaRawNode>> {
        val array = first.arrayOrNull("f")
            ?: return CloudResult.Failure(CloudError.MalformedResponse(provider = provider))
        val nodes = ArrayList<MegaRawNode>(array.items.size)
        for (item in array.items) {
            val obj = item as? MegaJsonValue.Obj
                ?: return CloudResult.Failure(CloudError.MalformedResponse(provider = provider))
            when (val parsed = parseRawNode(obj)) {
                is NodeParseResult.Node -> nodes.add(parsed.raw)
                NodeParseResult.Skip -> Unit
                NodeParseResult.Invalid -> return CloudResult.Failure(CloudError.MalformedResponse(provider = provider))
            }
        }
        return CloudResult.Success(nodes)
    }

    private fun parseRawNode(obj: MegaJsonValue.Obj): NodeParseResult {
        val handle = obj.stringOrNull("h")?.takeIf { it.isNotBlank() }
            ?: return NodeParseResult.Invalid
        if (!MegaLinkRules.isValidHandle(handle)) return NodeParseResult.Invalid
        val type = obj.longOrNull("t") ?: return NodeParseResult.Invalid
        val kind = when (type) {
            0L, 3L -> CloudResourceKind.FILE
            1L, 2L -> CloudResourceKind.FOLDER
            else -> return NodeParseResult.Skip
        }
        val parent = obj.stringOrNull("p")?.takeIf { it.isNotEmpty() }
        if (parent != null && !MegaLinkRules.isValidHandle(parent)) return NodeParseResult.Invalid
        val attributes = obj.objOrNull("a")
        val rawName = attributes?.stringOrNull("n")?.trim()?.takeIf { it.isNotEmpty() } ?: handle
        val sizeBytes = if (kind == CloudResourceKind.FILE && attributes != null && attributes.has("s")) {
            val parsed = attributes.longOrNull("s") ?: return NodeParseResult.Invalid
            if (parsed < 0L) return NodeParseResult.Invalid
            parsed
        } else {
            null
        }
        val modifiedAtEpochMillis = obj.longOrNull("ts")
            ?.takeIf { it >= 0L && it <= Long.MAX_VALUE / 1000L }
            ?.times(1000L)
        return NodeParseResult.Node(
            MegaRawNode(
                handle = handle,
                parent = parent,
                kind = kind,
                name = megaSafeSegment(rawName),
                sizeBytes = sizeBytes,
                modifiedAtEpochMillis = modifiedAtEpochMillis,
            ),
        )
    }

    private fun buildFolderTree(
        nodes: List<MegaRawNode>,
        rootHandle: String,
        rootFallbackName: String,
        rootProvenance: CloudProvenance,
        rootModifiedAtEpochMillis: Long?,
    ): CloudResult<CloudNode> {
        var rootDescriptor: MegaRawNode? = null
        val childrenByParent = LinkedHashMap<String, MutableList<MegaRawNode>>()
        for (node in nodes) {
            if (node.handle == rootHandle) {
                if (rootDescriptor == null) rootDescriptor = node
                // The requested root is represented once by the root node, never as its own child.
                continue
            }
            val parent = node.parent ?: continue
            childrenByParent.getOrPut(parent) { ArrayList() }.add(node)
        }
        if (rootDescriptor?.kind == CloudResourceKind.FILE) {
            return CloudResult.Failure(CloudError.NotFound(provider = provider, providerCode = "not_a_folder"))
        }
        if (rootDescriptor == null && childrenByParent[rootHandle].isNullOrEmpty()) {
            return CloudResult.Failure(CloudError.NotFound(provider = provider, providerCode = "handle"))
        }
        val visited = HashSet<String>()
        visited.add(rootHandle)
        val budget = NodeBudget(config.maxFolderNodes)
        val root = buildFolderNode(
            id = rootHandle,
            name = rootDescriptor?.name ?: megaSafeSegment(rootFallbackName),
            modifiedAtEpochMillis = rootDescriptor?.modifiedAtEpochMillis ?: rootModifiedAtEpochMillis,
            provenance = rootProvenance,
            depth = 0,
            childrenByParent = childrenByParent,
            visited = visited,
            budget = budget,
        )
        return CloudResult.Success(root)
    }

    private fun buildFolderNode(
        id: String,
        name: String,
        modifiedAtEpochMillis: Long?,
        provenance: CloudProvenance,
        depth: Int,
        childrenByParent: Map<String, List<MegaRawNode>>,
        visited: MutableSet<String>,
        budget: NodeBudget,
    ): CloudNode {
        budget.remaining -= 1
        if (depth >= config.maxFolderDepth) {
            // Nesting cap reached: the folder is listed as a node whose children were not fetched.
            return CloudNode(
                provider = provider,
                id = id,
                name = name,
                kind = CloudResourceKind.FOLDER,
                sizeBytes = null,
                children = emptyList(),
                childrenLoaded = false,
                provenance = provenance,
                modifiedAtEpochMillis = modifiedAtEpochMillis,
            )
        }
        val rawChildren = childrenByParent[id].orEmpty()
        val children = ArrayList<CloudNode>(rawChildren.size)
        var complete = true
        for (raw in rawChildren) {
            if (budget.remaining <= 0) {
                complete = false
                break
            }
            if (!visited.add(raw.handle)) {
                // A cycle or duplicate handle: the listing cannot be trusted as complete.
                complete = false
                continue
            }
            val childProvenance = CloudProvenance(
                source = CloudNodeSource.FOLDER_LISTING,
                parentId = id,
                relativePath = relativePathFor(provenance.relativePath, raw.name),
            )
            val child = buildChildNode(raw, childProvenance, depth + 1, childrenByParent, visited, budget)
            children.add(child)
            if (child.kind == CloudResourceKind.FOLDER && !child.childrenLoaded) complete = false
        }
        val aggregate = if (complete) sumKnownSizes(children) else null
        return CloudNode(
            provider = provider,
            id = id,
            name = name,
            kind = CloudResourceKind.FOLDER,
            sizeBytes = aggregate,
            children = children,
            childrenLoaded = complete,
            provenance = provenance,
            modifiedAtEpochMillis = modifiedAtEpochMillis,
        )
    }

    private fun buildChildNode(
        raw: MegaRawNode,
        provenance: CloudProvenance,
        depth: Int,
        childrenByParent: Map<String, List<MegaRawNode>>,
        visited: MutableSet<String>,
        budget: NodeBudget,
    ): CloudNode = when (raw.kind) {
        CloudResourceKind.FILE -> {
            budget.remaining -= 1
            CloudNode(
                provider = provider,
                id = raw.handle,
                name = raw.name,
                kind = CloudResourceKind.FILE,
                sizeBytes = raw.sizeBytes,
                mimeType = megaMimeTypeFor(raw.name),
                fileCategory = megaFileCategoryFor(raw.name),
                provenance = provenance,
                modifiedAtEpochMillis = raw.modifiedAtEpochMillis,
            )
        }
        CloudResourceKind.FOLDER -> buildFolderNode(
            id = raw.handle,
            name = raw.name,
            modifiedAtEpochMillis = raw.modifiedAtEpochMillis,
            provenance = provenance,
            depth = depth,
            childrenByParent = childrenByParent,
            visited = visited,
            budget = budget,
        )
    }

    /** Sum of known child sizes; `null` when any child size is unknown (2.11.8 honest total). */
    private fun sumKnownSizes(children: List<CloudNode>): Long? {
        var total = 0L
        for (child in children) {
            val size = child.sizeBytes ?: return null
            total = try {
                Math.addExact(total, size)
            } catch (_: ArithmeticException) {
                return null
            }
        }
        return total
    }

    // endregion

    // region auth + transport

    /** Pre-flight auth verdict that needs no HTTP call. Signed-out callers resolve public links anonymously. */
    private fun preflightError(auth: CloudAuthState): CloudError? = when (auth) {
        is CloudAuthState.Blocked -> CloudError.AccountBlocked(provider = provider)
        is CloudAuthState.SignedOut -> null
        is CloudAuthState.Expired -> if (auth.canRefresh) {
            CloudError.SessionExpired(provider = provider, httpStatus = null, refreshAvailable = true)
        } else {
            CloudError.SignInRequired(provider = provider, httpStatus = null)
        }
        is CloudAuthState.TokenPresent -> if (auth.expiresAtEpochMillis != null && auth.isExpiredAt(clock())) {
            CloudError.SessionExpired(provider = provider, httpStatus = null, refreshAvailable = true)
        } else {
            null
        }
    }

    private fun linkValidationError(link: CloudLink, kind: MegaLinkKind): CloudError? {
        if (!MegaLinkRules.isValidHandle(link.resourceId)) return CloudError.UnsupportedLink(provider)
        val expected = when (kind) {
            MegaLinkKind.FILE -> CloudResourceKind.FILE
            MegaLinkKind.FOLDER -> CloudResourceKind.FOLDER
        }
        if (link.resourceKind != null && link.resourceKind != expected && link.resourceKind != CloudResourceKind.FOLDER) {
            return CloudError.UnsupportedLink(provider)
        }
        if (link.shareKey != null && !MegaLinkRules.isValidShareKey(link.shareKey)) {
            return CloudError.InvalidShareKey(provider)
        }
        return null
    }

    /**
     * Resolves the caller's session for a request: anonymous (`null`) when signed out, otherwise
     * the stored session id from [MegaSessionTokenSource]. The id is secret: it is only placed in
     * the request URL by [ApiSession] and is never returned, logged or embedded in an error.
     */
    private suspend fun openSession(auth: CloudAuthState): CloudResult<ApiSession> {
        if (auth !is CloudAuthState.TokenPresent) {
            return CloudResult.Success(ApiSession(auth, sessionId = null))
        }
        val source = sessionTokens
            ?: return CloudResult.Failure(
                CloudError.SignInRequired(provider = provider, httpStatus = null, providerCode = "session_source_missing"),
            )
        return when (val result = source.sessionToken()) {
            is MegaSessionTokenResult.Unavailable -> CloudResult.Failure(result.error)
            is MegaSessionTokenResult.Available -> {
                val sessionId = result.sessionId
                if (sessionId.isBlank()) {
                    CloudResult.Failure(
                        CloudError.SignInRequired(provider = provider, httpStatus = null, providerCode = "session_token_blank"),
                    )
                } else if (result.expiresAtEpochMillis != null && clock() >= result.expiresAtEpochMillis) {
                    CloudResult.Failure(
                        CloudError.SessionExpired(provider = provider, httpStatus = null, refreshAvailable = true),
                    )
                } else {
                    CloudResult.Success(ApiSession(auth, sessionId = sessionId))
                }
            }
        }
    }

    /** One resolver conversation against the MEGA JSON API. Never logs URLs, headers or bodies. */
    private inner class ApiSession(
        private val auth: CloudAuthState,
        private val sessionId: String?,
    ) {
        suspend fun call(body: String): CloudResult<MegaJsonValue.Obj> {
            coroutineContext.ensureActive()
            val url = buildString {
                append(config.apiBase)
                append(MegaWire.API_PATH)
                if (sessionId != null) {
                    append("?sid=")
                    append(encodeQueryComponent(sessionId))
                }
            }
            val headers = mapOf(
                "Content-Type" to "application/json; charset=utf-8",
                "Accept" to "application/json",
            )
            val response = try {
                http.post(url, headers, body)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                return CloudResult.Failure(CloudError.TransientFailure(provider = provider, httpStatus = null))
            }
            coroutineContext.ensureActive()
            if (response.status !in 200..299) {
                return CloudResult.Failure(mapProviderError(response))
            }
            val envelope = MegaWire.parseEnvelope(response.body)
            if (envelope.isError) {
                return CloudResult.Failure(mapProviderError(response))
            }
            val first = envelope.first
                ?: return CloudResult.Failure(
                    CloudError.MalformedResponse(provider = provider, httpStatus = response.status),
                )
            return CloudResult.Success(first)
        }

        private fun mapProviderError(response: MegaHttpResponse): CloudError = CloudErrorMapping.map(
            CloudErrorInput(
                provider = provider,
                statusCode = response.status,
                body = response.body,
                headers = response.headers,
                authState = auth,
            ),
        )
    }

    // endregion

    override fun toString(): String = "MegaResolver(provider=$provider)"

    // region internal models + helpers

    private data class MegaDownloadLink(
        val url: String,
        val sizeBytes: Long?,
    ) {
        override fun toString(): String = "MegaDownloadLink(url=<redacted>, sizeBytes=$sizeBytes)"
    }

    private data class MegaRawNode(
        val handle: String,
        val parent: String?,
        val kind: CloudResourceKind,
        val name: String,
        val sizeBytes: Long?,
        val modifiedAtEpochMillis: Long?,
    )

    private class NodeBudget(var remaining: Int)

    private sealed interface NodeParseResult {
        data class Node(val raw: MegaRawNode) : NodeParseResult
        data object Skip : NodeParseResult
        data object Invalid : NodeParseResult
    }

    private companion object {
        private const val MAX_SEGMENT_LENGTH = 255
        private const val UNRESERVED = "-._~"
        private val HEX = "0123456789ABCDEF".toCharArray()

        /** A provider name reduced to a path-safe segment (no separators, control chars, dot names). */
        fun megaSafeSegment(name: String): String {
            val cleaned = buildString(name.length) {
                for (character in name) {
                    if (character == '/' || character == '\\' || character == '\u0000' || character.isISOControl()) {
                        append('_')
                    } else {
                        append(character)
                    }
                }
            }.trim()
            val bounded = if (cleaned.length > MAX_SEGMENT_LENGTH) cleaned.substring(0, MAX_SEGMENT_LENGTH) else cleaned
            return if (bounded.isEmpty() || bounded == "." || bounded == "..") "_" else bounded
        }

        fun relativePathFor(parentPath: String?, name: String): String {
            val segment = megaSafeSegment(name)
            return CloudPathSafety.joinRelativePath(parentPath, segment) ?: segment
        }

        fun uniqueRelativePath(base: String, used: MutableSet<String>): String {
            if (used.add(base)) return base
            var index = 2
            while (true) {
                val candidate = "$base ($index)"
                if (used.add(candidate)) return candidate
                index += 1
            }
        }

        fun encodeQueryComponent(value: String): String {
            val out = StringBuilder(value.length)
            for (byte in value.toByteArray(Charsets.UTF_8)) {
                val code = byte.toInt() and 0xFF
                val character = code.toChar()
                if (code < 0x80 && (character.isLetterOrDigit() || UNRESERVED.indexOf(character) >= 0)) {
                    out.append(character)
                } else {
                    out.append('%').append(HEX[code shr 4]).append(HEX[code and 0x0F])
                }
            }
            return out.toString()
        }

        fun extensionOf(name: String): String {
            val dot = name.lastIndexOf('.')
            if (dot <= 0 || dot == name.length - 1) return ""
            return name.substring(dot + 1).lowercase()
        }

        fun megaFileCategoryFor(name: String): CloudFileCategory = when (extensionOf(name)) {
            "mp4", "m4v", "mov", "mkv", "webm", "avi", "3gp", "flv", "wmv", "mpg", "mpeg", "ts" -> CloudFileCategory.VIDEO
            "mp3", "m4a", "aac", "wav", "flac", "ogg", "opus", "wma" -> CloudFileCategory.AUDIO
            "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "svg" -> CloudFileCategory.IMAGE
            "pdf", "txt", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "md", "rtf", "csv", "json", "xml" -> CloudFileCategory.DOCUMENT
            "zip", "rar", "7z", "tar", "gz", "bz2", "xz" -> CloudFileCategory.ARCHIVE
            else -> CloudFileCategory.OTHER
        }

        fun megaMimeTypeFor(name: String): String? = when (extensionOf(name)) {
            "mp4", "m4v" -> "video/mp4"
            "mov" -> "video/quicktime"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "wav" -> "audio/wav"
            "flac" -> "audio/flac"
            "ogg", "opus" -> "audio/ogg"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "pdf" -> "application/pdf"
            "txt" -> "text/plain"
            "zip" -> "application/zip"
            else -> null
        }
    }

    // endregion
}

/** The MEGA resource kind a classified link form points at. */
private enum class MegaLinkKind { FILE, FOLDER }

/**
 * MEGA link rules used by [MegaResolver]: which [CloudLinkForm]s are accepted, what handle/key
 * shapes are valid, and how a [CloudLink] maps to a file or folder flow.
 */
private object MegaLinkRules {
    private val HANDLE = Regex("^[A-Za-z0-9_-]{6,}$")
    private val SHARE_KEY = Regex("^[A-Za-z0-9_-]{6,}$")

    fun validHandlePattern(): Regex = HANDLE

    fun isValidHandle(value: String): Boolean = HANDLE.matches(value)

    fun isValidShareKey(value: String): Boolean = SHARE_KEY.matches(value)

    fun kindOf(form: CloudLinkForm): MegaLinkKind? = when (form) {
        CloudLinkForm.MEGA_FILE,
        CloudLinkForm.MEGA_EMBED,
        CloudLinkForm.MEGA_LEGACY_FILE,
        -> MegaLinkKind.FILE
        CloudLinkForm.MEGA_FOLDER,
        CloudLinkForm.MEGA_LEGACY_FOLDER,
        -> MegaLinkKind.FOLDER
        else -> null
    }
}
