package com.hyperdm.downloads.cloud

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * Dropbox resolver tests (catalog 2.11.4, W12-05).
 *
 * Decision H4: every provider interaction here is served by the synthetic canned fixtures in
 * [CloudMockFixtures] through [CloudMockRouter]; there is no live Dropbox call and every token,
 * link and key is the fixture's `syn-not-a-real-` placeholder.
 */
class DropboxResolverTest {

    private val dbx = CloudMockFixtures.Dropbox
    private val signedIn = CloudAuthState.TokenPresent(CloudProvider.DROPBOX)

    // region harness

    /** [DropboxHttpPort] backed by the synthetic router; responses carry no real network data. */
    private class MockDropboxPort(private val router: CloudMockRouter) : DropboxHttpPort {
        override suspend fun post(
            url: String,
            headers: Map<String, String>,
            body: String,
        ): DropboxHttpResponse {
            val response = router.handle(
                CloudMockRequest(method = "POST", url = url, headers = headers, body = body),
            )
            return DropboxHttpResponse(
                status = response.status,
                body = response.bodyBytes.toString(Charsets.UTF_8),
                headers = response.headers,
            )
        }
    }

    private class Harness(
        routes: List<CloudMockRoute> = CloudMockFixtures.Dropbox.routes,
        token: String? = CloudMockFixtures.Dropbox.SYNTHETIC_ACCESS_TOKEN,
        private val auth: CloudAuthState = CloudAuthState.TokenPresent(CloudProvider.DROPBOX),
        config: DropboxResolverConfig = DropboxResolverConfig(),
        now: Long = 1_000_000L,
    ) {
        val router = CloudMockRouter(routes)
        val port = MockDropboxPort(router)
        val resolver = DropboxResolver(
            http = port,
            tokens = object : CloudTokenProvider {
                override suspend fun authState(provider: CloudProvider): CloudAuthState = auth
            },
            accessTokens = { token },
            config = config,
            clock = { now },
        )
    }

    private fun CloudResult<CloudDownloadPlan>.plan(): CloudDownloadPlan = when (this) {
        is CloudResult.Success -> value
        is CloudResult.Failure -> throw AssertionError("expected a plan but got ${error.restriction}")
    }

    private fun CloudResult<CloudDownloadPlan.FolderExpansion>.expansion(): CloudDownloadPlan.FolderExpansion =
        when (this) {
            is CloudResult.Success -> value
            is CloudResult.Failure -> throw AssertionError("expected an expansion but got ${error.restriction}")
        }

    private fun CloudResult<*>.failure(): CloudError = when (this) {
        is CloudResult.Failure -> error
        is CloudResult.Success -> throw AssertionError("expected a failure but got a value")
    }

    private fun sharedFileLink(shareKey: String? = null): CloudLink = CloudLink(
        provider = CloudProvider.DROPBOX,
        form = CloudLinkForm.DROPBOX_SHARED_FILE,
        resourceId = dbx.SHARED_FILE_LINK_TOKEN,
        resourceKind = CloudResourceKind.FILE,
        shareKey = shareKey,
        normalizedUrl = dbx.sharedFileLinkUrl,
    )

    private fun sharedFolderLink(shareKey: String? = null): CloudLink = CloudLink(
        provider = CloudProvider.DROPBOX,
        form = CloudLinkForm.DROPBOX_SHARED_FOLDER,
        resourceId = dbx.SHARED_FOLDER_LINK_TOKEN,
        resourceKind = CloudResourceKind.FOLDER,
        shareKey = shareKey,
        normalizedUrl = dbx.sharedFolderLinkUrl,
    )

    private fun folderMetadataRoute(
        name: String = "test_dropbox_shared_link_folder",
        response: CloudMockResponse = CloudMockResponse(200, dbx.sharedFolderLinkMetadataJson),
        bodyContains: String? = null,
    ): CloudMockRoute = CloudMockRoute(
        name = name,
        provider = CloudProvider.DROPBOX,
        method = "POST",
        path = "/2/sharing/get_shared_link_metadata",
        bodyContains = bodyContains,
        response = response,
    )

    private fun listingRoute(
        path: String = "/2/files/list_folder",
        response: CloudMockResponse,
        bodyContains: String? = null,
        name: String = "test_dropbox_listing_$path",
    ): CloudMockRoute = CloudMockRoute(
        name = name,
        provider = CloudProvider.DROPBOX,
        method = "POST",
        path = path,
        bodyContains = bodyContains,
        response = response,
    )

    private fun linkMetadataEnvelope(metadataJson: String, allowDownload: Boolean, requirePassword: Boolean): String =
        """{"metadata":$metadataJson,"link_permissions":{"allow_download":$allowDownload,"require_password":$requirePassword}}"""

    // endregion

    // region shared single file

    @Test
    fun `shared file resolves to a direct download with the dl=1 URL form`() = runTest {
        val harness = Harness()

        val plan = harness.resolver.resolve(sharedFileLink(), signedIn).plan() as CloudDownloadPlan.DirectDownload

        assertThat(plan.node.provider).isEqualTo(CloudProvider.DROPBOX)
        assertThat(plan.node.id).isEqualTo(dbx.SHARED_FILE_ID)
        assertThat(plan.node.name).isEqualTo("Synthetic Shared Clip.mp4")
        assertThat(plan.node.kind).isEqualTo(CloudResourceKind.FILE)
        assertThat(plan.node.sizeBytes).isEqualTo(dbx.SHARED_FILE_SIZE_BYTES)
        assertThat(plan.node.mimeType).isEqualTo("video/mp4")
        assertThat(plan.node.fileCategory).isEqualTo(CloudFileCategory.VIDEO)
        assertThat(plan.node.downloadable).isTrue()
        assertThat(plan.node.provenance.source).isEqualTo(CloudNodeSource.SHARED_LINK)
        assertThat(plan.node.modifiedAtEpochMillis).isNotNull()

        assertThat(plan.target.url).isEqualTo(
            "https://www.dropbox.example.invalid/s/${dbx.SHARED_FILE_LINK_TOKEN}/Synthetic%20Shared%20Clip.mp4?dl=1",
        )
        assertThat(plan.target.nodeId).isEqualTo(dbx.SHARED_FILE_ID)
        assertThat(plan.target.fileName).isEqualTo("Synthetic Shared Clip.mp4")
        assertThat(plan.target.sizeBytes).isEqualTo(dbx.SHARED_FILE_SIZE_BYTES)
        assertThat(plan.target.relativePath).isNull()
        assertThat(plan.target.requiresBearerAuth).isFalse()
        assertThat(plan.targets).containsExactly(plan.target)
    }

    @Test
    fun `shared file resolution calls only the shared link metadata endpoint with a bearer header`() = runTest {
        val harness = Harness()

        harness.resolver.resolve(sharedFileLink(), signedIn)

        val requests = harness.router.requests
        assertThat(requests).hasSize(1)
        assertThat(requests.single().url).isEqualTo("https://api.dropboxapi.com/2/sharing/get_shared_link_metadata")
        assertThat(requests.single().header("Authorization")).isEqualTo("Bearer ${dbx.SYNTHETIC_ACCESS_TOKEN}")
        assertThat(requests.single().body.orEmpty()).contains(dbx.SHARED_FILE_LINK_TOKEN)
        assertThat(harness.router.unmatchedRequests).isEmpty()
    }

