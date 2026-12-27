package com.hyperdm.app.features.linkgrabber

import com.hyperdm.downloads.cloud.CloudAuthState
import com.hyperdm.downloads.cloud.CloudDownloadPlan
import com.hyperdm.downloads.cloud.CloudError
import com.hyperdm.downloads.cloud.CloudLink
import com.hyperdm.downloads.cloud.CloudLinkForm
import com.hyperdm.downloads.cloud.CloudNode
import com.hyperdm.downloads.cloud.CloudProvider
import com.hyperdm.downloads.cloud.CloudProviderResolver
import com.hyperdm.downloads.cloud.CloudResourceKind
import com.hyperdm.downloads.cloud.CloudRestrictionReason
import com.hyperdm.downloads.cloud.CloudResult
import com.hyperdm.downloads.cloud.CloudTransferTarget
import com.hyperdm.downloads.cloud.CloudUnsupportedReason
import com.hyperdm.downloads.cloud.CloudUrlClassification
import com.hyperdm.downloads.cloud.CloudUrlClassifier
import com.hyperdm.downloads.cloud.CloudUserAction
import kotlinx.coroutines.CancellationException

/**
 * Wave 12 Link Grabber cloud expansion hook (catalog 2.6.16; cloud contracts 2.11.1–2.11.8).
 *
 * The existing Grabber scans pages into [GrabbedLink] rows. This hook recognizes Google Drive,
 * Dropbox and MEGA share links among those rows (through the W12-01 [CloudUrlClassifier]), asks the
 * matching provider resolver for a [CloudDownloadPlan], and maps the plan into Grabber selectable
 * items ([CloudGrabberItem]) plus a Downloads handoff ([CloudGrabberHandoff]).
 *
 * Design rules:
 * - Pure and injectable: no Android types, no I/O of its own, no logging. Resolvers are supplied
 *   through [CloudGrabberResolverProvider], so the hook is JVM-testable with fake resolvers and
 *   makes no live Drive/Dropbox/MEGA call (decision H4).
 * - Privacy: a resolved [CloudTransferTarget] URL may be signed/short-lived and its `shareKey` may
 *   be decryption key material. Neither is ever placed in [GrabbedLink.url] (which is displayed,
 *   exported and handed to "open"/"preview") nor in any `toString`. Expanded items use a
 *   non-secret `cloud://<provider>/<nodeId>` identity ([CloudGrabberIdentity]) as the selection id.
 * - Honesty: provider/owner restrictions keep their typed [CloudRestrictionReason] and
 *   [CloudUserAction]; an owner-disabled file, a restricted file or a locked video never becomes a
 *   sign-in prompt. Targets that need the stored OAuth bearer token are reported as
 *   [CloudGrabberItemState.BEARER_AUTH_REQUIRED] because the plain Grabber batch cannot attach
 *   credentials yet (the same rule as the W12-07 picker handoff).
 */

/** Resolves the cloud resolver that serves a provider; supplied by the app DI graph. */
fun interface CloudGrabberResolverProvider {
    fun resolverFor(provider: CloudProvider): CloudProviderResolver?
}

/** Outcome of classifying one Grabber row URL against the W12-01 cloud classifier. */
sealed interface CloudGrabberDetection {
    /** A supported Drive/Dropbox/MEGA share link. */
    data class Cloud(val link: CloudLink) : CloudGrabberDetection

    /** A URL on a supported cloud host that is not a supported file/folder share link. */
    data class Unsupported(val provider: CloudProvider, val reason: CloudUnsupportedReason) : CloudGrabberDetection

    /** Not a supported cloud host (or not a valid http/https URL); the Grabber flow is unchanged. */
    data object NotCloud : CloudGrabberDetection
}

/**
 * Stable, non-secret selection identity for a cloud item inside the Grabber list.
 *
 * The identity is `cloud://<provider>/<nodeId>` (plus `/archive` for a whole-folder ZIP item). It
 * carries no share key, no resolved/signed URL and no page content, so it is safe as a
 * [GrabbedLink.url] key, a selection id and an exported line. It is deliberately not an openable
 * web URL: [CloudGrabberItem.shareUrl] is what an "open in browser" action should use.
 */
