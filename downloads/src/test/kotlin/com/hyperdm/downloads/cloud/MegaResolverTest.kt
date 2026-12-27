package com.hyperdm.downloads.cloud

import com.google.common.truth.Truth.assertThat
import com.hyperdm.core.network.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * MEGA resolver tests (catalog 2.11.5, 2.11.8, W12-06, decision H4).
 *
 * Every provider interaction is served by the synthetic fixtures in [CloudMockFixtures.Mega]
 * through [CloudMockRouter] (or a deliberately custom canned response for a specific error shape).
 * There is no live MEGA call, no real credential and no real signed URL: every value here is the
 * fixture's `syn-not-a-real-` / `.example.invalid` placeholder.
 */
class MegaResolverTest {

    private val mega = CloudMockFixtures.Mega
    private val signedOut = CloudAuthState.SignedOut(CloudProvider.MEGA)
    private val signedIn = CloudAuthState.TokenPresent(CloudProvider.MEGA)
    private val syntheticKey = "synthetic-share-key-000"
    private val syntheticFolderKey = "synthetic-folder-key-000"
    private val syntheticPassword = "synthetic-password-not-real-0001"
    private val now = 1_767_225_600_000L

    // region harness

    /** [MegaHttpPort] backed by the synthetic router; no network is involved. */
    private class MockMegaPort(private val router: CloudMockRouter) : MegaHttpPort {
        override suspend fun post(
            url: String,
            headers: Map<String, String>,
            body: String,
        ): MegaHttpResponse {
            val response = router.handle(
                CloudMockRequest(method = "POST", url = url, headers = headers, body = body),
            )
            return MegaHttpResponse(
                status = response.status,
                body = response.bodyBytes.toString(Charsets.UTF_8),
                headers = response.headers,
            )
        }
    }

    private class RecordingSaver(private val failure: Throwable? = null) : MegaSessionSaver {
        val records = mutableListOf<MegaSessionRecord>()
        var attempts = 0
            private set

        override suspend fun save(session: MegaSessionRecord) {
            attempts += 1
            failure?.let { throw it }
            records += session
        }
    }

    private class Harness(
        routes: List<CloudMockRoute> = CloudMockFixtures.Mega.routes,
        private val auth: CloudAuthState = CloudAuthState.SignedOut(CloudProvider.MEGA),
        private val sessionToken: MegaSessionTokenResult? = null,
        private val saver: MegaSessionSaver? = null,
        config: MegaResolverConfig = MegaResolverConfig(),
        private val now: Long = 1_767_225_600_000L,
        httpFactory: (CloudMockRouter) -> MegaHttpPort = { MockMegaPort(it) },
        withTokenProvider: Boolean = true,
    ) {
        val router = CloudMockRouter(routes)
        val resolver = MegaResolver(
            http = httpFactory(router),
            tokens = if (withTokenProvider) {
                object : CloudTokenProvider {
                    override suspend fun authState(provider: CloudProvider): CloudAuthState =
                        if (provider == CloudProvider.MEGA) auth else CloudAuthState.SignedOut(provider)
                }
            } else {
                null
            },
            sessionTokens = sessionToken?.let { result -> MegaSessionTokenSource { result } },
            sessionSaver = saver,
            config = config,
            clock = { now },
        )
    }

    private fun CloudResult<CloudDownloadPlan>.plan(): CloudDownloadPlan = when (this) {
        is CloudResult.Success -> value
        is CloudResult.Failure -> throw AssertionError("expected a plan but got ${error.restriction}")
    }

    private fun CloudResult<CloudDownloadPlan>.expansion(): CloudDownloadPlan.FolderExpansion =
        when (val plan = plan()) {
            is CloudDownloadPlan.FolderExpansion -> plan
            else -> throw AssertionError("expected a folder expansion but got $plan")
        }

    private fun CloudResult<*>.failure(): CloudError = when (this) {
        is CloudResult.Failure -> error
        is CloudResult.Success -> throw AssertionError("expected a failure but got a value")
    }

    private fun <T> CloudResult<T>.value(): T = when (this) {
        is CloudResult.Success -> value
        is CloudResult.Failure -> throw AssertionError("expected success but got ${error.restriction}")
    }

    private fun megaFileLink(
        handle: String = mega.FILE_VIDEO_ONE_HANDLE,
        shareKey: String? = null,
        form: CloudLinkForm = CloudLinkForm.MEGA_FILE,
        kind: CloudResourceKind? = CloudResourceKind.FILE,
    ): CloudLink = CloudLink(
        provider = CloudProvider.MEGA,
        form = form,
        resourceId = handle,
        resourceKind = kind,
        shareKey = shareKey,
        normalizedUrl = "https://mega.nz/file/$handle",
    )

    private fun megaFolderLink(
        handle: String = mega.ROOT_FOLDER_HANDLE,
        shareKey: String? = null,
        kind: CloudResourceKind? = CloudResourceKind.FOLDER,
    ): CloudLink = CloudLink(
        provider = CloudProvider.MEGA,
        form = CloudLinkForm.MEGA_FOLDER,
        resourceId = handle,
        resourceKind = kind,
        shareKey = shareKey,
        normalizedUrl = "https://mega.nz/folder/$handle",
    )

    private fun driveLink(): CloudLink = CloudLink(
        provider = CloudProvider.GOOGLE_DRIVE,
        form = CloudLinkForm.GOOGLE_DRIVE_FILE_PATH,
        resourceId = "syn_drive_file_video_01",
        resourceKind = CloudResourceKind.FILE,
        normalizedUrl = "https://drive.google.com/file/d/syn_drive_file_video_01/view",
    )

    private fun route(
        name: String = "test_mega_route",
        response: CloudMockResponse,
        bodyAction: String? = null,
        bodyContains: String? = null,
        queryContains: Map<String, String> = emptyMap(),
    ): CloudMockRoute = CloudMockRoute(
        name = name,
        provider = CloudProvider.MEGA,
        method = "POST",
        path = "/cs",
        response = response,
        queryContains = queryContains,
        bodyContains = bodyContains,
        bodyAction = bodyAction,
    )

    private fun json(
        body: String,
        status: Int = 200,
        headers: Map<String, String> = emptyMap(),
    ): CloudMockResponse = CloudMockResponse(status = status, body = body, headers = headers)

    private fun folderNodeJson(handle: String, parent: String, name: String, type: Int = 1): String =
        """{"h": "$handle", "p": "$parent", "t": $type, "a": {"n": "$name"}, "ts": 1767225600}"""

    private fun fileNodeJson(handle: String, parent: String, name: String, size: Long? = null): String =
        if (size == null) {
            """{"h": "$handle", "p": "$parent", "t": 0, "a": {"n": "$name"}, "ts": 1767225600}"""
        } else {
            """{"h": "$handle", "p": "$parent", "t": 0, "a": {"n": "$name", "s": $size}, "ts": 1767225600}"""
        }

    private fun listingJson(vararg nodes: String): String = "[{\"f\": [${nodes.joinToString(", ")}]}]"

    private fun CloudMockRequest.jsonBody(): MegaJsonValue.Obj =
        MegaJson.parse(body.orEmpty()) as MegaJsonValue.Obj

    private suspend fun folderFailure(response: CloudMockResponse): CloudError {
        val harness = Harness(
            routes = listOf(route("test_mega_folder_failure", response, bodyAction = "f")),
            now = now,
        )
        return harness.resolver.resolve(megaFolderLink(), signedOut).failure()
    }

    private suspend fun fileFailure(response: CloudMockResponse, auth: CloudAuthState = signedOut): CloudError {
        val harness = Harness(
            routes = listOf(route("test_mega_file_failure", response, bodyAction = "g")),
            auth = auth,
            now = now,
        )
        return harness.resolver.resolve(megaFileLink(), auth).failure()
    }

    // endregion

    // region public links and folder expansion