    @Test
    fun `share key stays on the target and is never placed in the download URL`() = runTest {
        val shareKey = "syn-not-a-real-rlkey-0001"
        val harness = Harness()

        val plan = harness.resolver.resolve(sharedFileLink(shareKey = shareKey), signedIn).plan()
            as CloudDownloadPlan.DirectDownload

        assertThat(plan.target.shareKey).isEqualTo(shareKey)
        assertThat(plan.target.url).doesNotContain(shareKey)
        assertThat(plan.target.toString()).doesNotContain(shareKey)
        assertThat(plan.target.toString()).doesNotContain("dropbox.example.invalid")
        // The metadata call itself carries the rlkey the API needs, in the request body only.
        assertThat(harness.router.requests.single().body.orEmpty()).contains("rlkey=$shareKey")
    }

    @Test
    fun `repeated resolutions of the same file link produce identical ordered plans`() = runTest {
        val first = Harness().resolver.resolve(sharedFileLink(), signedIn).plan()
        val second = Harness().resolver.resolve(sharedFileLink(), signedIn).plan()

        assertThat(first).isEqualTo(second)
        assertThat(first.targets.map { it.nodeId }).containsExactly(dbx.SHARED_FILE_ID)
    }

    // endregion

    // region whole folder as ZIP plan

    @Test
    fun `shared folder resolves to a whole-folder ZIP plan with a complete listing`() = runTest {
        val harness = Harness()

        val plan = harness.resolver.resolve(sharedFolderLink(), signedIn).plan() as CloudDownloadPlan.ZipArchive

        assertThat(plan.archiveFileName).isEqualTo("Synthetic Shared Folder.zip")
        assertThat(plan.folder.id).isEqualTo(dbx.SHARED_FOLDER_ID)
        assertThat(plan.folder.name).isEqualTo("Synthetic Shared Folder")
        assertThat(plan.folder.kind).isEqualTo(CloudResourceKind.FOLDER)
        assertThat(plan.folder.childrenLoaded).isTrue()
        assertThat(plan.folder.children.map { it.id })
            .containsExactly(dbx.FOLDER_VIDEO_ID, dbx.FOLDER_NOTES_ID, dbx.RESTRICTED_FILE_ID, dbx.SUBFOLDER_ID)
            .inOrder()

        val subfolder = plan.folder.find(dbx.SUBFOLDER_ID)!!
        assertThat(subfolder.kind).isEqualTo(CloudResourceKind.FOLDER)
        assertThat(subfolder.childrenLoaded).isTrue()
        assertThat(subfolder.children.map { it.id }).containsExactly(dbx.SUBFOLDER_FILE_ID)

        val video = plan.folder.find(dbx.FOLDER_VIDEO_ID)!!
        assertThat(video.provenance.source).isEqualTo(CloudNodeSource.FOLDER_LISTING)
        assertThat(video.provenance.parentId).isEqualTo(dbx.SHARED_FOLDER_ID)
        assertThat(video.provenance.relativePath).isEqualTo("Synthetic Folder Video.mp4")
        assertThat(video.sizeBytes).isEqualTo(dbx.FOLDER_VIDEO_SIZE_BYTES)

        val audio = plan.folder.find(dbx.SUBFOLDER_FILE_ID)!!
        assertThat(audio.provenance.relativePath)
            .isEqualTo("Synthetic Subfolder/Synthetic Subfolder Audio.m4a")
        assertThat(audio.fileCategory).isEqualTo(CloudFileCategory.AUDIO)

        assertThat(plan.folder.totalSizeBytes()).isEqualTo(dbx.SHARED_FOLDER_TOTAL_BYTES_INCLUDING_RESTRICTED)
    }

    @Test
    fun `whole-folder ZIP plan targets the folder share link and reports restricted files as skipped`() = runTest {
        val harness = Harness()

        val plan = harness.resolver.resolve(sharedFolderLink(), signedIn).plan() as CloudDownloadPlan.ZipArchive

        assertThat(plan.target.nodeId).isEqualTo(dbx.SHARED_FOLDER_ID)
        assertThat(plan.target.fileName).isEqualTo("Synthetic Shared Folder.zip")
        assertThat(plan.target.mimeType).isEqualTo("application/zip")
        assertThat(plan.target.sizeBytes).isNull()
        assertThat(plan.target.relativePath).isNull()
        assertThat(plan.target.requiresBearerAuth).isFalse()
        assertThat(plan.target.url).isEqualTo(
            "https://www.dropbox.example.invalid/s/${dbx.SHARED_FOLDER_LINK_TOKEN}?dl=1",
        )
        assertThat(plan.targets).containsExactly(plan.target)

        assertThat(plan.skipped.map { it.node.id }).containsExactly(dbx.RESTRICTED_FILE_ID)
        val skipped = plan.skipped.single()
        assertThat(skipped.reason).isEqualTo(CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS)
        assertThat(skipped.reason.promptsSignIn).isFalse()
        assertThat(skipped.reason.userAction).isEqualTo(CloudUserAction.CONTACT_OWNER)
        assertThat(skipped.node.restriction).isEqualTo(CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS)
        assertThat(skipped.node.downloadable).isFalse()
        // Restricted files are never offered as downloadable file descendants.
        assertThat(plan.folder.downloadableFiles().map { it.id })
            .containsExactly(dbx.FOLDER_VIDEO_ID, dbx.FOLDER_NOTES_ID, dbx.SUBFOLDER_FILE_ID)
    }

    @Test
    fun `ZIP plan lists the folder by id with the shared link url and never calls the content download endpoints`() =
        runTest {
            val harness = Harness()

            harness.resolver.resolve(sharedFolderLink(), signedIn)

            val requests = harness.router.requests
            assertThat(requests.map { urlPath(it) }).containsExactly(
                "/2/sharing/get_shared_link_metadata",
                "/2/files/list_folder",
                "/2/files/list_folder",
            ).inOrder()
            assertThat(requests[1].body.orEmpty()).contains("\"path\":\"${dbx.SHARED_FOLDER_ID}\"")
            assertThat(requests[1].body.orEmpty()).contains(dbx.SHARED_FOLDER_LINK_TOKEN)
            assertThat(requests[2].body.orEmpty()).contains("\"path\":\"${dbx.SUBFOLDER_ID}\"")
            assertThat(requests.none { urlPath(it) == "/2/files/download_zip" }).isTrue()
            assertThat(harness.router.unmatchedRequests).isEmpty()
        }

    @Test
    fun `an empty shared folder still yields a ZIP plan with a loaded empty listing`() = runTest {
        val routes = listOf(
            folderMetadataRoute(
                name = "test_dropbox_shared_empty_folder",
                response = CloudMockResponse(
                    200,
                    linkMetadataEnvelope(dbx.emptyFolderMetadataJson, allowDownload = true, requirePassword = false),
                ),
            ),
            listingRoute(
                response = CloudMockResponse(200, dbx.emptyFolderListingJson),
                bodyContains = dbx.EMPTY_FOLDER_ID,
                name = "test_dropbox_list_empty_folder",
            ),
        )
        val harness = Harness(routes = routes)

        val plan = harness.resolver.resolve(sharedFolderLink(), signedIn).plan() as CloudDownloadPlan.ZipArchive

        assertThat(plan.archiveFileName).isEqualTo("Synthetic Empty Folder.zip")
        assertThat(plan.folder.children).isEmpty()
        assertThat(plan.folder.childrenLoaded).isTrue()
        assertThat(plan.folder.totalSizeBytes()).isEqualTo(0L)
        assertThat(plan.skipped).isEmpty()
    }

