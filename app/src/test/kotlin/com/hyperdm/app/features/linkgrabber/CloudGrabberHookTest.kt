package com.hyperdm.app.features.linkgrabber

import com.hyperdm.downloads.cloud.CloudAuthState
import com.hyperdm.downloads.cloud.CloudDownloadPlan
import com.hyperdm.downloads.cloud.CloudError
import com.hyperdm.downloads.cloud.CloudLink
import com.hyperdm.downloads.cloud.CloudLinkForm
import com.hyperdm.downloads.cloud.CloudProvider
import com.hyperdm.downloads.cloud.CloudResourceKind
import com.hyperdm.downloads.cloud.CloudRestrictionReason
import com.hyperdm.downloads.cloud.CloudResult
import com.hyperdm.downloads.cloud.CloudSkippedItem
import com.hyperdm.downloads.cloud.CloudUnsupportedReason
import com.hyperdm.downloads.cloud.CloudUserAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * W12-08 unit tests for [CloudGrabberHook] (catalog 2.6.16, cloud contracts 2.11.1–2.11.8).
 * Offline: fake resolvers and synthetic fixtures only (decision H4).
 */
class CloudGrabberHookTest {

    // region classification

    @Test
    fun classify_driveFileLink_extractsFileIdentity() {
        val hook = CloudGrabberHook(providerMap())
        val detection = hook.classify(DRIVE_FILE_URL)
        assertTrue(detection is CloudGrabberDetection.Cloud)
        val link = (detection as CloudGrabberDetection.Cloud).link
        assertEquals(CloudProvider.GOOGLE_DRIVE, link.provider)
        assertEquals(CloudLinkForm.GOOGLE_DRIVE_FILE_PATH, link.form)
        assertEquals("DriveFile001", link.resourceId)
        assertEquals(CloudResourceKind.FILE, link.resourceKind)
        assertTrue(hook.isCloudLink(DRIVE_FILE_URL))
        assertTrue(hook.isCloudHost(DRIVE_FILE_URL))
    }

    @Test
    fun classify_driveFolderLink_extractsFolderIdentity() {
        val link = (CloudGrabberHook(providerMap()).classify(DRIVE_FOLDER_URL) as CloudGrabberDetection.Cloud).link
        assertEquals(CloudProvider.GOOGLE_DRIVE, link.provider)
        assertEquals(CloudLinkForm.GOOGLE_DRIVE_FOLDER_PATH, link.form)
        assertEquals("DriveFolder02", link.resourceId)
        assertEquals(CloudResourceKind.FOLDER, link.resourceKind)
    }

    @Test
    fun classify_driveOpenQueryLink_leavesResourceKindUnknownForResolver() {
        val link = (CloudGrabberHook(providerMap()).classify(DRIVE_OPEN_URL) as CloudGrabberDetection.Cloud).link
        assertEquals(CloudLinkForm.GOOGLE_DRIVE_OPEN_QUERY, link.form)
        assertEquals("DriveOpen003", link.resourceId)
        assertNull(link.resourceKind)
    }

    @Test
    fun classify_dropboxLinks_extractProviderIdKindAndShareKey() {
        val hook = CloudGrabberHook(providerMap())
        val file = (hook.classify(DROPBOX_FILE_URL) as CloudGrabberDetection.Cloud).link
        assertEquals(CloudProvider.DROPBOX, file.provider)
        assertEquals(CloudLinkForm.DROPBOX_SCL_FILE, file.form)
        assertEquals("dbxNode0001", file.resourceId)
        assertEquals(CloudResourceKind.FILE, file.resourceKind)
        assertEquals(SYNTHETIC_SHARE_KEY, file.shareKey)

        val folder = (hook.classify(DROPBOX_FOLDER_URL) as CloudGrabberDetection.Cloud).link
        assertEquals(CloudLinkForm.DROPBOX_SCL_FOLDER, folder.form)
        assertEquals("dbxFolder001", folder.resourceId)
        assertEquals(CloudResourceKind.FOLDER, folder.resourceKind)
        assertEquals("rlkeySynthetic02", folder.shareKey)
    }

    @Test
    fun classify_megaLinks_extractProviderIdKindAndDecryptionKey() {
        val hook = CloudGrabberHook(providerMap())
        val file = (hook.classify(MEGA_FILE_URL) as CloudGrabberDetection.Cloud).link
        assertEquals(CloudProvider.MEGA, file.provider)
        assertEquals(CloudLinkForm.MEGA_FILE, file.form)
        assertEquals("MegaHandle01", file.resourceId)
        assertEquals(CloudResourceKind.FILE, file.resourceKind)
        assertEquals("MegaSyntheticKey01", file.shareKey)

        val folder = (hook.classify(MEGA_FOLDER_URL) as CloudGrabberDetection.Cloud).link
        assertEquals(CloudLinkForm.MEGA_FOLDER, folder.form)
        assertEquals("MegaFolder01", folder.resourceId)
        assertEquals(CloudResourceKind.FOLDER, folder.resourceKind)
        assertEquals("MegaFolderKey002", folder.shareKey)
    }

    @Test
    fun classify_unsupportedCloudHostUrls_reportsProviderAndReason() {
        val hook = CloudGrabberHook(providerMap())
        val docs = hook.classify(DRIVE_DOCS_URL)
        assertTrue(docs is CloudGrabberDetection.Unsupported)
        assertEquals(CloudProvider.GOOGLE_DRIVE, (docs as CloudGrabberDetection.Unsupported).provider)
        assertEquals(CloudUnsupportedReason.UNRECOGNIZED_PATH, docs.reason)
        assertFalse(hook.isCloudLink(DRIVE_DOCS_URL))
        assertTrue(hook.isCloudHost(DRIVE_DOCS_URL))

        val short = hook.classify(DROPBOX_SHORT_URL)
        assertTrue(short is CloudGrabberDetection.Unsupported)
        assertEquals(CloudProvider.DROPBOX, (short as CloudGrabberDetection.Unsupported).provider)
        assertEquals(CloudUnsupportedReason.SHORT_LINK, short.reason)
    }

