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
import com.hyperdm.downloads.cloud.CloudUserAction
import org.junit.Test

/**
 * W12-07 unit tests for the Cloud Picker UI models (catalog 2.11.6, 2.11.7).
 * Pure JVM: no Android framework, no network, no credentials.
 */
class CloudPickerModelsTest {

    private fun file(
        id: String,
        name: String,
        size: Long?,
        restriction: CloudRestrictionReason? = null,
        category: CloudFileCategory = CloudFileCategory.OTHER,
    ) = CloudNode(
        provider = CloudProvider.GOOGLE_DRIVE,
        id = id,
        name = name,
        kind = CloudResourceKind.FILE,
        sizeBytes = size,
        fileCategory = category,
        restriction = restriction,
    )

    private fun folder(
        id: String,
        name: String,
        children: List<CloudNode> = emptyList(),
        childrenLoaded: Boolean = true,
        restriction: CloudRestrictionReason? = null,
    ) = CloudNode(
        provider = CloudProvider.GOOGLE_DRIVE,
        id = id,
        name = name,
        kind = CloudResourceKind.FOLDER,
        children = children,
        childrenLoaded = childrenLoaded,
        restriction = restriction,
    )

    private fun names(nodes: List<CloudNode>) = nodes.map { it.name }

    @Test
    fun `sorts folders first then files by name ascending case-insensitively`() {
        val nodes = listOf(
            file("f1", "b.txt", 100),
            folder("d1", "Zeta"),
            file("f2", "A.txt", 200),
            folder("d2", "alpha"),
            file("f3", "c.bin", null),
        )
        assertThat(names(CloudPickerSorter.sort(nodes, CloudPickerSort.NAME_ASCENDING)))
            .containsExactly("alpha", "Zeta", "A.txt", "b.txt", "c.bin").inOrder()
    }

    @Test
    fun `sorts folders first then files by name descending`() {
        val nodes = listOf(
            file("f1", "b.txt", 100),
            folder("d1", "Zeta"),
            file("f2", "A.txt", 200),
            folder("d2", "alpha"),
            file("f3", "c.bin", null),
        )
        assertThat(names(CloudPickerSorter.sort(nodes, CloudPickerSort.NAME_DESCENDING)))
            .containsExactly("Zeta", "alpha", "c.bin", "b.txt", "A.txt").inOrder()
    }

    @Test
    fun `sorts files by size ascending with unknown sizes last`() {
        val nodes = listOf(
            file("f1", "b.txt", 100),
            folder("d2", "alpha"),
            file("f2", "A.txt", 200),
            folder("d1", "Zeta"),
            file("f3", "c.bin", null),
        )
        assertThat(names(CloudPickerSorter.sort(nodes, CloudPickerSort.SIZE_ASCENDING)))
            .containsExactly("alpha", "Zeta", "b.txt", "A.txt", "c.bin").inOrder()
    }

    @Test
    fun `sorts files by size descending with unknown sizes last`() {
        val nodes = listOf(
            file("f1", "b.txt", 100),
            folder("d2", "alpha"),
            file("f2", "A.txt", 200),
            file("f3", "c.bin", null),
            folder("d1", "Zeta"),
        )
        assertThat(names(CloudPickerSorter.sort(nodes, CloudPickerSort.SIZE_DESCENDING)))
            .containsExactly("alpha", "Zeta", "A.txt", "b.txt", "c.bin").inOrder()
    }

    @Test
    fun `sorting is deterministic when names and sizes tie`() {
        val nodes = listOf(file("f2", "same.mp4", 10), file("f1", "same.mp4", 10))
        assertThat(CloudPickerSorter.sort(nodes, CloudPickerSort.NAME_ASCENDING).map { it.id })
            .containsExactly("f1", "f2").inOrder()
        assertThat(CloudPickerSorter.sort(nodes, CloudPickerSort.SIZE_ASCENDING).map { it.id })
            .containsExactly("f1", "f2").inOrder()
    }

