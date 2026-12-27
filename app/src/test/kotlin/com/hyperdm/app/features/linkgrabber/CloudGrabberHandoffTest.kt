package com.hyperdm.app.features.linkgrabber

import com.hyperdm.downloads.cloud.CloudDownloadPlan
import com.hyperdm.downloads.cloud.CloudError
import com.hyperdm.downloads.cloud.CloudProvider
import com.hyperdm.downloads.cloud.CloudRestrictionReason
import com.hyperdm.downloads.cloud.CloudResult
import com.hyperdm.downloads.cloud.CloudSkippedItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * W12-08 unit tests for [CloudGrabberHandoff]: resolver output → Grabber selectable items →
 * [GrabberDownloadBatch] handoff with honest blocked/skipped reporting. Offline fixtures only (H4).
 */
class CloudGrabberHandoffTest {

    // region fixtures

    private fun dropboxReadyResolver(): FakeCloudResolver = FakeCloudResolver(CloudProvider.DROPBOX) { link, _ ->
        val id = link.resourceId
        when (id) {
            "dbxNode0001" -> {
                val node = fileNode(CloudProvider.DROPBOX, id, "Clip One.mp4", sizeBytes = 2_400_000L, mimeType = "video/mp4")
                CloudResult.Success(
                    CloudDownloadPlan.DirectDownload(
                        link,
                        node,
                        target(
                            provider = CloudProvider.DROPBOX,
                            nodeId = id,
                            fileName = "Clip One.mp4",
                            url = RESOLVED_DROPBOX_URL,
                            sizeBytes = 2_400_000L,
                            mimeType = "video/mp4",
                            shareKey = SYNTHETIC_SHARE_KEY,
                        ),
                    ),
                )
            }
            "dbxNode0002" -> failure(CloudError.OwnerDisabledDownloads(provider = CloudProvider.DROPBOX, httpStatus = 403))
            "dbxNode0003" -> {
                val node = fileNode(CloudProvider.DROPBOX, id, "Private.pdf", sizeBytes = 90_000L, mimeType = "application/pdf")
                CloudResult.Success(
                    CloudDownloadPlan.DirectDownload(
                        link,
                        node,
                        target(
                            provider = CloudProvider.DROPBOX,
                            nodeId = id,
                            fileName = "Private.pdf",
                            url = "https://dl.dropboxusercontent.example/cdn/dbxNode0003?token=signed-synthetic-token-404",
                            sizeBytes = 90_000L,
                            mimeType = "application/pdf",
                            requiresBearerAuth = true,
                        ),
                    ),
                )
            }
            "dbxNode0004" -> failure(CloudError.RateLimited(provider = CloudProvider.DROPBOX, retryAfterSeconds = 15L))
            else -> failure(CloudError.Unknown(provider = CloudProvider.DROPBOX))
        }
    }

    private suspend fun dropboxItems(vararg urls: String): List<CloudGrabberItem> {
        val hook = CloudGrabberHook(providerMap(dropboxReadyResolver()))
        return urls.flatMap { url ->
            hook.expandRow(cloudRow(url, fileName = "Row"))!!.items
        }
    }

    // endregion