    @Test
    fun classify_nonCloudInputs_areNotCloud() {
        val hook = CloudGrabberHook(providerMap())
        for (raw in listOf(
            PLAIN_MEDIA_URL,
            "https://example.test/page",
            "",
            "not a url at all",
            "ftp://mega.nz/file/MegaHandle01",
            "https://drive.google.com.evil.test/file/d/DriveFile001/view",
        )) {
            assertEquals("expected NotCloud for $raw", CloudGrabberDetection.NotCloud, hook.classify(raw))
            assertFalse(hook.isCloudHost(raw))
            assertFalse(hook.isCloudLink(raw))
        }
    }

    @Test
    fun cloudRows_returnsOnlyDriveDropboxMegaHosts() {
        val hook = CloudGrabberHook(providerMap())
        val rows = listOf(
            cloudRow(PLAIN_MEDIA_URL, fileName = "sample-01.mp4"),
            cloudRow(DROPBOX_FILE_URL, fileName = "Clip One.mp4"),
            cloudRow(DRIVE_DOCS_URL, fileName = "DocSynthetic01"),
            cloudRow(MEGA_FOLDER_URL, fileName = "MegaFolder01"),
        )
        assertEquals(listOf(DROPBOX_FILE_URL, DRIVE_DOCS_URL, MEGA_FOLDER_URL), hook.cloudRows(rows).map { it.url })
    }

    // endregion

    // region resolver result -> selectable Grabber item

    @Test
    fun dropboxDirectDownload_mapsToReadySelectableItem() = runTest {
        val node = fileNode(
            provider = CloudProvider.DROPBOX,
            id = "dbxNode0001",
            name = "Clip One.mp4",
            sizeBytes = 2_400_000L,
            mimeType = "video/mp4",
            modifiedAtEpochMillis = 1_700_000_000_123L,
        )
        val target = target(
            provider = CloudProvider.DROPBOX,
            nodeId = "dbxNode0001",
            fileName = "Clip One.mp4",
            url = RESOLVED_DROPBOX_URL,
            sizeBytes = 2_400_000L,
            mimeType = "video/mp4",
            requiresBearerAuth = false,
            shareKey = SYNTHETIC_SHARE_KEY,
        )
        val resolver = FakeCloudResolver(CloudProvider.DROPBOX) { link, _ ->
            CloudResult.Success(CloudDownloadPlan.DirectDownload(link, node, target))
        }
        val hook = CloudGrabberHook(providerMap(resolver))
        val row = cloudRow(DROPBOX_FILE_URL, fileName = "Clip One.mp4", pageTitle = "Synthetic page")

        val expansion = hook.expandRow(row)
        assertNotNull(expansion)
        expansion!!
        assertEquals(DROPBOX_FILE_URL, expansion.sourceUrl)
        assertEquals(CloudProvider.DROPBOX, expansion.provider)
        assertEquals(CloudLinkForm.DROPBOX_SCL_FILE, expansion.linkForm)
        assertNull(expansion.error)
        assertTrue(expansion.hasSelectable)
        assertEquals(1, expansion.items.size)
        assertEquals(1, expansion.selectableItems.size)

        val item = expansion.items.single()
        assertEquals(CloudGrabberItemState.READY, item.state)
        assertTrue(item.selectable)
        assertNull(item.restriction)
        assertNull(item.error)
        assertEquals(CloudUserAction.NONE, item.userAction)
        assertFalse(item.promptsSignIn)
        assertEquals("cloud://dropbox/dbxNode0001", item.id)
        assertEquals(item.id, item.grabbed.url)
        assertEquals("dbxNode0001", item.nodeId)
        assertEquals(CloudResourceKind.FILE, item.resourceKind)
        assertEquals("Clip One.mp4", item.grabbed.fileName)
        assertEquals(2_400_000L, item.grabbed.sizeBytes)
        assertEquals(LinkKind.VIDEO, item.grabbed.kind)
        assertEquals("video/mp4", item.grabbed.mimeType)
        assertEquals("mp4", item.grabbed.extension)
        assertEquals("Synthetic page", item.grabbed.pageTitle)
        assertEquals("https://example.test/page", item.grabbed.sourcePageUrl)
        assertEquals(1_700_000_000_123L, item.grabbed.lastModifiedEpochMs)
        assertEquals(DROPBOX_FILE_URL, item.shareUrl)
        assertNull(item.relativePath)

        val resolvedTarget = item.target
        assertNotNull(resolvedTarget)
        assertEquals(RESOLVED_DROPBOX_URL, resolvedTarget!!.queueUrl)
        assertEquals(CloudProvider.DROPBOX, resolvedTarget.provider)
        assertEquals("dbxNode0001", resolvedTarget.nodeId)
        assertEquals(2_400_000L, resolvedTarget.sizeBytes)
        assertFalse(resolvedTarget.requiresBearerAuth)
        assertTrue(resolvedTarget.hasShareKey)
        assertTrue(item.needsKeyMaterial)
        assertFalse(item.needsBearerAuth)

        assertEquals(1, resolver.authReads)
        assertTrue(resolver.observedAuth is CloudAuthState.SignedOut)
        assertEquals(listOf("dbxNode0001"), resolver.requestedLinks.map { it.resourceId })
    }