    @Test
    fun `public file link resolves through the classifier to a direct download`() = runTest {
        val link = CloudUrlClassifier.classifyLink(
            "https://mega.nz/file/${mega.FILE_VIDEO_ONE_HANDLE}#$syntheticKey",
        )!!
        assertThat(link.provider).isEqualTo(CloudProvider.MEGA)
        assertThat(link.form).isEqualTo(CloudLinkForm.MEGA_FILE)
        assertThat(link.resourceId).isEqualTo(mega.FILE_VIDEO_ONE_HANDLE)
        assertThat(link.resourceKind).isEqualTo(CloudResourceKind.FILE)
        assertThat(link.shareKey).isEqualTo(syntheticKey)

        val harness = Harness(now = now)
        val plan = harness.resolver.resolve(link, signedOut).plan() as CloudDownloadPlan.DirectDownload

        assertThat(plan.link).isEqualTo(link)
        assertThat(plan.node.provider).isEqualTo(CloudProvider.MEGA)
        assertThat(plan.node.id).isEqualTo(mega.FILE_VIDEO_ONE_HANDLE)
        assertThat(plan.node.name).isEqualTo(mega.FILE_VIDEO_ONE_HANDLE)
        assertThat(plan.node.kind).isEqualTo(CloudResourceKind.FILE)
        assertThat(plan.node.sizeBytes).isEqualTo(mega.VIDEO_ONE_SIZE_BYTES)
        assertThat(plan.node.mimeType).isNull()
        assertThat(plan.node.fileCategory).isEqualTo(CloudFileCategory.OTHER)
        assertThat(plan.node.provenance.source).isEqualTo(CloudNodeSource.SHARED_LINK)
        assertThat(plan.node.downloadable).isTrue()

        assertThat(plan.target.provider).isEqualTo(CloudProvider.MEGA)
        assertThat(plan.target.nodeId).isEqualTo(mega.FILE_VIDEO_ONE_HANDLE)
        assertThat(plan.target.fileName).isEqualTo(mega.FILE_VIDEO_ONE_HANDLE)
        assertThat(plan.target.url).isEqualTo(mega.fileDownloadUrl)
        assertThat(plan.target.sizeBytes).isEqualTo(mega.VIDEO_ONE_SIZE_BYTES)
        assertThat(plan.target.relativePath).isNull()
        assertThat(plan.target.requiresBearerAuth).isFalse()
        assertThat(plan.target.shareKey).isEqualTo(syntheticKey)

        assertThat(harness.router.requests).hasSize(1)
        assertThat(harness.router.unmatchedRequests).isEmpty()
        val request = harness.router.requests.single()
        assertThat(request.method).isEqualTo("POST")
        assertThat(request.host).isEqualTo("g.api.mega.co.nz")
        assertThat(request.path).isEqualTo("/cs")
        assertThat(request.queryParam("sid")).isNull()
        assertThat(request.header("Content-Type")).contains("application/json")
        val body = request.jsonBody()
        assertThat(body.stringOrNull("a")).isEqualTo("g")
        assertThat(body.longOrNull("g")).isEqualTo(1L)
        assertThat(body.stringOrNull("n")).isEqualTo(mega.FILE_VIDEO_ONE_HANDLE)

        // No raw URL, signed token or share key leaks through toString.
        val planText = plan.toString()
        assertThat(planText).doesNotContain("downloads.example.invalid")
        assertThat(planText).doesNotContain("syn-not-a-real-token-0003")
        assertThat(planText).doesNotContain(syntheticKey)
    }

    @Test
    fun `embed and legacy file links resolve as public file links`() = runTest {
        val embed = CloudUrlClassifier.classifyLink(
            "https://mega.nz/embed/${mega.FILE_VIDEO_ONE_HANDLE}#$syntheticKey",
        )!!
        assertThat(embed.form).isEqualTo(CloudLinkForm.MEGA_EMBED)
        val embedPlan = Harness(now = now).resolver.resolve(embed, signedOut).plan()
        assertThat(embedPlan).isInstanceOf(CloudDownloadPlan.DirectDownload::class.java)

        val legacy = CloudUrlClassifier.classifyLink(
            "https://mega.co.nz/#!${mega.FILE_VIDEO_ONE_HANDLE}!$syntheticKey",
        )!!
        assertThat(legacy.form).isEqualTo(CloudLinkForm.MEGA_LEGACY_FILE)
        assertThat(legacy.resourceId).isEqualTo(mega.FILE_VIDEO_ONE_HANDLE)
        assertThat(legacy.shareKey).isEqualTo(syntheticKey)
        val legacyPlan = Harness(now = now).resolver.resolve(legacy, signedOut).plan() as CloudDownloadPlan.DirectDownload
        assertThat(legacyPlan.target.url).isEqualTo(mega.fileDownloadUrl)
        assertThat(legacyPlan.target.shareKey).isEqualTo(syntheticKey)
    }

    @Test
    fun `folder link expands nested folders and reports honest size totals`() = runTest {
        val link = CloudUrlClassifier.classifyLink(
            "https://mega.nz/folder/${mega.ROOT_FOLDER_HANDLE}#$syntheticFolderKey",
        )!!
        assertThat(link.form).isEqualTo(CloudLinkForm.MEGA_FOLDER)

        val harness = Harness(now = now)
        val expansion = harness.resolver.resolve(link, signedOut).expansion()
        val root = expansion.folder

        assertThat(root.id).isEqualTo(mega.ROOT_FOLDER_HANDLE)
        assertThat(root.name).isEqualTo("Synthetic Folder")
        assertThat(root.kind).isEqualTo(CloudResourceKind.FOLDER)
        assertThat(root.childrenLoaded).isTrue()
        assertThat(root.downloadable).isTrue()
        assertThat(root.provenance.source).isEqualTo(CloudNodeSource.SHARED_LINK)
        assertThat(root.modifiedAtEpochMillis).isEqualTo(1_767_225_600_000L)
        assertThat(root.sizeBytes).isEqualTo(mega.ROOT_FOLDER_TOTAL_BYTES)
        assertThat(root.totalSizeBytes()).isEqualTo(mega.ROOT_FOLDER_TOTAL_BYTES)

        assertThat(root.children.map { it.name }).containsExactly(
            "Synthetic Subfolder",
            "Synthetic Empty Folder",
            "Synthetic Video One.mp4",
            "Synthetic Video Two.mp4",
            "Synthetic Zero Byte File.txt",
        ).inOrder()

        val subfolder = root.find(mega.CHILD_FOLDER_HANDLE)!!
        assertThat(subfolder.kind).isEqualTo(CloudResourceKind.FOLDER)
        assertThat(subfolder.name).isEqualTo("Synthetic Subfolder")
        assertThat(subfolder.childrenLoaded).isTrue()
        assertThat(subfolder.sizeBytes).isEqualTo(mega.CHILD_FOLDER_BYTES)
        assertThat(subfolder.totalSizeBytes()).isEqualTo(mega.CHILD_FOLDER_BYTES)
        assertThat(subfolder.provenance.source).isEqualTo(CloudNodeSource.FOLDER_LISTING)
        assertThat(subfolder.provenance.parentId).isEqualTo(mega.ROOT_FOLDER_HANDLE)
        assertThat(subfolder.provenance.relativePath).isEqualTo("Synthetic Subfolder")
        assertThat(subfolder.children.map { it.id }).containsExactly(
            mega.FILE_PHOTO_HANDLE,
            mega.FILE_ARCHIVE_HANDLE,
        ).inOrder()
        val photo = subfolder.find(mega.FILE_PHOTO_HANDLE)!!
        assertThat(photo.provenance.parentId).isEqualTo(mega.CHILD_FOLDER_HANDLE)
        assertThat(photo.provenance.relativePath).isEqualTo("Synthetic Subfolder/Synthetic Photo.jpg")
        assertThat(photo.fileCategory).isEqualTo(CloudFileCategory.IMAGE)
        assertThat(photo.mimeType).isEqualTo("image/jpeg")
        assertThat(photo.sizeBytes).isEqualTo(mega.PHOTO_SIZE_BYTES)
        val archive = subfolder.find(mega.FILE_ARCHIVE_HANDLE)!!
        assertThat(archive.fileCategory).isEqualTo(CloudFileCategory.ARCHIVE)
        assertThat(archive.mimeType).isEqualTo("application/zip")
        assertThat(archive.sizeBytes).isEqualTo(mega.ARCHIVE_SIZE_BYTES)

        val emptyFolder = root.find(mega.EMPTY_FOLDER_HANDLE)!!
        assertThat(emptyFolder.childrenLoaded).isTrue()
        assertThat(emptyFolder.children).isEmpty()
        assertThat(emptyFolder.sizeBytes).isEqualTo(0L)
        assertThat(emptyFolder.totalSizeBytes()).isEqualTo(0L)

        val video = root.find(mega.FILE_VIDEO_ONE_HANDLE)!!
        assertThat(video.provenance.parentId).isEqualTo(mega.ROOT_FOLDER_HANDLE)
        assertThat(video.provenance.relativePath).isEqualTo("Synthetic Video One.mp4")
        assertThat(video.fileCategory).isEqualTo(CloudFileCategory.VIDEO)
        assertThat(video.mimeType).isEqualTo("video/mp4")
        assertThat(video.sizeBytes).isEqualTo(mega.VIDEO_ONE_SIZE_BYTES)
        val zeroByte = root.find(mega.FILE_ZERO_BYTE_HANDLE)!!
        assertThat(zeroByte.sizeBytes).isEqualTo(0L)
        assertThat(zeroByte.fileCategory).isEqualTo(CloudFileCategory.DOCUMENT)
        assertThat(zeroByte.mimeType).isEqualTo("text/plain")

        assertThat(root.flatten()).hasSize(8)
        assertThat(expansion.skipped).isEmpty()

        val targets = expansion.targets
        assertThat(targets.map { it.relativePath }).containsExactly(
            "Synthetic Subfolder/Synthetic Archive.zip",
            "Synthetic Subfolder/Synthetic Photo.jpg",
            "Synthetic Video One.mp4",
            "Synthetic Video Two.mp4",
            "Synthetic Zero Byte File.txt",
        ).inOrder()
        assertThat(targets.map { it.nodeId }).containsExactly(
            mega.FILE_ARCHIVE_HANDLE,
            mega.FILE_PHOTO_HANDLE,
            mega.FILE_VIDEO_ONE_HANDLE,
            mega.FILE_VIDEO_TWO_HANDLE,
            mega.FILE_ZERO_BYTE_HANDLE,
        ).inOrder()
        assertThat(targets.map { it.fileName }).containsExactly(
            "Synthetic Archive.zip",
            "Synthetic Photo.jpg",
            "Synthetic Video One.mp4",
            "Synthetic Video Two.mp4",
            "Synthetic Zero Byte File.txt",
        ).inOrder()
        assertThat(targets.map { it.sizeBytes }).containsExactly(
            mega.ARCHIVE_SIZE_BYTES,
            mega.PHOTO_SIZE_BYTES,
            mega.VIDEO_ONE_SIZE_BYTES,
            mega.VIDEO_TWO_SIZE_BYTES,
            mega.ZERO_BYTE_SIZE_BYTES,
        ).inOrder()
        for (target in targets) {
            assertThat(target.provider).isEqualTo(CloudProvider.MEGA)
            assertThat(target.url).isEqualTo(mega.fileDownloadUrl)
            assertThat(target.requiresBearerAuth).isFalse()
            assertThat(target.shareKey).isEqualTo(syntheticFolderKey)
            assertThat(CloudPathSafety.isSafeRelativePath(target.relativePath!!)).isTrue()
        }

        assertThat(harness.router.unmatchedRequests).isEmpty()
        assertThat(harness.router.requests).hasSize(6)
        for (request in harness.router.requests) {
            assertThat(request.host).isEqualTo("g.api.mega.co.nz")
            assertThat(request.path).isEqualTo("/cs")
            assertThat(request.queryParam("sid")).isNull()
        }
        val listRequests = harness.router.requests.filter { it.jsonBody().stringOrNull("a") == "f" }
        assertThat(listRequests).hasSize(1)
        assertThat(listRequests.single().jsonBody().stringOrNull("c")).isEqualTo(mega.ROOT_FOLDER_HANDLE)
        assertThat(listRequests.single().jsonBody().longOrNull("r")).isEqualTo(1L)
        val downloadRequests = harness.router.requests.filter { it.jsonBody().stringOrNull("a") == "g" }
        assertThat(downloadRequests).hasSize(5)
        assertThat(downloadRequests.map { it.jsonBody().stringOrNull("n") }).containsExactly(
            mega.FILE_PHOTO_HANDLE,
            mega.FILE_ARCHIVE_HANDLE,
            mega.FILE_VIDEO_ONE_HANDLE,
            mega.FILE_VIDEO_TWO_HANDLE,
            mega.FILE_ZERO_BYTE_HANDLE,
        )

        val expansionText = expansion.toString()
        assertThat(expansionText).doesNotContain("downloads.example.invalid")
        assertThat(expansionText).doesNotContain("syn-not-a-real-token-0003")
        assertThat(expansionText).doesNotContain(syntheticFolderKey)
    }

