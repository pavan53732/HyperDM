package com.hyperdm.app.features.cloud

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.hyperdm.downloads.cloud.CloudAuthState
import com.hyperdm.downloads.cloud.CloudDownloadPlan
import com.hyperdm.downloads.cloud.CloudError
import com.hyperdm.downloads.cloud.CloudLink
import com.hyperdm.downloads.cloud.CloudNode
import com.hyperdm.downloads.cloud.CloudProvider
import com.hyperdm.downloads.cloud.CloudProviderResolver
import com.hyperdm.downloads.cloud.CloudResourceKind
import com.hyperdm.downloads.cloud.CloudRestrictionReason
import com.hyperdm.downloads.cloud.CloudResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Shared Cloud Picker ViewModel (catalog 2.11.6, 2.11.7).
 *
 * Drives one picker session for one classified cloud [CloudLink]:
 * - reads the provider resolver's auth state and shows an honest disabled state when the user is
 *   signed out or the account is blocked (no misleading prompts for blocked accounts);
 * - resolves the link through the W12-01 [CloudProviderResolver] contract into a folder tree or a
 *   single-file view, expanding folders lazily only when their listing is not loaded yet;
 * - keeps a selection that survives sorting (name/size) and folder navigation;
 * - surfaces typed [CloudError]s and per-node [CloudRestrictionReason]s so the screen can show
 *   honest owner-disabled / restricted-file messages instead of generic failures.
 *
 * The ViewModel never logs, never stores tokens/URLs/share keys in its state and never touches
 * navigation or DI. It is constructed through [factory] from the app's DI-provided
 * [CloudPickerDependencies]. Every state branch and action below is consumed by
 * [CloudPickerScreen].
 */