    @Test
    fun megaDirectDownload_mapsToReadySelectableItemWithKeyMaterial() = runTest {
        val node = fileNode(
            provider = CloudProvider.MEGA,
            id = "MegaHandle01",
            name = "Movie.mkv",
            sizeBytes = 7_000_000_000L,
            mimeType = "video/x-matroska",
        )
        val target = target(
            provider = CloudProvider.MEGA,
            nodeId = "MegaHandle01",
            fileName = "Movie.mkv",
            url = RESOLVED_MEGA_URL,
            sizeBytes = 7_000_000_000L,
            mimeType = "video/x-matroska",
            requiresBearerAuth = false,
            shareKey = "MegaSyntheticKey01",
        )
        val resolver = FakeCloudResolver(CloudProvider.MEGA) { link, _ ->
            CloudResult.Success(CloudDownloadPlan.DirectDownload(link, node, target))
        }
        val hook = CloudGrabberHook(providerMap(resolver))

        val item = hook.expandRow(cloudRow(MEGA_FILE_URL, fileName = "Movie.mkv"))!!.items.single()
        assertEquals(CloudProvider.MEGA, item.provider)
        assertEquals(CloudGrabberItemState.READY, item.state)
        assertTrue(item.selectable)
        assertEquals("cloud://mega/MegaHandle01", item.id)
        assertEquals("Movie.mkv", item.grabbed.fileName)
        assertEquals(7_000_000_000L, item.grabbed.sizeBytes)
        assertEquals(LinkKind.VIDEO, item.grabbed.kind)
        assertEquals("mkv", item.grabbed.extension)
        assertEquals(RESOLVED_MEGA_URL, item.target!!.queueUrl)
        assertTrue(item.target!!.hasShareKey)
        assertTrue(item.needsKeyMaterial)
    }

    @Test
    fun driveBearerTarget_isHonestBearerAuthRequiredAndNeverSelectable() = runTest {
        val node = fileNode(
            provider = CloudProvider.GOOGLE_DRIVE,
            id = "DriveFile001",
            name = "Report.pdf",
            sizeBytes = 512_000L,
            mimeType = "application/pdf",
        )
        val target = target(
            provider = CloudProvider.GOOGLE_DRIVE,
            nodeId = "DriveFile001",
            fileName = "Report.pdf",
            url = RESOLVED_DRIVE_URL,
            sizeBytes = 512_000L,
            mimeType = "application/pdf",
            requiresBearerAuth = true,
        )
        val resolver = FakeCloudResolver(CloudProvider.GOOGLE_DRIVE) { link, _ ->
            CloudResult.Success(CloudDownloadPlan.DirectDownload(link, node, target))
        }
        val hook = CloudGrabberHook(providerMap(resolver))

        val expansion = hook.expandRow(cloudRow(DRIVE_FILE_URL, fileName = "Report.pdf"))!!
        assertFalse(expansion.hasSelectable)
        val item = expansion.items.single()
        assertEquals(CloudGrabberItemState.BEARER_AUTH_REQUIRED, item.state)
        assertFalse(item.selectable)
        assertTrue(item.needsBearerAuth)
        assertFalse(item.promptsSignIn)
        assertEquals(CloudUserAction.NONE, item.userAction)
        assertNull(item.restriction)
        assertNull(item.target)
        assertEquals("cloud://drive/DriveFile001", item.id)
        assertEquals("Report.pdf", item.grabbed.fileName)
        assertEquals(LinkKind.DOCUMENT, item.grabbed.kind)
        assertEquals(512_000L, item.grabbed.sizeBytes)
        assertNull(expansion.error)
    }