object CloudGrabberIdentity {
    const val SCHEME: String = "cloud://"

    fun forNode(provider: CloudProvider, nodeId: String, archive: Boolean = false): String {
        val slug = when (provider) {
            CloudProvider.GOOGLE_DRIVE -> "drive"
            CloudProvider.DROPBOX -> "dropbox"
            CloudProvider.MEGA -> "mega"
        }
        val encoded = encodeSegment(nodeId)
        return if (archive) "$SCHEME$slug/$encoded/archive" else "$SCHEME$slug/$encoded"
    }

    fun isCloudIdentity(url: String): Boolean = url.startsWith(SCHEME, ignoreCase = true)

    /** Percent-encodes everything outside `[A-Za-z0-9._~-]` so any provider id is a safe URL segment. */
    internal fun encodeSegment(value: String): String {
        val out = StringBuilder(value.length)
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val code = byte.toInt() and 0xFF
            val ch = code.toChar()
            if (code < 0x80 && (ch.isLetterOrDigit() || ch == '-' || ch == '_' || ch == '.' || ch == '~')) {
                out.append(ch)
            } else {
                out.append('%').append(HEX[code shr 4]).append(HEX[code and 0x0F])
            }
        }
        return out.toString()
    }

    private const val HEX = "0123456789ABCDEF"
}

/** Where a cloud item sits on the path from a share link to a queued download. */
enum class CloudGrabberItemState {
    /** Resolved to a queue-ready public URL that needs no bearer credential. */
    READY,

    /**
     * Resolved, but the target needs the stored OAuth bearer token (`requiresBearerAuth = true`,
     * Google Drive today). The plain Grabber batch cannot carry credentials, so the item is shown
     * with this honest state instead of a broken URL.
     */
    BEARER_AUTH_REQUIRED,

    /**
     * Restricted by the provider or the file owner (owner-disabled downloads, restricted file,
     * access denied, locked video, invalid share key, not found, expired link). Not selectable;
     * [CloudGrabberItem.restriction] carries the honest reason and next user action.
     */
    RESTRICTED,

    /** Sign-in or session refresh is genuinely required (`SIGN_IN_REQUIRED` / `SESSION_EXPIRED`). */
    AUTH_REQUIRED,

    /** The provider call failed (rate limited, quota, blocked account, transient, malformed, unknown). */
    FAILED,

    /** The link is on a supported cloud host but is not a supported share link. */
    UNSUPPORTED,
    ;

    /** Only [READY] items can be ticked for a download handoff. */
    val selectableForDownload: Boolean get() = this == READY
}

/** Maps a typed restriction reason to the honest Grabber item state. */
fun CloudRestrictionReason.toCloudGrabberItemState(): CloudGrabberItemState = when (this) {
    CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS,
    CloudRestrictionReason.RESTRICTED_FILE,
    CloudRestrictionReason.ACCESS_DENIED,
    CloudRestrictionReason.LOCKED_VIDEO,
    CloudRestrictionReason.INVALID_SHARE_KEY,
    CloudRestrictionReason.NOT_FOUND,
    CloudRestrictionReason.LINK_EXPIRED,
    -> CloudGrabberItemState.RESTRICTED

    CloudRestrictionReason.SIGN_IN_REQUIRED,
    CloudRestrictionReason.SESSION_EXPIRED,
    -> CloudGrabberItemState.AUTH_REQUIRED

    CloudRestrictionReason.UNSUPPORTED_LINK -> CloudGrabberItemState.UNSUPPORTED

    CloudRestrictionReason.RATE_LIMITED,
    CloudRestrictionReason.QUOTA_EXCEEDED,
    CloudRestrictionReason.ACCOUNT_BLOCKED,
    CloudRestrictionReason.TRANSIENT_FAILURE,
    CloudRestrictionReason.MALFORMED_RESPONSE,
    CloudRestrictionReason.UNKNOWN,
    -> CloudGrabberItemState.FAILED
}

/** Maps a typed provider error to the honest Grabber item state from its restriction. */
fun CloudError.toCloudGrabberItemState(): CloudGrabberItemState = restriction.toCloudGrabberItemState()