    @Test
    fun `legacy folder links classify and expand`() = runTest {
        val legacy = CloudUrlClassifier.classifyLink(
            "https://mega.co.nz/#F!${mega.ROOT_FOLDER_HANDLE}!$syntheticFolderKey",
        )!!
        assertThat(legacy.form).isEqualTo(CloudLinkForm.MEGA_LEGACY_FOLDER)
        assertThat(legacy.resourceKind).isEqualTo(CloudResourceKind.FOLDER)
        assertThat(legacy.shareKey).isEqualTo(syntheticFolderKey)

        val expansion = Harness(now = now).resolver.resolve(legacy, signedOut).expansion()
        assertThat(expansion.folder.id).isEqualTo(mega.ROOT_FOLDER_HANDLE)
        assertThat(expansion.folder.sizeBytes).isEqualTo(mega.ROOT_FOLDER_TOTAL_BYTES)
        assertThat(expansion.targets).hasSize(5)
        assertThat(expansion.targets.all { it.shareKey == syntheticFolderKey }).isTrue()
    }

    @Test
    fun `an empty folder with a listed root is genuinely empty and totals zero`() = runTest {
        val listing = listingJson(
            folderNodeJson(mega.ROOT_FOLDER_HANDLE, "", "Synthetic Empty Root"),
        )
        val harness = Harness(
            routes = listOf(route("test_mega_empty_folder", json(listing), bodyAction = "f")),
            now = now,
        )
        val expansion = harness.resolver.resolve(megaFolderLink(), signedOut).expansion()

        assertThat(expansion.folder.name).isEqualTo("Synthetic Empty Root")
        assertThat(expansion.folder.children).isEmpty()
        assertThat(expansion.folder.childrenLoaded).isTrue()
        assertThat(expansion.folder.sizeBytes).isEqualTo(0L)
        assertThat(expansion.folder.totalSizeBytes()).isEqualTo(0L)
        assertThat(expansion.targets).isEmpty()
        assertThat(expansion.skipped).isEmpty()
        assertThat(harness.router.requests).hasSize(1)
        assertThat(harness.router.unmatchedRequests).isEmpty()
    }

    @Test
    fun `a file size missing from the listing leaves totals unknown while the target uses the download size`() = runTest {
        val listing = listingJson(
            folderNodeJson(mega.ROOT_FOLDER_HANDLE, "", "Synthetic Root"),
            fileNodeJson(mega.FILE_VIDEO_ONE_HANDLE, mega.ROOT_FOLDER_HANDLE, "Synthetic Clip.mp4", size = null),
        )
        val harness = Harness(
            routes = listOf(
                route("test_mega_listing", json(listing), bodyAction = "f"),
                route("test_mega_download", json(mega.fileDownloadLinkResponseJson), bodyAction = "g"),
            ),
            now = now,
        )
        val expansion = harness.resolver.resolve(megaFolderLink(), signedOut).expansion()
        val file = expansion.folder.find(mega.FILE_VIDEO_ONE_HANDLE)!!

        assertThat(file.sizeBytes).isNull()
        assertThat(expansion.folder.childrenLoaded).isTrue()
        assertThat(expansion.folder.sizeBytes).isNull()
        assertThat(expansion.folder.totalSizeBytes()).isNull()
        assertThat(expansion.targets).hasSize(1)
        assertThat(expansion.targets.single().sizeBytes).isEqualTo(mega.VIDEO_ONE_SIZE_BYTES)
    }

    @Test
    fun `duplicate or cyclic handles are not trusted into an unbounded or double-counted tree`() = runTest {
        val duplicateListing = listingJson(
            folderNodeJson(mega.ROOT_FOLDER_HANDLE, "", "Synthetic Root"),
            fileNodeJson(mega.FILE_VIDEO_ONE_HANDLE, mega.ROOT_FOLDER_HANDLE, "First.mp4", mega.VIDEO_ONE_SIZE_BYTES),
            fileNodeJson(mega.FILE_VIDEO_ONE_HANDLE, mega.ROOT_FOLDER_HANDLE, "Second.mp4", mega.VIDEO_ONE_SIZE_BYTES),
        )
        val duplicateHarness = Harness(
            routes = listOf(
                route("test_mega_duplicate_listing", json(duplicateListing), bodyAction = "f"),
                route("test_mega_duplicate_download", json(mega.fileDownloadLinkResponseJson), bodyAction = "g"),
            ),
            now = now,
        )
        val duplicate = duplicateHarness.resolver.resolve(megaFolderLink(), signedOut).expansion()
        assertThat(duplicate.folder.children).hasSize(1)
        assertThat(duplicate.folder.childrenLoaded).isFalse()
        assertThat(duplicate.folder.sizeBytes).isNull()
        // The W12-01 contract's totalSizeBytes() still sums the listed children of an incomplete
        // folder; callers must check childrenLoaded/sizeBytes for the aggregate's honesty.
        assertThat(duplicate.folder.children.single().sizeBytes).isEqualTo(mega.VIDEO_ONE_SIZE_BYTES)
        assertThat(duplicate.targets).hasSize(1)
        assertThat(duplicateHarness.router.requests).hasSize(2)

        val cyclicListing = listingJson(
            folderNodeJson(mega.ROOT_FOLDER_HANDLE, "", "Synthetic Root"),
            folderNodeJson(mega.CHILD_FOLDER_HANDLE, mega.ROOT_FOLDER_HANDLE, "Loop"),
            folderNodeJson(mega.CHILD_FOLDER_HANDLE, mega.CHILD_FOLDER_HANDLE, "Loop"),
        )
        val cyclicHarness = Harness(
            routes = listOf(route("test_mega_cyclic_listing", json(cyclicListing), bodyAction = "f")),
            now = now,
        )
        val cyclic = cyclicHarness.resolver.resolve(megaFolderLink(), signedOut).expansion()
        assertThat(cyclic.folder.childrenLoaded).isFalse()
        assertThat(cyclic.folder.sizeBytes).isNull()
        assertThat(cyclic.targets).isEmpty()
        assertThat(cyclicHarness.router.requests).hasSize(1)
    }