    @Test
    fun folderExpansion_mapsTargetsAndRestrictedSkippedItems() = runTest {
        val fileA = fileNode(
            provider = CloudProvider.DROPBOX,
            id = "dbxNodeA0001",
            name = "One.mp4",
            mimeType = "video/mp4",
            relativePath = "Sub/Clips/One.mp4",
        )
        val fileB = fileNode(
            provider = CloudProvider.DROPBOX,
            id = "dbxNodeB0002",
            name = "Two.jpg",
            mimeType = "image/jpeg",
            relativePath = "Two.jpg",
        )
        val locked = fileNode(
            provider = CloudProvider.DROPBOX,
            id = "dbxLocked003",
            name = "Private.mov",
            mimeType = "video/quicktime",
            restriction = CloudRestrictionReason.RESTRICTED_FILE,
            relativePath = "Private.mov",
        )
        val folder = folderNode(
            provider = CloudProvider.DROPBOX,
            id = "dbxFolder001",
            name = "Archive",
            children = listOf(fileA, fileB, locked),
        )
        val targetA = target(
            provider = CloudProvider.DROPBOX,
            nodeId = "dbxNodeA0001",
            fileName = "One.mp4",
            url = "https://dl.dropboxusercontent.example/cdn/dbxNodeA0001?sig=one",
            sizeBytes = 3_000_000L,
            mimeType = "video/mp4",
            relativePath = "Sub/Clips/One.mp4",
        )
        val targetB = target(
            provider = CloudProvider.DROPBOX,
            nodeId = "dbxNodeB0002",
            fileName = "Two.jpg",
            url = "https://dl.dropboxusercontent.example/cdn/dbxNodeB0002?sig=two",
            sizeBytes = 120_000L,
            mimeType = "image/jpeg",
            relativePath = "Two.jpg",
        )
        val plan = CloudDownloadPlan.FolderExpansion(
            link = CloudLink(
                provider = CloudProvider.DROPBOX,
                form = CloudLinkForm.DROPBOX_SCL_FOLDER,
                resourceId = "dbxFolder001",
                resourceKind = CloudResourceKind.FOLDER,
                shareKey = "rlkeySynthetic02",
                normalizedUrl = "https://www.dropbox.com/scl/fo/dbxFolder001",
            ),
            folder = folder,
            targets = listOf(targetA, targetB),
            skipped = listOf(CloudSkippedItem(locked, CloudRestrictionReason.RESTRICTED_FILE)),
        )
        val resolver = FakeCloudResolver(CloudProvider.DROPBOX) { _, _ -> CloudResult.Success(plan) }
        val hook = CloudGrabberHook(providerMap(resolver))

        val expansion = hook.expandRow(cloudRow(DROPBOX_FOLDER_URL, fileName = "Archive"))!!
        assertEquals(CloudLinkForm.DROPBOX_SCL_FOLDER, expansion.linkForm)
        assertEquals(3, expansion.items.size)
        assertEquals(2, expansion.selectableItems.size)

        val itemA = expansion.items[0]
        assertEquals(CloudGrabberItemState.READY, itemA.state)
        assertEquals("cloud://dropbox/dbxNodeA0001", itemA.id)
        assertEquals("One.mp4", itemA.grabbed.fileName)
        assertEquals(LinkKind.VIDEO, itemA.grabbed.kind)
        assertEquals(3_000_000L, itemA.grabbed.sizeBytes)
        assertEquals("Sub/Clips/One.mp4", itemA.relativePath)
        assertEquals("Sub/Clips/One.mp4", itemA.target!!.relativePath)
        assertTrue(itemA.selectable)

        val itemB = expansion.items[1]
        assertEquals("cloud://dropbox/dbxNodeB0002", itemB.id)
        assertEquals(LinkKind.IMAGE, itemB.grabbed.kind)
        assertEquals("Two.jpg", itemB.relativePath)
        assertTrue(itemB.selectable)

        val skipped = expansion.items[2]
        assertEquals(CloudGrabberItemState.RESTRICTED, skipped.state)
        assertEquals(CloudRestrictionReason.RESTRICTED_FILE, skipped.restriction)
        assertEquals(CloudUserAction.REQUEST_ACCESS, skipped.userAction)
        assertFalse(skipped.promptsSignIn)
        assertFalse(skipped.selectable)
        assertNull(skipped.target)
        assertEquals("cloud://dropbox/dbxLocked003", skipped.id)
        assertEquals("Private.mov", skipped.grabbed.fileName)
        assertEquals("Private.mov", skipped.relativePath)
        assertEquals(CloudResourceKind.FILE, skipped.resourceKind)
    }

    @Test
    fun zipArchive_mapsWholeFolderArchiveItem() = runTest {
        val folder = folderNode(
            provider = CloudProvider.DROPBOX,
            id = "dbxFold0901",
            name = "Holiday Photos",
            childrenLoaded = true,
        )
        val target = target(
            provider = CloudProvider.DROPBOX,
            nodeId = "dbxFold0901",
            fileName = "Holiday Photos.zip",
            url = RESOLVED_ZIP_URL,
            requiresBearerAuth = false,
            relativePath = null,
        )
        val plan = CloudDownloadPlan.ZipArchive(
            link = CloudLink(
                provider = CloudProvider.DROPBOX,
                form = CloudLinkForm.DROPBOX_SCL_FOLDER,
                resourceId = "dbxFold0901",
                resourceKind = CloudResourceKind.FOLDER,
                shareKey = "rlkeySynthetic02",
                normalizedUrl = "https://www.dropbox.com/scl/fo/dbxFold0901",
            ),
            folder = folder,
            archiveFileName = "Holiday Photos.zip",
            target = target,
        )
        val resolver = FakeCloudResolver(CloudProvider.DROPBOX) { _, _ -> CloudResult.Success(plan) }
        val hook = CloudGrabberHook(providerMap(resolver))

        val expansion = hook.expandRow(cloudRow(DROPBOX_FOLDER_URL, fileName = "Archive"))!!
        val item = expansion.items.single()
        assertEquals(CloudGrabberItemState.READY, item.state)
        assertTrue(item.selectable)
        assertEquals("cloud://dropbox/dbxFold0901/archive", item.id)
        assertEquals("Holiday Photos.zip", item.grabbed.fileName)
        assertEquals(LinkKind.ARCHIVE, item.grabbed.kind)
        assertEquals("zip", item.grabbed.extension)
        assertEquals(RESOLVED_ZIP_URL, item.target!!.queueUrl)
        assertNull(item.relativePath)
    }

    @Test
    fun folderExpansionWithoutTargets_yieldsNoItems() = runTest {
        val folder = folderNode(
            provider = CloudProvider.DROPBOX,
            id = "dbxEmpty0001",
            name = "Empty",
            childrenLoaded = true,
        )
        val plan = CloudDownloadPlan.FolderExpansion(
            link = CloudLink(
                provider = CloudProvider.DROPBOX,
                form = CloudLinkForm.DROPBOX_SCL_FOLDER,
                resourceId = "dbxEmpty0001",
                resourceKind = CloudResourceKind.FOLDER,
                normalizedUrl = "https://www.dropbox.com/scl/fo/dbxEmpty0001",
            ),
            folder = folder,
            targets = emptyList(),
        )
        val resolver = FakeCloudResolver(CloudProvider.DROPBOX) { _, _ -> CloudResult.Success(plan) }
        val hook = CloudGrabberHook(providerMap(resolver))

        val expansion = hook.expandRow(cloudRow(DROPBOX_FOLDER_URL, fileName = "Archive"))!!
        assertTrue(expansion.isEmpty)
        assertFalse(expansion.hasSelectable)
        assertNull(expansion.error)
    }