class CloudPickerViewModel(
    private val dependencies: CloudPickerDependencies,
) : ViewModel() {

    private val _state = MutableStateFlow(CloudPickerUiState())
    val state: StateFlow<CloudPickerUiState> = _state.asStateFlow()

    private var link: CloudLink? = null
    private var resolver: CloudProviderResolver? = null
    private var auth: CloudAuthState? = null
    private var root: CloudNode? = null
    private var currentFolder: CloudNode? = null
    private var loadJob: Job? = null
    private var folderJob: Job? = null
    private val selectedIds = LinkedHashSet<String>()

    /**
     * Opens [link] and loads its items. Calling it again with the same link while already loaded is
     * a no-op, so Compose recomposition cannot restart the load. A link that ended in [ERROR] or
     * [DISABLED] is reloaded (for example after the user signs in).
     */
    fun open(link: CloudLink) {
        val sameLink = this.link == link
        val phase = _state.value.phase
        if (sameLink && (phase == CloudPickerPhase.LOADING ||
                phase == CloudPickerPhase.CONTENT ||
                phase == CloudPickerPhase.EMPTY)
        ) {
            return
        }
        this.link = link
        loadJob?.cancel()
        folderJob?.cancel()
        folderJob = null
        resolver = null
        auth = null
        root = null
        currentFolder = null
        selectedIds.clear()
        val sort = if (sameLink) _state.value.sort else CloudPickerSort.NAME_ASCENDING
        _state.value = CloudPickerUiState(
            provider = link.provider,
            phase = CloudPickerPhase.LOADING,
            sort = sort,
        )
        loadJob = viewModelScope.launch { load(link) }
    }

    /** Retries loading the current link (also used to re-read auth state from a disabled state). */
    fun retry() {
        val activeLink = link ?: return
        loadJob?.cancel()
        folderJob?.cancel()
        folderJob = null
        resolver = null
        auth = null
        root = null
        currentFolder = null
        selectedIds.clear()
        _state.value = CloudPickerUiState(
            provider = activeLink.provider,
            phase = CloudPickerPhase.LOADING,
            sort = _state.value.sort,
        )
        loadJob = viewModelScope.launch { load(activeLink) }
    }

    /** Changes the visible sort order. Never modifies [CloudPickerUiState.selectedIds]. */
    fun setSort(sort: CloudPickerSort) {
        val current = _state.value
        if (current.sort == sort) return
        val folder = currentFolder
        val items = if (folder != null && !current.isSingleFileLink) {
            CloudPickerSorter.sort(folder.children, sort).map { it.toCloudPickerItem() }
        } else {
            current.items
        }
        _state.value = current.copy(sort = sort, items = items)
    }

    /**
     * Opens a subfolder of the folder currently shown. Restricted folders and non-folder ids are
     * ignored. A folder whose listing is not loaded is expanded lazily through
     * [CloudProviderResolver.expandFolder]; its failure leaves the previous folder visible with
     * [CloudPickerUiState.folderError] set.
     */
    fun navigateInto(folderId: String) {
        val phase = _state.value.phase
        if (phase != CloudPickerPhase.CONTENT && phase != CloudPickerPhase.EMPTY) return
        val folder = currentFolder?.children?.firstOrNull { it.id == folderId } ?: return
        openFolder(folder)
    }

    /** Navigates to an already-visited folder identified by a breadcrumb. */
    fun navigateTo(folderId: String) {
        val phase = _state.value.phase
        if (phase != CloudPickerPhase.CONTENT && phase != CloudPickerPhase.EMPTY) return
        val folder = root?.find(folderId) ?: return
        if (folder.kind != CloudResourceKind.FOLDER) return
        openFolder(folder)
    }

    /** Goes one folder up; the root folder has no parent. */
    fun navigateUp() {
        val crumbs = _state.value.breadcrumbs
        if (crumbs.size < 2) return
        navigateTo(crumbs[crumbs.size - 2].id)
    }

    /**
     * Toggles selection of [nodeId]. Only downloadable nodes can be selected; a restricted item is
     * never added. Selection persists across sorts and folder navigation.
     */
    fun toggleSelection(nodeId: String) {
        val phase = _state.value.phase
        if (phase != CloudPickerPhase.CONTENT && phase != CloudPickerPhase.EMPTY) return
        val node = root?.find(nodeId) ?: return
        if (node.restriction != null) return
        if (!selectedIds.add(nodeId)) selectedIds.remove(nodeId)
        syncSelection()
    }

    /** Adds every selectable item currently visible to the selection. */
    fun selectAllVisible() {
        val current = _state.value
        if (current.phase != CloudPickerPhase.CONTENT) return
        for (item in current.items) {
            if (item.selectable) selectedIds.add(item.id)
        }
        syncSelection()
    }

    /** Clears the selection (including items selected in other folders). */
    fun clearSelection() {
        if (selectedIds.isEmpty()) return
        selectedIds.clear()
        syncSelection()
    }

    /** Dismisses the folder-error banner without changing the current folder. */
    fun dismissFolderError() {
        if (_state.value.folderError == null) return
        _state.value = _state.value.copy(folderError = null)
    }

    /**
     * Builds the confirmed selection for the download flow, or `null` when the current state has
     * nothing selectable selected. Selected entries are ordered by their position in the tree so
     * the result is deterministic regardless of selection order.
     */
    fun confirmSelection(): CloudPickerSelection? {
        val current = _state.value
        if (current.phase != CloudPickerPhase.CONTENT) return null
        val activeLink = link ?: return null
        val tree = root ?: return null
        val selectedNodes = tree.flatten().filter { it.id in selectedIds && it.restriction == null }
        if (selectedNodes.isEmpty()) return null
        val selected = selectedNodes.map { node ->
            CloudPickerSelectedItem(
                id = node.id,
                name = node.name,
                kind = node.kind,
                sizeBytes = if (node.isFolder) node.totalSizeBytes() else node.sizeBytes,
            )
        }
        return CloudPickerSelection(
            provider = activeLink.provider,
            link = activeLink,
            rootFolderId = if (current.isSingleFileLink) null else tree.id,
            selectedItems = selected,
            selectedSizeBytes = current.selectedSizeBytes,
            isSingleFile = current.isSingleFileLink,
        )
    }

    // region loading

    private suspend fun load(link: CloudLink) {
        val provider = link.provider
        val activeResolver = dependencies.resolverFor(provider)
        if (activeResolver == null) {
            showLinkError(CloudError.UnsupportedLink(provider))
            return
        }
        resolver = activeResolver
        val authState = try {
            activeResolver.authState()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (authState == null) {
            showLinkError(CloudError.TransientFailure(provider))
            return
        }
        auth = authState
        val disabled = cloudPickerDisabledReasonFor(authState)
        if (disabled != null) {
            root = null
            currentFolder = null
            selectedIds.clear()
            _state.value = _state.value.copy(
                provider = provider,
                phase = CloudPickerPhase.DISABLED,
                disabledReason = disabled,
                error = null,
                folderError = null,
                items = emptyList(),
                currentFolderId = null,
                breadcrumbs = emptyList(),
                selectedIds = emptySet(),
                selectedSizeBytes = 0L,
                isLoadingFolder = false,
                isSingleFileLink = false,
                supportsZipArchive = false,
                incompleteFolder = false,
            )
            return
        }
        val result = try {
            activeResolver.resolve(link, authState)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            CloudResult.Failure(CloudError.TransientFailure(provider))
        }
        when (result) {
            is CloudResult.Failure -> showLinkError(result.error)
            is CloudResult.Success -> applyPlan(link, activeResolver, authState, result.value)
        }
    }

    private suspend fun applyPlan(
        link: CloudLink,
        activeResolver: CloudProviderResolver,
        authState: CloudAuthState,
        plan: CloudDownloadPlan,
    ) {
        when (plan) {
            is CloudDownloadPlan.DirectDownload -> {
                root = plan.node
                currentFolder = null
                selectedIds.clear()
                val item = plan.node.toCloudPickerItem()
                if (item.selectable) selectedIds.add(item.id)
                val size = computeSelectionSize(root)
                _state.value = _state.value.copy(
                    provider = link.provider,
                    phase = CloudPickerPhase.CONTENT,
                    currentFolderId = null,
                    breadcrumbs = emptyList(),
                    items = listOf(item),
                    selectedIds = selectedIds.toSet(),
                    selectedSizeBytes = size,
                    isLoadingFolder = false,
                    folderError = null,
                    error = null,
                    disabledReason = null,
                    isSingleFileLink = true,
                    supportsZipArchive = false,
                    incompleteFolder = false,
                )
            }
            is CloudDownloadPlan.FolderExpansion ->
                showRootFolder(link.provider, activeResolver, authState, plan.folder, supportsZip = false)
            is CloudDownloadPlan.ZipArchive ->
                showRootFolder(link.provider, activeResolver, authState, plan.folder, supportsZip = true)
        }
    }

    private suspend fun showRootFolder(
        provider: CloudProvider,
        activeResolver: CloudProviderResolver,
        authState: CloudAuthState,
        folder: CloudNode,
        supportsZip: Boolean,
    ) {
        val rootRestriction = folder.restriction
        if (rootRestriction != null) {
            showLinkError(errorForRestriction(rootRestriction, provider))
            return
        }
        root = folder
        currentFolder = folder
        selectedIds.clear()
        if (folder.children.isEmpty() && !folder.childrenLoaded) {
            _state.value = _state.value.copy(
                provider = provider,
                phase = CloudPickerPhase.CONTENT,
                currentFolderId = folder.id,
                breadcrumbs = listOf(CloudPickerCrumb(folder.id, folder.name)),
                items = emptyList(),
                selectedIds = emptySet(),
                selectedSizeBytes = 0L,
                isLoadingFolder = true,
                folderError = null,
                error = null,
                disabledReason = null,
                isSingleFileLink = false,
                supportsZipArchive = supportsZip,
                incompleteFolder = false,
            )
            val expanded = try {
                activeResolver.expandFolder(folder, authState)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                CloudResult.Failure(CloudError.TransientFailure(provider))
            }
            when (expanded) {
                is CloudResult.Failure -> showLinkError(expanded.error)
                is CloudResult.Success -> {
                    root = expanded.value
                    populate(expanded.value, expanded.value, supportsZip = supportsZip)
                }
            }
        } else {
            populate(folder, folder, supportsZip = supportsZip)
        }
    }

    private fun openFolder(folder: CloudNode) {
        val activeResolver = resolver ?: return
        val currentAuth = auth ?: return
        if (folder.restriction != null) return
        val tree = root ?: return
        folderJob?.cancel()
        folderJob = null
        if (folder.childrenLoaded || folder.children.isNotEmpty()) {
            populate(tree, folder)
            return
        }
        val previousFolder = currentFolder
        val crumbs = breadcrumbsFor(tree, folder)
        _state.value = _state.value.copy(
            currentFolderId = folder.id,
            breadcrumbs = crumbs,
            items = emptyList(),
            isLoadingFolder = true,
            incompleteFolder = false,
            folderError = null,
        )
        folderJob = viewModelScope.launch {
            val result = try {
                activeResolver.expandFolder(folder, currentAuth)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                CloudResult.Failure(CloudError.TransientFailure(folder.provider))
            }
            folderJob = null
            when (result) {
                is CloudResult.Failure -> {
                    val restore = previousFolder
                    if (restore != null) {
                        populate(
                            tree = root ?: tree,
                            folder = restore,
                            folderError = result.error,
                        )
                    } else {
                        _state.value = _state.value.copy(
                            isLoadingFolder = false,
                            folderError = result.error,
                        )
                    }
                }
                is CloudResult.Success -> {
                    val expanded = result.value
                    val base = root ?: tree
                    val updatedTree = replaceNode(base, folder.id, expanded) ?: base
                    root = updatedTree
                    populate(updatedTree, expanded, folderError = null)
                }
            }
        }
    }

    private fun populate(
        tree: CloudNode,
        folder: CloudNode,
        supportsZip: Boolean = _state.value.supportsZipArchive,
        folderError: CloudError? = null,
    ) {
        root = tree
        currentFolder = folder
        val crumbs = breadcrumbsFor(tree, folder)
        val items = CloudPickerSorter.sort(folder.children, _state.value.sort).map { it.toCloudPickerItem() }
        val phase = if (items.isEmpty()) CloudPickerPhase.EMPTY else CloudPickerPhase.CONTENT
        _state.value = _state.value.copy(
            provider = folder.provider,
            phase = phase,
            currentFolderId = folder.id,
            breadcrumbs = crumbs,
            items = items,
            selectedIds = selectedIds.toSet(),
            selectedSizeBytes = computeSelectionSize(tree),
            isLoadingFolder = false,
            folderError = folderError,
            error = null,
            disabledReason = null,
            isSingleFileLink = false,
            supportsZipArchive = supportsZip,
            incompleteFolder = !folder.childrenLoaded,
        )
    }

    private fun showLinkError(error: CloudError) {
        loadJob = null
        folderJob?.cancel()
        folderJob = null
        root = null
        currentFolder = null
        selectedIds.clear()
        _state.value = _state.value.copy(
            phase = CloudPickerPhase.ERROR,
            error = error,
            disabledReason = null,
            folderError = null,
            items = emptyList(),
            currentFolderId = null,
            breadcrumbs = emptyList(),
            selectedIds = emptySet(),
            selectedSizeBytes = 0L,
            isLoadingFolder = false,
            isSingleFileLink = false,
            supportsZipArchive = false,
            incompleteFolder = false,
        )
    }

    // endregion

    // region helpers

    private fun syncSelection() {
        val current = _state.value
        _state.value = current.copy(
            selectedIds = selectedIds.toSet(),
            selectedSizeBytes = computeSelectionSize(root),
        )
    }

    private fun computeSelectionSize(tree: CloudNode?): Long? {
        if (selectedIds.isEmpty()) return 0L
        var total = 0L
        for (id in selectedIds) {
            val node = tree?.find(id) ?: return null
            val size = if (node.isFolder) node.totalSizeBytes() else node.sizeBytes
            if (size == null) return null
            total += size
        }
        return total
    }

    private fun breadcrumbsFor(tree: CloudNode, folder: CloudNode): List<CloudPickerCrumb> {
        val path = pathTo(tree, folder.id) ?: listOf(folder)
        return path.map { CloudPickerCrumb(it.id, it.name) }
    }

    private fun pathTo(node: CloudNode, targetId: String): List<CloudNode>? {
        if (node.id == targetId) return listOf(node)
        for (child in node.children) {
            val childPath = pathTo(child, targetId)
            if (childPath != null) return listOf(node) + childPath
        }
        return null
    }

    private fun replaceNode(node: CloudNode, targetId: String, replacement: CloudNode): CloudNode? {
        if (node.id == targetId) return replacement
        var changed = false
        val children = node.children.map { child ->
            val updated = replaceNode(child, targetId, replacement)
            if (updated != null) {
                changed = true
                updated
            } else {
                child
            }
        }
        return if (changed) node.copy(children = children) else null
    }

    private fun errorForRestriction(reason: CloudRestrictionReason, provider: CloudProvider): CloudError =
        when (reason) {
            CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS -> CloudError.OwnerDisabledDownloads(provider)
            CloudRestrictionReason.RESTRICTED_FILE -> CloudError.RestrictedFile(provider)
            CloudRestrictionReason.ACCESS_DENIED -> CloudError.AccessDenied(provider)
            CloudRestrictionReason.LOCKED_VIDEO -> CloudError.LockedVideo(provider)
            CloudRestrictionReason.SIGN_IN_REQUIRED -> CloudError.SignInRequired(provider)
            CloudRestrictionReason.SESSION_EXPIRED -> CloudError.SessionExpired(provider)
            CloudRestrictionReason.UNSUPPORTED_LINK -> CloudError.UnsupportedLink(provider)
            CloudRestrictionReason.INVALID_SHARE_KEY -> CloudError.InvalidShareKey(provider)
            CloudRestrictionReason.NOT_FOUND -> CloudError.NotFound(provider)
            CloudRestrictionReason.LINK_EXPIRED -> CloudError.LinkExpired(provider)
            CloudRestrictionReason.RATE_LIMITED -> CloudError.RateLimited(provider)
            CloudRestrictionReason.QUOTA_EXCEEDED -> CloudError.QuotaExceeded(provider)
            CloudRestrictionReason.ACCOUNT_BLOCKED -> CloudError.AccountBlocked(provider)
            CloudRestrictionReason.TRANSIENT_FAILURE -> CloudError.TransientFailure(provider)
            CloudRestrictionReason.MALFORMED_RESPONSE -> CloudError.MalformedResponse(provider)
            CloudRestrictionReason.UNKNOWN -> CloudError.Unknown(provider)
        }

    // endregion

    companion object {
        /** Factory used by the NavHost wiring snippet; no Hilt self-wiring lives in this class. */
        fun factory(dependencies: CloudPickerDependencies): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    require(modelClass.isAssignableFrom(CloudPickerViewModel::class.java)) {
                        "Unknown ViewModel class: ${modelClass.name}"
                    }
                    return CloudPickerViewModel(dependencies) as T
                }
            }
    }
}