    @Test
    fun `maps a node to a picker item without leaking sensitive fields`() {
        val child = file("c", "clip.mp4", 512L, category = CloudFileCategory.VIDEO)
        val folderNode = folder("d", "Videos", children = listOf(child))
        val mapped = folderNode.toCloudPickerItem()
        assertThat(mapped.id).isEqualTo("d")
        assertThat(mapped.name).isEqualTo("Videos")
        assertThat(mapped.isFolder).isTrue()
        assertThat(mapped.selectable).isTrue()
        assertThat(mapped.sizeBytes).isEqualTo(512L)
        assertThat(mapped.childrenLoaded).isTrue()
        assertThat(mapped.childCount).isEqualTo(1)
        assertThat(mapped.toString()).doesNotContain("shareKey")
    }

    @Test
    fun `restricted node maps to a non-selectable item`() {
        val restricted = file(
            "r",
            "secret.mp4",
            1_024L,
            restriction = CloudRestrictionReason.RESTRICTED_FILE,
        ).toCloudPickerItem()
        assertThat(restricted.isRestricted).isTrue()
        assertThat(restricted.selectable).isFalse()
        assertThat(restricted.restriction).isEqualTo(CloudRestrictionReason.RESTRICTED_FILE)
    }

    @Test
    fun `owner disabled file keeps its honest restriction reason`() {
        val item = file(
            "o",
            "owner.mp4",
            10L,
            restriction = CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS,
        ).toCloudPickerItem()
        assertThat(item.restriction).isEqualTo(CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS)
        assertThat(item.restriction!!.promptsSignIn).isFalse()
        assertThat(item.restriction!!.userAction).isEqualTo(CloudUserAction.CONTACT_OWNER)
        assertThat(cloudPickerMessageRes(item.restriction!!)).isEqualTo(R.string.cloud_picker_notice_owner_disabled)
    }

    @Test
    fun `every restriction reason maps to its own honest notice string`() {
        val ids = CloudRestrictionReason.entries.map { cloudPickerMessageRes(it) }
        assertThat(ids).doesNotContain(0)
        assertThat(ids.toSet()).hasSize(CloudRestrictionReason.entries.size)
        assertThat(cloudPickerMessageRes(CloudRestrictionReason.RESTRICTED_FILE))
            .isEqualTo(R.string.cloud_picker_notice_restricted_file)
        assertThat(cloudPickerMessageRes(CloudRestrictionReason.ACCESS_DENIED))
            .isEqualTo(R.string.cloud_picker_notice_access_denied)
        assertThat(cloudPickerMessageRes(CloudRestrictionReason.ACCOUNT_BLOCKED))
            .isEqualTo(R.string.cloud_picker_notice_account_blocked)
        assertThat(cloudPickerMessageRes(CloudRestrictionReason.RATE_LIMITED))
            .isEqualTo(R.string.cloud_picker_notice_rate_limited)
        assertThat(cloudPickerMessageRes(CloudRestrictionReason.UNKNOWN))
            .isEqualTo(R.string.cloud_picker_notice_unknown)
    }

    @Test
    fun `typed CloudError maps through its restriction reason`() {
        assertThat(cloudPickerMessageRes(CloudError.OwnerDisabledDownloads(CloudProvider.GOOGLE_DRIVE)))
            .isEqualTo(R.string.cloud_picker_notice_owner_disabled)
        assertThat(cloudPickerMessageRes(CloudError.RestrictedFile(CloudProvider.DROPBOX)))
            .isEqualTo(R.string.cloud_picker_notice_restricted_file)
        assertThat(cloudPickerMessageRes(CloudError.TransientFailure(CloudProvider.MEGA)))
            .isEqualTo(R.string.cloud_picker_notice_transient_failure)
    }