    // endregion

    // region honest error / unsupported states

    @Test
    fun expandRow_nonCloudRow_returnsNullAndNeverCallsResolvers() = runTest {
        val resolver = FakeCloudResolver(CloudProvider.DROPBOX) { _, _ ->
            throw AssertionError("resolver must not be called for a non-cloud row")
        }
        val hook = CloudGrabberHook(providerMap(resolver))
        val row = cloudRow(PLAIN_MEDIA_URL, fileName = "sample-01.mp4")

        assertNull(hook.expandRow(row))
        assertTrue(hook.expandAll(listOf(row)).isEmpty())
        assertTrue(resolver.requestedLinks.isEmpty())
        assertEquals(0, resolver.authReads)
    }

    @Test
    fun expandRow_unsupportedCloudUrl_reportsHonestUnsupportedState() = runTest {
        val resolver = FakeCloudResolver(CloudProvider.GOOGLE_DRIVE) { _, _ ->
            throw AssertionError("resolver must not be called for an unsupported cloud URL")
        }
        val hook = CloudGrabberHook(providerMap(resolver))
        val row = cloudRow(DRIVE_DOCS_URL, fileName = "DocSynthetic01")

        val expansion = hook.expandRow(row)!!
        assertEquals(CloudProvider.GOOGLE_DRIVE, expansion.provider)
        assertNull(expansion.linkForm)
        assertEquals(CloudUnsupportedReason.UNRECOGNIZED_PATH, expansion.unsupportedReason)
        assertTrue(expansion.isUnsupported)
        assertFalse(expansion.hasSelectable)
        val item = expansion.items.single()
        assertEquals(CloudGrabberItemState.UNSUPPORTED, item.state)
        assertEquals(CloudRestrictionReason.UNSUPPORTED_LINK, item.restriction)
        assertEquals(CloudUserAction.OPEN_IN_BROWSER, item.userAction)
        assertFalse(item.promptsSignIn)
        assertFalse(item.selectable)
        assertNull(item.target)
        assertNull(item.nodeId)
        assertEquals(DRIVE_DOCS_URL, item.id)
        assertEquals(row, item.grabbed)
        assertTrue(item.error is CloudError.UnsupportedLink)
        assertEquals(CloudUnsupportedReason.UNRECOGNIZED_PATH, (item.error as CloudError.UnsupportedLink).unsupportedReason)
        assertTrue(resolver.requestedLinks.isEmpty())
        assertEquals(0, resolver.authReads)

        val shortLink = hook.expandRow(cloudRow(DROPBOX_SHORT_URL, fileName = "AbCdEf123"))!!
        assertEquals(CloudProvider.DROPBOX, shortLink.provider)
        assertEquals(CloudUnsupportedReason.SHORT_LINK, shortLink.unsupportedReason)
        assertEquals(CloudGrabberItemState.UNSUPPORTED, shortLink.items.single().state)
    }

    @Test
    fun expandCloudRow_missingResolver_isHonestUnsupported() = runTest {
        val hook = CloudGrabberHook(providerMap())
        val row = cloudRow(DRIVE_FILE_URL, fileName = "Report.pdf")
        val expansion = hook.expandRow(row)!!
        val item = expansion.items.single()
        assertEquals(CloudGrabberItemState.UNSUPPORTED, item.state)
        assertEquals(CloudRestrictionReason.UNSUPPORTED_LINK, item.restriction)
        assertEquals(CloudUserAction.OPEN_IN_BROWSER, item.userAction)
        assertFalse(item.promptsSignIn)
        assertFalse(item.selectable)
        assertEquals("cloud://drive/DriveFile001", item.id)
        assertEquals("Report.pdf", item.grabbed.fileName)
        assertEquals(row.url, item.shareUrl)
        val error = item.error as CloudError.UnsupportedLink
        assertEquals(CloudProvider.GOOGLE_DRIVE, error.provider)
        assertNull(expansion.unsupportedReason)
        assertTrue(expansion.error is CloudError.UnsupportedLink)
    }

    @Test
    fun ownerDisabledDownloads_mapsToRestrictedWithoutSignInPrompt() = runTest {
        val resolver = FakeCloudResolver(CloudProvider.DROPBOX) { _, _ ->
            failure(
                CloudError.OwnerDisabledDownloads(
                    provider = CloudProvider.DROPBOX,
                    httpStatus = 403,
                    providerCode = "fileOwnerDisabled",
                ),
            )
        }
        val hook = CloudGrabberHook(providerMap(resolver))
        val row = cloudRow(DROPBOX_FILE_URL, fileName = "Clip One.mp4")

        val expansion = hook.expandRow(row)!!
        assertEquals(CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS, (expansion.error as CloudError).restriction)
        assertFalse(expansion.hasSelectable)
        val item = expansion.items.single()
        assertEquals(CloudGrabberItemState.RESTRICTED, item.state)
        assertEquals(CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS, item.restriction)
        assertEquals(CloudUserAction.CONTACT_OWNER, item.userAction)
        assertFalse(item.promptsSignIn)
        assertFalse(item.error!!.promptsSignIn)
        assertTrue(item.error!!.isOwnerDisabled)
        assertFalse(item.selectable)
        assertNull(item.target)
        assertEquals("cloud://dropbox/dbxNode0001", item.id)
        assertEquals("Clip One.mp4", item.grabbed.fileName)
        assertEquals(DROPBOX_FILE_URL, item.shareUrl)
        assertFalse(expansion.toString().contains("fileOwnerDisabled"))
    }