    @Test
    fun toBatch_readyItems_produceDownloadsHandoffWithSaveOptions() = runTest {
        val dropboxItem = dropboxItems(DROPBOX_FILE_URL).single()
        val megaNode = fileNode(CloudProvider.MEGA, "MegaHandle01", "Movie.mkv", sizeBytes = 7_000_000_000L, mimeType = "video/x-matroska")
        val megaResolver = FakeCloudResolver(CloudProvider.MEGA) { link, _ ->
            CloudResult.Success(
                CloudDownloadPlan.DirectDownload(
                    link,
                    megaNode,
                    target(
                        provider = CloudProvider.MEGA,
                        nodeId = "MegaHandle01",
                        fileName = "Movie.mkv",
                        url = RESOLVED_MEGA_URL,
                        sizeBytes = 7_000_000_000L,
                        mimeType = "video/x-matroska",
                        shareKey = "MegaSyntheticKey01",
                    ),
                ),
            )
        }
        val hook = CloudGrabberHook(providerMap(dropboxReadyResolver(), megaResolver))
        val megaItem = hook.expandRow(cloudRow(MEGA_FILE_URL, fileName = "Movie.mkv"))!!.items.single()

        val options = GrabberSaveOptions(
            openEditor = true,
            fileNamePrefix = "hd_",
            fileNameSuffix = "_v2",
            skipExistingFileNames = false,
        )
        val result = CloudGrabberHandoff.toBatch(listOf(dropboxItem, megaItem), options)

        assertTrue(result.hasBatch)
        assertFalse(result.hasBlocked)
        assertTrue(result.skippedExisting.isEmpty())
        assertEquals(2, result.queuedCount)
        val batch = result.batch!!
        assertEquals(listOf(RESOLVED_DROPBOX_URL, RESOLVED_MEGA_URL), batch.urls)
        assertTrue(batch.openEditor)
        assertEquals("hd_", batch.fileNamePrefix)
        assertEquals("_v2", batch.fileNameSuffix)
        assertEquals(listOf("cloud://dropbox/dbxNode0001", "cloud://mega/MegaHandle01"), result.queued.map { it.id })
    }

    @Test
    fun toBatch_mixedSelection_queuesOnlyReadyAndReportsBlockedHonestly() = runTest {
        val ready = dropboxItems(
            "https://www.dropbox.com/scl/fi/dbxNode0001/Clip%20One.mp4?rlkey=rlkeySynthetic01&dl=0",
            "https://www.dropbox.com/scl/fi/dbxNode0002/Secret%20Plan.pdf?rlkey=rlkeySynthetic02&dl=0",
            "https://www.dropbox.com/scl/fi/dbxNode0003/Private.pdf?rlkey=rlkeySynthetic03&dl=0",
            "https://www.dropbox.com/scl/fi/dbxNode0004/Slow.mp4?rlkey=rlkeySynthetic04&dl=0",
        )

        val result = CloudGrabberHandoff.toBatch(ready, GrabberSaveOptions(skipExistingFileNames = false))

        assertEquals(1, result.queuedCount)
        assertEquals(listOf("cloud://dropbox/dbxNode0001"), result.queued.map { it.id })
        assertEquals(listOf(RESOLVED_DROPBOX_URL), result.batch!!.urls)

        assertEquals(3, result.blocked.size)
        assertEquals(
            listOf(
                CloudGrabberItemState.RESTRICTED,
                CloudGrabberItemState.BEARER_AUTH_REQUIRED,
                CloudGrabberItemState.FAILED,
            ),
            result.blocked.map { it.state },
        )
        assertEquals(
            listOf(
                CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS,
                null,
                CloudRestrictionReason.RATE_LIMITED,
            ),
            result.blocked.map { it.restriction },
        )
        val ownerDisabled = result.blocked[0]
        assertFalse(ownerDisabled.promptsSignIn)
        assertFalse(ownerDisabled.selectable)
        val bearer = result.blocked[1]
        assertTrue(bearer.needsBearerAuth)
        assertFalse(bearer.selectable)
        val rateLimited = result.blocked[2]
        assertTrue(rateLimited.error!!.retryable)
        assertTrue(result.hasBlocked)
        assertTrue(result.batch!!.urls.none { it.contains("token=signed-synthetic-token-404") })
    }

