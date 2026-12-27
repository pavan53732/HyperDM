package com.hyperdm.downloads.cloud

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Test

class CloudContractsTest {

    private val driveFileLink = CloudLink(
        provider = CloudProvider.GOOGLE_DRIVE,
        form = CloudLinkForm.GOOGLE_DRIVE_FILE_PATH,
        resourceId = "driveFile",
        resourceKind = CloudResourceKind.FILE,
        shareKey = null,
        normalizedUrl = "https://drive.google.com/file/d/driveFile/view",
    )

    private val driveFolderLink = CloudLink(
        provider = CloudProvider.GOOGLE_DRIVE,
        form = CloudLinkForm.GOOGLE_DRIVE_FOLDER_PATH,
        resourceId = "driveFolder",
        resourceKind = CloudResourceKind.FOLDER,
        shareKey = null,
        normalizedUrl = "https://drive.google.com/drive/folders/driveFolder",
    )

    private val dropboxFolderLink = CloudLink(
        provider = CloudProvider.DROPBOX,
        form = CloudLinkForm.DROPBOX_SCL_FOLDER,
        resourceId = "dbxFOLDER",
        resourceKind = CloudResourceKind.FOLDER,
        shareKey = "dropboxRlkey",
        normalizedUrl = "https://www.dropbox.com/scl/fo/dbxFOLDER/Photos?dl=0",
    )

    private fun fileNode(
        provider: CloudProvider = CloudProvider.GOOGLE_DRIVE,
        id: String = "driveFile",
        name: String = "holiday.mp4",
        sizeBytes: Long? = 1_000L,
        restriction: CloudRestrictionReason? = null,
        children: List<CloudNode> = emptyList(),
        mimeType: String? = "video/mp4",
        fileCategory: CloudFileCategory = CloudFileCategory.VIDEO,
    ): CloudNode = CloudNode(
        provider = provider,
        id = id,
        name = name,
        kind = CloudResourceKind.FILE,
        sizeBytes = sizeBytes,
        mimeType = mimeType,
        fileCategory = fileCategory,
        children = children,
        restriction = restriction,
    )

    private fun folderNode(
        provider: CloudProvider = CloudProvider.GOOGLE_DRIVE,
        id: String = "driveFolder",
        name: String = "Shared folder",
        sizeBytes: Long? = null,
        children: List<CloudNode> = emptyList(),
        childrenLoaded: Boolean = false,
        restriction: CloudRestrictionReason? = null,
    ): CloudNode = CloudNode(
        provider = provider,
        id = id,
        name = name,
        kind = CloudResourceKind.FOLDER,
        sizeBytes = sizeBytes,
        children = children,
        childrenLoaded = childrenLoaded,
        restriction = restriction,
    )

    private fun target(
        provider: CloudProvider = CloudProvider.GOOGLE_DRIVE,
        nodeId: String = "driveFile",
        fileName: String = "holiday.mp4",
        relativePath: String? = null,
        url: String = "https://drive.google.com/uc?id=driveFile&export=download",
        shareKey: String? = null,
        requiresBearerAuth: Boolean = false,
        sizeBytes: Long? = 1_000L,
    ): CloudTransferTarget = CloudTransferTarget(
        provider = provider,
        nodeId = nodeId,
        fileName = fileName,
        url = url,
        sizeBytes = sizeBytes,
        relativePath = relativePath,
        requiresBearerAuth = requiresBearerAuth,
        shareKey = shareKey,
    )

    // region CloudNode