    @Test
    fun `expansion caps are honest about incomplete listings`() = runTest {
        val depthZeroHarness = Harness(config = MegaResolverConfig(maxFolderDepth = 0), now = now)
        val depthZero = depthZeroHarness.resolver.resolve(megaFolderLink(), signedOut).expansion()
        assertThat(depthZero.folder.children).isEmpty()
        assertThat(depthZero.folder.childrenLoaded).isFalse()
        assertThat(depthZero.folder.sizeBytes).isNull()
        assertThat(depthZero.folder.totalSizeBytes()).isNull()
        assertThat(depthZero.targets).isEmpty()
        assertThat(depthZeroHarness.router.requests).hasSize(1)

        val depthOneHarness = Harness(config = MegaResolverConfig(maxFolderDepth = 1), now = now)
        val depthOne = depthOneHarness.resolver.resolve(megaFolderLink(), signedOut).expansion()
        assertThat(depthOne.folder.children).hasSize(5)
        assertThat(depthOne.folder.childrenLoaded).isFalse()
        assertThat(depthOne.folder.sizeBytes).isNull()
        assertThat(depthOne.folder.totalSizeBytes()).isNull()
        val childFolder = depthOne.folder.find(mega.CHILD_FOLDER_HANDLE)!!
        assertThat(childFolder.childrenLoaded).isFalse()
        assertThat(childFolder.sizeBytes).isNull()
        assertThat(childFolder.children).isEmpty()
        assertThat(depthOne.targets.map { it.nodeId }).containsExactly(
            mega.FILE_VIDEO_ONE_HANDLE,
            mega.FILE_VIDEO_TWO_HANDLE,
            mega.FILE_ZERO_BYTE_HANDLE,
        )
        assertThat(depthOneHarness.router.requests.count { it.jsonBody().stringOrNull("a") == "g" }).isEqualTo(3)

        val nodeCapHarness = Harness(config = MegaResolverConfig(maxFolderNodes = 2), now = now)
        val nodeCapped = nodeCapHarness.resolver.resolve(megaFolderLink(), signedOut).expansion()
        assertThat(nodeCapped.folder.children).hasSize(1)
        assertThat(nodeCapped.folder.childrenLoaded).isFalse()
        assertThat(nodeCapped.folder.sizeBytes).isNull()
        assertThat(nodeCapped.folder.totalSizeBytes()).isNull()
        assertThat(nodeCapped.targets).isEmpty()
        assertThat(nodeCapHarness.router.requests).hasSize(1)
    }

    @Test
    fun `hostile node names are sanitized into safe targets and relative paths`() = runTest {
        val listing = listingJson(
            folderNodeJson(mega.ROOT_FOLDER_HANDLE, "", "Root"),
            folderNodeJson(mega.CHILD_FOLDER_HANDLE, mega.ROOT_FOLDER_HANDLE, "Sub/Dir"),
            fileNodeJson(mega.FILE_VIDEO_ONE_HANDLE, mega.CHILD_FOLDER_HANDLE, "../Clip: Part/1?.mp4", 1024L),
            fileNodeJson(mega.FILE_VIDEO_TWO_HANDLE, mega.CHILD_FOLDER_HANDLE, "..", 512L),
        )
        val harness = Harness(
            routes = listOf(
                route("test_mega_hostile_listing", json(listing), bodyAction = "f"),
                route("test_mega_hostile_download", json(mega.fileDownloadLinkResponseJson), bodyAction = "g"),
            ),
            now = now,
        )
        val expansion = harness.resolver.resolve(megaFolderLink(), signedOut).expansion()
        val subfolder = expansion.folder.find(mega.CHILD_FOLDER_HANDLE)!!

        assertThat(subfolder.name).isEqualTo("Sub_Dir")
        assertThat(subfolder.provenance.relativePath).isEqualTo("Sub_Dir")
        assertThat(expansion.targets.map { it.relativePath }).containsExactly(
            "Sub_Dir/.._Clip: Part_1?.mp4",
            "Sub_Dir/_",
        ).inOrder()
        for (target in expansion.targets) {
            assertThat(target.fileName).doesNotContain("/")
            assertThat(target.fileName).doesNotContain("\\")
            assertThat(CloudPathSafety.isSafeRelativePath(target.relativePath!!)).isTrue()
        }
    }

    @Test
    fun `duplicate file names receive unique relative paths`() = runTest {
        val listing = listingJson(
            folderNodeJson(mega.ROOT_FOLDER_HANDLE, "", "Root"),
            fileNodeJson(mega.FILE_VIDEO_ONE_HANDLE, mega.ROOT_FOLDER_HANDLE, "Clip.mp4", 1024L),
            fileNodeJson(mega.FILE_VIDEO_TWO_HANDLE, mega.ROOT_FOLDER_HANDLE, "Clip.mp4", 2048L),
        )
        val harness = Harness(
            routes = listOf(
                route("test_mega_duplicate_names_listing", json(listing), bodyAction = "f"),
                route("test_mega_duplicate_names_download", json(mega.fileDownloadLinkResponseJson), bodyAction = "g"),
            ),
            now = now,
        )
        val expansion = harness.resolver.resolve(megaFolderLink(), signedOut).expansion()
        assertThat(expansion.targets.map { it.relativePath }).containsExactly(
            "Clip.mp4",
            "Clip.mp4 (2)",
        ).inOrder()
    }

    // endregion

    // region restrictions and provider errors

    @Test
    fun `restricted file in a folder is skipped with its honest reason and never prompts sign in`() = runTest {
        val restrictedNode = fileNodeJson(mega.RESTRICTED_FILE_HANDLE, mega.ROOT_FOLDER_HANDLE, "Restricted Clip.mp4", 4096L)
        val listing = listingJson(
            folderNodeJson(mega.ROOT_FOLDER_HANDLE, "", "Synthetic Root"),
            restrictedNode,
            mega.videoOneNodeJson,
        )
        val harness = Harness(
            routes = listOf(
                route("test_mega_restricted_listing", json(listing), bodyAction = "f"),
                route(
                    "test_mega_restricted_download",
                    mega.errorDecryptionKey,
                    bodyAction = "g",
                    bodyContains = mega.RESTRICTED_FILE_HANDLE,
                ),
                route("test_mega_ok_download", json(mega.fileDownloadLinkResponseJson), bodyAction = "g"),
            ),
            now = now,
        )
        val expansion = harness.resolver.resolve(megaFolderLink(), signedOut).expansion()
        val restricted = expansion.folder.find(mega.RESTRICTED_FILE_HANDLE)!!

        assertThat(restricted.restriction).isEqualTo(CloudRestrictionReason.ACCESS_DENIED)
        assertThat(restricted.downloadable).isFalse()
        assertThat(restricted.restriction!!.promptsSignIn).isFalse()
        assertThat(restricted.restriction!!.userAction).isEqualTo(CloudUserAction.REQUEST_ACCESS)
        assertThat(expansion.targets.map { it.nodeId }).containsExactly(mega.FILE_VIDEO_ONE_HANDLE)
        assertThat(expansion.skipped).hasSize(1)
        assertThat(expansion.skipped.single().node.id).isEqualTo(mega.RESTRICTED_FILE_HANDLE)
        assertThat(expansion.skipped.single().reason).isEqualTo(CloudRestrictionReason.ACCESS_DENIED)
        assertThat(expansion.folder.sizeBytes).isEqualTo(4_096L + mega.VIDEO_ONE_SIZE_BYTES)
        assertThat(expansion.folder.childrenLoaded).isTrue()
        assertThat(harness.router.unmatchedRequests).isEmpty()
    }

    @Test
    fun `owner disabled file is an honest restriction that never asks to sign in`() = runTest {
        val error = fileFailure(
            json("""{"error":"fileOwnerDisabled","url":"https://downloads.example.invalid/secret?sig=syn-not-a-real-token-0003"}""", status = 403),
        )
        assertThat(error).isInstanceOf(CloudError.OwnerDisabledDownloads::class.java)
        assertThat(error.restriction).isEqualTo(CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS)
        assertThat(error.userAction).isEqualTo(CloudUserAction.CONTACT_OWNER)
        assertThat(error.isOwnerDisabled).isTrue()
        assertThat(error.promptsSignIn).isFalse()
        assertThat(error.retryable).isFalse()
        assertThat(error.providerCode).isEqualTo("fileOwnerDisabled")
        assertThat(error.toString()).doesNotContain("downloads.example.invalid")
        assertThat(error.toString()).doesNotContain("syn-not-a-real-token-0003")
        assertThat(error.message.orEmpty()).doesNotContain("downloads.example.invalid")

        val itemListing = listingJson(
            folderNodeJson(mega.ROOT_FOLDER_HANDLE, "", "Synthetic Root"),
            fileNodeJson(mega.RESTRICTED_FILE_HANDLE, mega.ROOT_FOLDER_HANDLE, "Owner Disabled.mp4", 2048L),
            mega.videoOneNodeJson,
        )
        val itemHarness = Harness(
            routes = listOf(
                route("test_mega_owner_listing", json(itemListing), bodyAction = "f"),
                route(
                    "test_mega_owner_disabled_download",
                    json("""{"error":"fileOwnerDisabled"}""", status = 403),
                    bodyAction = "g",
                    bodyContains = mega.RESTRICTED_FILE_HANDLE,
                ),
                route("test_mega_owner_ok_download", json(mega.fileDownloadLinkResponseJson), bodyAction = "g"),
            ),
            now = now,
        )
        val expansion = itemHarness.resolver.resolve(megaFolderLink(), signedOut).expansion()
        val skipped = expansion.skipped.single()
        assertThat(skipped.node.id).isEqualTo(mega.RESTRICTED_FILE_HANDLE)
        assertThat(skipped.reason).isEqualTo(CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS)
        assertThat(skipped.reason.promptsSignIn).isFalse()
        assertThat(skipped.node.restriction!!.userAction).isEqualTo(CloudUserAction.CONTACT_OWNER)
        assertThat(expansion.targets.map { it.nodeId }).containsExactly(mega.FILE_VIDEO_ONE_HANDLE)
    }

