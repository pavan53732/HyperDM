package com.hyperdm.downloads.cloud

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.net.URLDecoder
import kotlin.coroutines.cancellation.CancellationException

/**
 * Unit tests for [GoogleDriveResolver] (catalog 2.11.1–2.11.3) over canned mock HTTP responses.
 *
 * Decision H4: no live Google Drive call is made or claimed. Every response below is a synthetic
 * fixture served by [FakeDrivePort]; real Drive endpoints, OAuth consent and Drive-side quota,
 * abuse and locked-video payloads remain unverified until a manual live check is authorised.
 */
class GoogleDriveResolverTest {

    // region single file

    @Test
    fun `single video file resolves to a direct download with bearer auth and media url`() = runTest {
        val port = FakeDrivePort()
        port.metadata("file-1", jsonResponse(driveFileJson(id = "file-1", name = "clip.mp4", sizeBytes = 4096L)))
        port.media("file-1", GoogleDriveHttpResponse(statusCode = 200, body = ""))
        val tokens = FakeDriveTokens()
        val resolver = resolver(port, tokens)

        val link = fileLink("file-1")
        val plan = resolver.resolve(link, signedIn).successValue() as CloudDownloadPlan.DirectDownload

        assertThat(plan.link).isEqualTo(link)
        assertThat(plan.node.id).isEqualTo("file-1")
        assertThat(plan.node.name).isEqualTo("clip.mp4")
        assertThat(plan.node.kind).isEqualTo(CloudResourceKind.FILE)
        assertThat(plan.node.fileCategory).isEqualTo(CloudFileCategory.VIDEO)
        assertThat(plan.node.sizeBytes).isEqualTo(4096L)
        assertThat(plan.node.downloadable).isTrue()
        assertThat(plan.node.restriction).isNull()
        assertThat(plan.node.provenance.source).isEqualTo(CloudNodeSource.SHARED_LINK)
        assertThat(plan.node.provenance.relativePath).isNull()
        assertThat(plan.node.modifiedAtEpochMillis).isNotNull()

        val target = plan.target
        assertThat(target.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
        assertThat(target.nodeId).isEqualTo("file-1")
        assertThat(target.fileName).isEqualTo("clip.mp4")
        assertThat(target.url).isEqualTo("$API_BASE/drive/v3/files/file-1?alt=media")
        assertThat(target.sizeBytes).isEqualTo(4096L)
        assertThat(target.mimeType).isEqualTo("video/mp4")
        assertThat(target.relativePath).isNull()
        assertThat(target.requiresBearerAuth).isTrue()
        assertThat(target.shareKey).isNull()
        assertThat(plan.targets).containsExactly(target)

        // Metadata request first, then the one-byte ranged media probe (both authorized).
        assertThat(port.requests).hasSize(2)
        val metadataRequest = port.requests[0]
        assertThat(metadataRequest.url).startsWith("$API_BASE/drive/v3/files/file-1?")
        assertThat(metadataRequest.url).contains("supportsAllDrives=true")
        assertThat(metadataRequest.authorization).isEqualTo("Bearer $ACCESS_TOKEN")
        val probeRequest = port.requests[1]
        assertThat(probeRequest.url).isEqualTo("$API_BASE/drive/v3/files/file-1?alt=media")
        assertThat(probeRequest.header("Range")).isEqualTo("bytes=0-0")
        assertThat(probeRequest.authorization).isEqualTo("Bearer $ACCESS_TOKEN")
        assertThat(tokens.accessTokenCalls).isEqualTo(2)
        assertThat(tokens.refreshCalls).isEqualTo(0)
    }

    @Test
    fun `ranged probe accepts http 416 as proof the media endpoint exists`() = runTest {
        val port = FakeDrivePort()
        port.metadata("file-1", jsonResponse(driveFileJson(id = "file-1", name = "clip.mp4")))
        port.media(
            "file-1",
            GoogleDriveHttpResponse(
                statusCode = 416,
                body = "",
                headers = mapOf("Content-Range" to "bytes */2048"),
            ),
        )

        val plan = resolver(port).resolve(fileLink("file-1"), signedIn).successValue()
        assertThat(plan).isInstanceOf(CloudDownloadPlan.DirectDownload::class.java)
    }

    @Test
    fun `media probe is skipped when verification is disabled`() = runTest {
        val port = FakeDrivePort()
        port.metadata("file-1", jsonResponse(driveFileJson(id = "file-1", name = "clip.mp4")))
        val resolver = resolver(port, config = GoogleDriveConfig(apiBase = API_BASE, verifyFileDownloads = false))

        val plan = resolver.resolve(fileLink("file-1"), signedIn).successValue() as CloudDownloadPlan.DirectDownload
        assertThat(plan.target.url).endsWith("?alt=media")
        assertThat(port.requests).hasSize(1)
    }

    @Test
    fun `share key travels as a resource key query parameter but never lands in the plan`() = runTest {
        val port = FakeDrivePort()
        port.metadata("file-1", jsonResponse(driveFileJson(id = "file-1", name = "clip.mp4")))
        port.media("file-1", GoogleDriveHttpResponse(statusCode = 200, body = ""))
        val resolver = resolver(port)

        val plan = resolver.resolve(fileLink("file-1", shareKey = SHARE_KEY), signedIn).successValue()
        assertThat(port.requests[0].url).contains("resourceKey=$SHARE_KEY")
        assertThat(port.requests[1].url).isEqualTo("$API_BASE/drive/v3/files/file-1?alt=media&resourceKey=$SHARE_KEY")

        val target = (plan as CloudDownloadPlan.DirectDownload).target
        assertThat(target.shareKey).isNull()
        assertThat(target.url).contains("resourceKey=$SHARE_KEY")
        assertThat(plan.toString()).doesNotContain(SHARE_KEY)
        assertThat(target.toString()).doesNotContain(SHARE_KEY)
    }

    @Test
    fun `google native document resolves to an exported docx target`() = runTest {
        val port = FakeDrivePort()
        port.metadata(
            "doc-1",
            jsonResponse(
                driveFileJson(
                    id = "doc-1",
                    name = "Report",
                    mimeType = "application/vnd.google-apps.document",
                    sizeBytes = null,
                ),
            ),
        )
        val resolver = resolver(port)

        val plan = resolver.resolve(fileLink("doc-1"), signedIn).successValue() as CloudDownloadPlan.DirectDownload
        assertThat(plan.node.fileCategory).isEqualTo(CloudFileCategory.DOCUMENT)
        assertThat(plan.node.downloadable).isTrue()
        assertThat(plan.target.fileName).isEqualTo("Report.docx")
        assertThat(plan.target.sizeBytes).isNull()
        assertThat(plan.target.mimeType).isEqualTo(DOCX_MIME)
        assertThat(plan.target.url).isEqualTo("$API_BASE/drive/v3/files/doc-1/export?mimeType=application%2Fvnd.openxmlformats-officedocument.wordprocessingml.document")
        assertThat(plan.target.requiresBearerAuth).isTrue()
        // Native documents are exported, never probed through alt=media.
        assertThat(port.requests).hasSize(1)
    }

    @Test
    fun `google native document whose name already has the export extension is not double suffixed`() = runTest {
        val port = FakeDrivePort()
        port.metadata(
            "doc-1",
            jsonResponse(
                driveFileJson(
                    id = "doc-1",
                    name = "Report.docx",
                    mimeType = "application/vnd.google-apps.document",
                    sizeBytes = null,
                ),
            ),
        )
        val plan = resolver(port).resolve(fileLink("doc-1"), signedIn).successValue() as CloudDownloadPlan.DirectDownload
        assertThat(plan.target.fileName).isEqualTo("Report.docx")
    }

    @Test
    fun `google native type without an export format is a restricted file`() = runTest {
        val port = FakeDrivePort()
        port.metadata(
            "form-1",
            jsonResponse(
                driveFileJson(
                    id = "form-1",
                    name = "Survey",
                    mimeType = "application/vnd.google-apps.form",
                    sizeBytes = null,
                ),
            ),
        )
        val error = resolver(port).resolve(fileLink("form-1"), signedIn).failureError()

        assertThat(error).isInstanceOf(CloudError.RestrictedFile::class.java)
        assertThat(error.restriction).isEqualTo(CloudRestrictionReason.RESTRICTED_FILE)
        assertThat(error.userAction).isEqualTo(CloudUserAction.REQUEST_ACCESS)
        assertThat(error.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
        assertThat(port.requests).hasSize(1)
    }

    @Test
    fun `trashed file is reported as not found`() = runTest {
        val port = FakeDrivePort()
        port.metadata(
            "file-1",
            jsonResponse(driveFileJson(id = "file-1", name = "clip.mp4", trashed = true)),
        )
        val error = resolver(port).resolve(fileLink("file-1"), signedIn).failureError()

        assertThat(error).isInstanceOf(CloudError.NotFound::class.java)
        assertThat(error.providerCode).isEqualTo("trashed")
    }

    // endregion

    // region locked video and restrictions

    @Test
    fun `locked video metadata fails with LockedVideo and never probes the media endpoint`() = runTest {
        val port = FakeDrivePort()
        port.metadata(
            "vid-1",
            jsonResponse(
                driveFileJson(
                    id = "vid-1",
                    name = "locked.mp4",
                    mimeType = "video/mp4",
                    canDownload = false,
                ),
            ),
        )
        val error = resolver(port).resolve(fileLink("vid-1"), signedIn).failureError()

        assertThat(error).isInstanceOf(CloudError.LockedVideo::class.java)
        assertThat(error.restriction).isEqualTo(CloudRestrictionReason.LOCKED_VIDEO)
        assertThat(error.userAction).isEqualTo(CloudUserAction.OPEN_IN_BROWSER)
        assertThat(error.promptsSignIn).isFalse()
        assertThat(error.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
        assertThat(port.requests).hasSize(1)
    }

    @Test
    fun `video with a read only content restriction and no capabilities is a locked video`() = runTest {
        val port = FakeDrivePort()
        port.metadata(
            "vid-2",
            jsonResponse(
                driveFileJson(
                    id = "vid-2",
                    name = "restricted.mkv",
                    mimeType = "video/x-matroska",
                    canDownload = null,
                    readOnlyContentRestriction = true,
                ),
            ),
        )
        val error = resolver(port).resolve(fileLink("vid-2"), signedIn).failureError()
        assertThat(error).isInstanceOf(CloudError.LockedVideo::class.java)
    }

    @Test
    fun `non video file that cannot be downloaded is a restricted file`() = runTest {
        val port = FakeDrivePort()
        port.metadata(
            "pdf-1",
            jsonResponse(
                driveFileJson(
                    id = "pdf-1",
                    name = "manual.pdf",
                    mimeType = "application/pdf",
                    canDownload = false,
                ),
            ),
        )
        val error = resolver(port).resolve(fileLink("pdf-1"), signedIn).failureError()
        assertThat(error).isInstanceOf(CloudError.RestrictedFile::class.java)
        assertThat(error.userAction).isEqualTo(CloudUserAction.REQUEST_ACCESS)
    }

    @Test
    fun `media probe reported owner disabled failure is surfaced before a transfer starts`() = runTest {
        val port = FakeDrivePort()
        port.metadata("file-1", jsonResponse(driveFileJson(id = "file-1", name = "clip.mp4")))
        port.media("file-1", ownerDisabledResponse(403))
        val error = resolver(port).resolve(fileLink("file-1"), signedIn).failureError()

        assertThat(error).isInstanceOf(CloudError.OwnerDisabledDownloads::class.java)
        assertThat(error.promptsSignIn).isFalse()
        assertThat(error.userAction).isEqualTo(CloudUserAction.CONTACT_OWNER)
    }

    // endregion

    // region folder expansion

    @Test
    fun `folder resolution expands nested and paginated listings in deterministic order`() = runTest {
        val port = FakeDrivePort()
        port.metadata("folder-root", jsonResponse(driveFolderJson(id = "folder-root", name = "Holiday")))
        port.listing(
            "folder-root",
            jsonResponse(
                listingJson(
                    files = listOf(
                        driveFolderJson(id = "sub-1", name = "Clips"),
                        driveFileJson(id = "f-b", name = "b.mp4", sizeBytes = 20L),
                    ),
                    nextPageToken = "page-2",
                ),
            ),
            jsonResponse(
                listingJson(
                    files = listOf(
                        driveFileJson(id = "f-a", name = "A.mp4", sizeBytes = 10L),
                    ),
                ),
            ),
        )
        port.listing(
            "sub-1",
            jsonResponse(
                listingJson(
                    files = listOf(
                        driveFileJson(id = "f-c", name = "c.mkv", mimeType = "video/x-matroska", sizeBytes = 30L),
                    ),
                ),
            ),
        )
        val resolver = resolver(port)

        val plan = resolver.resolve(folderLink("folder-root"), signedIn).successValue() as CloudDownloadPlan.FolderExpansion
        val root = plan.folder

        assertThat(root.id).isEqualTo("folder-root")
        assertThat(root.name).isEqualTo("Holiday")
        assertThat(root.isFolder).isTrue()
        assertThat(root.childrenLoaded).isTrue()
        assertThat(root.children.map { it.name }).containsExactly("A.mp4", "b.mp4", "Clips").inOrder()

        val sub = root.children.single { it.id == "sub-1" }
        assertThat(sub.isFolder).isTrue()
        assertThat(sub.childrenLoaded).isTrue()
        assertThat(sub.provenance.source).isEqualTo(CloudNodeSource.FOLDER_LISTING)
        assertThat(sub.provenance.parentId).isEqualTo("folder-root")
        assertThat(sub.provenance.relativePath).isEqualTo("Clips")
        assertThat(sub.children.map { it.id }).containsExactly("f-c")
        assertThat(sub.children.single().provenance.relativePath).isEqualTo("Clips/c.mkv")

        // Targets are in tree order: the root's files first, then the nested folder's files.
        assertThat(plan.targets.map { it.relativePath })
            .containsExactly("A.mp4", "b.mp4", "Clips/c.mkv")
            .inOrder()
        assertThat(plan.targets.map { it.nodeId }).containsExactly("f-a", "f-b", "f-c").inOrder()
        assertThat(plan.targets.all { it.requiresBearerAuth }).isTrue()
        assertThat(plan.targets.map { it.url }).containsExactly(
            "$API_BASE/drive/v3/files/f-a?alt=media",
            "$API_BASE/drive/v3/files/f-b?alt=media",
            "$API_BASE/drive/v3/files/f-c?alt=media",
        )
        assertThat(plan.skipped).isEmpty()

        // Root metadata once, two listing pages for the root, one for the subfolder; no media probes.
        assertThat(port.metadataRequests("folder-root")).hasSize(1)
        assertThat(port.listingRequests("folder-root")).hasSize(2)
        assertThat(port.listingRequests("sub-1")).hasSize(1)
        assertThat(port.requests).hasSize(4)
    }

    @Test
    fun `folder expansion caps at maxFiles and marks the truncated listing incomplete`() = runTest {
        val port = FakeDrivePort()
        port.metadata("folder-root", jsonResponse(driveFolderJson(id = "folder-root", name = "Big")))
        port.listing(
            "folder-root",
            jsonResponse(
                listingJson(
                    files = listOf(
                        driveFileJson(id = "f-1", name = "one.mp4"),
                        driveFileJson(id = "f-2", name = "two.mp4"),
                        driveFileJson(id = "f-3", name = "three.mp4"),
                    ),
                ),
            ),
        )
        val resolver = resolver(port, config = GoogleDriveConfig(apiBase = API_BASE, maxFiles = 2))

        val plan = resolver.resolve(folderLink("folder-root"), signedIn).successValue() as CloudDownloadPlan.FolderExpansion
        assertThat(plan.folder.children).hasSize(2)
        assertThat(plan.folder.childrenLoaded).isFalse()
        assertThat(plan.targets.map { it.nodeId }).containsExactly("f-1", "f-2").inOrder()
    }

    @Test
    fun `folder expansion caps pagination and leaves unfetched pages unreported`() = runTest {
        val port = FakeDrivePort()
        port.metadata("folder-root", jsonResponse(driveFolderJson(id = "folder-root", name = "Paged")))
        port.listing(
            "folder-root",
            jsonResponse(
                listingJson(
                    files = listOf(driveFileJson(id = "f-1", name = "one.mp4")),
                    nextPageToken = "page-2",
                ),
            ),
            jsonResponse(
                listingJson(
                    files = listOf(driveFileJson(id = "f-2", name = "two.mp4")),
                ),
            ),
        )
        val resolver = resolver(port, config = GoogleDriveConfig(apiBase = API_BASE, maxPagesPerFolder = 1))

        val plan = resolver.resolve(folderLink("folder-root"), signedIn).successValue() as CloudDownloadPlan.FolderExpansion
        assertThat(plan.folder.childrenLoaded).isFalse()
        assertThat(plan.targets.map { it.nodeId }).containsExactly("f-1")
        assertThat(port.listingRequests("folder-root")).hasSize(1)
    }

    @Test
    fun `pagination stops when a page token repeats`() = runTest {
        val port = FakeDrivePort()
        port.metadata("folder-root", jsonResponse(driveFolderJson(id = "folder-root", name = "Loop")))
        port.listing(
            "folder-root",
            jsonResponse(
                listingJson(
                    files = listOf(driveFileJson(id = "f-1", name = "one.mp4")),
                    nextPageToken = "same-token",
                ),
            ),
            jsonResponse(
                listingJson(
                    files = listOf(driveFileJson(id = "f-2", name = "two.mp4")),
                    nextPageToken = "same-token",
                ),
            ),
        )
        val resolver = resolver(port)

        val plan = resolver.resolve(folderLink("folder-root"), signedIn).successValue() as CloudDownloadPlan.FolderExpansion
        assertThat(plan.folder.childrenLoaded).isFalse()
        assertThat(plan.targets.map { it.nodeId }).containsExactly("f-1", "f-2").inOrder()
        assertThat(port.listingRequests("folder-root")).hasSize(2)
    }

    @Test
    fun `an incomplete search in any page marks the folder incomplete`() = runTest {
        val port = FakeDrivePort()
        port.metadata("folder-root", jsonResponse(driveFolderJson(id = "folder-root", name = "Partial")))
        port.listing(
            "folder-root",
            jsonResponse(
                listingJson(
                    files = listOf(driveFileJson(id = "f-1", name = "one.mp4")),
                    incompleteSearch = true,
                ),
            ),
        )
        val resolver = resolver(port)

        val plan = resolver.resolve(folderLink("folder-root"), signedIn).successValue() as CloudDownloadPlan.FolderExpansion
        assertThat(plan.folder.childrenLoaded).isFalse()
        assertThat(plan.targets.map { it.nodeId }).containsExactly("f-1")
    }

    @Test
    fun `a folder cycle is broken instead of looping and the enclosing folder is incomplete`() = runTest {
        val port = FakeDrivePort()
        port.metadata("folder-root", jsonResponse(driveFolderJson(id = "folder-root", name = "Cycle")))
        port.listing(
            "folder-root",
            jsonResponse(
                listingJson(
                    files = listOf(
                        driveFolderJson(id = "sub-1", name = "Sub"),
                        driveFileJson(id = "f-root", name = "root.mp4"),
                    ),
                ),
            ),
        )
        port.listing(
            "sub-1",
            jsonResponse(
                listingJson(
                    files = listOf(
                        driveFolderJson(id = "folder-root", name = "Back To Root"),
                        driveFileJson(id = "f-sub", name = "sub.mp4"),
                    ),
                ),
            ),
        )
        val resolver = resolver(port)

        val plan = resolver.resolve(folderLink("folder-root"), signedIn).successValue() as CloudDownloadPlan.FolderExpansion
        val root = plan.folder
        assertThat(root.children.map { it.id }).containsExactly("sub-1", "f-root")
        val sub = root.children.single { it.id == "sub-1" }
        assertThat(sub.childrenLoaded).isFalse()
        assertThat(sub.children.map { it.id }).containsExactly("f-sub")
        assertThat(plan.targets.map { it.nodeId }).containsExactly("f-root", "f-sub").inOrder()
        assertThat(plan.targets.map { it.relativePath }).containsExactly("root.mp4", "Sub/sub.mp4").inOrder()
        // Root was listed once only: the cycle never re-listed it.
        assertThat(port.listingRequests("folder-root")).hasSize(1)
        assertThat(port.listingRequests("sub-1")).hasSize(1)
    }

    @Test
    fun `duplicate ids in a listing are dropped and the listing is marked incomplete`() = runTest {
        val port = FakeDrivePort()
        port.metadata("folder-root", jsonResponse(driveFolderJson(id = "folder-root", name = "Dupes")))
        port.listing(
            "folder-root",
            jsonResponse(
                listingJson(
                    files = listOf(
                        driveFileJson(id = "f-1", name = "one.mp4"),
                        driveFileJson(id = "f-1", name = "one-again.mp4"),
                        driveFileJson(id = "f-2", name = "two.mp4"),
                    ),
                ),
            ),
        )
        val resolver = resolver(port)

        val plan = resolver.resolve(folderLink("folder-root"), signedIn).successValue() as CloudDownloadPlan.FolderExpansion
        assertThat(plan.folder.childrenLoaded).isFalse()
        assertThat(plan.targets.map { it.nodeId }).containsExactly("f-1", "f-2").inOrder()
    }

    @Test
    fun `restricted children are skipped with their honest reason instead of becoming targets`() = runTest {
        val port = FakeDrivePort()
        port.metadata("folder-root", jsonResponse(driveFolderJson(id = "folder-root", name = "Mixed")))
        port.listing(
            "folder-root",
            jsonResponse(
                listingJson(
                    files = listOf(
                        driveFileJson(id = "v-locked", name = "locked.mp4", canDownload = false),
                        driveFileJson(id = "f-ok", name = "ok.mp4"),
                        driveFileJson(id = "p-denied", name = "paper.pdf", mimeType = "application/pdf", canDownload = false),
                    ),
                ),
            ),
        )
        val resolver = resolver(port)

        val plan = resolver.resolve(folderLink("folder-root"), signedIn).successValue() as CloudDownloadPlan.FolderExpansion
        assertThat(plan.targets.map { it.nodeId }).containsExactly("f-ok")
        assertThat(plan.skipped.map { it.node.id }).containsExactly("v-locked", "p-denied").inOrder()
        assertThat(plan.skipped.map { it.reason })
            .containsExactly(CloudRestrictionReason.LOCKED_VIDEO, CloudRestrictionReason.RESTRICTED_FILE)
            .inOrder()
        val locked = plan.skipped.first()
        assertThat(locked.node.downloadable).isFalse()
        assertThat(locked.node.fileCategory).isEqualTo(CloudFileCategory.VIDEO)
    }

    @Test
    fun `google native documents inside a folder become exported targets with a nested relative path`() = runTest {
        val port = FakeDrivePort()
        port.metadata("folder-root", jsonResponse(driveFolderJson(id = "folder-root", name = "Docs")))
        port.listing(
            "folder-root",
            jsonResponse(listingJson(files = listOf(driveFolderJson(id = "docs-1", name = "Reports")))),
        )
        port.listing(
            "docs-1",
            jsonResponse(
                listingJson(
                    files = listOf(
                        driveFileJson(
                            id = "doc-1",
                            name = "Quarterly",
                            mimeType = "application/vnd.google-apps.spreadsheet",
                            sizeBytes = null,
                        ),
                    ),
                ),
            ),
        )
        val resolver = resolver(port)

        val plan = resolver.resolve(folderLink("folder-root"), signedIn).successValue() as CloudDownloadPlan.FolderExpansion
        val target = plan.targets.single()
        assertThat(target.nodeId).isEqualTo("doc-1")
        assertThat(target.fileName).isEqualTo("Quarterly.xlsx")
        assertThat(target.relativePath).isEqualTo("Reports/Quarterly.xlsx")
        assertThat(target.mimeType).isEqualTo(XLSX_MIME)
        assertThat(target.url)
            .isEqualTo("$API_BASE/drive/v3/files/doc-1/export?mimeType=application%2Fvnd.openxmlformats-officedocument.spreadsheetml.sheet")
        assertThat(plan.folder.flatten().map { it.totalSizeBytes() }.filterNotNull().all { it == 0L || it >= 0L }).isTrue()
    }

    @Test
    fun `folder expansion stops at maxDepth and marks the deeper folder unloaded`() = runTest {
        val port = FakeDrivePort()
        port.metadata("folder-root", jsonResponse(driveFolderJson(id = "folder-root", name = "Deep")))
        port.listing(
            "folder-root",
            jsonResponse(listingJson(files = listOf(driveFolderJson(id = "sub-1", name = "Level1")))),
        )
        port.listing(
            "sub-1",
            jsonResponse(listingJson(files = listOf(driveFileJson(id = "f-deep", name = "deep.mp4")))),
        )
        val resolver = resolver(port, config = GoogleDriveConfig(apiBase = API_BASE, maxDepth = 0))

        val plan = resolver.resolve(folderLink("folder-root"), signedIn).successValue() as CloudDownloadPlan.FolderExpansion
        val sub = plan.folder.children.single()
        assertThat(sub.id).isEqualTo("sub-1")
        assertThat(sub.childrenLoaded).isFalse()
        assertThat(sub.children).isEmpty()
        assertThat(plan.targets).isEmpty()
        assertThat(port.listingRequests("sub-1")).isEmpty()
    }

    @Test
    fun `an empty loaded folder is reported as genuinely empty`() = runTest {
        val port = FakeDrivePort()
        port.metadata("folder-root", jsonResponse(driveFolderJson(id = "folder-root", name = "Empty")))
        port.listing("folder-root", jsonResponse(listingJson(files = emptyList())))

        val plan = resolver(port).resolve(folderLink("folder-root"), signedIn).successValue() as CloudDownloadPlan.FolderExpansion
        assertThat(plan.folder.children).isEmpty()
        assertThat(plan.folder.childrenLoaded).isTrue()
        assertThat(plan.folder.totalSizeBytes()).isEqualTo(0L)
        assertThat(plan.targets).isEmpty()
    }

    @Test
    fun `expandFolder loads a single level and leaves subfolders for later`() = runTest {
        val port = FakeDrivePort()
        port.listing(
            "folder-root",
            jsonResponse(
                listingJson(
                    files = listOf(
                        driveFolderJson(id = "sub-1", name = "Sub"),
                        driveFileJson(id = "f-1", name = "clip.mp4"),
                    ),
                ),
            ),
        )
        val resolver = resolver(port)
        val folder = CloudNode(
            provider = CloudProvider.GOOGLE_DRIVE,
            id = "folder-root",
            name = "Shared",
            kind = CloudResourceKind.FOLDER,
            provenance = CloudProvenance(source = CloudNodeSource.SHARED_LINK),
        )

        val expanded = resolver.expandFolder(folder, signedIn).successValue()
        assertThat(expanded.childrenLoaded).isTrue()
        assertThat(expanded.children.map { it.id }).containsExactly("f-1", "sub-1")
        val sub = expanded.children.single { it.id == "sub-1" }
        assertThat(sub.childrenLoaded).isFalse()
        assertThat(sub.children).isEmpty()
        assertThat(port.requests).hasSize(1)
    }

    @Test
    fun `expandFolder rejects a node that is not a drive folder`() = runTest {
        val port = FakeDrivePort()
        val fileNode = CloudNode(
            provider = CloudProvider.GOOGLE_DRIVE,
            id = "file-1",
            name = "clip.mp4",
            kind = CloudResourceKind.FILE,
        )
        val error = resolver(port).expandFolder(fileNode, signedIn).failureError()
        assertThat(error).isInstanceOf(CloudError.UnsupportedLink::class.java)
        assertThat((error as CloudError.UnsupportedLink).unsupportedReason)
            .isEqualTo(CloudUnsupportedReason.UNRECOGNIZED_PATH)
        assertThat(port.requests).isEmpty()
    }

    @Test
    fun `folder metadata that is a file resolves as a direct download`() = runTest {
        val port = FakeDrivePort()
        port.metadata("ambiguous-1", jsonResponse(driveFileJson(id = "ambiguous-1", name = "clip.mp4")))
        port.media("ambiguous-1", GoogleDriveHttpResponse(statusCode = 200, body = ""))
        val resolver = resolver(port)

        // /open?id= links are kind-ambiguous; metadata decides.
        val link = CloudLink(
            provider = CloudProvider.GOOGLE_DRIVE,
            form = CloudLinkForm.GOOGLE_DRIVE_OPEN_QUERY,
            resourceId = "ambiguous-1",
            resourceKind = null,
            normalizedUrl = "https://drive.google.com/open?id=ambiguous-1",
        )
        val plan = resolver.resolve(link, signedIn).successValue()
        assertThat(plan).isInstanceOf(CloudDownloadPlan.DirectDownload::class.java)
    }

    // endregion

    // region url classification

    @Test
    fun `resolving a drive folder url classifies it and expands the folder`() = runTest {
        val port = FakeDrivePort()
        port.metadata("folder-9", jsonResponse(driveFolderJson(id = "folder-9", name = "Shared")))
        port.listing(
            "folder-9",
            jsonResponse(listingJson(files = listOf(driveFileJson(id = "f-1", name = "one.mp4")))),
        )
        val resolver = resolver(port)

        val plan = resolver.resolve("https://drive.google.com/drive/folders/folder-9?usp=sharing", signedIn)
            .successValue() as CloudDownloadPlan.FolderExpansion
        assertThat(plan.link.resourceId).isEqualTo("folder-9")
        assertThat(plan.link.form).isEqualTo(CloudLinkForm.GOOGLE_DRIVE_FOLDER_PATH)
        assertThat(plan.targets.map { it.nodeId }).containsExactly("f-1")
    }

    @Test
    fun `non drive and unsupported urls fail with UnsupportedLink`() = runTest {
        val port = FakeDrivePort()
        val resolver = resolver(port)

        val notCloud = resolver.resolve("https://example.com/video.mp4", signedIn).failureError()
        assertThat(notCloud).isInstanceOf(CloudError.UnsupportedLink::class.java)
        assertThat(notCloud.provider).isNull()

        val dropbox = resolver.resolve("https://www.dropbox.com/scl/fi/abc/clip.mp4?rlkey=k", signedIn).failureError()
        assertThat(dropbox).isInstanceOf(CloudError.UnsupportedLink::class.java)

        val driveNotShare = resolver.resolve("https://drive.google.com/", signedIn).failureError()
        assertThat(driveNotShare).isInstanceOf(CloudError.UnsupportedLink::class.java)
        assertThat(port.requests).isEmpty()
    }

    @Test
    fun `link with a malformed drive id is rejected before any request`() = runTest {
        val port = FakeDrivePort()
        val link = CloudLink(
            provider = CloudProvider.GOOGLE_DRIVE,
            form = CloudLinkForm.GOOGLE_DRIVE_FILE_PATH,
            resourceId = "not a valid id",
            resourceKind = CloudResourceKind.FILE,
            normalizedUrl = "https://drive.google.com/file/d/not%20a%20valid%20id/view",
        )
        val error = resolver(port).resolve(link, signedIn).failureError()
        assertThat(error).isInstanceOf(CloudError.UnsupportedLink::class.java)
        assertThat((error as CloudError.UnsupportedLink).unsupportedReason)
            .isEqualTo(CloudUnsupportedReason.UNRECOGNIZED_PATH)
        assertThat(port.requests).isEmpty()
    }

    @Test
    fun `resolver metadata reports the drive provider and delegates auth state`() = runTest {
        val port = FakeDrivePort()
        val tokens = FakeDriveTokens(state = CloudAuthState.TokenPresent(CloudProvider.GOOGLE_DRIVE))
        val resolver = resolver(port, tokens)

        assertThat(resolver.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
        assertThat(resolver.supports(fileLink("file-1"))).isTrue()
        assertThat(resolver.supports(folderLink("folder-1"))).isTrue()
        assertThat(resolver.authState()).isEqualTo(CloudAuthState.TokenPresent(CloudProvider.GOOGLE_DRIVE))
        assertThat(port.requests).isEmpty()
    }

    // endregion

    // region owner disabled

    @Test
    fun `owner disabled payload maps to OwnerDisabledDownloads and never to a sign in prompt`() = runTest {
        val port = FakeDrivePort()
        port.metadata("od-1", ownerDisabledResponse(403))
        val error = resolver(port).resolve(fileLink("od-1"), signedIn).failureError()

        assertThat(error).isInstanceOf(CloudError.OwnerDisabledDownloads::class.java)
        val ownerDisabled = error as CloudError.OwnerDisabledDownloads
        assertThat(ownerDisabled.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
        assertThat(ownerDisabled.httpStatus).isEqualTo(403)
        assertThat(ownerDisabled.providerCode).isEqualTo("ownerNotActive")
        assertThat(error.restriction).isEqualTo(CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS)
        assertThat(error.userAction).isEqualTo(CloudUserAction.CONTACT_OWNER)
        assertThat(error.promptsSignIn).isFalse()
        assertThat(error.isAuthenticationProblem).isFalse()
        assertThat(error.isOwnerDisabled).isTrue()
        assertThat(error.retryable).isFalse()
    }

    @Test
    fun `owner disabled payload stays owner disabled even when the session is expired`() = runTest {
        val port = FakeDrivePort()
        port.metadata("od-1", ownerDisabledResponse(403))
        val tokens = FakeDriveTokens(state = CloudAuthState.Expired(CloudProvider.GOOGLE_DRIVE, canRefresh = true))

        val error = resolver(port, tokens).resolve(fileLink("od-1"), tokens.state).failureError()

        assertThat(error).isInstanceOf(CloudError.OwnerDisabledDownloads::class.java)
        assertThat(error.promptsSignIn).isFalse()
        assertThat(tokens.refreshCalls).isEqualTo(1)
        assertThat(tokens.accessTokenCalls).isEqualTo(0)
    }

    @Test
    fun `owner disabled payload on http 401 never becomes a sign in prompt`() = runTest {
        val port = FakeDrivePort()
        port.metadata("od-1", ownerDisabledResponse(401), ownerDisabledResponse(401))
        val tokens = FakeDriveTokens()

        val error = resolver(port, tokens).resolve(fileLink("od-1"), signedIn).failureError()

        assertThat(error).isInstanceOf(CloudError.OwnerDisabledDownloads::class.java)
        assertThat(error.promptsSignIn).isFalse()
        assertThat(tokens.refreshCalls).isEqualTo(1)
        assertThat(port.requests).hasSize(2)
    }

    @Test
    fun `owner disabled wording in a non standard payload is still owner disabled`() = runTest {
        val port = FakeDrivePort()
        port.metadata(
            "od-2",
            GoogleDriveHttpResponse(
                statusCode = 403,
                body = """{"error":{"code":403,"message":"The owner of this file has been disabled."}}""",
                headers = mapOf("Content-Type" to "application/json"),
            ),
        )
        val error = resolver(port).resolve(fileLink("od-2"), signedIn).failureError()
        assertThat(error).isInstanceOf(CloudError.OwnerDisabledDownloads::class.java)
        assertThat(error.promptsSignIn).isFalse()
        assertThat(error.providerCode).isNull()
    }

    @Test
    fun `owner disabled in a folder listing child is skipped rather than aborting the expansion`() = runTest {
        val port = FakeDrivePort()
        port.metadata("folder-root", jsonResponse(driveFolderJson(id = "folder-root", name = "Shared")))
        port.listing(
            "folder-root",
            jsonResponse(
                listingJson(
                    files = listOf(
                        driveFileJson(id = "od-child", name = "blocked.mp4", canDownload = false),
                        driveFileJson(id = "f-ok", name = "ok.mp4"),
                    ),
                ),
            ),
        )
        val plan = resolver(port).resolve(folderLink("folder-root"), signedIn).successValue() as CloudDownloadPlan.FolderExpansion
        assertThat(plan.targets.map { it.nodeId }).containsExactly("f-ok")
        assertThat(plan.skipped.single().node.restriction).isEqualTo(CloudRestrictionReason.LOCKED_VIDEO)
    }

    // endregion

    // region session and refresh

    @Test
    fun `expired session refreshes proactively once per resolution and uses the new token`() = runTest {
        val port = FakeDrivePort()
        port.metadata("file-1", jsonResponse(driveFileJson(id = "file-1", name = "clip.mp4")))
        port.media("file-1", GoogleDriveHttpResponse(statusCode = 200, body = ""))
        val tokens = FakeDriveTokens(state = CloudAuthState.Expired(CloudProvider.GOOGLE_DRIVE, canRefresh = true))

        val plan = resolver(port, tokens).resolve(fileLink("file-1"), tokens.state).successValue()

        assertThat(plan).isInstanceOf(CloudDownloadPlan.DirectDownload::class.java)
        assertThat(tokens.refreshCalls).isEqualTo(1)
        assertThat(tokens.accessTokenCalls).isEqualTo(0)
        assertThat(port.requests).hasSize(2)
        assertThat(port.requests.map { it.authorization }.distinct()).containsExactly("Bearer $REFRESHED_TOKEN")
    }

    @Test
    fun `expired session refreshes once even when a folder spans several listing pages`() = runTest {
        val port = FakeDrivePort()
        port.metadata("folder-root", jsonResponse(driveFolderJson(id = "folder-root", name = "Paged")))
        port.listing(
            "folder-root",
            jsonResponse(
                listingJson(files = listOf(driveFileJson(id = "f-1", name = "one.mp4")), nextPageToken = "p2"),
            ),
            jsonResponse(listingJson(files = listOf(driveFileJson(id = "f-2", name = "two.mp4")))),
        )
        val tokens = FakeDriveTokens(state = CloudAuthState.Expired(CloudProvider.GOOGLE_DRIVE, canRefresh = true))

        val plan = resolver(port, tokens).resolve(folderLink("folder-root"), tokens.state).successValue()

        assertThat(plan).isInstanceOf(CloudDownloadPlan.FolderExpansion::class.java)
        assertThat(tokens.refreshCalls).isEqualTo(1)
        assertThat(port.requests).hasSize(3)
        assertThat(port.requests.map { it.authorization }.distinct()).containsExactly("Bearer $REFRESHED_TOKEN")
    }

    @Test
    fun `expired session without refresh capability requires sign in without any request`() = runTest {
        val port = FakeDrivePort()
        val tokens = FakeDriveTokens(state = CloudAuthState.Expired(CloudProvider.GOOGLE_DRIVE, canRefresh = false))

        val error = resolver(port, tokens).resolve(fileLink("file-1"), tokens.state).failureError()

        assertThat(error).isInstanceOf(CloudError.SignInRequired::class.java)
        assertThat(error.promptsSignIn).isTrue()
        assertThat(port.requests).isEmpty()
        assertThat(tokens.refreshCalls).isEqualTo(0)
        assertThat(tokens.accessTokenCalls).isEqualTo(0)
    }

    @Test
    fun `http 401 refreshes the session once and retries the same request`() = runTest {
        val port = FakeDrivePort()
        port.metadata(
            "file-1",
            jsonErrorResponse(401, "authError", "Invalid Credentials"),
            jsonResponse(driveFileJson(id = "file-1", name = "clip.mp4")),
        )
        port.media("file-1", GoogleDriveHttpResponse(statusCode = 200, body = ""))
        val tokens = FakeDriveTokens()

        val plan = resolver(port, tokens).resolve(fileLink("file-1"), signedIn).successValue()

        assertThat(plan).isInstanceOf(CloudDownloadPlan.DirectDownload::class.java)
        assertThat(tokens.refreshCalls).isEqualTo(1)
        assertThat(port.requests).hasSize(3)
        assertThat(port.requests[0].authorization).isEqualTo("Bearer $ACCESS_TOKEN")
        assertThat(port.requests[1].url).isEqualTo(port.requests[0].url)
        assertThat(port.requests[1].authorization).isEqualTo("Bearer $REFRESHED_TOKEN")
        // The probe reuses the refreshed token from the same session instead of refreshing again.
        assertThat(port.requests[2].authorization).isEqualTo("Bearer $REFRESHED_TOKEN")
        assertThat(tokens.accessTokenCalls).isEqualTo(1)
    }

    @Test
    fun `a refreshed token that is rejected again requires sign in`() = runTest {
        val port = FakeDrivePort()
        port.metadata("file-1", jsonErrorResponse(401, "authError", "Invalid Credentials"))
        val tokens = FakeDriveTokens()

        val error = resolver(port, tokens).resolve(fileLink("file-1"), signedIn).failureError()

        assertThat(error).isInstanceOf(CloudError.SignInRequired::class.java)
        assertThat(error.promptsSignIn).isTrue()
        assertThat(error.httpStatus).isEqualTo(401)
        assertThat(tokens.refreshCalls).isEqualTo(1)
        assertThat(port.requests).hasSize(2)
    }

    @Test
    fun `stored session that reports an expired token refreshes before the first request`() = runTest {
        val port = FakeDrivePort()
        port.metadata("file-1", jsonResponse(driveFileJson(id = "file-1", name = "clip.mp4")))
        port.media("file-1", GoogleDriveHttpResponse(statusCode = 416, body = ""))
        val tokens = FakeDriveTokens(
            accessError = CloudError.SessionExpired(CloudProvider.GOOGLE_DRIVE, 401, refreshAvailable = true),
        )

        val plan = resolver(port, tokens).resolve(fileLink("file-1"), signedIn).successValue()

        assertThat(plan).isInstanceOf(CloudDownloadPlan.DirectDownload::class.java)
        assertThat(tokens.accessTokenCalls).isEqualTo(1)
        assertThat(tokens.refreshCalls).isEqualTo(1)
        assertThat(port.requests.map { it.authorization }.distinct()).containsExactly("Bearer $REFRESHED_TOKEN")
    }

    @Test
    fun `a failed refresh surfaces the token typed error without issuing a request`() = runTest {
        val port = FakeDrivePort()
        val tokens = FakeDriveTokens(
            state = CloudAuthState.Expired(CloudProvider.GOOGLE_DRIVE, canRefresh = true),
            refreshError = CloudError.SignInRequired(CloudProvider.GOOGLE_DRIVE, 400, "invalid_grant"),
        )

        val error = resolver(port, tokens).resolve(fileLink("file-1"), tokens.state).failureError()

        assertThat(error).isInstanceOf(CloudError.SignInRequired::class.java)
        assertThat(error.providerCode).isEqualTo("invalid_grant")
        assertThat(port.requests).isEmpty()
        assertThat(tokens.refreshCalls).isEqualTo(1)
    }

    @Test
    fun `signed out and blocked states fail without any request`() = runTest {
        val port = FakeDrivePort()

        val signedOutTokens = FakeDriveTokens(state = CloudAuthState.SignedOut(CloudProvider.GOOGLE_DRIVE))
        val signedOut = resolver(port, signedOutTokens)
            .resolve(fileLink("file-1"), signedOutTokens.state).failureError()
        assertThat(signedOut).isInstanceOf(CloudError.SignInRequired::class.java)

        val blockedTokens = FakeDriveTokens(state = CloudAuthState.Blocked(CloudProvider.GOOGLE_DRIVE))
        val blocked = resolver(port, blockedTokens)
            .resolve(fileLink("file-1"), blockedTokens.state).failureError()
        assertThat(blocked).isInstanceOf(CloudError.AccountBlocked::class.java)
        assertThat(blocked.userAction).isEqualTo(CloudUserAction.OPEN_IN_BROWSER)

        assertThat(port.requests).isEmpty()
        assertThat(signedOutTokens.refreshCalls).isEqualTo(0)
        assertThat(blockedTokens.refreshCalls).isEqualTo(0)
    }

    @Test
    fun `blank access token requires sign in before any request`() = runTest {
        val port = FakeDrivePort()
        val tokens = FakeDriveTokens(accessToken = "   ")

        val error = resolver(port, tokens).resolve(fileLink("file-1"), signedIn).failureError()
        assertThat(error).isInstanceOf(CloudError.SignInRequired::class.java)
        assertThat(port.requests).isEmpty()
    }

    @Test
    fun `a stored non refreshable token error propagates unchanged`() = runTest {
        val port = FakeDrivePort()
        val tokens = FakeDriveTokens(
            accessError = CloudError.AccountBlocked(CloudProvider.GOOGLE_DRIVE, 403, "userDisabled"),
        )

        val error = resolver(port, tokens).resolve(fileLink("file-1"), signedIn).failureError()

        assertThat(error).isInstanceOf(CloudError.AccountBlocked::class.java)
        assertThat(error.providerCode).isEqualTo("userDisabled")
        assertThat(port.requests).isEmpty()
        assertThat(tokens.refreshCalls).isEqualTo(0)
    }

    // endregion

    // region error mapping

    @Test
    fun `http 429 rate limit carries Retry-After as retryable seconds`() = runTest {
        val port = FakeDrivePort()
        port.metadata(
            "file-1",
            GoogleDriveHttpResponse(
                statusCode = 429,
                body = """{"error":{"code":429,"message":"Rate Limit Exceeded","errors":[{"reason":"userRateLimitExceeded","message":"User rate limit exceeded."}]}}""",
                headers = mapOf("Content-Type" to "application/json", "Retry-After" to "30"),
            ),
        )
        val error = resolver(port).resolve(fileLink("file-1"), signedIn).failureError()

        assertThat(error).isInstanceOf(CloudError.RateLimited::class.java)
        assertThat(error.httpStatus).isEqualTo(429)
        assertThat(error.retryAfterSeconds).isEqualTo(30L)
        assertThat(error.retryable).isTrue()
        assertThat(error.userAction).isEqualTo(CloudUserAction.RETRY_LATER)
        assertThat(error.providerCode).isEqualTo("userRateLimitExceeded")
    }

    @Test
    fun `drive 403 downloadQuotaExceeded maps to QuotaExceeded not rate limited`() = runTest {
        val port = FakeDrivePort()
        port.metadata(
            "file-1",
            GoogleDriveHttpResponse(
                statusCode = 403,
                body = """{"error":{"code":403,"message":"The download quota for this file has been exceeded.","errors":[{"reason":"downloadQuotaExceeded","message":"The download quota for this file has been exceeded."}]}}""",
                headers = mapOf("Content-Type" to "application/json"),
            ),
        )
        val error = resolver(port).resolve(fileLink("file-1"), signedIn).failureError()

        assertThat(error).isInstanceOf(CloudError.QuotaExceeded::class.java)
        assertThat(error.retryable).isTrue()
        assertThat(error.providerCode).isEqualTo("downloadQuotaExceeded")
    }

    @Test
    fun `http 5xx responses map to TransientFailure`() = runTest {
        for (status in listOf(500, 502, 503, 504)) {
            val port = FakeDrivePort()
            port.metadata("file-1", GoogleDriveHttpResponse(statusCode = status, body = "upstream error"))
            val error = resolver(port).resolve(fileLink("file-1"), signedIn).failureError()
            assertThat(error).isInstanceOf(CloudError.TransientFailure::class.java)
            assertThat(error.httpStatus).isEqualTo(status)
            assertThat(error.retryable).isTrue()
            assertThat(error.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
        }
    }

    @Test
    fun `transport io failure maps to TransientFailure with no status`() = runTest {
        val port = FakeDrivePort()
        port.transportFailure = { true }
        val error = resolver(port).resolve(fileLink("file-1"), signedIn).failureError()

        assertThat(error).isInstanceOf(CloudError.TransientFailure::class.java)
        assertThat(error.httpStatus).isNull()
        assertThat(error.retryAfterSeconds).isNull()
        assertThat(error.retryable).isTrue()
    }

    @Test
    fun `http 404 410 and plain 403 map to NotFound LinkExpired and AccessDenied`() = runTest {
        val notFoundPort = FakeDrivePort()
        notFoundPort.metadata(
            "missing",
            jsonErrorResponse(404, "notFound", "File not found: missing"),
        )
        assertThat(resolver(notFoundPort).resolve(fileLink("missing"), signedIn).failureError())
            .isInstanceOf(CloudError.NotFound::class.java)

        val expiredPort = FakeDrivePort()
        expiredPort.metadata("gone", GoogleDriveHttpResponse(statusCode = 410, body = ""))
        assertThat(resolver(expiredPort).resolve(fileLink("gone"), signedIn).failureError())
            .isInstanceOf(CloudError.LinkExpired::class.java)

        val deniedPort = FakeDrivePort()
        deniedPort.metadata("denied", GoogleDriveHttpResponse(statusCode = 403, body = "{}"))
        assertThat(resolver(deniedPort).resolve(fileLink("denied"), signedIn).failureError())
            .isInstanceOf(CloudError.AccessDenied::class.java)
    }

    @Test
    fun `malformed metadata json maps to MalformedResponse`() = runTest {
        val port = FakeDrivePort()
        port.metadata("file-1", GoogleDriveHttpResponse(statusCode = 200, body = "{not json"))
        val error = resolver(port).resolve(fileLink("file-1"), signedIn).failureError()

        assertThat(error).isInstanceOf(CloudError.MalformedResponse::class.java)
        assertThat(error.provider).isEqualTo(CloudProvider.GOOGLE_DRIVE)
        assertThat(error.httpStatus).isEqualTo(200)
        assertThat(error.retryable).isTrue()
    }

    @Test
    fun `metadata object without a name maps to MalformedResponse`() = runTest {
        val port = FakeDrivePort()
        port.metadata("file-1", GoogleDriveHttpResponse(statusCode = 200, body = """{"kind":"drive#file"}"""))
        val error = resolver(port).resolve(fileLink("file-1"), signedIn).failureError()
        assertThat(error).isInstanceOf(CloudError.MalformedResponse::class.java)
    }

    @Test
    fun `listing without a files array maps to MalformedResponse`() = runTest {
        val port = FakeDrivePort()
        port.metadata("folder-root", jsonResponse(driveFolderJson(id = "folder-root", name = "Broken")))
        port.listing("folder-root", GoogleDriveHttpResponse(statusCode = 200, body = """{"kind":"drive#fileList"}"""))
        val error = resolver(port).resolve(folderLink("folder-root"), signedIn).failureError()
        assertThat(error).isInstanceOf(CloudError.MalformedResponse::class.java)
    }

    @Test
    fun `listing entry that is not an object maps to MalformedResponse`() = runTest {
        val port = FakeDrivePort()
        port.metadata("folder-root", jsonResponse(driveFolderJson(id = "folder-root", name = "Broken")))
        port.listing("folder-root", GoogleDriveHttpResponse(statusCode = 200, body = """{"files":["oops"]}"""))
        val error = resolver(port).resolve(folderLink("folder-root"), signedIn).failureError()
        assertThat(error).isInstanceOf(CloudError.MalformedResponse::class.java)
    }

    @Test
    fun `resolver error mapping matches the W12-01 contract for status and payload driven failures`() = runTest {
        val cases = listOf(
            HttpCase(
                status = 403,
                body = """{"error":{"code":403,"message":"The user does not have sufficient permissions for this file.","errors":[{"reason":"insufficientFilePermissions","message":"Insufficient permissions"}]}}""",
            ),
            HttpCase(
                status = 403,
                body = """{"error":{"code":403,"message":"The download quota for this file has been exceeded.","errors":[{"reason":"downloadQuotaExceeded"}]}}""",
            ),
            HttpCase(
                status = 403,
                body = """{"error":{"code":403,"message":"User rate limit exceeded.","errors":[{"reason":"userRateLimitExceeded"}]}}""",
            ),
            HttpCase(status = 403, body = "{}"),
            HttpCase(status = 404, body = "{}"),
            HttpCase(status = 410, body = "{}"),
            HttpCase(status = 400, body = "{}"),
            HttpCase(status = 429, body = "{}", headers = mapOf("Retry-After" to "12")),
            HttpCase(status = 500, body = "internal error"),
            HttpCase(status = 503, body = ""),
        )
        for (case in cases) {
            val port = FakeDrivePort()
            port.metadata("file-1", GoogleDriveHttpResponse(case.status, case.body, case.headers))
            val resolverError = resolver(port).resolve(fileLink("file-1"), signedIn).failureError()
            val contractError = CloudErrorMapping.map(
                provider = CloudProvider.GOOGLE_DRIVE,
                statusCode = case.status,
                body = case.body,
                headers = case.headers,
                authState = signedIn,
            )
            assertThat(resolverError).isEqualTo(contractError)
        }
    }

    @Test
    fun `owner disabled honesty override is a deliberate deviation from the generic mapping`() = runTest {
        val port = FakeDrivePort()
        port.metadata("od-1", ownerDisabledResponse(403))
        val resolverError = resolver(port).resolve(fileLink("od-1"), signedIn).failureError()

        // W12-01 mapping only knows `fileOwnerDisabled`; Drive's `ownerNotActive` falls through to
        // AccessDenied there, so the resolver checks owner-disabled first.
        val generic = CloudErrorMapping.map(
            provider = CloudProvider.GOOGLE_DRIVE,
            statusCode = 403,
            body = OWNER_DISABLED_BODY_403,
            headers = mapOf("Content-Type" to "application/json"),
            authState = signedIn,
        )
        assertThat(generic).isInstanceOf(CloudError.AccessDenied::class.java)
        assertThat(resolverError).isInstanceOf(CloudError.OwnerDisabledDownloads::class.java)
        assertThat(resolverError.promptsSignIn).isFalse()
    }

    @Test
    fun `fileOwnerDisabled payload matches the W12-01 mapping exactly`() = runTest {
        val body = """{"error":{"code":403,"message":"The owner of this file has disabled downloads.","errors":[{"reason":"fileOwnerDisabled"}]}}"""
        val port = FakeDrivePort()
        port.metadata("od-2", GoogleDriveHttpResponse(403, body, mapOf("Content-Type" to "application/json")))
        val resolverError = resolver(port).resolve(fileLink("od-2"), signedIn).failureError()
        val contractError = CloudErrorMapping.map(
            provider = CloudProvider.GOOGLE_DRIVE,
            statusCode = 403,
            body = body,
            headers = mapOf("Content-Type" to "application/json"),
            authState = signedIn,
        )
        assertThat(resolverError).isEqualTo(contractError)
        assertThat(resolverError).isInstanceOf(CloudError.OwnerDisabledDownloads::class.java)
        assertThat(resolverError.promptsSignIn).isFalse()
    }

    // endregion

    // region secrets and cancellation

    @Test
    fun `no token or signed parameter leaks into plans errors or diagnostics strings`() = runTest {
        val port = FakeDrivePort()
        port.metadata("file-1", jsonResponse(driveFileJson(id = "file-1", name = "clip.mp4")))
        port.media("file-1", GoogleDriveHttpResponse(statusCode = 200, body = ""))
        val resolver = resolver(port)

        val plan = resolver.resolve(fileLink("file-1"), signedIn).successValue()
        assertThat(plan.toString()).doesNotContain(ACCESS_TOKEN)
        assertThat(plan.toString()).doesNotContain(REFRESHED_TOKEN)
        assertThat(plan.targets.joinToString { it.toString() }).doesNotContain(ACCESS_TOKEN)

        val failingPort = FakeDrivePort()
        failingPort.metadata("file-1", GoogleDriveHttpResponse(statusCode = 500, body = "boom"))
        val error = resolver(failingPort).resolve(fileLink("file-1"), signedIn).failureError()
        assertThat(error.message.orEmpty()).doesNotContain(ACCESS_TOKEN)
        assertThat(error.toString()).doesNotContain(ACCESS_TOKEN)

        assertThat(GoogleDriveTokenResult.Available(ACCESS_TOKEN).toString())
            .isEqualTo("Available(accessToken=<redacted>)")
        val responseString = GoogleDriveHttpResponse(
            statusCode = 200,
            body = "secret-body-bytes",
            headers = mapOf("a" to "b"),
        ).toString()
        assertThat(responseString).doesNotContain("secret-body-bytes")
        assertThat(responseString).contains("bodyChars=17")
    }

    @Test
    fun `a cancellation thrown by the transport propagates instead of becoming a transient error`() = runTest {
        val port = object : GoogleDriveHttpPort {
            override suspend fun get(url: String, headers: Map<String, String>): GoogleDriveHttpResponse {
                throw CancellationException("cancelled by caller")
            }
        }
        val resolver = GoogleDriveResolver(port, FakeDriveTokens())

        var thrown: Throwable? = null
        try {
            resolver.resolve(fileLink("file-1"), signedIn)
        } catch (error: Throwable) {
            thrown = error
        }
        assertThat(thrown).isInstanceOf(CancellationException::class.java)
    }

    @Test
    fun `cancelling an in flight resolution ends it without a plan or an error`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val port = object : GoogleDriveHttpPort {
            override suspend fun get(url: String, headers: Map<String, String>): GoogleDriveHttpResponse {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        val resolver = GoogleDriveResolver(port, FakeDriveTokens())
        var outcome: CloudResult<CloudDownloadPlan>? = null
        val job = launch(Dispatchers.Default) { outcome = resolver.resolve(fileLink("file-1"), signedIn) }
        entered.await()
        job.cancelAndJoin()

        assertThat(job.isCancelled).isTrue()
        assertThat(outcome).isNull()
    }

    @Test
    fun `http port adapters reject non positive body caps and config rejects unsafe bases`() {
        assertThrows(IllegalArgumentException::class.java) {
            GoogleDriveConfig(apiBase = "http://insecure.example")
        }
        assertThrows(IllegalArgumentException::class.java) {
            GoogleDriveConfig(apiBase = "https://drive.example/")
        }
        assertThrows(IllegalArgumentException::class.java) {
            GoogleDriveConfig(pageSize = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            GoogleDriveConfig(maxPagesPerFolder = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            GoogleDriveConfig(maxFiles = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            GoogleDriveConfig(maxFolders = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            GoogleDriveConfig(maxDepth = -1)
        }
    }

    @Test
    fun `synthetic json reader rejects malformed and truncated payloads`() {
        assertThat(DriveJson.parseObject("{not json")).isNull()
        assertThat(DriveJson.parseObject("")).isNull()
        assertThat(DriveJson.parseObject("""{"a":""")).isNull()
        assertThat(DriveJson.parseObject("""{"a":1,}""")).isNull()
        assertThat(DriveJson.parseObject("""{"a":"\q"}""")).isNull()
        assertThat(DriveJson.parseObject("[]")).isNull()
        val parsed = DriveJson.parseObject(
            """{"id":"x","name":"a\u0021b","size":"12","capabilities":{"canDownload":false},"files":[{"id":"y"}]}""",
        )
        assertThat(parsed).isNotNull()
        assertThat(parsed!!.string("id")).isEqualTo("x")
        assertThat(parsed.string("name")).isEqualTo("a!b")
        assertThat(parsed.long("size")).isEqualTo(12L)
        assertThat(parsed.obj("capabilities")!!.bool("canDownload")).isFalse()
        assertThat(parsed.array("files")!!.values).hasSize(1)
    }

    // endregion

    // region fixtures

    private class HttpCase(
        val status: Int,
        val body: String,
        val headers: Map<String, String> = mapOf("Content-Type" to "application/json"),
    )

    /** Canned-response HTTP port. No socket, no DNS, no live Drive traffic (decision H4). */
    private class FakeDrivePort : GoogleDriveHttpPort {
        data class RecordedRequest(val url: String, val headers: Map<String, String>) {
            val authorization: String? get() = header("Authorization")
            fun header(name: String): String? =
                headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        }

        private val metadata = LinkedHashMap<String, MutableList<GoogleDriveHttpResponse>>()
        private val media = LinkedHashMap<String, MutableList<GoogleDriveHttpResponse>>()
        private val listings = LinkedHashMap<String, MutableList<GoogleDriveHttpResponse>>()
        private val metadataCalls = HashMap<String, Int>()
        private val mediaCalls = HashMap<String, Int>()
        private val listingCalls = HashMap<String, Int>()

        val requests = ArrayList<RecordedRequest>()
        var transportFailure: ((String) -> Boolean)? = null

        fun metadata(id: String, vararg responses: GoogleDriveHttpResponse) {
            metadata.getOrPut(id) { ArrayList() }.addAll(responses)
        }

        fun media(id: String, vararg responses: GoogleDriveHttpResponse) {
            media.getOrPut(id) { ArrayList() }.addAll(responses)
        }

        fun listing(folderId: String, vararg pages: GoogleDriveHttpResponse) {
            listings.getOrPut(folderId) { ArrayList() }.addAll(pages)
        }

        fun metadataRequests(id: String): List<RecordedRequest> = requests.filter { request ->
            !request.url.contains("/drive/v3/files?") &&
                request.url.substringBefore('?').endsWith("/drive/v3/files/$id") &&
                !request.url.substringAfter('?', "").startsWith("alt=media")
        }

        fun listingRequests(folderId: String): List<RecordedRequest> = requests.filter { request ->
            if (request.url.substringBefore('?') != "$API_BASE/drive/v3/files") return@filter false
            val decoded = URLDecoder.decode(request.url.substringAfter('?', ""), "UTF-8")
            decoded.contains("'$folderId' in parents")
        }

        override suspend fun get(url: String, headers: Map<String, String>): GoogleDriveHttpResponse {
            requests.add(RecordedRequest(url, headers))
            if (transportFailure?.invoke(url) == true) throw IOException("mock transport failure")
            val path = url.substringBefore('?')
            val query = url.substringAfter('?', "")
            if (path == "$API_BASE/drive/v3/files") {
                val decoded = URLDecoder.decode(query, "UTF-8")
                val folderId = FOLDER_QUERY.find(decoded)?.groupValues?.get(1)
                    ?: return jsonErrorResponse(400, "invalid", "Missing parent query")
                val index = listingCalls.getOrDefault(folderId, 0)
                listingCalls[folderId] = index + 1
                val pages = listings[folderId] ?: return jsonErrorResponse(404, "notFound", "Unknown folder $folderId")
                return pages.getOrNull(index) ?: pages.last()
            }
            val id = path.substringAfterLast('/')
            return if (query.startsWith("alt=media")) {
                val index = mediaCalls.getOrDefault(id, 0)
                mediaCalls[id] = index + 1
                val responses = media[id] ?: return jsonErrorResponse(404, "notFound", "Unknown media $id")
                responses.getOrNull(index) ?: responses.last()
            } else {
                val index = metadataCalls.getOrDefault(id, 0)
                metadataCalls[id] = index + 1
                val responses = metadata[id] ?: return jsonErrorResponse(404, "notFound", "File not found: $id")
                responses.getOrNull(index) ?: responses.last()
            }
        }
    }

    private class FakeDriveTokens(
        val state: CloudAuthState = CloudAuthState.TokenPresent(CloudProvider.GOOGLE_DRIVE),
        var accessToken: String = ACCESS_TOKEN,
        var refreshToken: String? = REFRESHED_TOKEN,
        val accessError: CloudError? = null,
        val refreshError: CloudError? = null,
    ) : GoogleDriveTokenSource {
        var accessTokenCalls = 0
        var refreshCalls = 0

        override suspend fun authState(provider: CloudProvider): CloudAuthState = state

        override suspend fun accessToken(): GoogleDriveTokenResult {
            accessTokenCalls++
            accessError?.let { return GoogleDriveTokenResult.Unavailable(it) }
            return GoogleDriveTokenResult.Available(accessToken)
        }

        override suspend fun refreshAccessToken(): GoogleDriveTokenResult {
            refreshCalls++
            refreshError?.let { return GoogleDriveTokenResult.Unavailable(it) }
            val next = refreshToken
                ?: return GoogleDriveTokenResult.Unavailable(
                    CloudError.SignInRequired(CloudProvider.GOOGLE_DRIVE, 400),
                )
            accessToken = next
            return GoogleDriveTokenResult.Available(next)
        }
    }

    private val signedIn: CloudAuthState = CloudAuthState.TokenPresent(CloudProvider.GOOGLE_DRIVE)

    private fun resolver(
        port: GoogleDriveHttpPort,
        tokens: GoogleDriveTokenSource = FakeDriveTokens(),
        config: GoogleDriveConfig = GoogleDriveConfig(apiBase = API_BASE),
    ): GoogleDriveResolver = GoogleDriveResolver(port = port, tokens = tokens, config = config)

    private fun fileLink(id: String, shareKey: String? = null): CloudLink = CloudLink(
        provider = CloudProvider.GOOGLE_DRIVE,
        form = CloudLinkForm.GOOGLE_DRIVE_FILE_PATH,
        resourceId = id,
        resourceKind = CloudResourceKind.FILE,
        shareKey = shareKey,
        normalizedUrl = "https://drive.google.com/file/d/$id/view",
    )

    private fun folderLink(id: String, shareKey: String? = null): CloudLink = CloudLink(
        provider = CloudProvider.GOOGLE_DRIVE,
        form = CloudLinkForm.GOOGLE_DRIVE_FOLDER_PATH,
        resourceId = id,
        resourceKind = CloudResourceKind.FOLDER,
        shareKey = shareKey,
        normalizedUrl = "https://drive.google.com/drive/folders/$id",
    )

    private fun <T> CloudResult<T>.successValue(): T = when (this) {
        is CloudResult.Success -> value
        is CloudResult.Failure -> throw AssertionError("Expected success but failed with $error")
    }

    private fun <T> CloudResult<T>.failureError(): CloudError = when (this) {
        is CloudResult.Success -> throw AssertionError("Expected a failure but got $value")
        is CloudResult.Failure -> error
    }

    private fun jsonResponse(body: String): GoogleDriveHttpResponse =
        GoogleDriveHttpResponse(statusCode = 200, body = body, headers = mapOf("Content-Type" to "application/json"))

    private fun ownerDisabledResponse(status: Int): GoogleDriveHttpResponse =
        GoogleDriveHttpResponse(
            statusCode = status,
            body = if (status == 403) {
                OWNER_DISABLED_BODY_403
            } else {
                """{"error":{"code":$status,"message":"The owner of this file has been disabled.","errors":[{"reason":"ownerNotActive","message":"The owner of this file has been disabled."}]}}"""
            },
            headers = mapOf("Content-Type" to "application/json"),
        )

    private fun driveFileJson(
        id: String,
        name: String,
        mimeType: String = "video/mp4",
        sizeBytes: Long? = 1_024L,
        modifiedTime: String? = "2024-05-01T10:00:00.000Z",
        trashed: Boolean? = null,
        canDownload: Boolean? = null,
        readOnlyContentRestriction: Boolean? = null,
    ): String {
        val parts = ArrayList<String>()
        parts.add("\"id\":\"$id\"")
        parts.add("\"name\":\"$name\"")
        parts.add("\"mimeType\":\"$mimeType\"")
        if (sizeBytes != null) parts.add("\"size\":\"$sizeBytes\"")
        if (modifiedTime != null) parts.add("\"modifiedTime\":\"$modifiedTime\"")
        if (trashed != null) parts.add("\"trashed\":$trashed")
        if (canDownload != null) {
            parts.add("\"capabilities\":{\"canDownload\":$canDownload,\"canCopy\":true,\"canListChildren\":true}")
        }
        if (readOnlyContentRestriction != null) {
            parts.add("\"contentRestrictions\":[{\"readOnly\":$readOnlyContentRestriction}]")
        }
        return "{${parts.joinToString(",")}}"
    }

    private fun driveFolderJson(id: String, name: String): String =
        driveFileJson(id = id, name = name, mimeType = FOLDER_MIME, sizeBytes = null)

    private fun listingJson(
        files: List<String>,
        nextPageToken: String? = null,
        incompleteSearch: Boolean? = null,
    ): String = buildString {
        append("{\"kind\":\"drive#fileList\",\"files\":[").append(files.joinToString(",")).append("]")
        if (nextPageToken != null) append(",\"nextPageToken\":\"").append(nextPageToken).append("\"")
        if (incompleteSearch != null) append(",\"incompleteSearch\":").append(incompleteSearch)
        append("}")
    }

    private companion object {
        const val API_BASE = "https://drive.mock.test"
        const val ACCESS_TOKEN = "ya29.mock-access-token"
        const val REFRESHED_TOKEN = "ya29.mock-refreshed-token"
        const val SHARE_KEY = "0AbCdEfGhIjKlMnOpQrStUv"
        const val FOLDER_MIME = "application/vnd.google-apps.folder"
        const val DOCX_MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        const val XLSX_MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        const val OWNER_DISABLED_BODY_403 =
            """{"error":{"code":403,"message":"The owner of this file has been disabled.","errors":[{"reason":"ownerNotActive","message":"The owner of this file has been disabled."}]}}"""
        val FOLDER_QUERY = Regex("'([^']+)' in parents")

        fun jsonErrorResponse(status: Int, reason: String, message: String): GoogleDriveHttpResponse =
            GoogleDriveHttpResponse(
                statusCode = status,
                body = """{"error":{"code":$status,"message":"$message","errors":[{"reason":"$reason","message":"$message"}]}}""",
                headers = mapOf("Content-Type" to "application/json"),
            )
    }
}