    @Test
    fun `cloud node invariants reject blank ids names and negative sizes`() {
        assertThrows(IllegalArgumentException::class.java) {
            CloudNode(CloudProvider.GOOGLE_DRIVE, " ", "file.txt", CloudResourceKind.FILE)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CloudNode(CloudProvider.GOOGLE_DRIVE, "id", "", CloudResourceKind.FILE)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CloudNode(CloudProvider.GOOGLE_DRIVE, "id", "file.txt", CloudResourceKind.FILE, sizeBytes = -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CloudNode(
                CloudProvider.GOOGLE_DRIVE,
                "id",
                "file.txt",
                CloudResourceKind.FILE,
                modifiedAtEpochMillis = -1L,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            fileNode(children = listOf(fileNode(id = "child")))
        }
        // Folder children are allowed.
        val folder = folderNode(children = listOf(fileNode()))
        assertThat(folder.children).hasSize(1)
    }

    @Test
    fun `downloadable reflects restriction and tree helpers traverse nodes`() {
        val downloadable = fileNode(id = "f1")
        val restricted = fileNode(
            id = "f2",
            name = "locked.mp4",
            restriction = CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS,
        )
        val nested = folderNode(id = "nested", children = listOf(downloadable), childrenLoaded = true)
        val root = folderNode(
            id = "root",
            name = "Root",
            children = listOf(nested, restricted),
            childrenLoaded = true,
        )

        assertThat(downloadable.downloadable).isTrue()
        assertThat(downloadable.isFile).isTrue()
        assertThat(downloadable.isFolder).isFalse()
        assertThat(restricted.downloadable).isFalse()
        assertThat(root.downloadable).isTrue()
        assertThat(root.isFolder).isTrue()
        assertThat(root.isFile).isFalse()

        assertThat(root.find("root")).isSameInstanceAs(root)
        assertThat(root.find("f1")).isSameInstanceAs(downloadable)
        assertThat(root.find("f2")).isSameInstanceAs(restricted)
        assertThat(root.find("missing")).isNull()

        assertThat(root.flatten().map { it.id }).containsExactly("root", "nested", "f1", "f2").inOrder()
        assertThat(root.downloadableFiles().map { it.id }).containsExactly("f1")
        assertThat(nested.downloadableFiles().map { it.id }).containsExactly("f1")
    }

    @Test
    fun `totalSizeBytes handles files folders aggregates and unknown sizes`() {
        val sized = fileNode(id = "a", sizeBytes = 100L)
        val unknown = fileNode(id = "b", sizeBytes = null)

        assertThat(sized.totalSizeBytes()).isEqualTo(100L)
        assertThat(unknown.totalSizeBytes()).isNull()

        // Provider-reported aggregate wins over summing children.
        val aggregate = folderNode(id = "agg", sizeBytes = 500L, children = listOf(sized))
        assertThat(aggregate.totalSizeBytes()).isEqualTo(500L)

        // An empty folder is 0 only when its listing is known to be complete.
        assertThat(folderNode(id = "emptyLoaded", childrenLoaded = true).totalSizeBytes()).isEqualTo(0L)
        assertThat(folderNode(id = "emptyUnknown", childrenLoaded = false).totalSizeBytes()).isNull()

        val nested = folderNode(id = "nested", children = listOf(fileNode(id = "c", sizeBytes = 50L)), childrenLoaded = true)
        val sum = folderNode(id = "sum", children = listOf(sized, nested), childrenLoaded = true)
        assertThat(sum.totalSizeBytes()).isEqualTo(150L)

        val partial = folderNode(id = "partial", children = listOf(sized, unknown), childrenLoaded = true)
        assertThat(partial.totalSizeBytes()).isNull()
    }

    @Test
    fun `provenance requires a safe relative path`() {
        val valid = CloudProvenance(
            source = CloudNodeSource.FOLDER_LISTING,
            parentId = "parent",
            relativePath = "sub/report.pdf",
        )
        assertThat(valid.source).isEqualTo(CloudNodeSource.FOLDER_LISTING)
        assertThat(valid.parentId).isEqualTo("parent")
        assertThat(valid.relativePath).isEqualTo("sub/report.pdf")

        assertThrows(IllegalArgumentException::class.java) {
            CloudProvenance(CloudNodeSource.FOLDER_LISTING, relativePath = "../escape")
        }
        assertThrows(IllegalArgumentException::class.java) {
            CloudProvenance(CloudNodeSource.FOLDER_LISTING, relativePath = "/absolute")
        }
        assertThat(CloudProvenance(CloudNodeSource.SHARED_LINK).relativePath).isNull()
    }

    // endregion

    // region path safety

    @Test
    fun `path safety rejects traversal separators and unsafe names`() {
        assertThat(CloudPathSafety.isSafeSegment("report.pdf")).isTrue()
        assertThat(CloudPathSafety.isSafeSegment("My File (1).mp4")).isTrue()
        assertThat(CloudPathSafety.isSafeSegment("..")).isFalse()
        assertThat(CloudPathSafety.isSafeSegment(".")).isFalse()
        assertThat(CloudPathSafety.isSafeSegment("a/b")).isFalse()
        assertThat(CloudPathSafety.isSafeSegment("a\\b")).isFalse()
        assertThat(CloudPathSafety.isSafeSegment("")).isFalse()
        assertThat(CloudPathSafety.isSafeSegment("   ")).isFalse()
        assertThat(CloudPathSafety.isSafeSegment("a\u0000b")).isFalse()
        assertThat(CloudPathSafety.isSafeSegment("a\tb")).isFalse()
        assertThat(CloudPathSafety.isSafeSegment("a".repeat(256))).isFalse()
        assertThat(CloudPathSafety.isSafeSegment("a".repeat(255))).isTrue()
        assertThat(CloudPathSafety.isSafeFileName("photo.jpg")).isTrue()
        assertThat(CloudPathSafety.isSafeFileName("../photo.jpg")).isFalse()

        assertThat(CloudPathSafety.isSafeRelativePath("a/b/c.txt")).isTrue()
        assertThat(CloudPathSafety.isSafeRelativePath("a")).isTrue()
        assertThat(CloudPathSafety.isSafeRelativePath("/a/b")).isFalse()
        assertThat(CloudPathSafety.isSafeRelativePath("a/b/")).isFalse()
        assertThat(CloudPathSafety.isSafeRelativePath("a//b")).isFalse()
        assertThat(CloudPathSafety.isSafeRelativePath("a/../b")).isFalse()
        assertThat(CloudPathSafety.isSafeRelativePath("a\\b")).isFalse()
        assertThat(CloudPathSafety.isSafeRelativePath("")).isFalse()

        assertThat(CloudPathSafety.joinRelativePath(null, "a.txt")).isEqualTo("a.txt")
        assertThat(CloudPathSafety.joinRelativePath("dir", "a.txt")).isEqualTo("dir/a.txt")
        assertThat(CloudPathSafety.joinRelativePath("dir/sub", "a.txt")).isEqualTo("dir/sub/a.txt")
        assertThat(CloudPathSafety.joinRelativePath(null, "..")).isNull()
        assertThat(CloudPathSafety.joinRelativePath("dir", "a/b")).isNull()
        assertThat(CloudPathSafety.joinRelativePath("a/../b", "x")).isNull()
    }

    // endregion

    // region transfer target and skipped items

    @Test
    fun `transfer target invariants and redaction`() {
        val valid = target(
            relativePath = "folder/holiday.mp4",
            shareKey = "SUPER_SECRET_KEY",
            requiresBearerAuth = true,
        )
        assertThat(valid.relativePath).isEqualTo("folder/holiday.mp4")
        assertThat(valid.requiresBearerAuth).isTrue()

        val rendered = valid.toString()
        assertThat(rendered).contains("holiday.mp4")
        assertThat(rendered).contains("folder/holiday.mp4")
        assertThat(rendered).contains("url=<redacted>")
        assertThat(rendered).contains("shareKey=<redacted>")
        assertThat(rendered).doesNotContain("SUPER_SECRET_KEY")
        assertThat(rendered).doesNotContain("drive.google.com")

        assertThrows(IllegalArgumentException::class.java) { target(nodeId = " ") }
        assertThrows(IllegalArgumentException::class.java) { target(fileName = " ") }
        assertThrows(IllegalArgumentException::class.java) { target(url = " ") }
        assertThrows(IllegalArgumentException::class.java) { target(sizeBytes = -1L) }
        assertThrows(IllegalArgumentException::class.java) { target(relativePath = "../escape.mp4") }
        assertThrows(IllegalArgumentException::class.java) { target(relativePath = "folder\\file.mp4") }
    }

    @Test
    fun `skipped item must be a restricted node with the matching reason`() {
        val restricted = fileNode(id = "restricted", restriction = CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS)
        val skipped = CloudSkippedItem(restricted, CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS)
        assertThat(skipped.node.id).isEqualTo("restricted")
        assertThat(skipped.reason).isEqualTo(CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS)

        assertThrows(IllegalArgumentException::class.java) {
            CloudSkippedItem(restricted, CloudRestrictionReason.RESTRICTED_FILE)
        }
        val downloadable = fileNode(id = "ok")
        assertThrows(IllegalArgumentException::class.java) {
            CloudSkippedItem(downloadable, CloudRestrictionReason.RESTRICTED_FILE)
        }
    }

    // endregion

    // region plans

    @Test
    fun `direct download plan requires a downloadable file target for the link`() {
        val node = fileNode()
        val download = CloudDownloadPlan.DirectDownload(
            link = driveFileLink,
            node = node,
            target = target(),
        )
        assertThat(download.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
        assertThat(download.targets).containsExactly(download.target)
        assertThat(download.skipped).isEmpty()

        assertThrows(IllegalArgumentException::class.java) {
            CloudDownloadPlan.DirectDownload(driveFileLink, folderNode(), target())
        }
        assertThrows(IllegalArgumentException::class.java) {
            CloudDownloadPlan.DirectDownload(
                driveFileLink,
                fileNode(restriction = CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS),
                target(),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            CloudDownloadPlan.DirectDownload(driveFileLink, node, target(nodeId = "other"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CloudDownloadPlan.DirectDownload(
                driveFileLink,
                node,
                target(provider = CloudProvider.DROPBOX),
            )
        }
    }

    @Test
    fun `folder expansion plan enforces unique targets and tree membership`() {
        val a = fileNode(id = "a", name = "a.mp4", sizeBytes = 10L)
        val b = fileNode(id = "b", name = "b.mp4", sizeBytes = 20L)
        val restricted = fileNode(
            id = "c",
            name = "c.mp4",
            restriction = CloudRestrictionReason.RESTRICTED_FILE,
        )
        val folder = folderNode(
            id = "driveFolder",
            children = listOf(a, b, restricted),
            childrenLoaded = true,
        )

        val plan = CloudDownloadPlan.FolderExpansion(
            link = driveFolderLink,
            folder = folder,
            targets = listOf(
                target(nodeId = "a", fileName = "a.mp4", relativePath = "a.mp4"),
                target(nodeId = "b", fileName = "b.mp4", relativePath = "b.mp4"),
            ),
            skipped = listOf(CloudSkippedItem(restricted, CloudRestrictionReason.RESTRICTED_FILE)),
        )
        assertThat(plan.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
        assertThat(plan.targets.map { it.nodeId }).containsExactly("a", "b").inOrder()
        assertThat(plan.skipped).hasSize(1)
        assertThat(plan.skipped.single().node.id).isEqualTo("c")

        // Empty target list is allowed (e.g. everything restricted).
        val empty = CloudDownloadPlan.FolderExpansion(link = driveFolderLink, folder = folder)
        assertThat(empty.targets).isEmpty()

        // Duplicate relative paths.
        assertThrows(IllegalArgumentException::class.java) {
            CloudDownloadPlan.FolderExpansion(
                link = driveFolderLink,
                folder = folder,
                targets = listOf(
                    target(nodeId = "a", fileName = "a.mp4", relativePath = "same.mp4"),
                    target(nodeId = "b", fileName = "b.mp4", relativePath = "same.mp4"),
                ),
            )
        }
        // Duplicate node ids.
        assertThrows(IllegalArgumentException::class.java) {
            CloudDownloadPlan.FolderExpansion(
                link = driveFolderLink,
                folder = folder,
                targets = listOf(
                    target(nodeId = "a", fileName = "a.mp4", relativePath = "a.mp4"),
                    target(nodeId = "a", fileName = "a2.mp4", relativePath = "a2.mp4"),
                ),
            )
        }
        // Target that is not part of the loaded folder tree.
        assertThrows(IllegalArgumentException::class.java) {
            CloudDownloadPlan.FolderExpansion(
                link = driveFolderLink,
                folder = folder,
                targets = listOf(target(nodeId = "ghost", relativePath = "ghost.mp4")),
            )
        }
        // Wrong provider target.
        assertThrows(IllegalArgumentException::class.java) {
            CloudDownloadPlan.FolderExpansion(
                link = driveFolderLink,
                folder = folder,
                targets = listOf(
                    target(provider = CloudProvider.DROPBOX, nodeId = "a", fileName = "a.mp4", relativePath = "a.mp4"),
                ),
            )
        }
        // Restricted folder cannot be expanded.
        assertThrows(IllegalArgumentException::class.java) {
            CloudDownloadPlan.FolderExpansion(
                link = driveFolderLink,
                folder = folderNode(restriction = CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS),
            )
        }
        // File node is not a folder.
        assertThrows(IllegalArgumentException::class.java) {
            CloudDownloadPlan.FolderExpansion(link = driveFolderLink, folder = a)
        }
    }

    @Test
    fun `zip archive plan for dropbox whole-folder download validates archive name and target`() {
        val folder = folderNode(
            provider = CloudProvider.DROPBOX,
            id = "dbxFOLDER",
            name = "Photos",
            childrenLoaded = false,
        )
        val archiveTarget = target(
            provider = CloudProvider.DROPBOX,
            nodeId = "dbxFOLDER",
            fileName = "Photos.zip",
            relativePath = null,
            url = "https://dl.dropboxusercontent.com/zip_download_get/abc",
            shareKey = "dropboxRlkey",
        )
        val plan = CloudDownloadPlan.ZipArchive(
            link = dropboxFolderLink,
            folder = folder,
            archiveFileName = "Photos.zip",
            target = archiveTarget,
        )
        assertThat(plan.provider).isEqualTo(CloudProvider.DROPBOX)
        assertThat(plan.targets).containsExactly(archiveTarget)
        assertThat(plan.targets.single().shareKey).isEqualTo("dropboxRlkey")

        assertThrows(IllegalArgumentException::class.java) {
            CloudDownloadPlan.ZipArchive(dropboxFolderLink, folder, "Photos.tar", archiveTarget)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CloudDownloadPlan.ZipArchive(dropboxFolderLink, folder, "../evil.zip", archiveTarget)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CloudDownloadPlan.ZipArchive(
                dropboxFolderLink,
                folder,
                "Photos.zip",
                archiveTarget.copy(nodeId = "other"),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            CloudDownloadPlan.ZipArchive(
                dropboxFolderLink,
                folder,
                "Photos.zip",
                archiveTarget.copy(relativePath = "nested/Photos.zip"),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            CloudDownloadPlan.ZipArchive(
                dropboxFolderLink,
                folder,
                "Photos.zip",
                archiveTarget.copy(provider = CloudProvider.GOOGLE_DRIVE),
            )
        }
        val restrictedFile = fileNode(
            provider = CloudProvider.DROPBOX,
            id = "restrictedFile",
            name = "locked.mp4",
            restriction = CloudRestrictionReason.RESTRICTED_FILE,
        )
        val withSkipped = CloudDownloadPlan.ZipArchive(
            link = dropboxFolderLink,
            folder = folder,
            archiveFileName = "Photos.zip",
            target = archiveTarget,
            skipped = listOf(CloudSkippedItem(restrictedFile, CloudRestrictionReason.RESTRICTED_FILE)),
        )
        assertThat(withSkipped.skipped).hasSize(1)
        assertThat(withSkipped.skipped.single().node.id).isEqualTo("restrictedFile")
        assertThat(withSkipped.targets).containsExactly(archiveTarget)
        val fileAsFolder = fileNode(provider = CloudProvider.DROPBOX, id = "dbxFOLDER")
        assertThrows(IllegalArgumentException::class.java) {
            CloudDownloadPlan.ZipArchive(dropboxFolderLink, fileAsFolder, "Photos.zip", archiveTarget)
        }
    }

    // endregion

    // region result and auth helpers

    @Test
    fun `cloud result helpers expose success and failure values`() {
        val success = CloudResult.Success(42)
        assertThat(success.isSuccess).isTrue()
        assertThat(success.isFailure).isFalse()
        assertThat(success.getOrNull()).isEqualTo(42)
        assertThat(success.errorOrNull()).isNull()

        val failure = CloudResult.Failure(CloudError.NotFound(CloudProvider.MEGA, 404, "mega:-9"))
        assertThat(failure.isSuccess).isFalse()
        assertThat(failure.isFailure).isTrue()
        val failureValue: Any? = failure.getOrNull()
        assertThat(failureValue).isNull()
        assertThat(failure.errorOrNull()).isEqualTo(CloudError.NotFound(CloudProvider.MEGA, 404, "mega:-9"))
    }

    @Test
    fun `auth state helpers never carry token material and classify states`() {
        val present = CloudAuthState.TokenPresent(
            provider = CloudProvider.GOOGLE_DRIVE,
            expiresAtEpochMillis = 1_000L,
            scopes = listOf("drive.readonly"),
        )
        assertThat(present.isSignedIn).isTrue()
        assertThat(present.requiresRefresh).isFalse()
        assertThat(present.requiresSignIn).isFalse()
        assertThat(present.isExpiredAt(999L)).isFalse()
        assertThat(present.isExpiredAt(1_000L)).isTrue()
        assertThat(present.isExpiredAt(5_000L)).isTrue()
        assertThat(present.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)

        val neverExpiring = CloudAuthState.TokenPresent(CloudProvider.MEGA)
        assertThat(neverExpiring.isExpiredAt(Long.MAX_VALUE)).isFalse()
        assertThat(neverExpiring.scopes).isEmpty()

        val refreshable = CloudAuthState.Expired(CloudProvider.DROPBOX, canRefresh = true)
        assertThat(refreshable.isSignedIn).isFalse()
        assertThat(refreshable.requiresRefresh).isTrue()
        assertThat(refreshable.requiresSignIn).isFalse()
        assertThat(refreshable.provider).isEqualTo(CloudProvider.DROPBOX)

        val unrefreshable = CloudAuthState.Expired(CloudProvider.DROPBOX, canRefresh = false)
        assertThat(unrefreshable.requiresRefresh).isFalse()
        assertThat(unrefreshable.requiresSignIn).isTrue()

        val signedOut = CloudAuthState.SignedOut(CloudProvider.MEGA)
        assertThat(signedOut.isSignedIn).isFalse()
        assertThat(signedOut.requiresSignIn).isTrue()
        assertThat(signedOut.requiresRefresh).isFalse()

        val blocked = CloudAuthState.Blocked(CloudProvider.MEGA)
        assertThat(blocked.isSignedIn).isFalse()
        assertThat(blocked.requiresSignIn).isFalse()
        assertThat(blocked.requiresRefresh).isFalse()
    }

    // endregion

    // region restrictions and errors

    @Test
    fun `restriction reasons define honest user actions and retryability`() {
        val authProblems = setOf(
            CloudRestrictionReason.SIGN_IN_REQUIRED,
            CloudRestrictionReason.SESSION_EXPIRED,
        )
        val retryable = setOf(
            CloudRestrictionReason.RATE_LIMITED,
            CloudRestrictionReason.QUOTA_EXCEEDED,
            CloudRestrictionReason.TRANSIENT_FAILURE,
            CloudRestrictionReason.MALFORMED_RESPONSE,
        )
        for (reason in CloudRestrictionReason.values()) {
            assertThat(reason.promptsSignIn).isEqualTo(reason in authProblems)
            assertThat(reason.isAuthenticationProblem).isEqualTo(reason in authProblems)
            assertThat(reason.retryable).isEqualTo(reason in retryable)
        }

        assertThat(CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS.userAction)
            .isEqualTo(CloudUserAction.CONTACT_OWNER)
        assertThat(CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS.promptsSignIn).isFalse()
        assertThat(CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS.retryable).isFalse()

        assertThat(CloudRestrictionReason.RESTRICTED_FILE.userAction).isEqualTo(CloudUserAction.REQUEST_ACCESS)
        assertThat(CloudRestrictionReason.ACCESS_DENIED.userAction).isEqualTo(CloudUserAction.REQUEST_ACCESS)
        assertThat(CloudRestrictionReason.LOCKED_VIDEO.userAction).isEqualTo(CloudUserAction.OPEN_IN_BROWSER)
        assertThat(CloudRestrictionReason.UNSUPPORTED_LINK.userAction).isEqualTo(CloudUserAction.OPEN_IN_BROWSER)
        assertThat(CloudRestrictionReason.INVALID_SHARE_KEY.userAction).isEqualTo(CloudUserAction.OPEN_IN_BROWSER)
        assertThat(CloudRestrictionReason.LINK_EXPIRED.userAction).isEqualTo(CloudUserAction.OPEN_IN_BROWSER)
        assertThat(CloudRestrictionReason.NOT_FOUND.userAction).isEqualTo(CloudUserAction.CHOOSE_OTHER_FILE)
        assertThat(CloudRestrictionReason.ACCOUNT_BLOCKED.userAction).isEqualTo(CloudUserAction.OPEN_IN_BROWSER)
        assertThat(CloudRestrictionReason.SIGN_IN_REQUIRED.userAction).isEqualTo(CloudUserAction.SIGN_IN)
        assertThat(CloudRestrictionReason.SESSION_EXPIRED.userAction).isEqualTo(CloudUserAction.REFRESH_SESSION)
        assertThat(CloudRestrictionReason.RATE_LIMITED.userAction).isEqualTo(CloudUserAction.RETRY_LATER)
        assertThat(CloudRestrictionReason.QUOTA_EXCEEDED.userAction).isEqualTo(CloudUserAction.RETRY_LATER)
        assertThat(CloudRestrictionReason.TRANSIENT_FAILURE.userAction).isEqualTo(CloudUserAction.RETRY_LATER)
        assertThat(CloudRestrictionReason.MALFORMED_RESPONSE.userAction).isEqualTo(CloudUserAction.RETRY_LATER)
        assertThat(CloudRestrictionReason.UNKNOWN.userAction).isEqualTo(CloudUserAction.RETRY_LATER)
    }

    @Test
    fun `typed errors expose restriction user action and honest messages`() {
        val ownerDisabled = CloudError.OwnerDisabledDownloads(
            provider = CloudProvider.GOOGLE_DRIVE,
            httpStatus = 403,
            providerCode = "fileOwnerDisabled",
        )
        assertThat(ownerDisabled.restriction).isEqualTo(CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS)
        assertThat(ownerDisabled.userAction).isEqualTo(CloudUserAction.CONTACT_OWNER)
        assertThat(ownerDisabled.promptsSignIn).isFalse()
        assertThat(ownerDisabled.isAuthenticationProblem).isFalse()
        assertThat(ownerDisabled.isOwnerDisabled).isTrue()
        assertThat(ownerDisabled.providerCode).isEqualTo("fileOwnerDisabled")
        assertThat(ownerDisabled.message).doesNotContain("Sign in")

        val defaults = CloudError.NotFound()
        assertThat(defaults.provider).isNull()
        assertThat(defaults.httpStatus).isNull()
        assertThat(defaults.providerCode).isNull()
        assertThat(defaults.retryAfterSeconds).isNull()

        val restricted = CloudError.RestrictedFile(CloudProvider.GOOGLE_DRIVE, 403, "restricted")
        assertThat(restricted.restriction).isEqualTo(CloudRestrictionReason.RESTRICTED_FILE)
        assertThat(restricted.userAction).isEqualTo(CloudUserAction.REQUEST_ACCESS)

        val denied = CloudError.AccessDenied(CloudProvider.DROPBOX, 403)
        assertThat(denied.restriction).isEqualTo(CloudRestrictionReason.ACCESS_DENIED)

        val signIn = CloudError.SignInRequired(CloudProvider.GOOGLE_DRIVE)
        assertThat(signIn.restriction).isEqualTo(CloudRestrictionReason.SIGN_IN_REQUIRED)
        assertThat(signIn.promptsSignIn).isTrue()
        assertThat(signIn.isAuthenticationProblem).isTrue()
        assertThat(signIn.httpStatus).isEqualTo(401)

        val expired = CloudError.SessionExpired(CloudProvider.DROPBOX, 401, refreshAvailable = true, providerCode = "expired_access_token")
        assertThat(expired.restriction).isEqualTo(CloudRestrictionReason.SESSION_EXPIRED)
        assertThat(expired.requiresRefresh).isTrue()
        assertThat(expired.signInFallbackRequired).isFalse()
        assertThat(expired.userAction).isEqualTo(CloudUserAction.REFRESH_SESSION)
        assertThat(expired.promptsSignIn).isTrue()

        val expiredNoRefresh = CloudError.SessionExpired(CloudProvider.DROPBOX, 401, refreshAvailable = false)
        assertThat(expiredNoRefresh.requiresRefresh).isFalse()
        assertThat(expiredNoRefresh.signInFallbackRequired).isTrue()

        val locked = CloudError.LockedVideo(CloudProvider.GOOGLE_DRIVE)
        assertThat(locked.restriction).isEqualTo(CloudRestrictionReason.LOCKED_VIDEO)
        assertThat(locked.userAction).isEqualTo(CloudUserAction.OPEN_IN_BROWSER)

        val linkExpired = CloudError.LinkExpired(CloudProvider.MEGA, 410)
        assertThat(linkExpired.restriction).isEqualTo(CloudRestrictionReason.LINK_EXPIRED)

        val invalidKey = CloudError.InvalidShareKey(CloudProvider.MEGA, "mega:-14")
        assertThat(invalidKey.restriction).isEqualTo(CloudRestrictionReason.INVALID_SHARE_KEY)
        assertThat(invalidKey.httpStatus).isNull()

        val unsupported = CloudError.UnsupportedLink(
            provider = CloudProvider.DROPBOX,
            unsupportedReason = CloudUnsupportedReason.SHORT_LINK,
        )
        assertThat(unsupported.restriction).isEqualTo(CloudRestrictionReason.UNSUPPORTED_LINK)
        assertThat(unsupported.provider).isEqualTo(CloudProvider.DROPBOX)
        assertThat(unsupported.unsupportedReason).isEqualTo(CloudUnsupportedReason.SHORT_LINK)

        val rate = CloudError.RateLimited(CloudProvider.DROPBOX, 429, retryAfterSeconds = 30L, providerCode = "too_many_requests")
        assertThat(rate.restriction).isEqualTo(CloudRestrictionReason.RATE_LIMITED)
        assertThat(rate.retryAfterSeconds).isEqualTo(30L)
        assertThat(rate.retryable).isTrue()

        val quota = CloudError.QuotaExceeded(CloudProvider.GOOGLE_DRIVE, 403, null, "downloadQuotaExceeded")
        assertThat(quota.restriction).isEqualTo(CloudRestrictionReason.QUOTA_EXCEEDED)
        assertThat(quota.retryable).isTrue()

        val blocked = CloudError.AccountBlocked(CloudProvider.MEGA, 200, "mega:-16")
        assertThat(blocked.restriction).isEqualTo(CloudRestrictionReason.ACCOUNT_BLOCKED)
        assertThat(blocked.promptsSignIn).isFalse()

        val transient = CloudError.TransientFailure(CloudProvider.GOOGLE_DRIVE, 503, 5L)
        assertThat(transient.restriction).isEqualTo(CloudRestrictionReason.TRANSIENT_FAILURE)
        assertThat(transient.retryable).isTrue()
        assertThat(transient.retryAfterSeconds).isEqualTo(5L)

        val malformed = CloudError.MalformedResponse(CloudProvider.MEGA, 200)
        assertThat(malformed.restriction).isEqualTo(CloudRestrictionReason.MALFORMED_RESPONSE)
        assertThat(malformed.retryable).isTrue()

        val unknown = CloudError.Unknown(null, 418, null, "teapot")
        assertThat(unknown.restriction).isEqualTo(CloudRestrictionReason.UNKNOWN)
        assertThat(unknown.retryable).isFalse()
        assertThat(unknown.provider).isNull()
        assertThat(unknown.httpStatus).isEqualTo(418)
        assertThat(unknown.providerCode).isEqualTo("teapot")
    }

    // endregion

    // region resolver contract

    private class FakeResolver(override val provider: CloudProvider) : CloudProviderResolver {
        var lastLink: CloudLink? = null
        var lastAuth: CloudAuthState? = null

        override suspend fun authState(): CloudAuthState = CloudAuthState.SignedOut(provider)

        override suspend fun resolve(link: CloudLink, auth: CloudAuthState): CloudResult<CloudDownloadPlan> {
            lastLink = link
            lastAuth = auth
            return CloudResult.Failure(CloudError.UnsupportedLink(provider))
        }

        override suspend fun expandFolder(folder: CloudNode, auth: CloudAuthState): CloudResult<CloudNode> =
            CloudResult.Success(folder)
    }

    @Test
    fun `resolver contract classifies urls and dispatches supported cloud links`() = runTest {
        val resolver = FakeResolver(CloudProvider.GOOGLE_DRIVE)
        assertThat(resolver.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
        assertThat(resolver.authState()).isEqualTo(CloudAuthState.SignedOut(CloudProvider.GOOGLE_DRIVE))

        assertThat(resolver.supports(driveFileLink)).isTrue()
        assertThat(resolver.supports(dropboxFolderLink)).isFalse()

        val auth = CloudAuthState.TokenPresent(CloudProvider.GOOGLE_DRIVE)
        val dispatched = resolver.resolve("https://drive.google.com/file/d/driveFile/view?usp=sharing", auth)
        assertThat(resolver.lastLink).isNotNull()
        assertThat(resolver.lastLink!!.resourceId).isEqualTo("driveFile")
        assertThat(resolver.lastLink!!.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
        assertThat(resolver.lastAuth).isSameInstanceAs(auth)
        assertThat(dispatched).isInstanceOf(CloudResult.Failure::class.java)

        // A supported link for a different provider is rejected without calling resolve(link, auth).
        resolver.lastLink = null
        val wrongProvider = resolver.resolve("https://www.dropbox.com/scl/fo/dbxFOLDER/Photos?rlkey=secret&dl=0", auth)
        assertThat(resolver.lastLink).isNull()
        assertThat(wrongProvider).isInstanceOf(CloudResult.Failure::class.java)
        val wrongProviderError = (wrongProvider as CloudResult.Failure).error
        assertThat(wrongProviderError).isInstanceOf(CloudError.UnsupportedLink::class.java)
        assertThat((wrongProviderError as CloudError.UnsupportedLink).provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)

        // A provider URL that is not a supported share shape reports the owning provider.
        val shortLink = resolver.resolve("https://www.dropbox.com/l/abc", auth)
        assertThat(shortLink).isInstanceOf(CloudResult.Failure::class.java)
        val shortLinkError = (shortLink as CloudResult.Failure).error
        assertThat(shortLinkError).isInstanceOf(CloudError.UnsupportedLink::class.java)
        assertThat((shortLinkError as CloudError.UnsupportedLink).provider).isEqualTo(CloudProvider.DROPBOX)
        assertThat(resolver.lastLink).isNull()

        // Non-cloud strings are rejected cleanly with no provider.
        val notCloud = resolver.resolve("https://example.com/video.mp4", auth)
        assertThat(notCloud).isInstanceOf(CloudResult.Failure::class.java)
        val notCloudError = (notCloud as CloudResult.Failure).error
        assertThat(notCloudError).isInstanceOf(CloudError.UnsupportedLink::class.java)
        assertThat((notCloudError as CloudError.UnsupportedLink).provider).isNull()
        assertThat(resolver.lastLink).isNull()

        // Folder expansion is part of the contract.
        val folder = folderNode(children = listOf(fileNode()), childrenLoaded = true)
        val expanded = resolver.expandFolder(folder, auth)
        assertThat(expanded.getOrNull()).isSameInstanceAs(folder)
        assertThat(resolver.lastLink).isNull()
    }

    class FakeTokenProvider : CloudTokenProvider {
        override suspend fun authState(provider: CloudProvider): CloudAuthState =
            CloudAuthState.TokenPresent(provider)
    }

    @Test
    fun `token provider contract exposes only auth state`() = runTest {
        val tokenProvider: CloudTokenProvider = FakeTokenProvider()
        val state = tokenProvider.authState(CloudProvider.DROPBOX)
        assertThat(state).isInstanceOf(CloudAuthState.TokenPresent::class.java)
        assertThat(state.provider).isEqualTo(CloudProvider.DROPBOX)
        assertThat(state.requiresSignIn).isFalse()
        assertThat(state.requiresRefresh).isFalse()
    }

    // endregion
}