    @Test
    fun restrictedAndLockedErrors_mapToHonestRestrictedStates() = runTest {
        val cases = listOf(
            Triple(CloudError.RestrictedFile(provider = CloudProvider.DROPBOX), CloudRestrictionReason.RESTRICTED_FILE, CloudUserAction.REQUEST_ACCESS),
            Triple(CloudError.AccessDenied(provider = CloudProvider.DROPBOX), CloudRestrictionReason.ACCESS_DENIED, CloudUserAction.REQUEST_ACCESS),
            Triple(CloudError.LockedVideo(provider = CloudProvider.GOOGLE_DRIVE), CloudRestrictionReason.LOCKED_VIDEO, CloudUserAction.OPEN_IN_BROWSER),
            Triple(CloudError.NotFound(provider = CloudProvider.DROPBOX), CloudRestrictionReason.NOT_FOUND, CloudUserAction.CHOOSE_OTHER_FILE),
            Triple(CloudError.LinkExpired(provider = CloudProvider.MEGA), CloudRestrictionReason.LINK_EXPIRED, CloudUserAction.OPEN_IN_BROWSER),
            Triple(CloudError.InvalidShareKey(provider = CloudProvider.MEGA), CloudRestrictionReason.INVALID_SHARE_KEY, CloudUserAction.OPEN_IN_BROWSER),
        )
        for ((error, reason, action) in cases) {
            val provider = error.provider ?: CloudProvider.DROPBOX
            val url = when (provider) {
                CloudProvider.GOOGLE_DRIVE -> DRIVE_FILE_URL
                CloudProvider.DROPBOX -> DROPBOX_FILE_URL
                CloudProvider.MEGA -> MEGA_FILE_URL
            }
            val resolver = FakeCloudResolver(provider) { _, _ -> failure(error) }
            val hook = CloudGrabberHook(providerMap(resolver))
            val item = hook.expandRow(cloudRow(url, fileName = "File.bin"))!!.items.single()
            assertEquals("state for $reason", CloudGrabberItemState.RESTRICTED, item.state)
            assertEquals(reason, item.restriction)
            assertEquals(action, item.userAction)
            assertFalse("never a sign-in prompt for $reason", item.promptsSignIn)
            assertFalse(item.selectable)
            assertNull(item.target)
            assertEquals(error, item.error)
        }
    }

    @Test
    fun signInAndSessionExpired_mapToAuthRequiredWithSignInRemedy() = runTest {
        val signIn = FakeCloudResolver(CloudProvider.GOOGLE_DRIVE) { _, _ ->
            failure(CloudError.SignInRequired(provider = CloudProvider.GOOGLE_DRIVE))
        }
        val signInItem = CloudGrabberHook(providerMap(signIn))
            .expandRow(cloudRow(DRIVE_FILE_URL, fileName = "Report.pdf"))!!.items.single()
        assertEquals(CloudGrabberItemState.AUTH_REQUIRED, signInItem.state)
        assertEquals(CloudRestrictionReason.SIGN_IN_REQUIRED, signInItem.restriction)
        assertEquals(CloudUserAction.SIGN_IN, signInItem.userAction)
        assertTrue(signInItem.promptsSignIn)
        assertFalse(signInItem.selectable)
        assertNull(signInItem.target)

        val expired = FakeCloudResolver(CloudProvider.DROPBOX) { _, _ ->
            failure(CloudError.SessionExpired(provider = CloudProvider.DROPBOX, refreshAvailable = true))
        }
        val expiredItem = CloudGrabberHook(providerMap(expired))
            .expandRow(cloudRow(DROPBOX_FILE_URL, fileName = "Clip One.mp4"))!!.items.single()
        assertEquals(CloudGrabberItemState.AUTH_REQUIRED, expiredItem.state)
        assertEquals(CloudRestrictionReason.SESSION_EXPIRED, expiredItem.restriction)
        assertEquals(CloudUserAction.REFRESH_SESSION, expiredItem.userAction)
        assertTrue(expiredItem.promptsSignIn)
        assertFalse(expiredItem.selectable)
    }

    @Test
    fun providerAndTransientErrors_mapToFailedWithRetryHonesty() = runTest {
        val cases = listOf(
            CloudError.RateLimited(provider = CloudProvider.DROPBOX, retryAfterSeconds = 30L) to true,
            CloudError.QuotaExceeded(provider = CloudProvider.GOOGLE_DRIVE, retryAfterSeconds = 60L) to true,
            CloudError.TransientFailure(provider = CloudProvider.MEGA, httpStatus = 503) to true,
            CloudError.MalformedResponse(provider = CloudProvider.DROPBOX, httpStatus = 200) to true,
            CloudError.AccountBlocked(provider = CloudProvider.MEGA) to false,
            CloudError.Unknown(provider = CloudProvider.DROPBOX) to false,
        )
        for ((error, retryable) in cases) {
            val provider = error.provider ?: CloudProvider.DROPBOX
            val url = when (provider) {
                CloudProvider.GOOGLE_DRIVE -> DRIVE_FILE_URL
                CloudProvider.DROPBOX -> DROPBOX_FILE_URL
                CloudProvider.MEGA -> MEGA_FILE_URL
            }
            val hook = CloudGrabberHook(providerMap(FakeCloudResolver(provider) { _, _ -> failure(error) }))
            val item = hook.expandRow(cloudRow(url, fileName = "File.bin"))!!.items.single()
            assertEquals("state for ${error.restriction}", CloudGrabberItemState.FAILED, item.state)
            assertEquals(error.restriction, item.restriction)
            assertEquals(retryable, item.error!!.retryable)
            assertFalse(item.promptsSignIn)
            assertFalse(item.selectable)
            assertNull(item.target)
        }
    }