    @Test
    fun `folder level mega error codes map to typed errors`() = runTest {
        val expired = folderFailure(json("""[{"e": -8}]"""))
        assertThat(expired).isInstanceOf(CloudError.LinkExpired::class.java)
        assertThat(expired.provider).isEqualTo(CloudProvider.MEGA)
        assertThat(expired.providerCode).isEqualTo("mega:-8")
        assertThat(expired.httpStatus).isEqualTo(200)
        assertThat(expired.userAction).isEqualTo(CloudUserAction.OPEN_IN_BROWSER)
        assertThat(expired.promptsSignIn).isFalse()
        assertThat(expired.retryable).isFalse()

        val statusExpired = folderFailure(CloudMockResponse(410, ""))
        assertThat(statusExpired).isInstanceOf(CloudError.LinkExpired::class.java)
        assertThat(statusExpired.httpStatus).isEqualTo(410)
        assertThat(statusExpired.providerCode).isNull()

        val denied = folderFailure(json("""[{"e": -11}]"""))
        assertThat(denied).isInstanceOf(CloudError.AccessDenied::class.java)
        assertThat(denied.providerCode).isEqualTo("mega:-11")
        assertThat(denied.userAction).isEqualTo(CloudUserAction.REQUEST_ACCESS)
        assertThat(denied.promptsSignIn).isFalse()

        val blocked = folderFailure(json("""[{"e": -16}]"""))
        assertThat(blocked).isInstanceOf(CloudError.AccountBlocked::class.java)
        assertThat(blocked.providerCode).isEqualTo("mega:-16")
        assertThat(blocked.promptsSignIn).isFalse()
        assertThat(blocked.isOwnerDisabled).isFalse()

        val quota = folderFailure(
            json("""[{"e": -17}]""", headers = mapOf("Retry-After" to "120")),
        )
        assertThat(quota).isInstanceOf(CloudError.QuotaExceeded::class.java)
        assertThat(quota.providerCode).isEqualTo("mega:-17")
        assertThat(quota.retryAfterSeconds).isEqualTo(120L)
        assertThat(quota.retryable).isTrue()

        val rateLimited = folderFailure(
            json("""[{"e": -4}]""", headers = mapOf("Retry-After" to "30")),
        )
        assertThat(rateLimited).isInstanceOf(CloudError.RateLimited::class.java)
        assertThat(rateLimited.providerCode).isEqualTo("mega:-4")
        assertThat(rateLimited.retryAfterSeconds).isEqualTo(30L)
        assertThat(rateLimited.retryable).isTrue()

        val transient = folderFailure(json("""[{"e": -3}]"""))
        assertThat(transient).isInstanceOf(CloudError.TransientFailure::class.java)
        assertThat(transient.providerCode).isEqualTo("mega:-3")
        assertThat(transient.retryable).isTrue()

        val unknown = folderFailure(json("""[{"e": -22}]"""))
        assertThat(unknown).isInstanceOf(CloudError.Unknown::class.java)
        assertThat(unknown.providerCode).isEqualTo("mega:-22")

        val server = folderFailure(CloudMockResponse(500, ""))
        assertThat(server).isInstanceOf(CloudError.TransientFailure::class.java)
        assertThat(server.httpStatus).isEqualTo(500)
        assertThat(server.providerCode).isNull()

        val notFound = folderFailure(CloudMockResponse(404, ""))
        assertThat(notFound).isInstanceOf(CloudError.NotFound::class.java)
        assertThat(notFound.httpStatus).isEqualTo(404)
    }

    @Test
    fun `file download link errors map to typed errors`() = runTest {
        val wrongKey = fileFailure(json("""[{"e": -14}]"""))
        assertThat(wrongKey).isInstanceOf(CloudError.InvalidShareKey::class.java)
        assertThat(wrongKey.providerCode).isEqualTo("mega:-14")
        assertThat(wrongKey.restriction).isEqualTo(CloudRestrictionReason.INVALID_SHARE_KEY)

        val missing = fileFailure(json("""[{"e": -9}]"""))
        assertThat(missing).isInstanceOf(CloudError.NotFound::class.java)
        assertThat(missing.providerCode).isEqualTo("mega:-9")

        val signedOut401 = fileFailure(CloudMockResponse(401, ""))
        assertThat(signedOut401).isInstanceOf(CloudError.SignInRequired::class.java)
        assertThat(signedOut401.httpStatus).isEqualTo(401)
        assertThat(signedOut401.promptsSignIn).isTrue()

        val forbidden = fileFailure(CloudMockResponse(403, ""))
        assertThat(forbidden).isInstanceOf(CloudError.AccessDenied::class.java)
        assertThat(forbidden.httpStatus).isEqualTo(403)
    }

    @Test
    fun `malformed or inconsistent folder listings are rejected`() = runTest {
        val malformedJson = folderFailure(CloudMockResponse(200, mega.malformedJson))
        assertThat(malformedJson).isInstanceOf(CloudError.MalformedResponse::class.java)
        assertThat(malformedJson.provider).isEqualTo(CloudProvider.MEGA)
        assertThat(malformedJson.httpStatus).isEqualTo(200)

        val notJson = folderFailure(json("not json"))
        assertThat(notJson).isInstanceOf(CloudError.MalformedResponse::class.java)

        val invalidChild = folderFailure(
            json(
                listingJson(
                    folderNodeJson(mega.ROOT_FOLDER_HANDLE, "", "Root"),
                    """{"h":"bad handle!","p":"${mega.ROOT_FOLDER_HANDLE}","t":0,"a":{"n":"x","s":1}}""",
                ),
            ),
        )
        assertThat(invalidChild).isInstanceOf(CloudError.MalformedResponse::class.java)

        val missingHandle = folderFailure(
            json(listingJson(folderNodeJson(mega.ROOT_FOLDER_HANDLE, "", "Root"), """{"p":"${mega.ROOT_FOLDER_HANDLE}","t":0,"a":{"n":"x","s":1}}""")),
        )
        assertThat(missingHandle).isInstanceOf(CloudError.MalformedResponse::class.java)

        val missingType = folderFailure(
            json(listingJson(folderNodeJson(mega.ROOT_FOLDER_HANDLE, "", "Root"), """{"h":"syn-mega-file-001","p":"${mega.ROOT_FOLDER_HANDLE}","a":{"n":"x","s":1}}""")),
        )
        assertThat(missingType).isInstanceOf(CloudError.MalformedResponse::class.java)

        val negativeSize = folderFailure(
            json(listingJson(folderNodeJson(mega.ROOT_FOLDER_HANDLE, "", "Root"), fileNodeJson(mega.FILE_VIDEO_ONE_HANDLE, mega.ROOT_FOLDER_HANDLE, "x.mp4", -5L))),
        )
        assertThat(negativeSize).isInstanceOf(CloudError.MalformedResponse::class.java)

        val nonObjectNode = folderFailure(
            json("""[{"f":["not-an-object"]}]"""),
        )
        assertThat(nonObjectNode).isInstanceOf(CloudError.MalformedResponse::class.java)

        val unknownFolder = folderFailure(json(mega.emptyNodesResponseJson))
        assertThat(unknownFolder).isInstanceOf(CloudError.NotFound::class.java)
        assertThat(unknownFolder.providerCode).isEqualTo("handle")

        val fileAsFolder = folderFailure(
            json(listingJson(fileNodeJson(mega.ROOT_FOLDER_HANDLE, "", "Clip.mp4", 1024L))),
        )
        assertThat(fileAsFolder).isInstanceOf(CloudError.NotFound::class.java)
        assertThat(fileAsFolder.providerCode).isEqualTo("not_a_folder")
    }

    @Test
    fun `unknown node types are skipped and orphan nodes are not attached to the folder`() = runTest {
        val listing = listingJson(
            folderNodeJson(mega.ROOT_FOLDER_HANDLE, "", "Root"),
            """{"h":"syn-mega-unknown-001","p":"${mega.ROOT_FOLDER_HANDLE}","t":9,"a":{"n":"Strange"}}""",
            fileNodeJson(mega.FILE_VIDEO_ONE_HANDLE, "syn-mega-folder-other-01", "Orphan.mp4", 1024L),
        )
        val harness = Harness(
            routes = listOf(route("test_mega_skipped_nodes", json(listing), bodyAction = "f")),
            now = now,
        )
        val expansion = harness.resolver.resolve(megaFolderLink(), signedOut).expansion()

        assertThat(expansion.folder.children).isEmpty()
        assertThat(expansion.folder.childrenLoaded).isTrue()
        assertThat(expansion.folder.sizeBytes).isEqualTo(0L)
        assertThat(expansion.targets).isEmpty()
        assertThat(harness.router.requests).hasSize(1)
    }

    @Test
    fun `malformed download link responses are rejected`() = runTest {
        assertThat(fileFailure(json("""{}"""))).isInstanceOf(CloudError.MalformedResponse::class.java)
        assertThat(fileFailure(json("""[{"s":1048576}]"""))).isInstanceOf(CloudError.MalformedResponse::class.java)
        assertThat(fileFailure(json("""[{"g":"ftp://downloads.example.invalid/x","s":1}]""")))
            .isInstanceOf(CloudError.MalformedResponse::class.java)
        assertThat(fileFailure(json("""[{"g":"https://downloads.example.invalid/x","s":-1}]""")))
            .isInstanceOf(CloudError.MalformedResponse::class.java)
        assertThat(fileFailure(json("""[{"g":"https://downloads.example.invalid/x","s":"big"}]""")))
            .isInstanceOf(CloudError.MalformedResponse::class.java)
    }

