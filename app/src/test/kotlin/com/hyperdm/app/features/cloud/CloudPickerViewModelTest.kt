package com.hyperdm.app.features.cloud

import com.google.common.truth.Truth.assertThat
import com.hyperdm.app.R
import com.hyperdm.downloads.cloud.CloudAuthState
import com.hyperdm.downloads.cloud.CloudDownloadPlan
import com.hyperdm.downloads.cloud.CloudError
import com.hyperdm.downloads.cloud.CloudFileCategory
import com.hyperdm.downloads.cloud.CloudLink
import com.hyperdm.downloads.cloud.CloudLinkForm
import com.hyperdm.downloads.cloud.CloudNode
import com.hyperdm.downloads.cloud.CloudProvider
import com.hyperdm.downloads.cloud.CloudProviderResolver
import com.hyperdm.downloads.cloud.CloudResourceKind
import com.hyperdm.downloads.cloud.CloudRestrictionReason
import com.hyperdm.downloads.cloud.CloudResult
import com.hyperdm.downloads.cloud.CloudTransferTarget
import com.hyperdm.downloads.cloud.CloudUserAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * W12-07 unit tests for [CloudPickerViewModel] (catalog 2.11.6, 2.11.7).
 *
 * The ViewModel is exercised against the real W12-01 resolver contract ([CloudProviderResolver],
 * [CloudNode], [CloudError], [CloudDownloadPlan]) with an in-memory fake resolver: no network, no
 * live Drive/Dropbox/MEGA call, no real credentials (commission decision H4).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CloudPickerViewModelTest {

    @Before
    fun setUp() {
        // viewModelScope runs on Dispatchers.Main; an eager test dispatcher runs each load inline.
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // region fixtures

    private fun fileNode(
        id: String,
        name: String,
        size: Long?,
        restriction: CloudRestrictionReason? = null,
        provider: CloudProvider = CloudProvider.GOOGLE_DRIVE,
    ) = CloudNode(
        provider = provider,
        id = id,
        name = name,
        kind = CloudResourceKind.FILE,
        sizeBytes = size,
        fileCategory = CloudFileCategory.VIDEO,
        restriction = restriction,
    )

    private fun folderNode(
        id: String,
        name: String,
        children: List<CloudNode> = emptyList(),
        childrenLoaded: Boolean = true,
        restriction: CloudRestrictionReason? = null,
        provider: CloudProvider = CloudProvider.GOOGLE_DRIVE,
    ) = CloudNode(
        provider = provider,
        id = id,
        name = name,
        kind = CloudResourceKind.FOLDER,
        children = children,
        childrenLoaded = childrenLoaded,
        restriction = restriction,
    )

    private fun driveFolderLink(resourceId: String = "folderA1"): CloudLink = CloudLink(
        provider = CloudProvider.GOOGLE_DRIVE,
        form = CloudLinkForm.GOOGLE_DRIVE_FOLDER_PATH,
        resourceId = resourceId,
        resourceKind = CloudResourceKind.FOLDER,
        shareKey = null,
        normalizedUrl = "https://drive.google.com/drive/folders/$resourceId",
    )

    private fun driveFileLink(resourceId: String = "fileB2"): CloudLink = CloudLink(
        provider = CloudProvider.GOOGLE_DRIVE,
        form = CloudLinkForm.GOOGLE_DRIVE_FILE_PATH,
        resourceId = resourceId,
        resourceKind = CloudResourceKind.FILE,
        shareKey = null,
        normalizedUrl = "https://drive.google.com/file/d/$resourceId/view",
    )

    private fun dropboxFolderLink(resourceId: String = "folderC3"): CloudLink = CloudLink(
        provider = CloudProvider.DROPBOX,
        form = CloudLinkForm.DROPBOX_SHARED_FOLDER,
        resourceId = resourceId,
        resourceKind = CloudResourceKind.FOLDER,
        shareKey = null,
        normalizedUrl = "https://www.dropbox.com/scl/fo/$resourceId",
    )

    private class FakeResolver(
        override val provider: CloudProvider,
        var auth: CloudAuthState = CloudAuthState.TokenPresent(provider),
        var authFailure: Exception? = null,
        var resolveHandler: suspend (CloudLink, CloudAuthState) -> CloudResult<CloudDownloadPlan> = { _, _ ->
            CloudResult.Failure(CloudError.UnsupportedLink(provider))
        },
    ) : CloudProviderResolver {
        var resolveCalls = 0
        var expandCalls = 0
        var lastAuthSeen: CloudAuthState? = null
        var expandHandler: suspend (CloudNode, CloudAuthState) -> CloudResult<CloudNode> = { folder, _ ->
            CloudResult.Success(folder)
        }

        override suspend fun authState(): CloudAuthState {
            authFailure?.let { throw it }
            return auth
        }

        override suspend fun resolve(
            link: CloudLink,
            auth: CloudAuthState,
        ): CloudResult<CloudDownloadPlan> {
            resolveCalls++
            lastAuthSeen = auth
            return resolveHandler(link, auth)
        }

        override suspend fun expandFolder(
            folder: CloudNode,
            auth: CloudAuthState,
        ): CloudResult<CloudNode> {
            expandCalls++
            return expandHandler(folder, auth)
        }
    }

    private fun viewModelFor(resolver: CloudProviderResolver): CloudPickerViewModel =
        CloudPickerViewModel(CloudPickerDependencies.of(resolver))

    private fun loadedFolderViewModel(
        folder: CloudNode,
        link: CloudLink = driveFolderLink(),
        provider: CloudProvider = CloudProvider.GOOGLE_DRIVE,
    ): Pair<CloudPickerViewModel, FakeResolver> {
        val resolver = FakeResolver(
            provider = provider,
            resolveHandler = { _, _ -> CloudResult.Success(CloudDownloadPlan.FolderExpansion(link, folder)) },
        )
        val viewModel = viewModelFor(resolver)
        viewModel.open(link)
        return viewModel to resolver
    }

    // endregion

    // region loading

    @Test
    fun `opens a Drive folder link and shows folders first then sorted files`() {
        val root = folderNode(
            "root",
            "Shared",
            children = listOf(
                fileNode("f2", "b.mp4", 20L),
                folderNode("d1", "Sub", childrenLoaded = false),
                fileNode("f1", "a.mp4", 10L),
                fileNode("f3", "C.mp4", 30L),
            ),
        )
        val (viewModel, resolver) = loadedFolderViewModel(root)
        val state = viewModel.state.value

        assertThat(resolver.resolveCalls).isEqualTo(1)
        assertThat(state.phase).isEqualTo(CloudPickerPhase.CONTENT)
        assertThat(state.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
        assertThat(state.items.map { it.name }).containsExactly("Sub", "a.mp4", "b.mp4", "C.mp4").inOrder()
        assertThat(state.breadcrumbs).containsExactly(CloudPickerCrumb("root", "Shared"))
        assertThat(state.currentFolderId).isEqualTo("root")
        assertThat(state.isSingleFileLink).isFalse()
        assertThat(state.supportsZipArchive).isFalse()
        assertThat(state.incompleteFolder).isFalse()
        assertThat(state.selectedCount).isEqualTo(0)
        assertThat(state.selectedSizeBytes).isEqualTo(0L)
        assertThat(state.isBusy).isFalse()
        assertThat(state.isOwnerDisabled).isFalse()
    }

    @Test
    fun `a loaded empty folder is an honest empty state`() {
        val (viewModel, _) = loadedFolderViewModel(folderNode("root", "Empty"))
        val state = viewModel.state.value

        assertThat(state.phase).isEqualTo(CloudPickerPhase.EMPTY)
        assertThat(state.items).isEmpty()
        assertThat(state.incompleteFolder).isFalse()
        assertThat(state.canConfirm).isFalse()
    }

    @Test
    fun `an unloaded root folder is expanded once through expandFolder`() {
        val loaded = folderNode(
            "root",
            "Shared",
            children = listOf(fileNode("f1", "a.mp4", 10L)),
        )
        val pending = folderNode("root", "Shared", children = emptyList(), childrenLoaded = false)
        val resolver = FakeResolver(
            provider = CloudProvider.GOOGLE_DRIVE,
            resolveHandler = { _, _ ->
                CloudResult.Success(CloudDownloadPlan.FolderExpansion(driveFolderLink(), pending))
            },
        )
        resolver.expandHandler = { _, _ -> CloudResult.Success(loaded) }
        val viewModel = viewModelFor(resolver)

        viewModel.open(driveFolderLink())
        val state = viewModel.state.value

        assertThat(resolver.expandCalls).isEqualTo(1)
        assertThat(state.phase).isEqualTo(CloudPickerPhase.CONTENT)
        assertThat(state.items.map { it.id }).containsExactly("f1")
        assertThat(state.isLoadingFolder).isFalse()
    }

    @Test
    fun `a root folder whose expansion fails shows the typed error`() {
        val pending = folderNode("root", "Shared", children = emptyList(), childrenLoaded = false)
        val resolver = FakeResolver(
            provider = CloudProvider.GOOGLE_DRIVE,
            resolveHandler = { _, _ ->
                CloudResult.Success(CloudDownloadPlan.FolderExpansion(driveFolderLink(), pending))
            },
        )
        resolver.expandHandler = { _, _ ->
            CloudResult.Failure(CloudError.RateLimited(CloudProvider.GOOGLE_DRIVE, retryAfterSeconds = 30L))
        }
        val viewModel = viewModelFor(resolver)

        viewModel.open(driveFolderLink())
        val state = viewModel.state.value

        assertThat(state.phase).isEqualTo(CloudPickerPhase.ERROR)
        assertThat(state.error).isInstanceOf(CloudError.RateLimited::class.java)
        assertThat(state.canRetry).isTrue()
        assertThat(cloudPickerMessageRes(state.error!!)).isEqualTo(R.string.cloud_picker_notice_rate_limited)
    }

    @Test
    fun `opening the same link while loaded does not resolve again`() {
        val (viewModel, resolver) = loadedFolderViewModel(
            folderNode("root", "Shared", children = listOf(fileNode("f1", "a.mp4", 10L))),
        )
        viewModel.open(driveFolderLink())
        viewModel.open(driveFolderLink())
        assertThat(resolver.resolveCalls).isEqualTo(1)
    }

    @Test
    fun `opening a different link resets selection and sort`() {
        val rootA = folderNode(
            "rootA",
            "A",
            children = listOf(fileNode("a1", "one.mp4", 10L), fileNode("a2", "two.mp4", 20L)),
        )
        val rootB = folderNode("rootB", "B", children = listOf(fileNode("b1", "bee.mp4", 5L)))
        val linkA = driveFolderLink("folderA1")
        val linkB = driveFolderLink("folderB1")
        val resolver = FakeResolver(
            provider = CloudProvider.GOOGLE_DRIVE,
            resolveHandler = { link, _ ->
                val root = if (link.resourceId == linkA.resourceId) rootA else rootB
                CloudResult.Success(CloudDownloadPlan.FolderExpansion(link, root))
            },
        )
        val viewModel = viewModelFor(resolver)

        viewModel.open(linkA)
        viewModel.toggleSelection("a1")
        viewModel.setSort(CloudPickerSort.SIZE_DESCENDING)
        assertThat(viewModel.state.value.sort).isEqualTo(CloudPickerSort.SIZE_DESCENDING)
        assertThat(viewModel.state.value.selectedIds).containsExactly("a1")

        viewModel.open(linkB)
        val state = viewModel.state.value
        assertThat(resolver.resolveCalls).isEqualTo(2)
        assertThat(state.sort).isEqualTo(CloudPickerSort.NAME_ASCENDING)
        assertThat(state.selectedIds).isEmpty()
        assertThat(state.items.map { it.id }).containsExactly("b1")
        assertThat(state.currentFolderId).isEqualTo("rootB")
    }

    // endregion

    // region disabled and error states

    @Test
    fun `a signed-out provider shows the disabled state without calling the resolver`() {
        val resolver = FakeResolver(
            provider = CloudProvider.GOOGLE_DRIVE,
            auth = CloudAuthState.SignedOut(CloudProvider.GOOGLE_DRIVE),
        )
        val viewModel = viewModelFor(resolver)

        viewModel.open(driveFolderLink())
        val state = viewModel.state.value

        assertThat(resolver.resolveCalls).isEqualTo(0)
        assertThat(state.phase).isEqualTo(CloudPickerPhase.DISABLED)
        assertThat(state.disabledReason).isEqualTo(CloudPickerDisabledReason.SIGNED_OUT)
        assertThat(state.items).isEmpty()
        assertThat(state.canConfirm).isFalse()
        assertThat(state.canRetry).isTrue()
        assertThat(state.disabledReason!!.promptsSignIn).isTrue()
        assertThat(cloudPickerDisabledMessageRes(state.disabledReason!!))
            .isEqualTo(R.string.cloud_picker_disabled_signed_out)
    }

    @Test
    fun `a blocked account shows the blocked state and never prompts to sign in`() {
        val resolver = FakeResolver(
            provider = CloudProvider.MEGA,
            auth = CloudAuthState.Blocked(CloudProvider.MEGA),
        )
        val link = CloudLink(
            provider = CloudProvider.MEGA,
            form = CloudLinkForm.MEGA_FOLDER,
            resourceId = "megaFolder1",
            resourceKind = CloudResourceKind.FOLDER,
            shareKey = null,
            normalizedUrl = "https://mega.nz/folder/megaFolder1",
        )
        val viewModel = viewModelFor(resolver)

        viewModel.open(link)
        val state = viewModel.state.value

        assertThat(resolver.resolveCalls).isEqualTo(0)
        assertThat(state.phase).isEqualTo(CloudPickerPhase.DISABLED)
        assertThat(state.disabledReason).isEqualTo(CloudPickerDisabledReason.ACCOUNT_BLOCKED)
        assertThat(state.disabledReason!!.promptsSignIn).isFalse()
        assertThat(state.disabledReason!!.userAction).isNotEqualTo(CloudUserAction.SIGN_IN)
        assertThat(cloudPickerDisabledMessageRes(state.disabledReason!!))
            .isEqualTo(R.string.cloud_picker_disabled_account_blocked)
    }

    @Test
    fun `an expired session without refresh is disabled with a sign-in remedy`() {
        val resolver = FakeResolver(
            provider = CloudProvider.DROPBOX,
            auth = CloudAuthState.Expired(CloudProvider.DROPBOX, canRefresh = false),
        )
        val viewModel = viewModelFor(resolver)

        viewModel.open(dropboxFolderLink())
        val state = viewModel.state.value

        assertThat(resolver.resolveCalls).isEqualTo(0)
        assertThat(state.phase).isEqualTo(CloudPickerPhase.DISABLED)
        assertThat(state.disabledReason)
            .isEqualTo(CloudPickerDisabledReason.SESSION_EXPIRED_REFRESH_UNAVAILABLE)
        assertThat(state.disabledReason!!.promptsSignIn).isTrue()
    }

    @Test
    fun `an expired session that can refresh still resolves with the expired snapshot`() {
        val provider = CloudProvider.DROPBOX
        val link = dropboxFolderLink()
        val root = folderNode(
            "root",
            "Shared",
            children = listOf(fileNode("d1", "clip.mp4", 12L, provider = provider)),
            provider = provider,
        )
        val resolver = FakeResolver(
            provider = provider,
            auth = CloudAuthState.Expired(provider, canRefresh = true),
            resolveHandler = { _, _ -> CloudResult.Success(CloudDownloadPlan.FolderExpansion(link, root)) },
        )
        val viewModel = viewModelFor(resolver)

        viewModel.open(link)
        val state = viewModel.state.value

        assertThat(resolver.resolveCalls).isEqualTo(1)
        assertThat(resolver.lastAuthSeen).isInstanceOf(CloudAuthState.Expired::class.java)
        assertThat(state.phase).isEqualTo(CloudPickerPhase.CONTENT)
        assertThat(state.items.map { it.id }).containsExactly("d1")
    }

    @Test
    fun `owner disabled error is shown honestly and offers no retry or sign-in`() {
        val resolver = FakeResolver(
            provider = CloudProvider.GOOGLE_DRIVE,
            resolveHandler = { _, _ ->
                CloudResult.Failure(CloudError.OwnerDisabledDownloads(CloudProvider.GOOGLE_DRIVE))
            },
        )
        val viewModel = viewModelFor(resolver)

        viewModel.open(driveFileLink())
        val state = viewModel.state.value

        assertThat(state.phase).isEqualTo(CloudPickerPhase.ERROR)
        assertThat(state.isOwnerDisabled).isTrue()
        assertThat(state.canRetry).isFalse()
        assertThat(state.error!!.promptsSignIn).isFalse()
        assertThat(state.error!!.userAction).isEqualTo(CloudUserAction.CONTACT_OWNER)
        assertThat(cloudPickerMessageRes(state.error!!))
            .isEqualTo(R.string.cloud_picker_notice_owner_disabled)
        assertThat(cloudPickerActionHintRes(state.error!!.userAction))
            .isEqualTo(R.string.cloud_picker_action_contact_owner)
    }

    @Test
    fun `restricted file error is shown honestly and offers no retry`() {
        val resolver = FakeResolver(
            provider = CloudProvider.GOOGLE_DRIVE,
            resolveHandler = { _, _ ->
                CloudResult.Failure(CloudError.RestrictedFile(CloudProvider.GOOGLE_DRIVE))
            },
        )
        val viewModel = viewModelFor(resolver)

        viewModel.open(driveFileLink())
        val state = viewModel.state.value

        assertThat(state.phase).isEqualTo(CloudPickerPhase.ERROR)
        assertThat(state.isOwnerDisabled).isFalse()
        assertThat(state.canRetry).isFalse()
        assertThat(cloudPickerMessageRes(state.error!!))
            .isEqualTo(R.string.cloud_picker_notice_restricted_file)
        assertThat(cloudPickerActionHintRes(state.error!!.userAction))
            .isEqualTo(R.string.cloud_picker_action_request_access)
    }

    @Test
    fun `a rate-limited error is retryable and retry reloads the link`() {
        val root = folderNode("root", "Shared", children = listOf(fileNode("f1", "a.mp4", 10L)))
        val link = driveFolderLink()
        var firstAttempt = true
        val resolver = FakeResolver(
            provider = CloudProvider.GOOGLE_DRIVE,
            resolveHandler = { _, _ ->
                if (firstAttempt) {
                    firstAttempt = false
                    CloudResult.Failure(CloudError.RateLimited(CloudProvider.GOOGLE_DRIVE, retryAfterSeconds = 5L))
                } else {
                    CloudResult.Success(CloudDownloadPlan.FolderExpansion(link, root))
                }
            },
        )
        val viewModel = viewModelFor(resolver)

        viewModel.open(link)
        assertThat(viewModel.state.value.phase).isEqualTo(CloudPickerPhase.ERROR)
        assertThat(viewModel.state.value.canRetry).isTrue()

        viewModel.retry()
        val state = viewModel.state.value
        assertThat(resolver.resolveCalls).isEqualTo(2)
        assertThat(state.phase).isEqualTo(CloudPickerPhase.CONTENT)
        assertThat(state.error).isNull()
        assertThat(state.items.map { it.id }).containsExactly("f1")
    }

    @Test
    fun `opening the same link again after an error reloads it`() {
        val root = folderNode("root", "Shared", children = listOf(fileNode("f1", "a.mp4", 10L)))
        val link = driveFolderLink()
        var attempt = 0
        val resolver = FakeResolver(
            provider = CloudProvider.GOOGLE_DRIVE,
            resolveHandler = { _, _ ->
                attempt++
                if (attempt == 1) {
                    CloudResult.Failure(CloudError.TransientFailure(CloudProvider.GOOGLE_DRIVE))
                } else {
                    CloudResult.Success(CloudDownloadPlan.FolderExpansion(link, root))
                }
            },
        )
        val viewModel = viewModelFor(resolver)

        viewModel.open(link)
        assertThat(viewModel.state.value.phase).isEqualTo(CloudPickerPhase.ERROR)
        viewModel.open(link)
        assertThat(resolver.resolveCalls).isEqualTo(2)
        assertThat(viewModel.state.value.phase).isEqualTo(CloudPickerPhase.CONTENT)
    }

    @Test
    fun `a missing resolver is reported as an unsupported link`() {
        val viewModel = CloudPickerViewModel(
            CloudPickerDependencies(CloudPickerResolverProvider { null }),
        )

        viewModel.open(driveFolderLink())
        val state = viewModel.state.value

        assertThat(state.phase).isEqualTo(CloudPickerPhase.ERROR)
        assertThat(state.error).isInstanceOf(CloudError.UnsupportedLink::class.java)
        assertThat(state.canRetry).isFalse()
        assertThat(cloudPickerMessageRes(state.error!!))
            .isEqualTo(R.string.cloud_picker_notice_unsupported_link)
    }

    @Test
    fun `a failing auth read is reported as a retryable transient failure`() {
        val resolver = FakeResolver(
            provider = CloudProvider.GOOGLE_DRIVE,
            authFailure = IllegalStateException("token store unavailable"),
        )
        val viewModel = viewModelFor(resolver)

        viewModel.open(driveFolderLink())
        val state = viewModel.state.value

        assertThat(state.phase).isEqualTo(CloudPickerPhase.ERROR)
        assertThat(state.error).isInstanceOf(CloudError.TransientFailure::class.java)
        assertThat(state.canRetry).isTrue()
        assertThat(resolver.resolveCalls).isEqualTo(0)
    }

    @Test
    fun `an expanded resolver that throws is mapped to a typed transient failure`() {
        val resolver = FakeResolver(
            provider = CloudProvider.GOOGLE_DRIVE,
            resolveHandler = { _, _ -> throw IllegalStateException("transport bug") },
        )
        val viewModel = viewModelFor(resolver)

        viewModel.open(driveFolderLink())
        val state = viewModel.state.value

        assertThat(state.phase).isEqualTo(CloudPickerPhase.ERROR)
        assertThat(state.error).isInstanceOf(CloudError.TransientFailure::class.java)
    }

    // endregion

    // region selection

    @Test
    fun `restricted items are visible but can never be selected`() {
        val root = folderNode(
            "root",
            "Shared",
            children = listOf(
                fileNode("ok", "ok.mp4", 10L),
                fileNode(
                    "restricted",
                    "restricted.mp4",
                    99L,
                    restriction = CloudRestrictionReason.RESTRICTED_FILE,
                ),
                fileNode(
                    "ownerDisabled",
                    "owner.mp4",
                    99L,
                    restriction = CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS,
                ),
            ),
        )
        val (viewModel, _) = loadedFolderViewModel(root)
        val items = viewModel.state.value.items

        assertThat(items.map { it.id }).containsExactly("ok", "ownerDisabled", "restricted")
        assertThat(items.first { it.id == "restricted" }.selectable).isFalse()
        assertThat(items.first { it.id == "ownerDisabled" }.selectable).isFalse()
        assertThat(items.first { it.id == "ownerDisabled" }.restriction)
            .isEqualTo(CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS)

        viewModel.toggleSelection("restricted")
        viewModel.toggleSelection("ownerDisabled")
        assertThat(viewModel.state.value.selectedIds).isEmpty()
        assertThat(viewModel.state.value.canConfirm).isFalse()

        viewModel.toggleSelection("ok")
        assertThat(viewModel.state.value.selectedIds).containsExactly("ok")
        assertThat(viewModel.state.value.selectedSizeBytes).isEqualTo(10L)
    }

    @Test
    fun `multi-select toggles items and tracks the selected size`() {
        val root = folderNode(
            "root",
            "Shared",
            children = listOf(
                fileNode("f1", "a.mp4", 10L),
                fileNode("f2", "b.mp4", 20L),
                fileNode("f3", "c.mp4", 30L),
            ),
        )
        val (viewModel, _) = loadedFolderViewModel(root)

        viewModel.toggleSelection("f1")
        viewModel.toggleSelection("f3")
        var state = viewModel.state.value
        assertThat(state.selectedIds).containsExactly("f1", "f3")
        assertThat(state.selectedCount).isEqualTo(2)
        assertThat(state.selectedSizeBytes).isEqualTo(40L)
        assertThat(state.canConfirm).isTrue()

        viewModel.toggleSelection("f1")
        state = viewModel.state.value
        assertThat(state.selectedIds).containsExactly("f3")
        assertThat(state.selectedSizeBytes).isEqualTo(30L)
    }

    @Test
    fun `a selected folder counts its resolved total size and unknown sizes stay unknown`() {
        val folder = folderNode(
            "sub",
            "Sub",
            children = listOf(fileNode("s1", "s1.mp4", 7L), fileNode("s2", "s2.mp4", 8L)),
        )
        val root = folderNode(
            "root",
            "Shared",
            children = listOf(folder, fileNode("unknown", "stream.mp4", null)),
        )
        val (viewModel, _) = loadedFolderViewModel(root)

        viewModel.toggleSelection("sub")
        assertThat(viewModel.state.value.selectedSizeBytes).isEqualTo(15L)

        viewModel.toggleSelection("unknown")
        assertThat(viewModel.state.value.selectedIds).containsExactly("sub", "unknown")
        assertThat(viewModel.state.value.selectedSizeBytes).isNull()
    }

    @Test
    fun `sorting by name and size preserves the selection`() {
        val root = folderNode(
            "root",
            "Shared",
            children = listOf(
                fileNode("f1", "a.mp4", 10L),
                fileNode("f2", "b.mp4", 20L),
                fileNode("f3", "c.mp4", 300L),
            ),
        )
        val (viewModel, _) = loadedFolderViewModel(root)

        viewModel.toggleSelection("f1")
        viewModel.toggleSelection("f3")
        val selectedBefore = viewModel.state.value.selectedIds

        viewModel.setSort(CloudPickerSort.SIZE_DESCENDING)
        var state = viewModel.state.value
        assertThat(state.sort).isEqualTo(CloudPickerSort.SIZE_DESCENDING)
        assertThat(state.items.map { it.id }).containsExactly("f3", "f2", "f1").inOrder()
        assertThat(state.selectedIds).isEqualTo(selectedBefore)
        assertThat(state.selectedSizeBytes).isEqualTo(310L)
        assertThat(state.canConfirm).isTrue()

        viewModel.setSort(CloudPickerSort.SIZE_ASCENDING)
        state = viewModel.state.value
        assertThat(state.items.map { it.id }).containsExactly("f1", "f2", "f3").inOrder()
        assertThat(state.selectedIds).isEqualTo(selectedBefore)

        viewModel.setSort(CloudPickerSort.NAME_DESCENDING)
        state = viewModel.state.value
        assertThat(state.items.map { it.id }).containsExactly("f3", "f2", "f1").inOrder()
        assertThat(state.selectedIds).isEqualTo(selectedBefore)

        viewModel.setSort(CloudPickerSort.NAME_ASCENDING)
        state = viewModel.state.value
        assertThat(state.items.map { it.id }).containsExactly("f1", "f2", "f3").inOrder()
        assertThat(state.selectedIds).isEqualTo(selectedBefore)
    }

    @Test
    fun `select all visible only selects selectable visible items and clear empties everything`() {
        val root = folderNode(
            "root",
            "Shared",
            children = listOf(
                fileNode("f1", "a.mp4", 10L),
                fileNode("r1", "r.mp4", 5L, restriction = CloudRestrictionReason.RESTRICTED_FILE),
                fileNode("f2", "b.mp4", 20L),
            ),
        )
        val (viewModel, _) = loadedFolderViewModel(root)

        assertThat(viewModel.state.value.canSelectAll).isTrue()
        viewModel.selectAllVisible()
        assertThat(viewModel.state.value.selectedIds).containsExactly("f1", "f2")
        assertThat(viewModel.state.value.selectedSizeBytes).isEqualTo(30L)
        assertThat(viewModel.state.value.canSelectAll).isFalse()

        viewModel.clearSelection()
        assertThat(viewModel.state.value.selectedIds).isEmpty()
        assertThat(viewModel.state.value.selectedSizeBytes).isEqualTo(0L)
        assertThat(viewModel.state.value.canConfirm).isFalse()
    }

    @Test
    fun `confirming without a selection returns null`() {
        val (viewModel, _) = loadedFolderViewModel(
            folderNode("root", "Shared", children = listOf(fileNode("f1", "a.mp4", 10L))),
        )
        assertThat(viewModel.confirmSelection()).isNull()
    }

    @Test
    fun `confirming returns the selected items in tree order with safe metadata`() {
        val root = folderNode(
            "root",
            "Shared",
            children = listOf(
                fileNode("f1", "a.mp4", 10L),
                fileNode("f2", "b.mp4", 20L),
                fileNode("f3", "c.mp4", 30L),
            ),
        )
        val (viewModel, _) = loadedFolderViewModel(root)

        viewModel.toggleSelection("f3")
        viewModel.toggleSelection("f1")
        val selection = viewModel.confirmSelection()

        assertThat(selection).isNotNull()
        assertThat(selection!!.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
        assertThat(selection.rootFolderId).isEqualTo("root")
        assertThat(selection.isSingleFile).isFalse()
        assertThat(selection.selectedIds).containsExactly("f1", "f3").inOrder()
        assertThat(selection.selectedItems.map { it.name }).containsExactly("a.mp4", "c.mp4").inOrder()
        assertThat(selection.selectedSizeBytes).isEqualTo(40L)
        assertThat(selection.link).isEqualTo(driveFolderLink())
        assertThat(selection.toString()).doesNotContain("drive.google.com")
    }

    // endregion

    // region navigation

    @Test
    fun `selection survives folder navigation and breadcrumb jumps`() {
        val sub = folderNode(
            "sub",
            "Sub",
            children = listOf(fileNode("s1", "sub-file.mp4", 5L)),
        )
        val root = folderNode(
            "root",
            "Shared",
            children = listOf(sub, fileNode("r1", "root-file.mp4", 10L)),
        )
        val (viewModel, _) = loadedFolderViewModel(root)

        viewModel.toggleSelection("r1")
        viewModel.navigateInto("sub")

        var state = viewModel.state.value
        assertThat(state.currentFolderId).isEqualTo("sub")
        assertThat(state.breadcrumbs).containsExactly(
            CloudPickerCrumb("root", "Shared"),
            CloudPickerCrumb("sub", "Sub"),
        ).inOrder()
        assertThat(state.items.map { it.id }).containsExactly("s1")
        assertThat(state.selectedIds).containsExactly("r1")
        assertThat(state.canConfirm).isTrue()

        viewModel.toggleSelection("s1")
        state = viewModel.state.value
        assertThat(state.selectedIds).containsExactly("r1", "s1")
        assertThat(state.selectedSizeBytes).isEqualTo(15L)

        viewModel.navigateUp()
        state = viewModel.state.value
        assertThat(state.currentFolderId).isEqualTo("root")
        assertThat(state.breadcrumbs).containsExactly(CloudPickerCrumb("root", "Shared"))
        assertThat(state.items.map { it.id }).containsExactly("sub", "r1").inOrder()
        assertThat(state.selectedIds).containsExactly("r1", "s1")

        viewModel.navigateTo("sub")
        state = viewModel.state.value
        assertThat(state.currentFolderId).isEqualTo("sub")
        assertThat(state.items.map { it.id }).containsExactly("s1")

        val selection = viewModel.confirmSelection()
        assertThat(selection!!.selectedIds).containsExactly("s1", "r1").inOrder()
    }

    @Test
    fun `navigateUp at the root does nothing`() {
        val (viewModel, _) = loadedFolderViewModel(
            folderNode("root", "Shared", children = listOf(fileNode("f1", "a.mp4", 10L))),
        )
        viewModel.navigateUp()
        assertThat(viewModel.state.value.currentFolderId).isEqualTo("root")
        assertThat(viewModel.state.value.breadcrumbs).hasSize(1)
    }

    @Test
    fun `a lazy folder loads through expandFolder and shows its children`() {
        val lazyFolder = folderNode("lazy", "Lazy", children = emptyList(), childrenLoaded = false)
        val root = folderNode(
            "root",
            "Shared",
            children = listOf(lazyFolder, fileNode("f1", "root-file.mp4", 10L)),
        )
        val resolver = FakeResolver(
            provider = CloudProvider.GOOGLE_DRIVE,
            resolveHandler = { _, _ ->
                CloudResult.Success(CloudDownloadPlan.FolderExpansion(driveFolderLink(), root))
            },
        )
        resolver.expandHandler = { folder, _ ->
            CloudResult.Success(
                folder.copy(
                    children = listOf(fileNode("deep", "deep.mp4", 8L)),
                    childrenLoaded = true,
                ),
            )
        }
        val viewModel = viewModelFor(resolver)

        viewModel.open(driveFolderLink())
        viewModel.navigateInto("lazy")
        val state = viewModel.state.value

        assertThat(resolver.expandCalls).isEqualTo(1)
        assertThat(state.currentFolderId).isEqualTo("lazy")
        assertThat(state.breadcrumbs.map { it.id }).containsExactly("root", "lazy").inOrder()
        assertThat(state.items.map { it.id }).containsExactly("deep")
        assertThat(state.isLoadingFolder).isFalse()
        assertThat(state.folderError).isNull()

        // Returning to the root uses the cached, now-expanded tree without another resolver call.
        viewModel.navigateUp()
        assertThat(resolver.expandCalls).isEqualTo(1)
        assertThat(viewModel.state.value.items.map { it.id }).containsExactly("lazy", "f1").inOrder()
    }

    @Test
    fun `a failing lazy folder keeps the previous folder visible with a dismissible error`() {
        val lazyFolder = folderNode("lazy", "Lazy", children = emptyList(), childrenLoaded = false)
        val root = folderNode(
            "root",
            "Shared",
            children = listOf(lazyFolder, fileNode("f1", "root-file.mp4", 10L)),
        )
        val resolver = FakeResolver(
            provider = CloudProvider.GOOGLE_DRIVE,
            resolveHandler = { _, _ ->
                CloudResult.Success(CloudDownloadPlan.FolderExpansion(driveFolderLink(), root))
            },
        )
        resolver.expandHandler = { _, _ ->
            CloudResult.Failure(CloudError.AccessDenied(CloudProvider.GOOGLE_DRIVE, httpStatus = 403))
        }
        val viewModel = viewModelFor(resolver)

        viewModel.open(driveFolderLink())
        viewModel.toggleSelection("f1")
        viewModel.navigateInto("lazy")
        val state = viewModel.state.value

        assertThat(resolver.expandCalls).isEqualTo(1)
        assertThat(state.phase).isEqualTo(CloudPickerPhase.CONTENT)
        assertThat(state.isLoadingFolder).isFalse()
        assertThat(state.folderError).isInstanceOf(CloudError.AccessDenied::class.java)
        assertThat(cloudPickerMessageRes(state.folderError!!))
            .isEqualTo(R.string.cloud_picker_notice_access_denied)
        assertThat(state.currentFolderId).isEqualTo("root")
        assertThat(state.items.map { it.id }).containsExactly("lazy", "f1").inOrder()
        assertThat(state.selectedIds).containsExactly("f1")

        viewModel.dismissFolderError()
        assertThat(viewModel.state.value.folderError).isNull()
    }

    @Test
    fun `restricted folders are listed but cannot be opened or selected`() {
        val blockedFolder = folderNode(
            "blocked",
            "Blocked",
            children = listOf(fileNode("hidden", "hidden.mp4", 1L)),
            restriction = CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS,
        )
        val root = folderNode(
            "root",
            "Shared",
            children = listOf(blockedFolder, fileNode("f1", "a.mp4", 10L)),
        )
        val resolver = FakeResolver(
            provider = CloudProvider.GOOGLE_DRIVE,
            resolveHandler = { _, _ ->
                CloudResult.Success(CloudDownloadPlan.FolderExpansion(driveFolderLink(), root))
            },
        )
        val viewModel = viewModelFor(resolver)

        viewModel.open(driveFolderLink())
        val blockedItem = viewModel.state.value.items.first { it.id == "blocked" }
        assertThat(blockedItem.isRestricted).isTrue()
        assertThat(blockedItem.selectable).isFalse()
        assertThat(blockedItem.restriction).isEqualTo(CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS)

        viewModel.navigateInto("blocked")
        viewModel.toggleSelection("blocked")
        val state = viewModel.state.value
        assertThat(resolver.expandCalls).isEqualTo(0)
        assertThat(state.currentFolderId).isEqualTo("root")
        assertThat(state.selectedIds).isEmpty()
    }

    // endregion

    // region plan shapes

    @Test
    fun `a single-file direct download link is preselected and confirms as a single file`() {
        val link = driveFileLink()
        val node = fileNode("fileB2", "movie.mp4", 1_234L)
        val target = CloudTransferTarget(
            provider = CloudProvider.GOOGLE_DRIVE,
            nodeId = node.id,
            fileName = node.name,
            url = "https://drive.example.invalid/download/fileB2",
            sizeBytes = node.sizeBytes,
            requiresBearerAuth = true,
        )
        val resolver = FakeResolver(
            provider = CloudProvider.GOOGLE_DRIVE,
            resolveHandler = { _, _ ->
                CloudResult.Success(CloudDownloadPlan.DirectDownload(link, node, target))
            },
        )
        val viewModel = viewModelFor(resolver)

        viewModel.open(link)
        val state = viewModel.state.value

        assertThat(state.phase).isEqualTo(CloudPickerPhase.CONTENT)
        assertThat(state.isSingleFileLink).isTrue()
        assertThat(state.items.map { it.id }).containsExactly("fileB2")
        assertThat(state.selectedIds).containsExactly("fileB2")
        assertThat(state.selectedSizeBytes).isEqualTo(1_234L)
        assertThat(state.canConfirm).isTrue()

        viewModel.setSort(CloudPickerSort.SIZE_DESCENDING)
        assertThat(viewModel.state.value.items.map { it.id }).containsExactly("fileB2")

        val selection = viewModel.confirmSelection()
        assertThat(selection).isNotNull()
        assertThat(selection!!.isSingleFile).isTrue()
        assertThat(selection.rootFolderId).isNull()
        assertThat(selection.selectedIds).containsExactly("fileB2")
        assertThat(selection.selectedItems.single().name).isEqualTo("movie.mp4")
    }

    @Test
    fun `a Dropbox zip archive plan exposes the zip hint`() {
        val link = dropboxFolderLink()
        val folder = folderNode(
            "root",
            "Shared",
            children = listOf(fileNode("d1", "clip.mp4", 12L, provider = CloudProvider.DROPBOX)),
            provider = CloudProvider.DROPBOX,
        )
        val target = CloudTransferTarget(
            provider = CloudProvider.DROPBOX,
            nodeId = folder.id,
            fileName = "Shared.zip",
            url = "https://dropbox.example.invalid/zip/root",
            relativePath = null,
            requiresBearerAuth = true,
        )
        val plan = CloudDownloadPlan.ZipArchive(
            link = link,
            folder = folder,
            archiveFileName = "Shared.zip",
            target = target,
        )
        val resolver = FakeResolver(
            provider = CloudProvider.DROPBOX,
            resolveHandler = { _, _ -> CloudResult.Success(plan) },
        )
        val viewModel = viewModelFor(resolver)

        viewModel.open(link)
        val state = viewModel.state.value

        assertThat(state.phase).isEqualTo(CloudPickerPhase.CONTENT)
        assertThat(state.supportsZipArchive).isTrue()
        assertThat(state.isSingleFileLink).isFalse()
        assertThat(state.items.map { it.id }).containsExactly("d1")
    }

    @Test
    fun `a folder plan with unloaded children marks the listing incomplete`() {
        val root = folderNode(
            "root",
            "Shared",
            children = listOf(fileNode("f1", "a.mp4", 10L)),
            childrenLoaded = false,
        )
        val (viewModel, _) = loadedFolderViewModel(root)
        assertThat(viewModel.state.value.incompleteFolder).isTrue()
    }

    // endregion

    // region privacy

    @Test
    fun `picker state never carries the link url or its share key`() {
        val link = CloudLink(
            provider = CloudProvider.GOOGLE_DRIVE,
            form = CloudLinkForm.GOOGLE_DRIVE_FOLDER_PATH,
            resourceId = "folderSecret1",
            resourceKind = CloudResourceKind.FOLDER,
            shareKey = "SECRET-SHARE-KEY",
            normalizedUrl = "https://drive.google.com/drive/folders/folderSecret1",
        )
        val root = folderNode("root", "Shared", children = listOf(fileNode("f1", "a.mp4", 10L)))
        val resolver = FakeResolver(
            provider = CloudProvider.GOOGLE_DRIVE,
            resolveHandler = { _, _ -> CloudResult.Success(CloudDownloadPlan.FolderExpansion(link, root)) },
        )
        val viewModel = viewModelFor(resolver)

        viewModel.open(link)
        val state = viewModel.state.value
        val text = state.toString()

        assertThat(text).doesNotContain("SECRET-SHARE-KEY")
        assertThat(text).doesNotContain("drive.google.com")
        // The state carries only ids, names and typed errors, never URL/key material.
        assertThat(state.items.single().name).isEqualTo("a.mp4")
        viewModel.toggleSelection("f1")
        assertThat(viewModel.state.value.toString()).doesNotContain("SECRET-SHARE-KEY")
    }

    // endregion
}