/**
 * Opaque handoff target for one [CloudGrabberItemState.READY] cloud item.
 *
 * [queueUrl] is the resolver's resolved download URL. It may be signed/short-lived and [shareKey]
 * may be decryption key material, so both are redacted from [toString] and must never be logged,
 * rendered or exported. [CloudGrabberHandoff.toBatch] is the only consumer of [queueUrl].
 */
class CloudGrabberTarget internal constructor(
    val provider: CloudProvider,
    val nodeId: String,
    val fileName: String,
    private val url: String,
    val sizeBytes: Long?,
    val mimeType: String?,
    val relativePath: String?,
    val requiresBearerAuth: Boolean,
    private val shareKey: String?,
) {
    /** Resolved download URL for the Downloads batch. Sensitive: never log or display. */
    internal val queueUrl: String get() = url

    /** True when the link carried key material (Dropbox `rlkey`, MEGA decryption key) the plain URL omits. */
    val hasShareKey: Boolean get() = !shareKey.isNullOrEmpty()

    override fun toString(): String =
        "CloudGrabberTarget(provider=$provider, nodeId=$nodeId, fileName=$fileName, sizeBytes=$sizeBytes, " +
            "mimeType=$mimeType, relativePath=$relativePath, requiresBearerAuth=$requiresBearerAuth, " +
            "hasShareKey=$hasShareKey, url=<redacted>, shareKey=${if (shareKey == null) "null" else "<redacted>"})"
}

/**
 * One cloud node projected into the Grabber's selectable item model.
 *
 * [grabbed] is the Grabber row: [GrabbedLink.url] is a non-secret [CloudGrabberIdentity] (or, for
 * an unsupported cloud link, the original cloud URL), never a resolved/signed URL. [shareUrl] is
 * the pasted link the item came from, safe to open in a browser.
 */
data class CloudGrabberItem(
    val grabbed: GrabbedLink,
    val provider: CloudProvider?,
    val nodeId: String?,
    val resourceKind: CloudResourceKind?,
    val state: CloudGrabberItemState,
    /** Honest restriction for every non-[CloudGrabberItemState.READY] item. */
    val restriction: CloudRestrictionReason? = null,
    /** Typed provider error when the provider call failed or the link shape is unsupported. */
    val error: CloudError? = null,
    /** Why a cloud-host URL was not accepted (unsupported link shapes only). */
    val unsupportedReason: CloudUnsupportedReason? = null,
    /** Opaque resolved target for READY items; null for every other state. */
    val target: CloudGrabberTarget? = null,
    /** Safe relative path inside the shared folder for folder-expansion items. */
    val relativePath: String? = null,
    /** The share link the item was expanded from. Safe to open; never a resolved/signed URL. */
    val shareUrl: String? = null,
) {
    /** Selection id in the Grabber list. */
    val id: String get() = grabbed.url

    /** True only for READY items with a resolved, credential-free target. */
    val selectable: Boolean
        get() = state == CloudGrabberItemState.READY && restriction == null &&
            target != null && !target.requiresBearerAuth

    /** True when the target needs the stored bearer token which the Grabber batch cannot carry yet. */
    val needsBearerAuth: Boolean get() = state == CloudGrabberItemState.BEARER_AUTH_REQUIRED

    /** True when a READY target carries key material the plain queue URL omits (see [CloudGrabberTarget.hasShareKey]). */
    val needsKeyMaterial: Boolean get() = target?.hasShareKey == true

    /** The honest next user action for a restricted/failed item, or [CloudUserAction.NONE] for READY items. */
    val userAction: CloudUserAction get() = restriction?.userAction ?: CloudUserAction.NONE

    /** True only when the honest remedy is authentication (never true for owner-disabled/restricted files). */
    val promptsSignIn: Boolean get() = restriction?.promptsSignIn == true

    override fun toString(): String =
        "CloudGrabberItem(id=$id, provider=$provider, nodeId=$nodeId, name=${grabbed.fileName}, " +
            "kind=${grabbed.kind}, sizeBytes=${grabbed.sizeBytes}, state=$state, restriction=$restriction, " +
            "selectable=$selectable)"
}