    @Test
    fun restrictionReasonToState_onlyAuthReasonsRequireAuth() {
        for (reason in CloudRestrictionReason.entries) {
            val state = reason.toCloudGrabberItemState()
            assertEquals(
                "auth mapping for $reason",
                reason.promptsSignIn,
                state == CloudGrabberItemState.AUTH_REQUIRED,
            )
            assertFalse(
                "only READY is selectable; $reason must not be READY",
                state.selectableForDownload,
            )
        }
        assertEquals(CloudGrabberItemState.AUTH_REQUIRED, CloudRestrictionReason.SIGN_IN_REQUIRED.toCloudGrabberItemState())
        assertEquals(CloudGrabberItemState.AUTH_REQUIRED, CloudRestrictionReason.SESSION_EXPIRED.toCloudGrabberItemState())
        assertEquals(CloudGrabberItemState.RESTRICTED, CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS.toCloudGrabberItemState())
        assertEquals(CloudGrabberItemState.RESTRICTED, CloudRestrictionReason.LOCKED_VIDEO.toCloudGrabberItemState())
        assertEquals(CloudGrabberItemState.UNSUPPORTED, CloudRestrictionReason.UNSUPPORTED_LINK.toCloudGrabberItemState())
        assertEquals(CloudGrabberItemState.FAILED, CloudRestrictionReason.RATE_LIMITED.toCloudGrabberItemState())
        assertEquals(CloudGrabberItemState.FAILED, CloudRestrictionReason.UNKNOWN.toCloudGrabberItemState())
    }

    @Test
    fun resolverThrows_mapsToUnknownFailureInsteadOfCrashing() = runTest {
        val resolver = FakeCloudResolver(CloudProvider.DROPBOX) { _, _ ->
            throw IllegalStateException("synthetic probe failure with https://secret.example/a?token=abc")
        }
        val hook = CloudGrabberHook(providerMap(resolver))
        val expansion = hook.expandRow(cloudRow(DROPBOX_FILE_URL, fileName = "Clip One.mp4"))!!
        val item = expansion.items.single()
        assertEquals(CloudGrabberItemState.FAILED, item.state)
        assertEquals(CloudRestrictionReason.UNKNOWN, item.restriction)
        val error = item.error as CloudError.Unknown
        assertEquals(CloudProvider.DROPBOX, error.provider)
        assertNull(error.providerCode)
        assertFalse(item.selectable)
        assertFalse(expansion.toString().contains("secret.example"))
    }

    @Test
    fun resolverThrowsTypedCloudError_mapsToThatHonestRestriction() = runTest {
        val resolver = FakeCloudResolver(CloudProvider.DROPBOX) { _, _ ->
            throw CloudError.OwnerDisabledDownloads(provider = CloudProvider.DROPBOX, httpStatus = 403)
        }
        val hook = CloudGrabberHook(providerMap(resolver))
        val item = hook.expandRow(cloudRow(DROPBOX_FILE_URL, fileName = "Clip One.mp4"))!!.items.single()
        assertEquals(CloudGrabberItemState.RESTRICTED, item.state)
        assertEquals(CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS, item.restriction)
        assertFalse(item.promptsSignIn)
        assertFalse(item.selectable)
    }

    @Test
    fun authStateThrows_isTreatedAsSignedOutAndStillResolves() = runTest {
        val node = fileNode(CloudProvider.MEGA, "MegaHandle01", "Movie.mkv", mimeType = "video/x-matroska")
        val target = target(
            provider = CloudProvider.MEGA,
            nodeId = "MegaHandle01",
            fileName = "Movie.mkv",
            url = RESOLVED_MEGA_URL,
            mimeType = "video/x-matroska",
        )
        val resolver = FakeCloudResolver(
            provider = CloudProvider.MEGA,
            authFailure = IllegalStateException("token store unavailable"),
        ) { link, _ ->
            CloudResult.Success(CloudDownloadPlan.DirectDownload(link, node, target))
        }
        val hook = CloudGrabberHook(providerMap(resolver))
        val item = hook.expandRow(cloudRow(MEGA_FILE_URL, fileName = "Movie.mkv"))!!.items.single()
        assertEquals(CloudGrabberItemState.READY, item.state)
        assertTrue(resolver.observedAuth is CloudAuthState.SignedOut)
        assertEquals(CloudProvider.MEGA, resolver.observedAuth!!.provider)
    }

    @Test
    fun cancellationFromResolver_propagates() {
        val resolver = FakeCloudResolver(CloudProvider.DROPBOX) { _, _ ->
            throw CancellationException("synthetic cancellation")
        }
        val hook = CloudGrabberHook(providerMap(resolver))
        val row = cloudRow(DROPBOX_FILE_URL, fileName = "Clip One.mp4")
        assertThrows(CancellationException::class.java) {
            runBlocking { hook.expandRow(row) }
        }
    }

    // endregion

    // region row replacement, identity and privacy

