package com.hyperdm.app.features.cloud

import com.hyperdm.app.R
import com.hyperdm.downloads.cloud.CloudAuthState
import com.hyperdm.downloads.cloud.CloudError
import com.hyperdm.downloads.cloud.CloudFileCategory
import com.hyperdm.downloads.cloud.CloudLink
import com.hyperdm.downloads.cloud.CloudNode
import com.hyperdm.downloads.cloud.CloudProvider
import com.hyperdm.downloads.cloud.CloudProviderResolver
import com.hyperdm.downloads.cloud.CloudResourceKind
import com.hyperdm.downloads.cloud.CloudRestrictionReason
import com.hyperdm.downloads.cloud.CloudUserAction
import java.util.Locale

/**
 * Wave 12 shared Cloud Picker UI models (catalog 2.11.6, 2.11.7).
 *
 * These types are provider-neutral and sensitive-data free: nothing here carries a token, a share
 * key, a signed URL or a provider response body. The picker works over the W12-01 resolver contract
 * ([CloudNode], [CloudError], [CloudProviderResolver]) and stays generic over resolver item models,
 * so Drive (W12-03), Dropbox (W12-05) and MEGA (W12-06) nodes are all rendered the same way.
 */

/** Sort orders offered by the picker (2.11.6). Changing the sort never changes the selection. */
enum class CloudPickerSort {
    NAME_ASCENDING,
    NAME_DESCENDING,
    SIZE_ASCENDING,
    SIZE_DESCENDING,
}

/** One file or folder row shown in the picker. Sensitive fields (URL/key) never reach this model. */
data class CloudPickerItem(
    val id: String,
    val name: String,
    val kind: CloudResourceKind,
    val sizeBytes: Long? = null,
    val fileCategory: CloudFileCategory = CloudFileCategory.OTHER,
    /** Non-null when the provider/owner restricts the item; such an item can never be selected. */
    val restriction: CloudRestrictionReason? = null,
    val childrenLoaded: Boolean = false,
    val childCount: Int = 0,
) {
    val isFolder: Boolean get() = kind == CloudResourceKind.FOLDER
    val isRestricted: Boolean get() = restriction != null

    /** Downloadable items (files and folders) are selectable; restricted items are not. */
    val selectable: Boolean get() = restriction == null
}

/** One breadcrumb segment of the path from the link root to the folder being browsed. */
data class CloudPickerCrumb(
    val id: String,
    val name: String,
)

/** Why the picker cannot browse at all. Never contains an auth prompt for a blocked account. */
enum class CloudPickerDisabledReason(
    val userAction: CloudUserAction,
    val promptsSignIn: Boolean,
) {
    /** No stored token: the honest remedy is signing in to the provider. */
    SIGNED_OUT(CloudUserAction.SIGN_IN, promptsSignIn = true),

    /** The stored session expired and no refresh credential is usable: sign in again. */
    SESSION_EXPIRED_REFRESH_UNAVAILABLE(CloudUserAction.SIGN_IN, promptsSignIn = true),

    /** The provider account is blocked/disabled; signing in again cannot lift the block. */
    ACCOUNT_BLOCKED(CloudUserAction.OPEN_IN_BROWSER, promptsSignIn = false),
}

/** Top-level screen state, driven only by [CloudPickerViewModel]. */
enum class CloudPickerPhase {
    LOADING,
    CONTENT,
    EMPTY,
    ERROR,
    DISABLED,
}

/**
 * Immutable state of the Cloud Picker screen.
 *
 * [items] is the already-sorted projection of the current folder (or, for a single-file link, the
 * one file). [selectedIds] is the selection across the whole resolved tree and is independent of
 * [sort] and folder navigation, so re-sorting or browsing never drops a selection.
 */
data class CloudPickerUiState(
    val provider: CloudProvider? = null,
    val phase: CloudPickerPhase = CloudPickerPhase.LOADING,
    val sort: CloudPickerSort = CloudPickerSort.NAME_ASCENDING,
    val currentFolderId: String? = null,
    val breadcrumbs: List<CloudPickerCrumb> = emptyList(),
    val items: List<CloudPickerItem> = emptyList(),
    val selectedIds: Set<String> = emptySet(),
    val selectedSizeBytes: Long? = null,
    val isLoadingFolder: Boolean = false,
    /** Error from lazily opening a folder; the previous folder stays visible underneath it. */
    val folderError: CloudError? = null,
    /** Error/disabled notice for the whole link (typing preserved from the resolver contract). */
    val error: CloudError? = null,
    val disabledReason: CloudPickerDisabledReason? = null,
    val isSingleFileLink: Boolean = false,
    val supportsZipArchive: Boolean = false,
    /** True when the current folder listing was truncated by the resolver (`childrenLoaded == false`). */
    val incompleteFolder: Boolean = false,
) {
    val selectedCount: Int get() = selectedIds.size

    val isBusy: Boolean get() = phase == CloudPickerPhase.LOADING || isLoadingFolder

    val canConfirm: Boolean
        get() = phase == CloudPickerPhase.CONTENT && selectedIds.isNotEmpty() && !isLoadingFolder

    val canRetry: Boolean
        get() = (phase == CloudPickerPhase.ERROR && error?.retryable == true) || phase == CloudPickerPhase.DISABLED

    /** True when there is at least one selectable item in the current view (for "Select all"). */
    val canSelectAll: Boolean
        get() = phase == CloudPickerPhase.CONTENT && items.any { it.selectable && it.id !in selectedIds }

    /** True when the owner disabled downloads for this link/item; never a sign-in prompt. */
    val isOwnerDisabled: Boolean get() = error?.isOwnerDisabled == true

    val hasVisibleSelection: Boolean get() = selectedCount > 0
}