/** Result of expanding one Grabber row (or one unsupported cloud URL) through the cloud contracts. */
data class CloudGrabberExpansion(
    /** [GrabbedLink.url] of the Grabber row this expansion replaces. Never rendered by [toString]. */
    val sourceUrl: String,
    val provider: CloudProvider? = null,
    val linkForm: CloudLinkForm? = null,
    val items: List<CloudGrabberItem> = emptyList(),
    /** Link-level provider error, if resolution failed. */
    val error: CloudError? = null,
    /** Why an unsupported cloud-host URL was not expanded. */
    val unsupportedReason: CloudUnsupportedReason? = null,
) {
    val isEmpty: Boolean get() = items.isEmpty()
    val selectableItems: List<CloudGrabberItem> get() = items.filter { it.selectable }
    val blockedItems: List<CloudGrabberItem> get() = items.filter { !it.selectable }
    val hasSelectable: Boolean get() = items.any { it.selectable }
    val isUnsupported: Boolean get() = unsupportedReason != null

    /** Redacts the typed error to its restriction reason so no provider code or message is rendered. */
    override fun toString(): String =
        "CloudGrabberExpansion(provider=$provider, linkForm=$linkForm, items=${items.size}, " +
            "selectable=${selectableItems.size}, errorRestriction=${error?.restriction}, " +
            "unsupportedReason=$unsupportedReason)"
}

/**
 * Pure Link Grabber cloud expansion hook. Recognizes Drive/Dropbox/MEGA links in Grabber rows and
 * maps resolver results into [CloudGrabberItem]s for the Grabber list and the Downloads handoff.
 */