    @Test
    fun `every user action maps to a distinct next step and NONE has no hint`() {
        assertThat(cloudPickerActionHintRes(CloudUserAction.NONE)).isNull()
        val hints = CloudUserAction.entries.filter { it != CloudUserAction.NONE }.map {
            cloudPickerActionHintRes(it)
        }
        assertThat(hints.filterNotNull()).hasSize(hints.size)
        assertThat(hints.filterNotNull().toSet())
            .hasSize(CloudUserAction.entries.size - 1)
        assertThat(cloudPickerActionHintRes(CloudUserAction.CONTACT_OWNER))
            .isEqualTo(R.string.cloud_picker_action_contact_owner)
    }

    @Test
    fun `disabled reasons derive honestly from the auth snapshot`() {
        assertThat(cloudPickerDisabledReasonFor(CloudAuthState.SignedOut(CloudProvider.GOOGLE_DRIVE)))
            .isEqualTo(CloudPickerDisabledReason.SIGNED_OUT)
        assertThat(cloudPickerDisabledReasonFor(CloudAuthState.Blocked(CloudProvider.MEGA)))
            .isEqualTo(CloudPickerDisabledReason.ACCOUNT_BLOCKED)
        assertThat(cloudPickerDisabledReasonFor(CloudAuthState.Expired(CloudProvider.DROPBOX, canRefresh = false)))
            .isEqualTo(CloudPickerDisabledReason.SESSION_EXPIRED_REFRESH_UNAVAILABLE)
        assertThat(cloudPickerDisabledReasonFor(CloudAuthState.Expired(CloudProvider.DROPBOX, canRefresh = true)))
            .isNull()
        assertThat(cloudPickerDisabledReasonFor(CloudAuthState.TokenPresent(CloudProvider.GOOGLE_DRIVE)))
            .isNull()
    }

    @Test
    fun `account blocked is never turned into a sign-in prompt`() {
        val reason = CloudPickerDisabledReason.ACCOUNT_BLOCKED
        assertThat(reason.promptsSignIn).isFalse()
        assertThat(reason.userAction).isNotEqualTo(CloudUserAction.SIGN_IN)
        assertThat(cloudPickerDisabledMessageRes(reason))
            .isEqualTo(R.string.cloud_picker_disabled_account_blocked)
        assertThat(cloudPickerDisabledMessageRes(CloudPickerDisabledReason.SIGNED_OUT))
            .isEqualTo(R.string.cloud_picker_disabled_signed_out)
        assertThat(cloudPickerDisabledMessageRes(CloudPickerDisabledReason.SESSION_EXPIRED_REFRESH_UNAVAILABLE))
            .isEqualTo(R.string.cloud_picker_disabled_session_expired)
    }

    @Test
    fun `sort and provider labels come from distinct string resources`() {
        val sortIds = CloudPickerSort.entries.map { cloudPickerSortLabelRes(it) }
        assertThat(sortIds).doesNotContain(0)
        assertThat(sortIds.toSet()).hasSize(CloudPickerSort.entries.size)
        assertThat(cloudPickerProviderLabelRes(CloudProvider.GOOGLE_DRIVE))
            .isEqualTo(R.string.cloud_picker_provider_google_drive)
        assertThat(cloudPickerProviderLabelRes(CloudProvider.DROPBOX))
            .isEqualTo(R.string.cloud_picker_provider_dropbox)
        assertThat(cloudPickerProviderLabelRes(CloudProvider.MEGA))
            .isEqualTo(R.string.cloud_picker_provider_mega)
        assertThat(cloudPickerProviderLabelRes(null)).isEqualTo(R.string.cloud_picker_title)
    }