/** The outcome handed to the download flow when the user confirms a selection. */
data class CloudPickerSelection(
    val provider: CloudProvider,
    val link: CloudLink,
    val rootFolderId: String? = null,
    val selectedItems: List<CloudPickerSelectedItem> = emptyList(),
    val selectedSizeBytes: Long? = null,
    val isSingleFile: Boolean = false,
) {
    val selectedIds: List<String> get() = selectedItems.map { it.id }

    override fun toString(): String =
        "CloudPickerSelection(provider=$provider, rootFolderId=$rootFolderId, " +
            "selectedCount=${selectedItems.size}, selectedSizeBytes=$selectedSizeBytes, " +
            "isSingleFile=$isSingleFile)"
}

/** One confirmed selection entry. Only safe metadata is kept: id, display name, kind and size. */
data class CloudPickerSelectedItem(
    val id: String,
    val name: String,
    val kind: CloudResourceKind,
    val sizeBytes: Long? = null,
)

/** Port the picker asks for the resolver that serves a provider link. */
fun interface CloudPickerResolverProvider {
    fun resolverFor(provider: CloudProvider): CloudProviderResolver?
}

/**
 * Dependencies of [CloudPickerViewModel], supplied by the app's DI graph (see the W12-07 handoff
 * report for the exact AppModule/NavHost snippets). It holds no credentials itself: resolvers read
 * the encrypted token store through their own token seams.
 */
class CloudPickerDependencies(
    private val resolvers: CloudPickerResolverProvider,
) {
    fun resolverFor(provider: CloudProvider): CloudProviderResolver? = resolvers.resolverFor(provider)

    companion object {
        fun of(resolvers: Map<CloudProvider, CloudProviderResolver>): CloudPickerDependencies =
            CloudPickerDependencies(CloudPickerResolverProvider { provider -> resolvers[provider] })

        fun of(vararg resolvers: CloudProviderResolver): CloudPickerDependencies =
            of(resolvers.associateBy { it.provider })
    }
}

/** Deterministic ordering used by the picker. Folders are always listed before files. */
object CloudPickerSorter {

    fun sort(nodes: List<CloudNode>, sort: CloudPickerSort): List<CloudNode> {
        val nameAscending = compareBy<CloudNode>(
            { it.name.lowercase(Locale.ROOT) },
            { it.name },
            { it.id },
        )
        val nameDescending = compareByDescending<CloudNode> { it.name.lowercase(Locale.ROOT) }
            .thenByDescending { it.name }
            .thenBy { it.id }
        val sizeAscending = compareBy<CloudNode> { it.sizeBytes == null }
            .thenBy { it.sizeBytes ?: Long.MAX_VALUE }
            .then(nameAscending)
        val sizeDescending = compareBy<CloudNode> { it.sizeBytes == null }
            .thenByDescending { it.sizeBytes ?: 0L }
            .then(nameAscending)

        val folders = nodes.filter { it.isFolder }
        val files = nodes.filterNot { it.isFolder }
        val orderedFolders = if (sort == CloudPickerSort.NAME_DESCENDING) {
            folders.sortedWith(nameDescending)
        } else {
            folders.sortedWith(nameAscending)
        }
        val orderedFiles = when (sort) {
            CloudPickerSort.NAME_ASCENDING -> files.sortedWith(nameAscending)
            CloudPickerSort.NAME_DESCENDING -> files.sortedWith(nameDescending)
            CloudPickerSort.SIZE_ASCENDING -> files.sortedWith(sizeAscending)
            CloudPickerSort.SIZE_DESCENDING -> files.sortedWith(sizeDescending)
        }
        return orderedFolders + orderedFiles
    }
}

/** Projects a resolver [CloudNode] into the picker row model. */
fun CloudNode.toCloudPickerItem(): CloudPickerItem = CloudPickerItem(
    id = id,
    name = name,
    kind = kind,
    sizeBytes = if (isFolder) totalSizeBytes() else sizeBytes,
    fileCategory = fileCategory,
    restriction = restriction,
    childrenLoaded = childrenLoaded,
    childCount = children.size,
)