    @Test
    fun `archive file names are sanitised and never double a zip extension`() {
        assertThat(DropboxResolver.archiveNameFor("Synthetic Shared Folder")).isEqualTo("Synthetic Shared Folder.zip")
        assertThat(DropboxResolver.archiveNameFor("Holiday.ZIP")).isEqualTo("Holiday.zip")
        assertThat(DropboxResolver.archiveNameFor("bad/name")).isEqualTo("bad_name.zip")
        assertThat(DropboxResolver.archiveNameFor("..")).isEqualTo("_.zip")
    }

    // endregion

    // region selected files

    @Test
    fun `selected files from a shared folder become ordered direct downloads`() = runTest {
        val harness = Harness()
        val link = sharedFolderLink()
        val zip = harness.resolver.resolve(link, signedIn).plan() as CloudDownloadPlan.ZipArchive

        val expansion = harness.resolver.resolveSelection(
            link = link,
            folder = zip.folder,
            selectedIds = listOf(dbx.SUBFOLDER_ID, dbx.FOLDER_VIDEO_ID),
            auth = signedIn,
        ).expansion()

        assertThat(expansion.targets.map { it.nodeId }).containsExactly(dbx.FOLDER_VIDEO_ID, dbx.SUBFOLDER_FILE_ID).inOrder()
        assertThat(expansion.targets.map { it.relativePath }).containsExactly(
            "Synthetic Folder Video.mp4",
            "Synthetic Subfolder/Synthetic Subfolder Audio.m4a",
        ).inOrder()
        val videoTarget = expansion.targets[0]
        assertThat(videoTarget.url).isEqualTo(
            "https://www.dropbox.example.invalid/s/${dbx.SHARED_FOLDER_LINK_TOKEN}/" +
                "Synthetic%20Folder%20Video.mp4?dl=1",
        )
        assertThat(videoTarget.fileName).isEqualTo("Synthetic Folder Video.mp4")
        assertThat(videoTarget.sizeBytes).isEqualTo(dbx.FOLDER_VIDEO_SIZE_BYTES)
        assertThat(videoTarget.mimeType).isEqualTo("video/mp4")
        assertThat(videoTarget.requiresBearerAuth).isFalse()

        val audioTarget = expansion.targets[1]
        assertThat(audioTarget.url).isEqualTo(
            "https://www.dropbox.example.invalid/s/${dbx.SHARED_FOLDER_LINK_TOKEN}/" +
                "Synthetic%20Subfolder/Synthetic%20Subfolder%20Audio.m4a?dl=1",
        )
        assertThat(audioTarget.fileName).isEqualTo("Synthetic Subfolder Audio.m4a")
        assertThat(audioTarget.mimeType).isEqualTo("audio/mp4")
        assertThat(expansion.skipped).isEmpty()
        assertThat(expansion.folder.id).isEqualTo(dbx.SHARED_FOLDER_ID)
    }

    @Test
    fun `a loaded folder selection makes no additional HTTP requests`() = runTest {
        val harness = Harness()
        val link = sharedFolderLink()
        val zip = harness.resolver.resolve(link, signedIn).plan() as CloudDownloadPlan.ZipArchive
        val requestCountAfterResolve = harness.router.requests.size

        harness.resolver.resolveSelection(link, zip.folder, listOf(dbx.FOLDER_NOTES_ID), signedIn)

        assertThat(harness.router.requests).hasSize(requestCountAfterResolve)
    }

    @Test
    fun `an unloaded folder is listed before the selection is expanded`() = runTest {
        val harness = Harness()
        val link = sharedFolderLink()
        val unloaded = CloudNode(
            provider = CloudProvider.DROPBOX,
            id = dbx.SHARED_FOLDER_ID,
            name = "Synthetic Shared Folder",
            kind = CloudResourceKind.FOLDER,
            childrenLoaded = false,
        )

        val expansion = harness.resolver.resolveSelection(link, unloaded, listOf(dbx.FOLDER_NOTES_ID), signedIn)
            .expansion()

        assertThat(expansion.targets.map { it.nodeId }).containsExactly(dbx.FOLDER_NOTES_ID)
        assertThat(expansion.targets.single().relativePath).isEqualTo("Synthetic Folder Notes.txt")
        assertThat(harness.router.requests.map { urlPath(it) }).containsExactly(
            "/2/files/list_folder",
            "/2/files/list_folder",
        ).inOrder()
        assertThat(harness.router.unmatchedRequests).isEmpty()
    }

    @Test
    fun `a selected folder contributes its downloadable descendants`() = runTest {
        val harness = Harness()
        val link = sharedFolderLink()
        val zip = harness.resolver.resolve(link, signedIn).plan() as CloudDownloadPlan.ZipArchive

        val expansion = harness.resolver.resolveSelection(link, zip.folder, listOf(dbx.SUBFOLDER_ID), signedIn)
            .expansion()

        assertThat(expansion.targets.map { it.nodeId }).containsExactly(dbx.SUBFOLDER_FILE_ID)
        assertThat(expansion.targets.single().relativePath)
            .isEqualTo("Synthetic Subfolder/Synthetic Subfolder Audio.m4a")
    }

    @Test
    fun `restricted selections are skipped with an honest reason and never a sign-in prompt`() = runTest {
        val harness = Harness()
        val link = sharedFolderLink()
        val zip = harness.resolver.resolve(link, signedIn).plan() as CloudDownloadPlan.ZipArchive

        val expansion = harness.resolver.resolveSelection(
            link = link,
            folder = zip.folder,
            selectedIds = listOf(dbx.RESTRICTED_FILE_ID, dbx.FOLDER_NOTES_ID),
            auth = signedIn,
        ).expansion()

        assertThat(expansion.targets.map { it.nodeId }).containsExactly(dbx.FOLDER_NOTES_ID)
        assertThat(expansion.skipped.map { it.node.id }).containsExactly(dbx.RESTRICTED_FILE_ID)
        val skipped = expansion.skipped.single()
        assertThat(skipped.reason).isEqualTo(CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS)
        assertThat(skipped.reason.promptsSignIn).isFalse()
        assertThat(skipped.reason.userAction).isEqualTo(CloudUserAction.CONTACT_OWNER)
    }