    @Test
    fun toBatch_folderExpansionWithSkippedRestrictedItem_queuesReadyAndBlocksSkipped() = runTest {
        val fileA = fileNode(CloudProvider.DROPBOX, "dbxNodeA0001", "One.mp4", mimeType = "video/mp4", relativePath = "One.mp4")
        val locked = fileNode(
            CloudProvider.DROPBOX,
            "dbxLocked003",
            "Private.mov",
            mimeType = "video/quicktime",
            restriction = CloudRestrictionReason.RESTRICTED_FILE,
            relativePath = "Private.mov",
        )
        val folder = folderNode(CloudProvider.DROPBOX, "dbxFolder001", "Archive", children = listOf(fileA, locked))
        val plan = CloudDownloadPlan.FolderExpansion(
            link = com.hyperdm.downloads.cloud.CloudUrlClassifier.classifyLink(DROPBOX_FOLDER_URL)!!,
            folder = folder,
            targets = listOf(
                target(
                    provider = CloudProvider.DROPBOX,
                    nodeId = "dbxNodeA0001",
                    fileName = "One.mp4",
                    url = "https://dl.dropboxusercontent.example/cdn/dbxNodeA0001?sig=one",
                    mimeType = "video/mp4",
                    relativePath = "One.mp4",
                ),
            ),
            skipped = listOf(CloudSkippedItem(locked, CloudRestrictionReason.RESTRICTED_FILE)),
        )
        val resolver = FakeCloudResolver(CloudProvider.DROPBOX) { _, _ -> CloudResult.Success(plan) }
        val hook = CloudGrabberHook(providerMap(resolver))
        val items = hook.expandRow(cloudRow(DROPBOX_FOLDER_URL, fileName = "Archive"))!!.items
        assertEquals(2, items.size)

        val result = CloudGrabberHandoff.toBatch(items)

        assertEquals(1, result.queuedCount)
        assertEquals("cloud://dropbox/dbxNodeA0001", result.queued.single().id)
        assertEquals(listOf("https://dl.dropboxusercontent.example/cdn/dbxNodeA0001?sig=one"), result.batch!!.urls)
        assertEquals(1, result.blocked.size)
        assertEquals("cloud://dropbox/dbxLocked003", result.blocked.single().id)
        assertEquals(CloudGrabberItemState.RESTRICTED, result.blocked.single().state)
        assertEquals(CloudRestrictionReason.RESTRICTED_FILE, result.blocked.single().restriction)
    }

    @Test
    fun toBatch_skipExistingFileNames_skipsCaseInsensitivelyAndReportsSkipped() = runTest {
        val item = dropboxItems(DROPBOX_FILE_URL).single()
        assertEquals("Clip One.mp4", item.grabbed.fileName)

        val skipped = CloudGrabberHandoff.toBatch(
            selected = listOf(item),
            options = GrabberSaveOptions(skipExistingFileNames = true),
            existingFileNames = listOf("clip one.mp4", "other.mp4"),
        )
        assertNull(skipped.batch)
        assertFalse(skipped.hasBatch)
        assertEquals(0, skipped.queuedCount)
        assertTrue(skipped.blocked.isEmpty())
        assertEquals(listOf("cloud://dropbox/dbxNode0001"), skipped.skippedExisting.map { it.id })
        assertFalse(skipped.isEmpty)
        assertFalse(skipped.hasBlocked)

        val queued = CloudGrabberHandoff.toBatch(
            selected = listOf(item),
            options = GrabberSaveOptions(skipExistingFileNames = true),
            existingFileNames = listOf("other.mp4"),
        )
        assertNotNull(queued.batch)
        assertEquals(listOf(RESOLVED_DROPBOX_URL), queued.batch!!.urls)
        assertTrue(queued.skippedExisting.isEmpty())

        val notSkipped = CloudGrabberHandoff.toBatch(
            selected = listOf(item),
            options = GrabberSaveOptions(skipExistingFileNames = false),
            existingFileNames = listOf("clip one.mp4"),
        )
        assertNotNull(notSkipped.batch)
        assertEquals(1, notSkipped.queuedCount)
        assertTrue(notSkipped.skippedExisting.isEmpty())
    }