    @Test
    fun `download link without a size is kept unknown`() = runTest {
        val harness = Harness(
            routes = listOf(
                route(
                    "test_mega_sizeless_download",
                    json("""[{"g":"https://downloads.example.invalid/mega/syn-mega-file-001","at":"syn-not-a-real-mega-download-token"}]"""),
                    bodyAction = "g",
                ),
            ),
            now = now,
        )
        val plan = harness.resolver.resolve(megaFileLink(), signedOut).plan() as CloudDownloadPlan.DirectDownload

        assertThat(plan.node.sizeBytes).isNull()
        assertThat(plan.target.sizeBytes).isNull()
        assertThat(plan.toString()).doesNotContain("syn-not-a-real-mega-download-token")
        assertThat(plan.toString()).doesNotContain("downloads.example.invalid")
    }

    // endregion

    // region auth and sessions

    @Test
    fun `signed in caller sends the stored session id only in the sid query parameter`() = runTest {
        val harness = Harness(
            auth = signedIn,
            sessionToken = MegaSessionTokenResult.Available(
                sessionId = mega.SESSION_PLACEHOLDER,
                expiresAtEpochMillis = now + 60_000L,
            ),
            now = now,
        )
        val plan = harness.resolver.resolve(megaFileLink(), signedIn).plan() as CloudDownloadPlan.DirectDownload

        assertThat(harness.router.requests).hasSize(1)
        val request = harness.router.requests.single()
        assertThat(request.queryParam("sid")).isEqualTo(mega.SESSION_PLACEHOLDER)
        assertThat(request.host).isEqualTo("g.api.mega.co.nz")
        assertThat(request.path).isEqualTo("/cs")
        for ((_, value) in request.headers) {
            assertThat(value).doesNotContain(mega.SESSION_PLACEHOLDER)
        }
        assertThat(plan.toString()).doesNotContain(mega.SESSION_PLACEHOLDER)
        assertThat(harness.resolver.toString()).isEqualTo("MegaResolver(provider=MEGA)")
    }

    @Test
    fun `expired or blocked auth states fail before any request`() = runTest {
        val expiredRefreshable = Harness(
            auth = CloudAuthState.Expired(CloudProvider.MEGA, canRefresh = true),
            now = now,
        )
        val refresh = expiredRefreshable.resolver.resolve(megaFileLink(), CloudAuthState.Expired(CloudProvider.MEGA, true)).failure()
        assertThat(refresh).isInstanceOf(CloudError.SessionExpired::class.java)
        assertThat((refresh as CloudError.SessionExpired).requiresRefresh).isTrue()
        assertThat(refresh.httpStatus).isNull()
        assertThat(refresh.promptsSignIn).isTrue()
        assertThat(expiredRefreshable.router.requests).isEmpty()

        val expiredUnrefreshable = Harness(
            auth = CloudAuthState.Expired(CloudProvider.MEGA, canRefresh = false),
            now = now,
        )
        val signIn = expiredUnrefreshable.resolver.resolve(megaFileLink(), CloudAuthState.Expired(CloudProvider.MEGA, false)).failure()
        assertThat(signIn).isInstanceOf(CloudError.SignInRequired::class.java)
        assertThat(signIn.promptsSignIn).isTrue()
        assertThat(expiredUnrefreshable.router.requests).isEmpty()

        val blocked = Harness(auth = CloudAuthState.Blocked(CloudProvider.MEGA), now = now)
        val blockedError = blocked.resolver.resolve(megaFileLink(), CloudAuthState.Blocked(CloudProvider.MEGA)).failure()
        assertThat(blockedError).isInstanceOf(CloudError.AccountBlocked::class.java)
        assertThat(blockedError.promptsSignIn).isFalse()
        assertThat(blockedError.isOwnerDisabled).isFalse()
        assertThat(blocked.router.requests).isEmpty()

        val staleToken = CloudAuthState.TokenPresent(CloudProvider.MEGA, expiresAtEpochMillis = now)
        val staleHarness = Harness(auth = staleToken, now = now)
        val staleError = staleHarness.resolver.resolve(megaFileLink(), staleToken).failure()
        assertThat(staleError).isInstanceOf(CloudError.SessionExpired::class.java)
        assertThat((staleError as CloudError.SessionExpired).requiresRefresh).isTrue()
        assertThat(staleHarness.router.requests).isEmpty()
    }

    @Test
    fun `missing blank or expired stored session material is rejected without a request`() = runTest {
        val missingSource = Harness(auth = signedIn, sessionToken = null, now = now)
        val missingError = missingSource.resolver.resolve(megaFileLink(), signedIn).failure()
        assertThat(missingError).isInstanceOf(CloudError.SignInRequired::class.java)
        assertThat(missingError.providerCode).isEqualTo("session_source_missing")
        assertThat(missingSource.router.requests).isEmpty()

        val blankSource = Harness(
            auth = signedIn,
            sessionToken = MegaSessionTokenResult.Available(sessionId = "   ", expiresAtEpochMillis = now + 60_000L),
            now = now,
        )
        val blankError = blankSource.resolver.resolve(megaFileLink(), signedIn).failure()
        assertThat(blankError).isInstanceOf(CloudError.SignInRequired::class.java)
        assertThat(blankError.providerCode).isEqualTo("session_token_blank")
        assertThat(blankSource.router.requests).isEmpty()

        val expiredMaterial = Harness(
            auth = signedIn,
            sessionToken = MegaSessionTokenResult.Available(sessionId = mega.SESSION_PLACEHOLDER, expiresAtEpochMillis = now),
            now = now,
        )
        val expiredError = expiredMaterial.resolver.resolve(megaFileLink(), signedIn).failure()
        assertThat(expiredError).isInstanceOf(CloudError.SessionExpired::class.java)
        assertThat((expiredError as CloudError.SessionExpired).requiresRefresh).isTrue()
        assertThat(expiredMaterial.router.requests).isEmpty()

        val unavailable = Harness(
            auth = signedIn,
            sessionToken = MegaSessionTokenResult.Unavailable(
                CloudError.SessionExpired(provider = CloudProvider.MEGA, refreshAvailable = true),
            ),
            now = now,
        )
        val unavailableError = unavailable.resolver.resolve(megaFileLink(), signedIn).failure()
        assertThat(unavailableError).isInstanceOf(CloudError.SessionExpired::class.java)
        assertThat((unavailableError as CloudError.SessionExpired).requiresRefresh).isTrue()
        assertThat(unavailable.router.requests).isEmpty()
    }

    @Test
    fun `a rejected stored session is a refreshable session error while signed in`() = runTest {
        val routes = listOf(
            route(
                "test_mega_rejected_session",
                json("""[{"e": -15}]"""),
                bodyAction = "g",
                queryContains = mapOf("sid" to mega.SESSION_PLACEHOLDER),
            ),
        )
        val harness = Harness(
            routes = routes,
            auth = signedIn,
            sessionToken = MegaSessionTokenResult.Available(
                sessionId = mega.SESSION_PLACEHOLDER,
                expiresAtEpochMillis = now + 60_000L,
            ),
            now = now,
        )
        val error = harness.resolver.resolve(megaFileLink(), signedIn).failure()

        assertThat(error).isInstanceOf(CloudError.SessionExpired::class.java)
        assertThat(error.providerCode).isEqualTo("mega:-15")
        assertThat((error as CloudError.SessionExpired).requiresRefresh).isTrue()
        assertThat(error.signInFallbackRequired).isFalse()
        assertThat(error.promptsSignIn).isTrue()
        assertThat(error.toString()).doesNotContain(mega.SESSION_PLACEHOLDER)
        assertThat(harness.router.requests).hasSize(1)
    }

    @Test
    fun `an unknown session id while signed out is a sign in prompt not an expired session`() = runTest {
        val error = fileFailure(json("""[{"e": -15}]"""), auth = signedOut)

        assertThat(error).isInstanceOf(CloudError.SignInRequired::class.java)
        assertThat(error.providerCode).isEqualTo("mega:-15")
        assertThat(error.promptsSignIn).isTrue()
    }

    @Test
    fun `a restricted signed in session maps to an account block not a sign in prompt`() = runTest {
        val routes = listOf(
            route(
                "test_mega_restricted_session",
                json("""[{"e": -16}]""", status = 403),
                bodyAction = "g",
                queryContains = mapOf("sid" to mega.RESTRICTED_SESSION_PLACEHOLDER),
            ),
        )
        val harness = Harness(
            routes = routes,
            auth = signedIn,
            sessionToken = MegaSessionTokenResult.Available(
                sessionId = mega.RESTRICTED_SESSION_PLACEHOLDER,
                expiresAtEpochMillis = now + 60_000L,
            ),
            now = now,
        )
        val error = harness.resolver.resolve(megaFileLink(), signedIn).failure()

        assertThat(error).isInstanceOf(CloudError.AccountBlocked::class.java)
        assertThat(error.providerCode).isEqualTo("mega:-16")
        assertThat(error.promptsSignIn).isFalse()
        assertThat(harness.router.requests).hasSize(1)
    }