    @Test
    fun `selecting a restricted-only subtree yields no targets and no error`() = runTest {
        val restrictedOnly = linkMetadataEnvelope(
            dbx.restrictedFileMetadataJson,
            allowDownload = true,
            requirePassword = false,
        )
        val folderMetadata = linkMetadataEnvelope(
            dbx.sharedFolderMetadataJson,
            allowDownload = true,
            requirePassword = false,
        )
        val routes = listOf(
            folderMetadataRoute(name = "test_folder_meta", response = CloudMockResponse(200, folderMetadata)),
            listingRoute(
                response = CloudMockResponse(
                    200,
                    """{"entries":[${dbx.restrictedFileMetadataJson}],"cursor":"c1","has_more":false}""",
                ),
                name = "test_restricted_only_listing",
            ),
        )
        val harness = Harness(routes = routes)
        val link = sharedFolderLink()
        val zip = harness.resolver.resolve(link, signedIn).plan() as CloudDownloadPlan.ZipArchive
        assertThat(restrictedOnly).isNotEmpty()

        val expansion = harness.resolver.resolveSelection(link, zip.folder, listOf(dbx.RESTRICTED_FILE_ID), signedIn)
            .expansion()

        assertThat(expansion.targets).isEmpty()
        assertThat(expansion.skipped.map { it.node.id }).containsExactly(dbx.RESTRICTED_FILE_ID)
    }

    @Test
    fun `selection of an id that is not in the folder fails with NotFound`() = runTest {
        val harness = Harness()
        val link = sharedFolderLink()
        val zip = harness.resolver.resolve(link, signedIn).plan() as CloudDownloadPlan.ZipArchive

        val result = harness.resolver.resolveSelection(link, zip.folder, listOf("id:not-in-tree"), signedIn)

        val error = (result as CloudResult.Failure).error
        assertThat(error).isInstanceOf(CloudError.NotFound::class.java)
        assertThat(error.restriction).isEqualTo(CloudRestrictionReason.NOT_FOUND)
    }

    @Test
    fun `selection targets stay deterministic when duplicate names collide`() = runTest {
        val duplicateA = dbx.folderFileNotesJson
        val duplicateB = dbx.folderFileNotesJson.replace(dbx.FOLDER_NOTES_ID, "id:syn_dropbox_duplicate_notes")
        val folderMetadata = linkMetadataEnvelope(
            dbx.sharedFolderMetadataJson,
            allowDownload = true,
            requirePassword = false,
        )
        val routes = listOf(
            folderMetadataRoute(name = "test_folder_meta", response = CloudMockResponse(200, folderMetadata)),
            listingRoute(
                response = CloudMockResponse(
                    200,
                    """{"entries":[$duplicateB,$duplicateA],"cursor":"c1","has_more":false}""",
                ),
                name = "test_duplicate_names_listing",
            ),
        )
        val link = sharedFolderLink()
        val folderNode = CloudNode(
            provider = CloudProvider.DROPBOX,
            id = dbx.SHARED_FOLDER_ID,
            name = "Synthetic Shared Folder",
            kind = CloudResourceKind.FOLDER,
        )

        val first = Harness(routes = routes).resolver.resolveSelection(
            link,
            folderNode,
            listOf(dbx.FOLDER_NOTES_ID, "id:syn_dropbox_duplicate_notes"),
            signedIn,
        ).expansion()
        val second = Harness(routes = routes).resolver.resolveSelection(
            link,
            folderNode,
            listOf("id:syn_dropbox_duplicate_notes", dbx.FOLDER_NOTES_ID),
            signedIn,
        ).expansion()

        assertThat(first.relativePaths()).containsExactly(
            "Synthetic Folder Notes.txt",
            "Synthetic Folder Notes.txt (2)",
        ).inOrder()
        assertThat(first.targets).isEqualTo(second.targets)
        assertThat(first.targets.map { it.relativePath }).containsNoDuplicates()
    }

    private fun CloudDownloadPlan.FolderExpansion.relativePaths(): List<String> =
        targets.map { it.relativePath.orEmpty() }

    // endregion

    // region pagination, caps and cycle guard

    @Test
    fun `paginated folder listing follows list_folder continue in order`() = runTest {
        val routes = listOf(folderMetadataRoute()) + dbx.paginatedFolderRoutes
        val harness = Harness(routes = routes, config = DropboxResolverConfig(maxFolderDepth = 0))

        val plan = harness.resolver.resolve(sharedFolderLink(), signedIn).plan() as CloudDownloadPlan.ZipArchive

        assertThat(plan.folder.children.map { it.id })
            .containsExactly(dbx.FOLDER_VIDEO_ID, dbx.FOLDER_NOTES_ID, dbx.RESTRICTED_FILE_ID, dbx.SUBFOLDER_ID)
            .inOrder()
        // maxFolderDepth = 0 leaves the subfolder unlisted, so the tree is honestly incomplete.
        assertThat(plan.folder.find(dbx.SUBFOLDER_ID)!!.childrenLoaded).isFalse()
        assertThat(plan.folder.childrenLoaded).isFalse()

        val paths = harness.router.requests.map { urlPath(it) }
        assertThat(paths).containsExactly(
            "/2/sharing/get_shared_link_metadata",
            "/2/files/list_folder",
            "/2/files/list_folder/continue",
        ).inOrder()
        assertThat(harness.router.requests[2].body.orEmpty()).contains(dbx.CURSOR_FIRST)
        assertThat(harness.router.unmatchedRequests).isEmpty()
    }

    @Test
    fun `page cap stops pagination early and marks the folder incomplete`() = runTest {
        val routes = listOf(folderMetadataRoute()) + dbx.paginatedFolderRoutes
        val harness = Harness(routes = routes, config = DropboxResolverConfig(maxListPages = 1, maxFolderDepth = 0))

        val plan = harness.resolver.resolve(sharedFolderLink(), signedIn).plan() as CloudDownloadPlan.ZipArchive

        assertThat(plan.folder.children.map { it.id })
            .containsExactly(dbx.FOLDER_VIDEO_ID, dbx.FOLDER_NOTES_ID)
            .inOrder()
        assertThat(plan.folder.childrenLoaded).isFalse()
        assertThat(plan.skipped).isEmpty()
        val paths = harness.router.requests.map { urlPath(it) }
        assertThat(paths).containsExactly(
            "/2/sharing/get_shared_link_metadata",
            "/2/files/list_folder",
        ).inOrder()
    }

    @Test
    fun `entry cap bounds accepted entries across a folder listing`() = runTest {
        val harness = Harness(config = DropboxResolverConfig(maxFolderEntries = 1))

        val plan = harness.resolver.resolve(sharedFolderLink(), signedIn).plan() as CloudDownloadPlan.ZipArchive

        assertThat(plan.folder.children.map { it.id }).containsExactly(dbx.FOLDER_VIDEO_ID)
        assertThat(plan.folder.childrenLoaded).isFalse()
        val paths = harness.router.requests.map { urlPath(it) }
        assertThat(paths).containsExactly(
            "/2/sharing/get_shared_link_metadata",
            "/2/files/list_folder",
        ).inOrder()
    }