    @Test
    fun `ui state derived flags respond to phase and selection`() {
        val item = file("a", "a.mp4", 10L).toCloudPickerItem()
        val restricted = file("b", "b.mp4", 5L, restriction = CloudRestrictionReason.RESTRICTED_FILE)
            .toCloudPickerItem()
        val content = CloudPickerUiState(
            phase = CloudPickerPhase.CONTENT,
            items = listOf(item, restricted),
        )
        assertThat(content.canConfirm).isFalse()
        assertThat(content.canSelectAll).isTrue()
        assertThat(content.isBusy).isFalse()

        val selected = content.copy(selectedIds = setOf("a"), selectedSizeBytes = 10L)
        assertThat(selected.canConfirm).isTrue()
        assertThat(selected.selectedCount).isEqualTo(1)
        assertThat(selected.isOwnerDisabled).isFalse()

        val loading = selected.copy(isLoadingFolder = true)
        assertThat(loading.canConfirm).isFalse()
        assertThat(loading.isBusy).isTrue()
    }

    @Test
    fun `retry is offered only for retryable errors or a disabled session`() {
        val ownerDisabled = CloudPickerUiState(
            phase = CloudPickerPhase.ERROR,
            error = CloudError.OwnerDisabledDownloads(CloudProvider.GOOGLE_DRIVE),
        )
        assertThat(ownerDisabled.isOwnerDisabled).isTrue()
        assertThat(ownerDisabled.canRetry).isFalse()

        val rateLimited = CloudPickerUiState(
            phase = CloudPickerPhase.ERROR,
            error = CloudError.RateLimited(CloudProvider.DROPBOX),
        )
        assertThat(rateLimited.canRetry).isTrue()

        val disabled = CloudPickerUiState(
            phase = CloudPickerPhase.DISABLED,
            disabledReason = CloudPickerDisabledReason.SIGNED_OUT,
        )
        assertThat(disabled.canRetry).isTrue()
        assertThat(disabled.canConfirm).isFalse()
    }

    @Test
    fun `selection summary redacts the link url and share key`() {
        val link = CloudLink(
            provider = CloudProvider.MEGA,
            form = CloudLinkForm.MEGA_FILE,
            resourceId = "abc123",
            resourceKind = CloudResourceKind.FILE,
            shareKey = "SECRET-SHARE-KEY",
            normalizedUrl = "https://mega.nz/file/abc123#SECRET-SHARE-KEY",
        )
        val selection = CloudPickerSelection(
            provider = CloudProvider.MEGA,
            link = link,
            rootFolderId = null,
            selectedItems = listOf(
                CloudPickerSelectedItem("abc123", "movie.mp4", CloudResourceKind.FILE, 42L),
            ),
            selectedSizeBytes = 42L,
            isSingleFile = true,
        )
        val text = selection.toString()
        assertThat(text).contains("selectedCount=1")
        assertThat(text).doesNotContain("SECRET-SHARE-KEY")
        assertThat(text).doesNotContain("mega.nz")
        assertThat(selection.selectedIds).containsExactly("abc123")
    }

    @Test
    fun `dependencies expose the resolver wired for a provider`() {
        val drive = stubResolver(CloudProvider.GOOGLE_DRIVE)
        val dropbox = stubResolver(CloudProvider.DROPBOX)
        val deps = CloudPickerDependencies.of(drive, dropbox)
        assertThat(deps.resolverFor(CloudProvider.GOOGLE_DRIVE)).isSameInstanceAs(drive)
        assertThat(deps.resolverFor(CloudProvider.DROPBOX)).isSameInstanceAs(dropbox)
        assertThat(deps.resolverFor(CloudProvider.MEGA)).isNull()
    }

    private fun stubResolver(provider: CloudProvider): CloudProviderResolver =
        object : CloudProviderResolver {
            override val provider: CloudProvider = provider
            override suspend fun authState(): CloudAuthState = CloudAuthState.SignedOut(provider)
            override suspend fun resolve(link: CloudLink, auth: CloudAuthState): CloudResult<CloudDownloadPlan> =
                CloudResult.Failure(CloudError.UnsupportedLink(provider))
            override suspend fun expandFolder(folder: CloudNode, auth: CloudAuthState): CloudResult<CloudNode> =
                CloudResult.Failure(CloudError.UnsupportedLink(provider))
        }
}