    @Test
    fun `authState and supports read the provider contract`() = runTest {
        assertThat(Harness(now = now).resolver.authState()).isEqualTo(signedOut)
        assertThat(Harness(auth = signedIn, now = now).resolver.authState()).isEqualTo(signedIn)
        assertThat(Harness(auth = signedIn, withTokenProvider = false, now = now).resolver.authState()).isEqualTo(signedOut)

        val resolver = Harness(now = now).resolver
        assertThat(resolver.provider).isEqualTo(CloudProvider.MEGA)
        assertThat(resolver.supports(megaFileLink())).isTrue()
        assertThat(resolver.supports(megaFolderLink())).isTrue()
        assertThat(resolver.supports(driveLink())).isFalse()
    }

    // endregion

    // region sign in

    @Test
    fun `sign in saves the session through the saver and returns no secrets`() = runTest {
        val saver = RecordingSaver()
        val harness = Harness(saver = saver, now = now)
        val summary = harness.resolver.signIn(mega.SYNTHETIC_EMAIL, syntheticPassword).value()

        assertThat(summary.accountLabel).isEqualTo(mega.SYNTHETIC_EMAIL)
        assertThat(summary.userHandle).isEqualTo(mega.USER_HANDLE_PLACEHOLDER)
        assertThat(summary.obtainedAtEpochMillis).isEqualTo(now)
        assertThat(summary.expiresAtEpochMillis).isEqualTo(now + MegaResolverConfig.DEFAULT_SESSION_LIFETIME_MILLIS)

        assertThat(saver.attempts).isEqualTo(1)
        assertThat(saver.records).hasSize(1)
        val record = saver.records.single()
        assertThat(record.sessionId).isEqualTo(mega.SESSION_PLACEHOLDER)
        assertThat(record.obtainedAtEpochMillis).isEqualTo(now)
        assertThat(record.expiresAtEpochMillis).isEqualTo(now + MegaResolverConfig.DEFAULT_SESSION_LIFETIME_MILLIS)
        assertThat(record.accountLabel).isEqualTo(mega.SYNTHETIC_EMAIL)
        assertThat(record.userHandle).isEqualTo(mega.USER_HANDLE_PLACEHOLDER)

        assertThat(harness.router.requests).hasSize(1)
        assertThat(harness.router.unmatchedRequests).isEmpty()
        val request = harness.router.requests.single()
        assertThat(request.host).isEqualTo("g.api.mega.co.nz")
        assertThat(request.path).isEqualTo("/cs")
        assertThat(request.queryParam("sid")).isNull()
        val body = request.jsonBody()
        assertThat(body.stringOrNull("a")).isEqualTo("us")
        assertThat(body.stringOrNull("user")).isEqualTo(mega.SYNTHETIC_EMAIL)
        assertThat(body.stringOrNull("password")).isEqualTo(syntheticPassword)

        val summaryText = summary.toString()
        assertThat(summaryText).doesNotContain(mega.SESSION_PLACEHOLDER)
        assertThat(summaryText).doesNotContain(mega.SYNTHETIC_EMAIL)
        assertThat(summaryText).doesNotContain(mega.USER_HANDLE_PLACEHOLDER)
        assertThat(summaryText).doesNotContain(syntheticPassword)

        val recordText = record.toString()
        assertThat(recordText).doesNotContain(mega.SESSION_PLACEHOLDER)
        assertThat(recordText).doesNotContain(mega.SYNTHETIC_EMAIL)
        assertThat(recordText).doesNotContain(mega.USER_HANDLE_PLACEHOLDER)
        assertThat(recordText).doesNotContain(syntheticPassword)
    }

    @Test
    fun `sign in without a session id or without a saver fails honestly`() = runTest {
        val missingSessid = Harness(
            routes = listOf(
                route(
                    "test_mega_login_missing_sessid",
                    json("""[{"ok":1,"u":"syn_not_a_real_mega_user_handle"}]"""),
                    bodyAction = "us",
                ),
            ),
            saver = RecordingSaver(),
            now = now,
        )
        val malformed = missingSessid.resolver.signIn(mega.SYNTHETIC_EMAIL, syntheticPassword).failure()
        assertThat(malformed).isInstanceOf(CloudError.MalformedResponse::class.java)
        assertThat(missingSessid.router.requests).hasSize(1)

        val blankSessid = Harness(
            routes = listOf(
                route("test_mega_login_blank_sessid", json("""[{"ok":1,"sessid":"   "}]"""), bodyAction = "us"),
            ),
            saver = RecordingSaver(),
            now = now,
        )
        assertThat(blankSessid.resolver.signIn(mega.SYNTHETIC_EMAIL, syntheticPassword).failure())
            .isInstanceOf(CloudError.MalformedResponse::class.java)

        val noSaver = Harness(saver = null, now = now)
        val noSaverError = noSaver.resolver.signIn(mega.SYNTHETIC_EMAIL, syntheticPassword).failure()
        assertThat(noSaverError).isInstanceOf(CloudError.Unknown::class.java)
        assertThat(noSaverError.providerCode).isEqualTo("session_store_unavailable")
        assertThat(noSaver.router.requests).hasSize(1)
    }

    @Test
    fun `sign in storage failures are typed and cancellation propagates`() = runTest {
        val failingSaver = RecordingSaver(failure = IllegalStateException("synthetic-storage-boom"))
        val failingHarness = Harness(saver = failingSaver, now = now)
        val failed = failingHarness.resolver.signIn(mega.SYNTHETIC_EMAIL, syntheticPassword).failure()
        assertThat(failed).isInstanceOf(CloudError.Unknown::class.java)
        assertThat(failed.providerCode).isEqualTo("session_store_failed")
        assertThat(failingSaver.attempts).isEqualTo(1)
        assertThat(failingSaver.records).isEmpty()
        assertThat(failed.toString()).doesNotContain("synthetic-storage-boom")

        val cancellingSaver = RecordingSaver(failure = CancellationException("synthetic-cancel"))
        val cancellingHarness = Harness(saver = cancellingSaver, now = now)
        val thrown = runCatching {
            cancellingHarness.resolver.signIn(mega.SYNTHETIC_EMAIL, syntheticPassword)
        }.exceptionOrNull()
        assertThat(thrown).isInstanceOf(CancellationException::class.java)
        assertThat(thrown!!.message).isEqualTo("synthetic-cancel")
        assertThat(cancellingSaver.attempts).isEqualTo(1)
    }

    @Test
    fun `sign in rejects blank credentials without a request`() = runTest {
        val saver = RecordingSaver()
        val harness = Harness(saver = saver, now = now)

        val blankEmail = harness.resolver.signIn("   ", syntheticPassword).failure()
        assertThat(blankEmail).isInstanceOf(CloudError.SignInRequired::class.java)
        assertThat(blankEmail.providerCode).isEqualTo("missing_credentials")
        assertThat(blankEmail.promptsSignIn).isTrue()

        val blankPassword = harness.resolver.signIn(mega.SYNTHETIC_EMAIL, "").failure()
        assertThat(blankPassword).isInstanceOf(CloudError.SignInRequired::class.java)
        assertThat(blankPassword.providerCode).isEqualTo("missing_credentials")

        assertThat(harness.router.requests).isEmpty()
        assertThat(saver.attempts).isEqualTo(0)
    }

    @Test
    fun `sign in provider errors are mapped through the shared mapper`() = runTest {
        val blockedSaver = RecordingSaver()
        val blockedHarness = Harness(
            routes = listOf(
                route(
                    "test_mega_login_blocked",
                    json("""[{"e": -16}]"""),
                    bodyAction = "us",
                    bodyContains = mega.SYNTHETIC_EMAIL,
                ),
            ),
            saver = blockedSaver,
            now = now,
        )
        val blocked = blockedHarness.resolver.signIn(mega.SYNTHETIC_EMAIL, syntheticPassword).failure()
        assertThat(blocked).isInstanceOf(CloudError.AccountBlocked::class.java)
        assertThat(blocked.providerCode).isEqualTo("mega:-16")
        assertThat(blocked.promptsSignIn).isFalse()
        assertThat(blockedSaver.attempts).isEqualTo(0)

        val invalidSaver = RecordingSaver()
        val invalidHarness = Harness(
            routes = listOf(
                route(
                    "test_mega_login_invalid",
                    json("""[{"e": -15}]"""),
                    bodyAction = "us",
                    bodyContains = mega.SYNTHETIC_EMAIL,
                ),
            ),
            saver = invalidSaver,
            now = now,
        )
        val invalid = invalidHarness.resolver.signIn(mega.SYNTHETIC_EMAIL, syntheticPassword).failure()
        assertThat(invalid).isInstanceOf(CloudError.SignInRequired::class.java)
        assertThat(invalid.providerCode).isEqualTo("mega:-15")
        assertThat(invalid.promptsSignIn).isTrue()
        assertThat(invalidSaver.attempts).isEqualTo(0)

        val limitedSaver = RecordingSaver()
        val limitedHarness = Harness(
            routes = listOf(
                route(
                    "test_mega_login_limited",
                    json("""[{"e": -4}]""", status = 429, headers = mapOf("Retry-After" to "60")),
                    bodyAction = "us",
                    bodyContains = mega.SYNTHETIC_EMAIL,
                ),
            ),
            saver = limitedSaver,
            now = now,
        )
        val limited = limitedHarness.resolver.signIn(mega.SYNTHETIC_EMAIL, syntheticPassword).failure()
        assertThat(limited).isInstanceOf(CloudError.RateLimited::class.java)
        assertThat(limited.providerCode).isEqualTo("mega:-4")
        assertThat(limited.retryAfterSeconds).isEqualTo(60L)
        assertThat(limitedSaver.attempts).isEqualTo(0)
    }