/** Honest message resource for a typed restriction/error reason (2.11.7). */
fun cloudPickerMessageRes(reason: CloudRestrictionReason): Int = when (reason) {
    CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS -> R.string.cloud_picker_notice_owner_disabled
    CloudRestrictionReason.RESTRICTED_FILE -> R.string.cloud_picker_notice_restricted_file
    CloudRestrictionReason.ACCESS_DENIED -> R.string.cloud_picker_notice_access_denied
    CloudRestrictionReason.LOCKED_VIDEO -> R.string.cloud_picker_notice_locked_video
    CloudRestrictionReason.SIGN_IN_REQUIRED -> R.string.cloud_picker_notice_sign_in_required
    CloudRestrictionReason.SESSION_EXPIRED -> R.string.cloud_picker_notice_session_expired
    CloudRestrictionReason.UNSUPPORTED_LINK -> R.string.cloud_picker_notice_unsupported_link
    CloudRestrictionReason.INVALID_SHARE_KEY -> R.string.cloud_picker_notice_invalid_share_key
    CloudRestrictionReason.NOT_FOUND -> R.string.cloud_picker_notice_not_found
    CloudRestrictionReason.LINK_EXPIRED -> R.string.cloud_picker_notice_link_expired
    CloudRestrictionReason.RATE_LIMITED -> R.string.cloud_picker_notice_rate_limited
    CloudRestrictionReason.QUOTA_EXCEEDED -> R.string.cloud_picker_notice_quota_exceeded
    CloudRestrictionReason.ACCOUNT_BLOCKED -> R.string.cloud_picker_notice_account_blocked
    CloudRestrictionReason.TRANSIENT_FAILURE -> R.string.cloud_picker_notice_transient_failure
    CloudRestrictionReason.MALFORMED_RESPONSE -> R.string.cloud_picker_notice_malformed_response
    CloudRestrictionReason.UNKNOWN -> R.string.cloud_picker_notice_unknown
}

/** Honest message resource for a typed [CloudError] from the resolver contract. */
fun cloudPickerMessageRes(error: CloudError): Int = cloudPickerMessageRes(error.restriction)

/** Honest next-step hint resource for a [CloudUserAction]; `null` when no action applies. */
fun cloudPickerActionHintRes(action: CloudUserAction): Int? = when (action) {
    CloudUserAction.NONE -> null
    CloudUserAction.SIGN_IN -> R.string.cloud_picker_action_sign_in
    CloudUserAction.REFRESH_SESSION -> R.string.cloud_picker_action_refresh_session
    CloudUserAction.RETRY_LATER -> R.string.cloud_picker_action_retry_later
    CloudUserAction.REQUEST_ACCESS -> R.string.cloud_picker_action_request_access
    CloudUserAction.CONTACT_OWNER -> R.string.cloud_picker_action_contact_owner
    CloudUserAction.OPEN_IN_BROWSER -> R.string.cloud_picker_action_open_in_browser
    CloudUserAction.CHOOSE_OTHER_FILE -> R.string.cloud_picker_action_choose_other_file
}

/** Honest message resource for a disabled picker state. */
fun cloudPickerDisabledMessageRes(reason: CloudPickerDisabledReason): Int = when (reason) {
    CloudPickerDisabledReason.SIGNED_OUT -> R.string.cloud_picker_disabled_signed_out
    CloudPickerDisabledReason.SESSION_EXPIRED_REFRESH_UNAVAILABLE -> R.string.cloud_picker_disabled_session_expired
    CloudPickerDisabledReason.ACCOUNT_BLOCKED -> R.string.cloud_picker_disabled_account_blocked
}

/** Display label resource for a sort order. */
fun cloudPickerSortLabelRes(sort: CloudPickerSort): Int = when (sort) {
    CloudPickerSort.NAME_ASCENDING -> R.string.cloud_picker_sort_name_ascending
    CloudPickerSort.NAME_DESCENDING -> R.string.cloud_picker_sort_name_descending
    CloudPickerSort.SIZE_ASCENDING -> R.string.cloud_picker_sort_size_ascending
    CloudPickerSort.SIZE_DESCENDING -> R.string.cloud_picker_sort_size_descending
}

/** Display label resource for the link's provider (or the generic picker title when unknown). */
fun cloudPickerProviderLabelRes(provider: CloudProvider?): Int = when (provider) {
    CloudProvider.GOOGLE_DRIVE -> R.string.cloud_picker_provider_google_drive
    CloudProvider.DROPBOX -> R.string.cloud_picker_provider_dropbox
    CloudProvider.MEGA -> R.string.cloud_picker_provider_mega
    null -> R.string.cloud_picker_title
}

/** The disabled reason implied by an auth snapshot, or `null` when browsing may proceed. */
fun cloudPickerDisabledReasonFor(auth: CloudAuthState): CloudPickerDisabledReason? = when (auth) {
    is CloudAuthState.SignedOut -> CloudPickerDisabledReason.SIGNED_OUT
    is CloudAuthState.Blocked -> CloudPickerDisabledReason.ACCOUNT_BLOCKED
    is CloudAuthState.Expired ->
        if (auth.canRefresh) null else CloudPickerDisabledReason.SESSION_EXPIRED_REFRESH_UNAVAILABLE
    is CloudAuthState.TokenPresent -> null
}