    @Test
    fun `repeated cursor is rejected as a malformed provider response`() = runTest {
        val loopCursor = "syn_dropbox_cursor_loop"
        val routes = listOf(
            folderMetadataRoute(),
            listingRoute(
                response = CloudMockResponse(
                    200,
                    """{"entries":[],"cursor":"$loopCursor","has_more":true}""",
                ),
                name = "test_loop_first",
            ),
            listingRoute(
                path = "/2/files/list_folder/continue",
                response = CloudMockResponse(
                    200,
                    """{"entries":[],"cursor":"$loopCursor","has_more":true}""",
                ),
                name = "test_loop_continue",
            ),
        )
        val harness = Harness(routes = routes)

        val error = harness.resolver.resolve(sharedFolderLink(), signedIn).failure()

        assertThat(error).isInstanceOf(CloudError.MalformedResponse::class.java)
        assertThat(error.restriction).isEqualTo(CloudRestrictionReason.MALFORMED_RESPONSE)
        assertThat(error.retryable).isTrue()
        // The guard stops the loop after the repeated cursor reappears: metadata, page 1, page 2.
        assertThat(harness.router.requests.map { urlPath(it) }).containsExactly(
            "/2/sharing/get_shared_link_metadata",
            "/2/files/list_folder",
            "/2/files/list_folder/continue",
        ).inOrder()
    }

    @Test
    fun `has_more without a cursor is rejected as a malformed provider response`() = runTest {
        val routes = listOf(
            folderMetadataRoute(),
            listingRoute(
                response = CloudMockResponse(200, """{"entries":[],"has_more":true}"""),
                name = "test_missing_cursor",
            ),
        )
        val harness = Harness(routes = routes)

        val error = harness.resolver.resolve(sharedFolderLink(), signedIn).failure()

        assertThat(error).isInstanceOf(CloudError.MalformedResponse::class.java)
        assertThat(error.httpStatus).isEqualTo(200)
    }

    @Test
    fun `resolver config rejects non-positive caps`() {
        val pageCap = try {
            DropboxResolverConfig(maxListPages = 0)
            null
        } catch (expected: IllegalArgumentException) {
            expected
        }
        val entryCap = try {
            DropboxResolverConfig(maxFolderEntries = 0)
            null
        } catch (expected: IllegalArgumentException) {
            expected
        }
        val depthCap = try {
            DropboxResolverConfig(maxFolderDepth = -1)
            null
        } catch (expected: IllegalArgumentException) {
            expected
        }
        assertThat(pageCap).isNotNull()
        assertThat(entryCap).isNotNull()
        assertThat(depthCap).isNotNull()
        // Depth 0 is valid: list direct children only.
        assertThat(DropboxResolverConfig(maxFolderDepth = 0).maxFolderDepth).isEqualTo(0)
    }

    // endregion

    // region auth, session refresh and cancellation

    @Test
    fun `expired session with a refreshable credential fails before any HTTP call`() = runTest {
        val expired = CloudAuthState.Expired(CloudProvider.DROPBOX, canRefresh = true)
        val harness = Harness(auth = expired)

        val error = harness.resolver.resolve(sharedFileLink(), expired).failure()

        assertThat(error).isInstanceOf(CloudError.SessionExpired::class.java)
        val sessionExpired = error as CloudError.SessionExpired
        assertThat(sessionExpired.refreshAvailable).isTrue()
        assertThat(sessionExpired.httpStatus).isNull()
        assertThat(error.restriction).isEqualTo(CloudRestrictionReason.SESSION_EXPIRED)
        assertThat(error.retryable).isFalse()
        assertThat(error.promptsSignIn).isTrue()
        assertThat(harness.router.requests).isEmpty()
    }

    @Test
    fun `expired session whose refresh credential is unusable requires a fresh sign-in`() = runTest {
        val expired = CloudAuthState.Expired(CloudProvider.DROPBOX, canRefresh = false)
        val harness = Harness(auth = expired)

        val error = harness.resolver.resolve(sharedFolderLink(), expired).failure()

        assertThat(error).isInstanceOf(CloudError.SignInRequired::class.java)
        assertThat(error.restriction).isEqualTo(CloudRestrictionReason.SIGN_IN_REQUIRED)
        assertThat(error.httpStatus).isNull()
        assertThat(harness.router.requests).isEmpty()
    }

    @Test
    fun `a token past its stored expiry is treated as an expired session with no network call`() = runTest {
        val stale = CloudAuthState.TokenPresent(
            provider = CloudProvider.DROPBOX,
            expiresAtEpochMillis = 500L,
        )
        val harness = Harness(auth = stale, now = 1_000L)

        val error = harness.resolver.resolve(sharedFileLink(), stale).failure()

        assertThat(error).isInstanceOf(CloudError.SessionExpired::class.java)
        assertThat((error as CloudError.SessionExpired).refreshAvailable).isTrue()
        assertThat(harness.router.requests).isEmpty()
    }

    @Test
    fun `a token still inside its stored expiry proceeds to the provider`() = runTest {
        val fresh = CloudAuthState.TokenPresent(
            provider = CloudProvider.DROPBOX,
            expiresAtEpochMillis = 9_999_999L,
        )
        val harness = Harness(auth = fresh, now = 1_000L)

        val plan = harness.resolver.resolve(sharedFileLink(), fresh).plan()

        assertThat(plan).isInstanceOf(CloudDownloadPlan.DirectDownload::class.java)
        assertThat(harness.router.requests).hasSize(1)
    }

    @Test
    fun `provider rejected token maps to session expired with refresh available`() = runTest {
        val harness = Harness(token = dbx.EXPIRED_ACCESS_TOKEN)

        val error = harness.resolver.resolve(sharedFileLink(), signedIn).failure()

        assertThat(error).isInstanceOf(CloudError.SessionExpired::class.java)
        val sessionExpired = error as CloudError.SessionExpired
        assertThat(sessionExpired.refreshAvailable).isTrue()
        assertThat(sessionExpired.httpStatus).isEqualTo(401)
        assertThat(sessionExpired.providerCode.orEmpty()).contains("expired_access_token")
        assertThat(harness.router.requests.single().header("Authorization"))
            .isEqualTo("Bearer ${dbx.EXPIRED_ACCESS_TOKEN}")
        assertThat(harness.router.unmatchedRequests).isEmpty()
    }

    @Test
    fun `signed out state requires sign-in without touching the network`() = runTest {
        val signedOut = CloudAuthState.SignedOut(CloudProvider.DROPBOX)
        val harness = Harness(auth = signedOut)

        val error = harness.resolver.resolve(sharedFileLink(), signedOut).failure()

        assertThat(error).isInstanceOf(CloudError.SignInRequired::class.java)
        assertThat(error.httpStatus).isNull()
        assertThat(error.promptsSignIn).isTrue()
        assertThat(harness.router.requests).isEmpty()
    }

    @Test
    fun `blocked account is reported as AccountBlocked and does not prompt for sign-in`() = runTest {
        val blocked = CloudAuthState.Blocked(CloudProvider.DROPBOX)
        val harness = Harness(auth = blocked)

        val error = harness.resolver.resolve(sharedFolderLink(), blocked).failure()

        assertThat(error).isInstanceOf(CloudError.AccountBlocked::class.java)
        assertThat(error.restriction).isEqualTo(CloudRestrictionReason.ACCOUNT_BLOCKED)
        assertThat(error.promptsSignIn).isFalse()
        assertThat(harness.router.requests).isEmpty()
    }

    @Test
    fun `missing access token fails with SignInRequired instead of sending an unauthenticated call`() = runTest {
        val harness = Harness(token = null)

        val error = harness.resolver.resolve(sharedFileLink(), signedIn).failure()

        assertThat(error).isInstanceOf(CloudError.SignInRequired::class.java)
        assertThat(harness.router.requests).isEmpty()
    }