class CloudGrabberHook(
    private val resolvers: CloudGrabberResolverProvider,
) {
    /** Classifies one URL. Never throws and never performs I/O. */
    fun classify(rawUrl: String): CloudGrabberDetection = when (val classification = CloudUrlClassifier.classify(rawUrl)) {
        is CloudUrlClassification.Cloud -> CloudGrabberDetection.Cloud(classification.link)
        is CloudUrlClassification.Unsupported ->
            CloudGrabberDetection.Unsupported(classification.provider, classification.reason)
        CloudUrlClassification.NotCloud -> CloudGrabberDetection.NotCloud
    }

    /** True only for a supported Drive/Dropbox/MEGA file or folder share link. */
    fun isCloudLink(rawUrl: String): Boolean = classify(rawUrl) is CloudGrabberDetection.Cloud

    /** True when [rawUrl] belongs to a cloud host the hook handles (supported or not). */
    fun isCloudHost(rawUrl: String): Boolean = classify(rawUrl) !is CloudGrabberDetection.NotCloud

    /** Grabber rows that cloud expansion should replace, in input order. */
    fun cloudRows(links: List<GrabbedLink>): List<GrabbedLink> = links.filter { isCloudHost(it.url) }

    /**
     * Expands one Grabber row. Returns `null` for a non-cloud row (the normal Grabber flow keeps
     * it untouched). Never throws for provider failures: resolver errors, missing resolvers,
     * unsupported link shapes and auth failures all become honest items. Cancellation propagates.
     */
    suspend fun expandRow(row: GrabbedLink): CloudGrabberExpansion? {
        return when (val detection = classify(row.url)) {
            CloudGrabberDetection.NotCloud -> null
            is CloudGrabberDetection.Unsupported -> unsupportedExpansion(row, detection.provider, detection.reason)
            is CloudGrabberDetection.Cloud -> expandCloudRow(row, detection.link)
        }
    }

    /** Expands every cloud row among [links]; non-cloud rows are skipped. Deterministic order. */
    suspend fun expandAll(links: List<GrabbedLink>): List<CloudGrabberExpansion> =
        links.mapNotNull { expandRow(it) }

    private suspend fun expandCloudRow(row: GrabbedLink, link: CloudLink): CloudGrabberExpansion {
        val resolver = resolvers.resolverFor(link.provider)
            ?: return failureExpansion(row, link, CloudError.UnsupportedLink(provider = link.provider))
        val auth = readAuthState(resolver, link.provider)
        val result = try {
            resolver.resolve(link, auth)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: CloudError) {
            // A resolver is expected to return Failure, but a thrown typed CloudError is still honest.
            CloudResult.Failure(e)
        } catch (_: Exception) {
            CloudResult.Failure(CloudError.Unknown(provider = link.provider))
        }
        return when (result) {
            is CloudResult.Failure -> failureExpansion(row, link, result.error)
            is CloudResult.Success -> planExpansion(row, link, result.value)
        }
    }

    /** Reads the stored auth snapshot; a resolver that cannot read it is treated as signed out. */
    private suspend fun readAuthState(resolver: CloudProviderResolver, provider: CloudProvider): CloudAuthState =
        try {
            resolver.authState()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            CloudAuthState.SignedOut(provider)
        }

    private fun planExpansion(row: GrabbedLink, link: CloudLink, plan: CloudDownloadPlan): CloudGrabberExpansion {
        val items = ArrayList<CloudGrabberItem>()
        when (plan) {
            is CloudDownloadPlan.DirectDownload -> {
                items += targetItem(row, link, plan.node, plan.target, archive = false)
            }
            is CloudDownloadPlan.FolderExpansion -> {
                for (target in plan.targets) {
                    items += targetItem(row, link, plan.folder.find(target.nodeId), target, archive = false)
                }
                for (skipped in plan.skipped) {
                    items += restrictedItem(row, link, skipped.node, skipped.reason)
                }
            }
            is CloudDownloadPlan.ZipArchive -> {
                items += targetItem(
                    row = row,
                    link = link,
                    node = plan.folder,
                    target = plan.target,
                    archive = true,
                    archiveName = plan.archiveFileName,
                )
                for (skipped in plan.skipped) {
                    items += restrictedItem(row, link, skipped.node, skipped.reason)
                }
            }
        }
        return CloudGrabberExpansion(
            sourceUrl = row.url,
            provider = link.provider,
            linkForm = link.form,
            items = items,
        )
    }

    private fun targetItem(
        row: GrabbedLink,
        link: CloudLink,
        node: CloudNode?,
        target: CloudTransferTarget,
        archive: Boolean,
        archiveName: String? = null,
    ): CloudGrabberItem {
        val name = LinkFileNameResolver.sanitizeFileName(archiveName ?: target.fileName)
        val mime = target.mimeType ?: node?.mimeType
        val extension = GrabbedLink.extractExtension(name)
        val kind = LinkKindClassifier.fromExtensionOrMime(extension, mime)
        val state = if (target.requiresBearerAuth) {
            CloudGrabberItemState.BEARER_AUTH_REQUIRED
        } else {
            CloudGrabberItemState.READY
        }
        val id = CloudGrabberIdentity.forNode(link.provider, target.nodeId, archive = archive)
        val grabbed = GrabbedLink(
            url = id,
            fileName = name,
            kind = kind,
            sizeBytes = target.sizeBytes ?: node?.sizeBytes,
            mimeType = mime,
            sourcePageUrl = row.sourcePageUrl,
            pageTitle = row.pageTitle,
            anchorText = null,
            depth = row.depth,
            lastModifiedEpochMs = node?.modifiedAtEpochMillis,
            extension = extension,
        )
        val holder = if (state == CloudGrabberItemState.READY) {
            CloudGrabberTarget(
                provider = target.provider,
                nodeId = target.nodeId,
                fileName = name,
                url = target.url,
                sizeBytes = target.sizeBytes ?: node?.sizeBytes,
                mimeType = mime,
                relativePath = target.relativePath,
                requiresBearerAuth = target.requiresBearerAuth,
                shareKey = target.shareKey,
            )
        } else null
        return CloudGrabberItem(
            grabbed = grabbed,
            provider = link.provider,
            nodeId = target.nodeId,
            resourceKind = CloudResourceKind.FILE,
            state = state,
            restriction = null,
            error = null,
            unsupportedReason = null,
            target = holder,
            relativePath = target.relativePath,
            shareUrl = row.url,
        )
    }

    private fun restrictedItem(
        row: GrabbedLink,
        link: CloudLink,
        node: CloudNode,
        reason: CloudRestrictionReason,
    ): CloudGrabberItem {
        val name = LinkFileNameResolver.sanitizeFileName(node.name)
        val extension = GrabbedLink.extractExtension(name)
        val grabbed = GrabbedLink(
            url = CloudGrabberIdentity.forNode(link.provider, node.id),
            fileName = name,
            kind = LinkKindClassifier.fromExtensionOrMime(extension, node.mimeType),
            sizeBytes = node.sizeBytes,
            mimeType = node.mimeType,
            sourcePageUrl = row.sourcePageUrl,
            pageTitle = row.pageTitle,
            depth = row.depth,
            lastModifiedEpochMs = node.modifiedAtEpochMillis,
            extension = extension,
        )
        return CloudGrabberItem(
            grabbed = grabbed,
            provider = link.provider,
            nodeId = node.id,
            resourceKind = node.kind,
            state = reason.toCloudGrabberItemState(),
            restriction = reason,
            error = null,
            unsupportedReason = null,
            target = null,
            relativePath = node.provenance.relativePath,
            shareUrl = row.url,
        )
    }

    private fun failureExpansion(row: GrabbedLink, link: CloudLink, error: CloudError): CloudGrabberExpansion {
        val state = error.toCloudGrabberItemState()
        val id = CloudGrabberIdentity.forNode(link.provider, link.resourceId)
        val name = row.fileName.takeIf { it.isNotBlank() }?.let { LinkFileNameResolver.sanitizeFileName(it) }
            ?: LinkFileNameResolver.sanitizeFileName(link.resourceId)
        val extension = GrabbedLink.extractExtension(name)
        val grabbed = row.copy(
            url = id,
            fileName = name,
            kind = LinkKindClassifier.fromExtensionOrMime(extension, row.mimeType),
            extension = extension,
        )
        val item = CloudGrabberItem(
            grabbed = grabbed,
            provider = link.provider,
            nodeId = link.resourceId,
            resourceKind = link.resourceKind,
            state = state,
            restriction = error.restriction,
            error = error,
            unsupportedReason = (error as? CloudError.UnsupportedLink)?.unsupportedReason,
            target = null,
            relativePath = null,
            shareUrl = row.url,
        )
        return CloudGrabberExpansion(
            sourceUrl = row.url,
            provider = link.provider,
            linkForm = link.form,
            items = listOf(item),
            error = error,
            unsupportedReason = item.unsupportedReason,
        )
    }

    private fun unsupportedExpansion(
        row: GrabbedLink,
        provider: CloudProvider,
        reason: CloudUnsupportedReason,
    ): CloudGrabberExpansion {
        val error = CloudError.UnsupportedLink(provider = provider, unsupportedReason = reason)
        val item = CloudGrabberItem(
            grabbed = row,
            provider = provider,
            nodeId = null,
            resourceKind = null,
            state = CloudGrabberItemState.UNSUPPORTED,
            restriction = CloudRestrictionReason.UNSUPPORTED_LINK,
            error = error,
            unsupportedReason = reason,
            target = null,
            relativePath = null,
            shareUrl = row.url,
        )
        return CloudGrabberExpansion(
            sourceUrl = row.url,
            provider = provider,
            linkForm = null,
            items = listOf(item),
            error = error,
            unsupportedReason = reason,
        )
    }
}