    @Test
    fun `sign in session deadline overflow is rejected before saving`() = runTest {
        val saver = RecordingSaver()
        val harness = Harness(saver = saver, now = Long.MAX_VALUE)

        val error = harness.resolver.signIn(mega.SYNTHETIC_EMAIL, syntheticPassword).failure()

        assertThat(error).isInstanceOf(CloudError.Unknown::class.java)
        assertThat(error.providerCode).isEqualTo("session_lifetime_overflow")
        assertThat(saver.attempts).isEqualTo(0)
        assertThat(harness.router.requests).hasSize(1)
    }

    // endregion

    // region expandFolder

    @Test
    fun `expandFolder loads a fresh tree without fetching download links`() = runTest {
        val folder = CloudNode(
            provider = CloudProvider.MEGA,
            id = mega.ROOT_FOLDER_HANDLE,
            name = "Stale Name",
            kind = CloudResourceKind.FOLDER,
            sizeBytes = 999L,
            children = listOf(
                CloudNode(
                    provider = CloudProvider.MEGA,
                    id = "syn-mega-stale-child-01",
                    name = "Stale Child",
                    kind = CloudResourceKind.FILE,
                ),
            ),
            childrenLoaded = false,
            provenance = CloudProvenance(CloudNodeSource.SHARED_LINK),
        )
        val harness = Harness(now = now)
        val fresh = harness.resolver.expandFolder(folder, signedOut).value()

        assertThat(fresh.id).isEqualTo(mega.ROOT_FOLDER_HANDLE)
        assertThat(fresh.name).isEqualTo("Synthetic Folder")
        assertThat(fresh.childrenLoaded).isTrue()
        assertThat(fresh.sizeBytes).isEqualTo(mega.ROOT_FOLDER_TOTAL_BYTES)
        assertThat(fresh.totalSizeBytes()).isEqualTo(mega.ROOT_FOLDER_TOTAL_BYTES)
        assertThat(fresh.children).hasSize(5)
        assertThat(fresh.find("syn-mega-stale-child-01")).isNull()
        assertThat(folder.sizeBytes).isEqualTo(999L)
        assertThat(folder.children).hasSize(1)

        assertThat(harness.router.requests).hasSize(1)
        assertThat(harness.router.unmatchedRequests).isEmpty()
        val request = harness.router.requests.single()
        assertThat(request.jsonBody().stringOrNull("a")).isEqualTo("f")
        assertThat(request.jsonBody().stringOrNull("c")).isEqualTo(mega.ROOT_FOLDER_HANDLE)
    }

    @Test
    fun `expandFolder rejects non mega non folder and invalid handles without a request`() = runTest {
        val harness = Harness(now = now)
        val folder = CloudNode(
            provider = CloudProvider.MEGA,
            id = mega.ROOT_FOLDER_HANDLE,
            name = "Synthetic Folder",
            kind = CloudResourceKind.FOLDER,
            childrenLoaded = false,
        )

        val wrongProvider = harness.resolver.expandFolder(folder.copy(provider = CloudProvider.DROPBOX), signedOut).failure()
        assertThat(wrongProvider).isInstanceOf(CloudError.UnsupportedLink::class.java)

        val file = harness.resolver.expandFolder(
            folder.copy(kind = CloudResourceKind.FILE, name = "Clip.mp4"),
            signedOut,
        ).failure()
        assertThat(file).isInstanceOf(CloudError.Unknown::class.java)
        assertThat(file.restriction).isEqualTo(CloudRestrictionReason.UNKNOWN)

        val invalidHandle = harness.resolver.expandFolder(folder.copy(id = "abc"), signedOut).failure()
        assertThat(invalidHandle).isInstanceOf(CloudError.NotFound::class.java)
        assertThat(invalidHandle.providerCode).isEqualTo("handle")

        assertThat(harness.router.requests).isEmpty()
    }

    @Test
    fun `expandFolder uses the stored session when signed in`() = runTest {
        val harness = Harness(
            auth = signedIn,
            sessionToken = MegaSessionTokenResult.Available(
                sessionId = mega.SESSION_PLACEHOLDER,
                expiresAtEpochMillis = now + 60_000L,
            ),
            now = now,
        )
        val folder = CloudNode(
            provider = CloudProvider.MEGA,
            id = mega.ROOT_FOLDER_HANDLE,
            name = "Synthetic Folder",
            kind = CloudResourceKind.FOLDER,
        )

        val fresh = harness.resolver.expandFolder(folder, signedIn).value()
        assertThat(fresh.children).hasSize(5)
        assertThat(harness.router.requests).hasSize(1)
        assertThat(harness.router.requests.single().queryParam("sid")).isEqualTo(mega.SESSION_PLACEHOLDER)
    }

    // endregion

    // region link validation and transport

    @Test
    fun `unsupported links and invalid link material fail before any request`() = runTest {
        val harness = Harness(now = now)

        val wrongProvider = harness.resolver.resolve(driveLink(), signedOut).failure()
        assertThat(wrongProvider).isInstanceOf(CloudError.UnsupportedLink::class.java)
        assertThat(wrongProvider.provider).isEqualTo(CloudProvider.MEGA)

        val unsupportedForm = harness.resolver.resolve(
            megaFileLink(form = CloudLinkForm.GOOGLE_DRIVE_FILE_PATH),
            signedOut,
        ).failure()
        assertThat(unsupportedForm).isInstanceOf(CloudError.UnsupportedLink::class.java)

        val invalidFileHandle = harness.resolver.resolve(megaFileLink(handle = "abc"), signedOut).failure()
        assertThat(invalidFileHandle).isInstanceOf(CloudError.UnsupportedLink::class.java)

        val invalidFolderHandle = harness.resolver.resolve(megaFolderLink(handle = "bad handle!"), signedOut).failure()
        assertThat(invalidFolderHandle).isInstanceOf(CloudError.UnsupportedLink::class.java)

        val folderWithFileKind = harness.resolver.resolve(megaFolderLink(kind = CloudResourceKind.FILE), signedOut).failure()
        assertThat(folderWithFileKind).isInstanceOf(CloudError.UnsupportedLink::class.java)

        val shortKey = harness.resolver.resolve(megaFileLink(shareKey = "short"), signedOut).failure()
        assertThat(shortKey).isInstanceOf(CloudError.InvalidShareKey::class.java)
        assertThat(shortKey.restriction).isEqualTo(CloudRestrictionReason.INVALID_SHARE_KEY)
        assertThat(shortKey.promptsSignIn).isFalse()

        val badKey = harness.resolver.resolve(megaFileLink(shareKey = "bad key!"), signedOut).failure()
        assertThat(badKey).isInstanceOf(CloudError.InvalidShareKey::class.java)

        assertThat(harness.router.requests).isEmpty()
    }

    @Test
    fun `transport exceptions become transient failures and cancellation propagates`() = runTest {
        val failing = Harness(
            httpFactory = { MegaHttpPort { _, _, _ -> throw IllegalStateException("synthetic-transport-boom") } },
            now = now,
        )
        val error = failing.resolver.resolve(megaFileLink(), signedOut).failure()
        assertThat(error).isInstanceOf(CloudError.TransientFailure::class.java)
        assertThat(error.provider).isEqualTo(CloudProvider.MEGA)
        assertThat(error.httpStatus).isNull()
        assertThat(error.retryable).isTrue()
        assertThat(error.toString()).doesNotContain("synthetic-transport-boom")
        assertThat(error.message.orEmpty()).doesNotContain("synthetic-transport-boom")

        val cancelling = Harness(
            httpFactory = { MegaHttpPort { _, _, _ -> throw CancellationException("synthetic-cancel") } },
            now = now,
        )
        val thrown = runCatching {
            cancelling.resolver.resolve(megaFileLink(), signedOut)
        }.exceptionOrNull()
        assertThat(thrown).isInstanceOf(CancellationException::class.java)
        assertThat(thrown!!.message).isEqualTo("synthetic-cancel")
    }

    @Test
    fun `production http port posts through the shared core client`() = runTest {
        val router = CloudMockRouter()
        val resolver = MegaResolver(
            http = MegaHttpClientPort(HttpClient(router.okHttpClient())),
            clock = { now },
        )

        val plan = resolver.resolve(megaFileLink(), signedOut).plan() as CloudDownloadPlan.DirectDownload

        assertThat(plan.target.url).isEqualTo(mega.fileDownloadUrl)
        assertThat(plan.node.sizeBytes).isEqualTo(mega.VIDEO_ONE_SIZE_BYTES)
        assertThat(router.requests).hasSize(1)
        val request = router.requests.single()
        assertThat(request.host).isEqualTo("g.api.mega.co.nz")
        assertThat(request.path).isEqualTo("/cs")
        assertThat(router.unmatchedRequests).isEmpty()
    }

    // endregion
}