    @Test
    fun toBatch_duplicateSelectionIds_areQueuedOnce() = runTest {
        val item = dropboxItems(DROPBOX_FILE_URL).single()
        val result = CloudGrabberHandoff.toBatch(listOf(item, item), GrabberSaveOptions(skipExistingFileNames = false))
        assertEquals(1, result.queuedCount)
        assertEquals(listOf(RESOLVED_DROPBOX_URL), result.batch!!.urls)
    }

    @Test
    fun toBatch_emptySelection_hasNoBatchAndIsEmpty() {
        val result = CloudGrabberHandoff.toBatch(emptyList())
        assertTrue(result.isEmpty)
        assertNull(result.batch)
        assertFalse(result.hasBatch)
        assertFalse(result.hasBlocked)
        assertEquals(0, result.queuedCount)
    }

    @Test
    fun toBatch_onlyBlockedItems_returnsNoBatch() = runTest {
        val ownerDisabled = dropboxItems("https://www.dropbox.com/scl/fi/dbxNode0002/Secret%20Plan.pdf?rlkey=rlkeySynthetic02&dl=0").single()
        assertEquals(CloudGrabberItemState.RESTRICTED, ownerDisabled.state)

        val result = CloudGrabberHandoff.toBatch(listOf(ownerDisabled), GrabberSaveOptions(skipExistingFileNames = false))
        assertNull(result.batch)
        assertFalse(result.hasBatch)
        assertTrue(result.hasBlocked)
        assertEquals(0, result.queuedCount)
        assertEquals(listOf("cloud://dropbox/dbxNode0002"), result.blocked.map { it.id })
        assertEquals(CloudRestrictionReason.OWNER_DISABLED_DOWNLOADS, result.blocked.single().restriction)
    }

    @Test
    fun toBatch_selectionFromExpandItems_matchesDocumentsHandoffOrder() = runTest {
        val hook = CloudGrabberHook(providerMap(dropboxReadyResolver()))
        val rows = listOf(
            cloudRow(PLAIN_MEDIA_URL, fileName = "sample-01.mp4"),
            cloudRow("https://www.dropbox.com/scl/fi/dbxNode0001/Clip%20One.mp4?rlkey=rlkeySynthetic01&dl=0", fileName = "Clip One.mp4"),
            cloudRow("https://www.dropbox.com/scl/fi/dbxNode0002/Secret%20Plan.pdf?rlkey=rlkeySynthetic02&dl=0", fileName = "Secret Plan.pdf"),
        )
        val items = CloudGrabberHandoff.expandItems(hook, rows)
        assertEquals(2, items.size)

        val result = CloudGrabberHandoff.toBatch(items, GrabberSaveOptions(skipExistingFileNames = false))
        assertEquals(1, result.queuedCount)
        assertEquals(listOf(RESOLVED_DROPBOX_URL), result.batch!!.urls)
        assertEquals(listOf("cloud://dropbox/dbxNode0002"), result.blocked.map { it.id })
        // The plain row is not part of the cloud selection but the Grabber keeps it untouched.
        val expandedRows = CloudGrabberHandoff.expandRows(hook, rows)
        assertTrue(expandedRows.any { it.url == PLAIN_MEDIA_URL })
        assertEquals(3, expandedRows.size)
    }

    @Test
    fun batchResultToString_redactsResolvedUrlsAndKeyMaterial() = runTest {
        val ready = dropboxItems(DROPBOX_FILE_URL).single()
        val result = CloudGrabberHandoff.toBatch(listOf(ready), GrabberSaveOptions(skipExistingFileNames = false))
        val text = result.toString()
        assertTrue(text.contains("<redacted>"))
        assertTrue(text.contains("queued=1"))
        for (secret in listOf(RESOLVED_DROPBOX_URL, SIGNED_TOKEN_MARKER, SYNTHETIC_SHARE_KEY, "rlkey")) {
            assertFalse("CloudGrabberBatchResult.toString leaked $secret", text.contains(secret))
        }
    }
}