/** Outcome of turning selected cloud Grabber items into a Downloads batch. */
data class CloudGrabberBatchResult(
    /** Ready batch for [PendingGrabberDownloadBatch], or null when nothing is queue-ready. */
    val batch: GrabberDownloadBatch?,
    /** Items included in [batch] (READY, not skipped as an existing file). */
    val queued: List<CloudGrabberItem>,
    /** Selected items that cannot be queued, each with its honest state/restriction. */
    val blocked: List<CloudGrabberItem>,
    /** READY items skipped because "skip existing file names" is on. */
    val skippedExisting: List<CloudGrabberItem> = emptyList(),
) {
    val isEmpty: Boolean get() = queued.isEmpty() && blocked.isEmpty() && skippedExisting.isEmpty()
    val hasBatch: Boolean get() = batch != null
    val hasBlocked: Boolean get() = blocked.isNotEmpty()
    val queuedCount: Int get() = queued.size

    /** The batch URLs are resolved/signed and must never be logged; redact them from [toString]. */
    override fun toString(): String =
        "CloudGrabberBatchResult(queued=${queued.size}, blocked=${blocked.size}, " +
            "skippedExisting=${skippedExisting.size}, batch=${if (batch == null) "null" else "<redacted>"})"
}

/**
 * Pure mapping from selected cloud Grabber items to the existing Downloads handoff
 * ([GrabberDownloadBatch]) with honest reporting of everything that cannot be queued.
 */