    @Test
    fun `authState reads the stored token provider snapshot`() = runTest {
        val stored = CloudAuthState.TokenPresent(CloudProvider.DROPBOX, expiresAtEpochMillis = 42L)
        assertThat(Harness(auth = stored).resolver.authState()).isEqualTo(stored)

        val withoutProvider = DropboxResolver(http = MockDropboxPort(CloudMockRouter()), accessTokens = { "syn" })
        assertThat(withoutProvider.authState()).isEqualTo(CloudAuthState.SignedOut(CloudProvider.DROPBOX))
    }

    @Test
    fun `cancellation propagates and is never mapped to a transient failure`() = runTest {
        val cancellingPort = object : DropboxHttpPort {
            override suspend fun post(
                url: String,
                headers: Map<String, String>,
                body: String,
            ): DropboxHttpResponse = throw CancellationException("synthetic cancellation")
        }
        val resolver = DropboxResolver(http = cancellingPort, accessTokens = { dbx.SYNTHETIC_ACCESS_TOKEN })

        var thrown: CancellationException? = null
        try {
            resolver.resolve(sharedFileLink(), signedIn)
        } catch (expected: CancellationException) {
            thrown = expected
        }

        assertThat(thrown).isNotNull()
        assertThat(thrown!!.message).isEqualTo("synthetic cancellation")
    }

    @Test
    fun `transport failure maps to a retryable transient failure`() = runTest {
        val failingPort = object : DropboxHttpPort {
            override suspend fun post(
                url: String,
                headers: Map<String, String>,
                body: String,
            ): DropboxHttpResponse = throw java.io.IOException("synthetic transport failure")
        }
        val resolver = DropboxResolver(http = failingPort, accessTokens = { dbx.SYNTHETIC_ACCESS_TOKEN })

        val result = resolver.resolve(sharedFileLink(), signedIn)

        val error = (result as CloudResult.Failure).error
        assertThat(error).isInstanceOf(CloudError.TransientFailure::class.java)
        assertThat(error.retryable).isTrue()
        assertThat(error.message).doesNotContain("synthetic transport failure")
    }

    // endregion

    // region error mapping conformance

    @Test
    fun `rate limited provider response maps to RateLimited with retry-after seconds`() = runTest {
        val routes = listOf(
            folderMetadataRoute(),
            listingRoute(response = dbx.errorRateLimit, name = "test_rate_limit"),
        )
        val harness = Harness(routes = routes)

        val error = harness.resolver.resolve(sharedFolderLink(), signedIn).failure()

        assertThat(error).isInstanceOf(CloudError.RateLimited::class.java)
        assertThat(error.httpStatus).isEqualTo(429)
        assertThat(error.retryAfterSeconds).isEqualTo(60L)
        assertThat(error.restriction).isEqualTo(CloudRestrictionReason.RATE_LIMITED)
        assertThat(error.retryable).isTrue()
    }

    @Test
    fun `server errors map to a retryable transient failure`() = runTest {
        val responses = listOf(dbx.errorInternal, dbx.errorServiceUnavailable)
        for (response in responses) {
            val routes = listOf(
                folderMetadataRoute(),
                listingRoute(response = response, name = "test_server_error_${response.status}"),
            )
            val harness = Harness(routes = routes)

            val error = harness.resolver.resolve(sharedFolderLink(), signedIn).failure()

            assertThat(error).isInstanceOf(CloudError.TransientFailure::class.java)
            assertThat(error.httpStatus).isEqualTo(response.status)
            assertThat(error.retryable).isTrue()
            assertThat(error.restriction).isEqualTo(CloudRestrictionReason.TRANSIENT_FAILURE)
        }
    }

    @Test
    fun `shared link specific errors map to typed errors`() = runTest {
        // Expired link (synthetic shared_link_not_found shape on HTTP 409).
        val expired = Harness().resolver.resolve(
            sharedFolderLink().copy(normalizedUrl = dbx.expiredSharedLinkUrl),
            signedIn,
        ).failure()
        assertThat(expired).isInstanceOf(CloudError.NotFound::class.java)
        assertThat(expired.httpStatus).isEqualTo(409)
        assertThat(expired.restriction).isEqualTo(CloudRestrictionReason.NOT_FOUND)

        // Access-denied link (shared_link_access_denied on HTTP 403).
        val restricted = Harness().resolver.resolve(
            sharedFolderLink().copy(normalizedUrl = dbx.restrictedSharedLinkUrl),
            signedIn,
        ).failure()
        assertThat(restricted).isInstanceOf(CloudError.AccessDenied::class.java)
        assertThat(restricted.httpStatus).isEqualTo(403)
        assertThat(restricted.restriction).isEqualTo(CloudRestrictionReason.ACCESS_DENIED)
        assertThat(restricted.promptsSignIn).isFalse()
    }

    @Test
    fun `endpoint path errors map to NotFound on both 409 and 404 statuses`() = runTest {
        for (response in listOf(dbx.errorNotFound, dbx.errorNotFoundHttp)) {
            val routes = listOf(
                folderMetadataRoute(response = response),
            )
            val harness = Harness(routes = routes)

            val error = harness.resolver.resolve(sharedFolderLink(), signedIn).failure()

            assertThat(error).isInstanceOf(CloudError.NotFound::class.java)
            assertThat(error.httpStatus).isEqualTo(response.status)
            assertThat(error.promptsSignIn).isFalse()
        }
    }

    @Test
    fun `insufficient permissions path error maps to AccessDenied`() = runTest {
        val routes = listOf(
            folderMetadataRoute(),
            listingRoute(response = dbx.errorRestrictedPath, name = "test_insufficient_permissions"),
        )
        val harness = Harness(routes = routes)

        val error = harness.resolver.resolve(sharedFolderLink(), signedIn).failure()

        assertThat(error).isInstanceOf(CloudError.AccessDenied::class.java)
        assertThat(error.httpStatus).isEqualTo(409)
        assertThat(error.promptsSignIn).isFalse()
    }

    @Test
    fun `malformed request error maps exactly as CloudErrorMapping defines`() = runTest {
        val routes = listOf(folderMetadataRoute(response = dbx.errorBadRequest))
        val harness = Harness(routes = routes)

        val error = harness.resolver.resolve(sharedFolderLink(), signedIn).failure()

        // Conformance: the resolver never reinterprets a provider payload; CloudErrorMapping does.
        val expected = CloudErrorMapping.map(
            CloudErrorInput(
                provider = CloudProvider.DROPBOX,
                statusCode = dbx.errorBadRequest.status,
                body = dbx.errorBadRequest.body,
                headers = dbx.errorBadRequest.headers,
                authState = signedIn,
            ),
        )
        assertThat(error).isEqualTo(expected)
        assertThat(error).isInstanceOf(CloudError.Unknown::class.java)
        assertThat(error.httpStatus).isEqualTo(400)
        assertThat(error.providerCode).isEqualTo("malformed_json")
        assertThat(error.promptsSignIn).isFalse()
    }