    @Test
    fun expandRows_replacesCloudRowsInPlaceAndDeduplicatesIdentities() = runTest {
        val node = fileNode(CloudProvider.DROPBOX, "dbxNode0001", "Clip One.mp4", mimeType = "video/mp4")
        val target = target(
            provider = CloudProvider.DROPBOX,
            nodeId = "dbxNode0001",
            fileName = "Clip One.mp4",
            url = RESOLVED_DROPBOX_URL,
            mimeType = "video/mp4",
        )
        val resolver = FakeCloudResolver(CloudProvider.DROPBOX) { link, _ ->
            CloudResult.Success(CloudDownloadPlan.DirectDownload(link, node, target))
        }
        val hook = CloudGrabberHook(providerMap(resolver))
        val plainRow = cloudRow(PLAIN_MEDIA_URL, fileName = "sample-01.mp4")
        val dropboxRow = cloudRow(DROPBOX_FILE_URL, fileName = "Clip One.mp4")
        val duplicateRow = cloudRow("https://dropbox.com/s/dbxNode0001/Clip%20One.mp4", fileName = "Clip One.mp4")
        val docsRow = cloudRow(DRIVE_DOCS_URL, fileName = "DocSynthetic01")

        val rows = listOf(plainRow, dropboxRow, docsRow, duplicateRow)
        val expanded = CloudGrabberHandoff.expandRows(hook, rows)

        assertEquals(3, expanded.size)
        assertEquals(plainRow, expanded[0])
        assertEquals("cloud://dropbox/dbxNode0001", expanded[1].url)
        assertEquals("Clip One.mp4", expanded[1].fileName)
        assertEquals(LinkKind.VIDEO, expanded[1].kind)
        assertEquals(docsRow, expanded[2])
        assertTrue(expanded.none { it.url == DROPBOX_FILE_URL })
        assertTrue(expanded.none { it.url.contains(SIGNED_TOKEN_MARKER) })

        val items = CloudGrabberHandoff.expandItems(hook, rows)
        assertEquals(listOf("cloud://dropbox/dbxNode0001", DRIVE_DOCS_URL), items.map { it.id })
        assertEquals(CloudGrabberItemState.READY, items[0].state)
        assertEquals(CloudGrabberItemState.UNSUPPORTED, items[1].state)
    }

    @Test
    fun identity_isStableNonSecretAndPercentEncoded() {
        assertEquals("cloud://drive/DriveFile001", CloudGrabberIdentity.forNode(CloudProvider.GOOGLE_DRIVE, "DriveFile001"))
        assertEquals("cloud://dropbox/dbxNode0001", CloudGrabberIdentity.forNode(CloudProvider.DROPBOX, "dbxNode0001"))
        assertEquals("cloud://mega/MegaHandle01", CloudGrabberIdentity.forNode(CloudProvider.MEGA, "MegaHandle01"))
        assertEquals("cloud://dropbox/dbxFolder001/archive", CloudGrabberIdentity.forNode(CloudProvider.DROPBOX, "dbxFolder001", archive = true))
        assertEquals("cloud://mega/a%2Fb%20c%3Fd/archive", CloudGrabberIdentity.forNode(CloudProvider.MEGA, "a/b c?d", archive = true))
        assertTrue(CloudGrabberIdentity.isCloudIdentity("cloud://drive/DriveFile001"))
        assertFalse(CloudGrabberIdentity.isCloudIdentity(DRIVE_FILE_URL))
        assertFalse(CloudGrabberIdentity.isCloudIdentity(PLAIN_MEDIA_URL))
    }

    @Test
    fun toString_neverExposesResolvedUrlsShareKeysOrSignedTokens() = runTest {
        val node = fileNode(CloudProvider.DROPBOX, "dbxNode0001", "Clip One.mp4", mimeType = "video/mp4")
        val target = target(
            provider = CloudProvider.DROPBOX,
            nodeId = "dbxNode0001",
            fileName = "Clip One.mp4",
            url = RESOLVED_DROPBOX_URL,
            mimeType = "video/mp4",
            shareKey = SYNTHETIC_SHARE_KEY,
        )
        val resolver = FakeCloudResolver(CloudProvider.DROPBOX) { link, _ ->
            CloudResult.Success(CloudDownloadPlan.DirectDownload(link, node, target))
        }
        val hook = CloudGrabberHook(providerMap(resolver))
        val expansion = hook.expandRow(cloudRow(DROPBOX_FILE_URL, fileName = "Clip One.mp4"))!!
        val item = expansion.items.single()
        val resolvedTarget = item.target!!

        val itemText = item.toString()
        val expansionText = expansion.toString()
        val targetText = resolvedTarget.toString()
        val grabbedText = item.grabbed.toString()
        assertEquals(
            "CloudGrabberTarget(provider=DROPBOX, nodeId=dbxNode0001, fileName=Clip One.mp4, sizeBytes=1500000, " +
                "mimeType=video/mp4, relativePath=null, requiresBearerAuth=false, hasShareKey=true, " +
                "url=<redacted>, shareKey=<redacted>)",
            targetText,
        )
        assertTrue(targetText.contains("url=<redacted>"))
        for (secret in listOf(RESOLVED_DROPBOX_URL, SIGNED_TOKEN_MARKER, SYNTHETIC_SHARE_KEY, DROPBOX_FILE_URL, "rlkey")) {
            assertFalse("item.toString leaked $secret", itemText.contains(secret))
            assertFalse("expansion.toString leaked $secret", expansionText.contains(secret))
            assertFalse("target.toString leaked $secret", targetText.contains(secret))
            assertFalse("grabbed.toString leaked $secret", grabbedText.contains(secret))
        }
        // The resolved URL is still available to the handoff (only) through queueUrl.
        assertEquals(RESOLVED_DROPBOX_URL, resolvedTarget.queueUrl)
        // The identity is what the Grabber list renders, exports and hands to "open".
        assertEquals("cloud://dropbox/dbxNode0001", item.grabbed.url)
        assertTrue(itemText.contains("state=READY"))
        assertTrue(itemText.contains("selectable=true"))
        assertTrue(expansionText.contains("items=1"))
        assertTrue(expansionText.contains("selectable=1"))
    }

    // endregion
}