object CloudGrabberHandoff {
    /**
     * Builds the Downloads handoff for [selected] cloud items.
     *
     * - READY items whose target needs no bearer credential are queued (same rule as the W12-07
     *   picker handoff: `requiresBearerAuth == false`).
     * - `skipExistingFileNames` drops READY items whose file name is already in
     *   [existingFileNames] and reports them in [CloudGrabberBatchResult.skippedExisting].
     * - Everything else (bearer-auth targets, restricted/auth/failed/unsupported items) is
     *   reported in [CloudGrabberBatchResult.blocked] with its typed state/restriction; it is
     *   never silently enqueued as a broken URL.
     */
    fun toBatch(
        selected: List<CloudGrabberItem>,
        options: GrabberSaveOptions = GrabberSaveOptions(),
        existingFileNames: Collection<String> = emptyList(),
    ): CloudGrabberBatchResult {
        val distinct = selected.distinctBy { it.id }
        val existingLower = existingFileNames.mapTo(HashSet()) { it.lowercase() }
        val blocked = ArrayList<CloudGrabberItem>()
        val skippedExisting = ArrayList<CloudGrabberItem>()
        val queued = ArrayList<CloudGrabberItem>()
        val urls = ArrayList<String>()
        for (item in distinct) {
            val target = item.target
            if (!item.selectable || target == null || target.requiresBearerAuth) {
                blocked += item
                continue
            }
            if (options.skipExistingFileNames && item.grabbed.fileName.lowercase() in existingLower) {
                skippedExisting += item
                continue
            }
            queued += item
            urls += target.queueUrl
        }
        val batch = if (urls.isEmpty()) {
            null
        } else {
            GrabberDownloadBatch(
                urls = urls,
                openEditor = options.openEditor,
                fileNamePrefix = options.fileNamePrefix,
                fileNameSuffix = options.fileNameSuffix,
            )
        }
        return CloudGrabberBatchResult(
            batch = batch,
            queued = queued,
            blocked = blocked,
            skippedExisting = skippedExisting,
        )
    }

    /**
     * Convenience for the Grabber ViewModel: expands every cloud row and returns the resulting
     * items keyed by selection id, keeping first-seen order and dropping duplicates (the same
     * cloud file found twice collapses onto one `cloud://` identity).
     */
    suspend fun expandItems(hook: CloudGrabberHook, rows: List<GrabbedLink>): List<CloudGrabberItem> {
        val seen = LinkedHashMap<String, CloudGrabberItem>()
        for (expansion in hook.expandAll(rows)) {
            for (item in expansion.items) {
                seen.putIfAbsent(item.id, item)
            }
        }
        return seen.values.toList()
    }

    /**
     * Convenience for the Grabber ViewModel: expands cloud rows, replaces them with their
     * expansion items and returns the new list for the Grabber results.
     *
     * Non-cloud rows are preserved in place. A cloud row is replaced by its items at the row's
     * position (an empty expansion removes the raw cloud link). Duplicate selection ids are kept
     * once. The returned rows are plain [GrabbedLink]s; the caller keeps the matching
     * [CloudGrabberItem]s (from [expandItems]) for state and handoff.
     */
    suspend fun expandRows(hook: CloudGrabberHook, rows: List<GrabbedLink>): List<GrabbedLink> {
        val expansions = hook.expandAll(rows)
        val bySource = expansions.groupBy { it.sourceUrl }
        val emitted = HashSet<String>()
        val result = ArrayList<GrabbedLink>(rows.size)
        for (row in rows) {
            val matched = bySource[row.url]
            if (matched == null) {
                if (emitted.add(row.url)) result += row
                continue
            }
            for (expansion in matched) {
                for (item in expansion.items) {
                    if (emitted.add(item.id)) result += item.grabbed
                }
            }
        }
        return result
    }
}