    @Test
    fun `owner disabled link permission is reported as owner-disabled and never as sign-in`() = runTest {
        val routes = listOf(
            folderMetadataRoute(
                name = "test_owner_disabled_link",
                response = CloudMockResponse(
                    200,
                    linkMetadataEnvelope(
                        dbx.sharedFileMetadataJson,
                        allowDownload = false,
                        requirePassword = false,
                    ),
                ),
            ),
        )
        val harness = Harness(routes = routes)

        val error = harness.resolver.resolve(sharedFileLink(), signedIn).failure()

        assertThat(error).isInstanceOf(CloudError.OwnerDisabledDownloads::class.java)
        assertThat(error.isOwnerDisabled).isTrue()
        assertThat(error.restriction).isEqualTo(CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS)
        assertThat(error.promptsSignIn).isFalse()
        assertThat(error.userAction).isEqualTo(CloudUserAction.CONTACT_OWNER)
        assertThat((error as CloudError.OwnerDisabledDownloads).providerCode).isEqualTo("allow_download")
    }

    @Test
    fun `a file the owner marked not downloadable is reported as owner-disabled`() = runTest {
        val routes = listOf(
            folderMetadataRoute(
                name = "test_not_downloadable_file",
                response = CloudMockResponse(
                    200,
                    linkMetadataEnvelope(
                        dbx.restrictedFileMetadataJson,
                        allowDownload = true,
                        requirePassword = false,
                    ),
                ),
            ),
        )
        val harness = Harness(routes = routes)

        val error = harness.resolver.resolve(sharedFileLink(), signedIn).failure()

        assertThat(error).isInstanceOf(CloudError.OwnerDisabledDownloads::class.java)
        assertThat((error as CloudError.OwnerDisabledDownloads).providerCode).isEqualTo("is_downloadable")
        assertThat(error.promptsSignIn).isFalse()
    }

    @Test
    fun `owner disabled provider error payload maps to owner-disabled on the listing path`() = runTest {
        val ownerDisabledPayload = """
            {
              "error_summary": "path/file_owner_disabled/...",
              "error": {
                ".tag": "path",
                "path": {".tag": "file_owner_disabled"}
              }
            }
        """.trimIndent()
        val routes = listOf(
            folderMetadataRoute(),
            listingRoute(
                response = CloudMockResponse(403, ownerDisabledPayload),
                name = "test_owner_disabled_listing",
            ),
        )
        val harness = Harness(routes = routes)

        val error = harness.resolver.resolve(sharedFolderLink(), signedIn).failure()

        assertThat(error).isInstanceOf(CloudError.OwnerDisabledDownloads::class.java)
        assertThat(error.httpStatus).isEqualTo(403)
        assertThat(error.promptsSignIn).isFalse()
        // CloudErrorMapping reports the matched payload token verbatim (the error_summary field).
        assertThat((error as CloudError.OwnerDisabledDownloads).providerCode)
            .isEqualTo("path/file_owner_disabled")
        assertThat(error.providerCode).contains("file_owner_disabled")
    }

    @Test
    fun `password protected shared link is restricted and never asks the user to sign in`() = runTest {
        val routes = listOf(
            folderMetadataRoute(
                name = "test_password_link",
                response = CloudMockResponse(
                    200,
                    linkMetadataEnvelope(
                        dbx.sharedFileMetadataJson,
                        allowDownload = true,
                        requirePassword = true,
                    ),
                ),
            ),
        )
        val harness = Harness(routes = routes)

        val error = harness.resolver.resolve(sharedFileLink(), signedIn).failure()

        assertThat(error).isInstanceOf(CloudError.RestrictedFile::class.java)
        assertThat((error as CloudError.RestrictedFile).providerCode).isEqualTo("require_password")
        assertThat(error.restriction).isEqualTo(CloudRestrictionReason.RESTRICTED_FILE)
        assertThat(error.promptsSignIn).isFalse()
        assertThat(harness.router.requests).hasSize(1)
    }

    @Test
    fun `malformed metadata JSON maps to MalformedResponse without echoing the body`() = runTest {
        val routes = listOf(
            folderMetadataRoute(response = CloudMockResponse(200, "{\"metadata\": {\"id\": \"id:syn\"")),
        )
        val harness = Harness(routes = routes)

        val error = harness.resolver.resolve(sharedFileLink(), signedIn).failure()

        assertThat(error).isInstanceOf(CloudError.MalformedResponse::class.java)
        assertThat(error.httpStatus).isEqualTo(200)
        assertThat(error.message).doesNotContain("id:syn")
        assertThat(error.providerCode).isNull()
    }

    @Test
    fun `malformed listing JSON maps to MalformedResponse`() = runTest {
        val routes = listOf(
            folderMetadataRoute(),
            listingRoute(response = CloudMockResponse(200, dbx.malformedJson), name = "test_malformed_listing"),
        )
        val harness = Harness(routes = routes)

        val error = harness.resolver.resolve(sharedFolderLink(), signedIn).failure()

        assertThat(error).isInstanceOf(CloudError.MalformedResponse::class.java)
        assertThat(error.httpStatus).isEqualTo(200)
        assertThat(error.retryable).isTrue()
    }

    @Test
    fun `metadata with an unknown entry tag maps to MalformedResponse`() = runTest {
        val routes = listOf(
            folderMetadataRoute(
                response = CloudMockResponse(
                    200,
                    """{"metadata":{".tag":"deleted","id":"id:syn_deleted","name":"Gone"},"link_permissions":{"allow_download":true,"require_password":false}}""",
                ),
            ),
        )
        val harness = Harness(routes = routes)

        val error = harness.resolver.resolve(sharedFileLink(), signedIn).failure()

        assertThat(error).isInstanceOf(CloudError.MalformedResponse::class.java)
    }

    @Test
    fun `listing entries with a non-integer size map to MalformedResponse`() = runTest {
        val badEntry = """{".tag":"file","id":"id:syn_bad_size","name":"Bad.bin","size":"big","is_downloadable":true}"""
        val routes = listOf(
            folderMetadataRoute(),
            listingRoute(
                response = CloudMockResponse(200, """{"entries":[$badEntry],"cursor":"c1","has_more":false}"""),
                name = "test_bad_size_listing",
            ),
        )
        val harness = Harness(routes = routes)

        val error = harness.resolver.resolve(sharedFolderLink(), signedIn).failure()

        assertThat(error).isInstanceOf(CloudError.MalformedResponse::class.java)
    }

    // endregion

    // region link forms, unsupported input and privacy

    @Test
    fun `non-Dropbox links and unsupported forms are rejected without any network call`() = runTest {
        val harness = Harness()
        val megaLink = CloudLink(
            provider = CloudProvider.MEGA,
            form = CloudLinkForm.MEGA_FILE,
            resourceId = "synMegaId001",
            resourceKind = CloudResourceKind.FILE,
            normalizedUrl = "https://mega.example.invalid/file/synMegaId001",
        )
        val unsupportedForm = CloudLink(
            provider = CloudProvider.DROPBOX,
            form = CloudLinkForm.MEGA_FILE,
            resourceId = dbx.SHARED_FILE_LINK_TOKEN,
            resourceKind = CloudResourceKind.FILE,
            normalizedUrl = dbx.sharedFileLinkUrl,
        )

        val wrongProvider = harness.resolver.resolve(megaLink, signedIn).failure()
        val wrongForm = harness.resolver.resolve(unsupportedForm, signedIn).failure()

        assertThat(wrongProvider).isInstanceOf(CloudError.UnsupportedLink::class.java)
        assertThat(wrongForm).isInstanceOf(CloudError.UnsupportedLink::class.java)
        assertThat(wrongProvider.restriction).isEqualTo(CloudRestrictionReason.UNSUPPORTED_LINK)
        assertThat(harness.router.requests).isEmpty()
    }

    @Test
    fun `supports only accepts Dropbox links`() {
        val resolver = Harness().resolver
        assertThat(resolver.provider).isEqualTo(CloudProvider.DROPBOX)
        assertThat(resolver.supports(sharedFileLink())).isTrue()
        assertThat(resolver.supports(sharedFolderLink())).isTrue()
        assertThat(
            resolver.supports(
                CloudLink(
                    provider = CloudProvider.GOOGLE_DRIVE,
                    form = CloudLinkForm.GOOGLE_DRIVE_FILE_PATH,
                    resourceId = "synDriveId001",
                    resourceKind = CloudResourceKind.FILE,
                    normalizedUrl = "https://drive.example.invalid/file/d/synDriveId001",
                ),
            ),
        ).isFalse()
    }

    @Test
    fun `SCL file and direct download forms resolve through the same shared link metadata flow`() = runTest {
        val sclFile = CloudLink(
            provider = CloudProvider.DROPBOX,
            form = CloudLinkForm.DROPBOX_SCL_FILE,
            resourceId = dbx.SHARED_FILE_LINK_TOKEN,
            resourceKind = CloudResourceKind.FILE,
            normalizedUrl = "https://www.dropbox.example.invalid/scl/fi/${dbx.SHARED_FILE_LINK_TOKEN}/Synthetic%20Shared%20Clip.mp4",
        )
        val plan = Harness().resolver.resolve(sclFile, signedIn).plan() as CloudDownloadPlan.DirectDownload
        assertThat(plan.target.url).isEqualTo(
            "https://www.dropbox.example.invalid/scl/fi/${dbx.SHARED_FILE_LINK_TOKEN}/Synthetic%20Shared%20Clip.mp4?dl=1",
        )

        val directFile = CloudLink(
            provider = CloudProvider.DROPBOX,
            form = CloudLinkForm.DROPBOX_DIRECT_FILE,
            resourceId = dbx.SHARED_FILE_LINK_TOKEN,
            resourceKind = CloudResourceKind.FILE,
            normalizedUrl = "https://dl.dropboxusercontent.com/s/${dbx.SHARED_FILE_LINK_TOKEN}/Synthetic%20Shared%20Clip.mp4?dl=1&raw=1",
        )
        // The metadata API call uses the canonical www.dropbox.com share URL form.
        assertThat(DropboxResolver.sharedLinkUrlForApi(directFile)).isEqualTo(
            "https://www.dropbox.com/s/${dbx.SHARED_FILE_LINK_TOKEN}/Synthetic%20Shared%20Clip.mp4?dl=1",
        )
    }

    @Test
    fun `expandFolder lists folder children by id without a shared link url`() = runTest {
        val harness = Harness()
        val folder = CloudNode(
            provider = CloudProvider.DROPBOX,
            id = dbx.SHARED_FOLDER_ID,
            name = "Synthetic Shared Folder",
            kind = CloudResourceKind.FOLDER,
        )

        val expanded = when (val result = harness.resolver.expandFolder(folder, signedIn)) {
            is CloudResult.Success -> result.value
            is CloudResult.Failure -> throw AssertionError("expected expansion but got ${result.error.restriction}")
        }

        assertThat(expanded.childrenLoaded).isTrue()
        assertThat(expanded.children.map { it.id })
            .containsExactly(dbx.FOLDER_VIDEO_ID, dbx.FOLDER_NOTES_ID, dbx.RESTRICTED_FILE_ID, dbx.SUBFOLDER_ID)
            .inOrder()
        assertThat(harness.router.requests[0].body.orEmpty()).doesNotContain("shared_link")
    }

    @Test
    fun `expandFolder rejects a file node and a foreign provider`() = runTest {
        val harness = Harness()
        val fileNode = CloudNode(
            provider = CloudProvider.DROPBOX,
            id = dbx.SHARED_FILE_ID,
            name = "Synthetic Shared Clip.mp4",
            kind = CloudResourceKind.FILE,
        )
        val foreign = CloudNode(
            provider = CloudProvider.MEGA,
            id = "synMegaFolder01",
            name = "Synthetic Mega Folder",
            kind = CloudResourceKind.FOLDER,
        )

        val fileResult = harness.resolver.expandFolder(fileNode, signedIn) as CloudResult.Failure
        val foreignResult = harness.resolver.expandFolder(foreign, signedIn) as CloudResult.Failure

        assertThat(fileResult.error).isInstanceOf(CloudError.Unknown::class.java)
        assertThat(foreignResult.error).isInstanceOf(CloudError.UnsupportedLink::class.java)
        assertThat(harness.router.requests).isEmpty()
    }

    @Test
    fun `resolving a raw non-cloud URL reports UnsupportedLink`() = runTest {
        val result = Harness().resolver.resolve("https://example.invalid/not-a-cloud-link", signedIn)

        val error = (result as CloudResult.Failure).error
        assertThat(error).isInstanceOf(CloudError.UnsupportedLink::class.java)
        assertThat(error.promptsSignIn).isFalse()
    }

    @Test
    fun `errors and plan renderings never leak the bearer token, share keys or raw share links`() = runTest {
        val shareKey = "syn-not-a-real-rlkey-0002"
        val token = dbx.SYNTHETIC_ACCESS_TOKEN
        val secretLink = dbx.expiredSharedLinkUrl

        val failure = Harness().resolver.resolve(
            sharedFolderLink(shareKey = shareKey).copy(normalizedUrl = secretLink),
            signedIn,
        ).failure()
        val failureText = buildString {
            append(failure.message.orEmpty())
            append(failure.toString())
            append(failure.providerCode.orEmpty())
        }

        assertThat(failureText).doesNotContain(token)
        assertThat(failureText).doesNotContain(shareKey)
        assertThat(failureText).doesNotContain(dbx.EXPIRED_SHARED_LINK_TOKEN)
        // `httpStatus=` in the rendered error is a status field, not a URL: check for URL shapes.
        assertThat(failureText).doesNotContain("https://")
        assertThat(failureText).doesNotContain("www.dropbox.com")
        assertThat(failureText).doesNotContain("dropboxapi.com")

        val plan = Harness().resolver.resolve(
            sharedFolderLink(shareKey = shareKey),
            signedIn,
        ).plan() as CloudDownloadPlan.ZipArchive
        val planText = buildString {
            append(plan.target.toString())
            append(plan.folder.toString())
            append(plan.link.toString())
            append(plan.toString())
        }

        // A plan legitimately carries the share link and its share key: the downloader needs them.
        // What it must never carry is the bearer token the resolver used for its API call.
        assertThat(planText).doesNotContain(token)
        assertThat(planText).doesNotContain("Authorization")
        assertThat(planText).contains("url=<redacted>")
        assertThat(planText).contains("shareKey=<redacted>")
        assertThat(plan.target.shareKey).isEqualTo(shareKey)
    }

    // endregion

    private fun urlPath(request: CloudMockRequest): String = request.path
}
