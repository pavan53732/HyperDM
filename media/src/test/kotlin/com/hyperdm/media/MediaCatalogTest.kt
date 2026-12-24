package com.hyperdm.media

import com.hyperdm.core.media.MediaObservation
import com.hyperdm.media.manifest.EnrichedManifest
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaCatalogTest {

    private fun observation(
        url: String = "https://media.example/video.mp4",
        contentType: String? = "video/mp4",
        documentId: String? = "doc-a",
        statusCode: Int = 200,
        contentLength: Long? = null,
        contentRange: String? = null,
        totalLength: Long? = null,
        isSegment: Boolean = false,
    ) = MediaObservation(
        url = url,
        contentType = contentType,
        statusCode = statusCode,
        tabId = "tab-1",
        documentId = documentId,
        contentLength = contentLength,
        contentDisposition = null,
        resourceType = "media",
        contentRange = contentRange,
        totalLength = totalLength,
        isSegment = isSegment,
    )

    @Test
    fun directMediaIsConfirmed() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation())

        val candidate = catalog.candidates.value.single()
        assertTrue(candidate.confirmed)
        assertEquals(Availability.AVAILABLE, candidate.availability)
        assertEquals("doc-a", candidate.documentId)
        assertEquals(1, catalog.confirmedCount.value)
    }

    @Test
    fun manifestStaysUnconfirmedAndUnsupported() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(contentType = "application/vnd.apple.mpegurl"))

        val candidate = catalog.candidates.value.single()
        assertFalse(candidate.confirmed)
        assertEquals(Availability.UNSUPPORTED, candidate.availability)
        assertEquals(0, catalog.confirmedCount.value)
    }

    @Test
    fun lateObservationFromPreviousDocumentIsIgnored() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-a"))
        catalog.reset("doc-b")

        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/late.mp4"))

        assertTrue(catalog.candidates.value.isEmpty())
        assertEquals(0, catalog.confirmedCount.value)
    }

    @Test
    fun resetForTheDocumentAlreadyTrackedKeepsCandidates() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-a"))
        catalog.reset("doc-a")

        assertEquals(1, catalog.candidates.value.size)
    }

    @Test
    fun newDocumentIsAttributedAndAccepted() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-a"))
        catalog.reset("doc-b")

        catalog.observe(observation(documentId = "doc-b", url = "https://media.example/b.mp4"))

        val candidate = catalog.candidates.value.single()
        assertEquals("doc-b", candidate.documentId)
        assertEquals("https://media.example/b.mp4", candidate.url)
    }

    @Test
    fun newDocumentInTheSameTabReplacesTheOldCandidates() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/a.mp4"))

        // No reset(): the observation itself is the document boundary.
        catalog.observe(observation(documentId = "doc-b", url = "https://media.example/b.mp4"))

        val candidate = catalog.candidates.value.single()
        assertEquals("doc-b", candidate.documentId)
        assertEquals("https://media.example/b.mp4", candidate.url)
        assertEquals(1, catalog.confirmedCount.value)
    }

    @Test
    fun lateObservationFromOldDocumentIsIgnoredAfterInTabNavigation() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/a.mp4"))
        catalog.observe(observation(documentId = "doc-b", url = "https://media.example/b.mp4"))

        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/late-a.mp4"))

        assertEquals(listOf("https://media.example/b.mp4"), catalog.candidates.value.map { it.url })
    }

    @Test
    fun staleDocumentIdsStayBoundedAcrossManyDocumentChanges() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-0", url = "https://media.example/0.mp4"))
        catalog.observe(observation(documentId = "doc-1", url = "https://media.example/1.mp4"))

        // doc-0 is still remembered as stale, so its late observation is rejected.
        catalog.observe(observation(documentId = "doc-0", url = "https://media.example/late-0.mp4"))
        assertEquals(listOf("https://media.example/1.mp4"), catalog.candidates.value.map { it.url })

        // Fifty more document changes push doc-0 out of the bounded FIFO stale set.
        for (i in 2..51) {
            catalog.observe(observation(documentId = "doc-$i", url = "https://media.example/$i.mp4"))
        }

        // Once evicted it is no longer remembered as stale and can be adopted again.
        catalog.observe(observation(documentId = "doc-0", url = "https://media.example/0-again.mp4"))

        val candidate = catalog.candidates.value.single()
        assertEquals("doc-0", candidate.documentId)
        assertEquals("https://media.example/0-again.mp4", candidate.url)
    }

    @Test
    fun resetThenObserveAcceptsTheNextDocument() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-a"))

        catalog.reset()
        catalog.observe(observation(documentId = "doc-b", url = "https://media.example/b.mp4"))

        assertEquals("doc-b", catalog.candidates.value.single().documentId)
    }

    @Test
    fun resetToAPreviouslyStaleDocumentAcceptsItsObservations() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/a.mp4"))
        catalog.observe(observation(documentId = "doc-b", url = "https://media.example/b.mp4"))

        // doc-a is stale now, but an explicit reset makes it current again.
        catalog.reset("doc-a")
        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/a2.mp4"))

        assertEquals("doc-a", catalog.candidates.value.single().documentId)
    }

    @Test
    fun clearDropsCandidatesWithoutPoisoningTheNextDocument() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/a.mp4"))

        // A clear for another document is ignored.
        catalog.clear("doc-b")
        assertEquals(1, catalog.candidates.value.size)

        catalog.clear("doc-a")
        assertTrue(catalog.candidates.value.isEmpty())
        assertEquals(0, catalog.confirmedCount.value)

        // The same document can be observed again: clear() did not mark it stale.
        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/a2.mp4"))
        assertEquals("doc-a", catalog.candidates.value.single().documentId)
    }

    @Test
    fun documentChangeClearsTheModelOrder() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/a.mp4", contentLength = 100))
        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/b.mp4", contentLength = 200))
        val ids = catalog.candidates.value.associateBy { it.url }
        val reversed = listOf(ids.getValue("https://media.example/a.mp4").id, ids.getValue("https://media.example/b.mp4").id)

        catalog.rankWithModel(reversed)
        assertEquals(reversed, catalog.candidates.value.map { it.id })

        // The new document observes the same URLs; the old model order must not survive.
        catalog.observe(observation(documentId = "doc-b", url = "https://media.example/a.mp4", contentLength = 100))
        catalog.observe(observation(documentId = "doc-b", url = "https://media.example/b.mp4", contentLength = 200))

        // Local ranking prefers the larger content length.
        assertEquals(
            listOf("https://media.example/b.mp4", "https://media.example/a.mp4"),
            catalog.candidates.value.map { it.url },
        )
    }

    @Test
    fun modelOrderReordersWithoutChangingTheCandidateSet() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(url = "https://media.example/a.mp4"))
        catalog.observe(observation(url = "https://media.example/b.mp4"))
        val before = catalog.candidates.value.associateBy { it.url }
        val reversed = listOf(before.getValue("https://media.example/b.mp4").id, before.getValue("https://media.example/a.mp4").id)

        catalog.rankWithModel(reversed)

        assertEquals(reversed, catalog.candidates.value.map { it.id })
        // Same entries, same URLs: only the order changed.
        assertEquals(before, catalog.candidates.value.associateBy { it.url })
    }

    @Test
    fun modelOrderThatIsNotAPermutationIsIgnored() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(url = "https://media.example/a.mp4"))
        catalog.observe(observation(url = "https://media.example/b.mp4"))
        val local = catalog.candidates.value.map { it.id }

        catalog.rankWithModel(listOf(local.first(), local.first()))
        assertEquals(local, catalog.candidates.value.map { it.id })

        catalog.rankWithModel(listOf("unknown-id"))
        assertEquals(local, catalog.candidates.value.map { it.id })
    }

    @Test
    fun aNewObservationDropsTheModelOrder() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(url = "https://media.example/a.mp4"))
        catalog.observe(observation(url = "https://media.example/b.mp4"))
        val local = catalog.candidates.value.map { it.id }
        catalog.rankWithModel(local.reversed())
        assertEquals(local.reversed(), catalog.candidates.value.map { it.id })

        // Re-observing an existing URL keeps the same ID set but still invalidates the order.
        catalog.observe(observation(url = "https://media.example/a.mp4"))

        assertEquals(local, catalog.candidates.value.map { it.id })
    }

    @Test
    fun nonSuccessResponsesAreNotCatalogued() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(statusCode = 404))

        assertTrue(catalog.candidates.value.isEmpty())
    }

    // --- page-declared media -------------------------------------------------

    private fun declared(
        url: String = "https://media.example/declared.mp4",
        contentType: String? = null,
        documentId: String? = "doc-a",
        element: String = "video",
    ) = MediaObservation(
        url = url,
        contentType = contentType,
        statusCode = 0,
        tabId = "tab-1",
        documentId = documentId,
        contentLength = null,
        contentDisposition = null,
        resourceType = element,
    )

    @Test
    fun declaredMediaIsUnconfirmedAndNeverCounted() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observeDeclared(declared(contentType = "video/mp4"))

        val candidate = catalog.candidates.value.single()
        assertFalse(candidate.confirmed)
        assertEquals(0, catalog.confirmedCount.value)
        assertEquals("doc-a", candidate.documentId)
    }

    @Test
    fun declaredMediaDeduplicatesByUrl() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observeDeclared(declared(url = "https://media.example/a.mp4", element = "video"))
        catalog.observeDeclared(declared(url = "https://media.example/a.mp4", element = "source"))

        assertEquals(1, catalog.candidates.value.size)
        assertEquals(0, catalog.confirmedCount.value)
    }

    @Test
    fun declaredMediaThatIsLaterObservedBecomesConfirmedOnce() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observeDeclared(declared(url = "https://media.example/a.mp4"))
        assertEquals(0, catalog.confirmedCount.value)

        catalog.observe(observation(url = "https://media.example/a.mp4"))

        val candidate = catalog.candidates.value.single()
        assertTrue(candidate.confirmed)
        assertEquals(1, catalog.confirmedCount.value)
    }

    @Test
    fun confirmedMediaIsNotDemotedByADeclaration() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(url = "https://media.example/a.mp4"))

        catalog.observeDeclared(declared(url = "https://media.example/a.mp4"))

        val candidate = catalog.candidates.value.single()
        assertTrue(candidate.confirmed)
        assertEquals(1, catalog.confirmedCount.value)
    }

    @Test
    fun declaredMediaFromAStaleDocumentIsIgnored() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observeDeclared(declared(documentId = "doc-a", url = "https://media.example/a.mp4"))
        catalog.reset("doc-b")

        catalog.observeDeclared(declared(documentId = "doc-a", url = "https://media.example/late.mp4"))

        assertTrue(catalog.candidates.value.isEmpty())
    }

    @Test
    fun aNewDocumentFromDeclaredMediaIsABoundary() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observeDeclared(declared(documentId = "doc-a", url = "https://media.example/a.mp4"))

        // No reset(): the declaration itself carries the new document id.
        catalog.observeDeclared(declared(documentId = "doc-b", url = "https://media.example/b.mp4"))

        val candidate = catalog.candidates.value.single()
        assertEquals("doc-b", candidate.documentId)
        assertEquals("https://media.example/b.mp4", candidate.url)
    }

    @Test
    fun declaredMediaWithoutADocumentAttachesToTheCurrentOne() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(documentId = "doc-a", url = "https://media.example/a.mp4"))

        catalog.observeDeclared(declared(documentId = null, url = "https://media.example/b.mp4"))

        assertEquals(
            mapOf(
                "https://media.example/a.mp4" to "doc-a",
                "https://media.example/b.mp4" to "doc-a",
            ),
            catalog.candidates.value.associate { it.url to it.documentId },
        )
    }

    @Test
    fun declaredManifestStaysUnconfirmedAndUnsupported() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observeDeclared(
            declared(contentType = "application/vnd.apple.mpegurl", url = "https://media.example/a.m3u8"),
        )

        val candidate = catalog.candidates.value.single()
        assertFalse(candidate.confirmed)
        assertEquals(Availability.UNSUPPORTED, candidate.availability)
        assertEquals(0, catalog.confirmedCount.value)
    }

    // --- segments, partial ranges and enrichment ---------------------------------

    @Test
    fun segmentMimeTypesAndFlagsNeverInflateConfirmedCount() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(url = "https://media.example/seg-001.ts", contentType = "video/mp2t", contentLength = 225_000L))
        catalog.observe(observation(url = "https://media.example/seg-002.m4s", contentType = "video/iso.segment", contentLength = 225_000L))
        catalog.observe(observation(url = "https://media.example/00001.ts", contentType = "video/mp2t", contentLength = 225_000L))
        catalog.observe(observation(url = "https://media.example/chunk_12.mp4", contentType = "video/mp4", isSegment = true))
        catalog.observe(observation(url = "https://media.example/video.mp4", contentType = "video/mp4", contentLength = 104_857_600L))

        assertEquals(1, catalog.candidates.value.size)
        assertEquals("https://media.example/video.mp4", catalog.candidates.value.single().url)
        assertEquals(1, catalog.confirmedCount.value)
    }

    @Test
    fun partial206UsesContentRangeTotalInsteadOfChunkLength() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(
            observation(
                statusCode = 206,
                contentLength = 230_400L,
                contentRange = "bytes 0-230399/104857600",
                totalLength = 104_857_600L,
            ),
        )

        val candidate = catalog.candidates.value.single()
        assertEquals(104_857_600L, candidate.contentLength)
        assertEquals(1, catalog.confirmedCount.value)
    }

    @Test
    fun partial206WithoutTotalDoesNotClaimChunkAsFullSize() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(statusCode = 206, contentLength = 230_400L))

        val candidate = catalog.candidates.value.single()
        assertEquals(null, candidate.contentLength)

        // A later range response with Content-Range fills in the real full size.
        catalog.observe(
            observation(
                statusCode = 206,
                contentLength = 230_400L,
                contentRange = "bytes 230400-460799/104857600",
                totalLength = 104_857_600L,
            ),
        )
        assertEquals(104_857_600L, catalog.candidates.value.single().contentLength)
        assertEquals(1, catalog.candidates.value.size)
        assertEquals(1, catalog.confirmedCount.value)
    }

    @Test
    fun repeatedRangeObservationsDeduplicateByUrlAndKeepLargestSize() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(statusCode = 206, contentLength = 225_000L, totalLength = 50_000_000L))
        catalog.observe(observation(statusCode = 206, contentLength = 225_000L, totalLength = 100_000_000L))
        catalog.observe(observation(statusCode = 206, contentLength = 225_000L))

        assertEquals(1, catalog.candidates.value.size)
        assertEquals(100_000_000L, catalog.candidates.value.single().contentLength)
        assertEquals(1, catalog.confirmedCount.value)
    }

    @Test
    fun enrichedVodManifestBecomesConfirmedWhileLiveAndDrmStayUnavailable() = runTest {
        val catalog = MediaCatalog.empty()
        val vod = observation(url = "https://media.example/master.m3u8", contentType = "application/vnd.apple.mpegurl")
        val live = observation(url = "https://media.example/live.m3u8", contentType = "application/vnd.apple.mpegurl")
        val drm = observation(url = "https://media.example/drm.mpd", contentType = "application/dash+xml")
        catalog.observe(vod)
        catalog.observe(live)
        catalog.observe(drm)
        assertEquals(0, catalog.confirmedCount.value)

        val byUrl = catalog.candidates.value.associateBy { it.url }
        catalog.applyEnrichment(
            byUrl.getValue(vod.url).id,
            EnrichedManifest(
                variants = listOf(
                    com.hyperdm.media.MediaVariant(vod.url, "720p", bandwidth = 2_000_000),
                    com.hyperdm.media.MediaVariant(vod.url, "1080p", bandwidth = 5_000_000),
                ),
                availability = Availability.AVAILABLE,
                status = "Ready to download",
                durationMs = 120_000L,
                estimatedSizeBytes = 30_000_000L,
            ),
        )
        catalog.applyEnrichment(
            byUrl.getValue(live.url).id,
            EnrichedManifest(availability = Availability.LIVE, status = "Live"),
        )
        catalog.applyEnrichment(
            byUrl.getValue(drm.url).id,
            EnrichedManifest(availability = Availability.DRM, status = "DRM"),
        )

        val updated = catalog.candidates.value.associateBy { it.url }
        assertTrue(updated.getValue(vod.url).confirmed)
        assertEquals(Availability.AVAILABLE, updated.getValue(vod.url).availability)
        assertEquals(2, updated.getValue(vod.url).variants.size)
        assertEquals(120_000L, updated.getValue(vod.url).durationMs)
        assertEquals(30_000_000L, updated.getValue(vod.url).estimatedSizeBytes)
        assertFalse(updated.getValue(live.url).confirmed)
        assertEquals(Availability.LIVE, updated.getValue(live.url).availability)
        assertEquals(Availability.DRM, updated.getValue(drm.url).availability)
        assertEquals(1, catalog.confirmedCount.value)

        // A repeated wire observation must not demote the promoted manifest.
        catalog.observe(vod)
        assertTrue(catalog.candidates.value.first { it.url == vod.url }.confirmed)
        assertEquals(Availability.AVAILABLE, catalog.candidates.value.first { it.url == vod.url }.availability)
    }

    // --- accounting ----------------------------------------------------------

    @Test
    fun tallyCountsAdmittedMediaAndDownloadable() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(url = "https://media.example/a.mp4"))

        val tally = catalog.tally.value
        assertEquals(1, tally.intercepted)
        assertEquals(0, tally.segments)
        assertEquals(0, tally.nonMedia)
        assertEquals(0, tally.nonSuccess)
        assertEquals(1, tally.admitted)
        assertEquals(1, tally.downloadable)
        assertFalse(tally.hidesAnything)
    }

    @Test
    fun tallyAttributesEveryRejectionToAReason() = runTest {
        val catalog = MediaCatalog.empty()
        // One accepted direct file, then one of each rejection.
        catalog.observe(observation(url = "https://media.example/a.mp4"))
        catalog.observe(observation(url = "https://media.example/seg-1.ts", contentType = "video/mp2t"))
        catalog.observe(observation(url = "https://media.example/page.html", contentType = "text/html"))
        catalog.observe(observation(url = "https://media.example/b.mp4", statusCode = 403))

        val tally = catalog.tally.value
        assertEquals(4, tally.intercepted)
        assertEquals(1, tally.segments)
        assertEquals(1, tally.nonMedia)
        assertEquals(1, tally.nonSuccess)
        assertEquals(1, tally.admitted)
        // Every intercepted response is either admitted or attributed to exactly one reason.
        assertEquals(tally.intercepted, tally.admitted + tally.dropped)
    }

    @Test
    fun tallyFlagsSegmentByNameEvenWithAPlayableContentType() = runTest {
        val catalog = MediaCatalog.empty()
        // A chunk served as video/mp4 is still a chunk; it must not be counted as non-media.
        catalog.observe(observation(url = "https://media.example/chunk-12.mp4", contentType = "video/mp4"))

        val tally = catalog.tally.value
        assertEquals(1, tally.intercepted)
        assertEquals(1, tally.segments)
        assertEquals(0, tally.nonMedia)
        assertEquals(0, tally.admitted)
        assertEquals(emptyList<MediaCandidate>(), catalog.candidates.value)
    }

    @Test
    fun tallyCountsRepeatedUrlAsDuplicateWithoutDoubleCountingRejections() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(url = "https://media.example/a.mp4"))
        catalog.observe(observation(url = "https://media.example/a.mp4"))

        val tally = catalog.tally.value
        assertEquals(2, tally.intercepted)
        assertEquals(1, tally.duplicates)
        assertEquals(1, tally.admitted)
        // A duplicate merged into an existing candidate; it is not a *rejected* response.
        assertEquals(0, tally.rejected)
        assertEquals(tally.intercepted, tally.admitted + tally.dropped)
    }

    @Test
    fun tallyCountsLateResponseFromAnAbandonedDocument() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(url = "https://media.example/old.mp4", documentId = "doc-a"))
        catalog.reset("doc-b")
        catalog.observe(observation(url = "https://media.example/late.mp4", documentId = "doc-a"))

        val tally = catalog.tally.value
        assertEquals(1, tally.staleDocument)
        assertEquals(0, tally.admitted)
        assertEquals(emptyList<MediaCandidate>(), catalog.candidates.value)
    }

    @Test
    fun tallyResetsWithTheDocument() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observe(observation(url = "https://media.example/seg-1.ts", contentType = "video/mp2t"))
        assertEquals(1, catalog.tally.value.segments)

        catalog.reset("doc-b")

        assertEquals(MediaTally.EMPTY, catalog.tally.value)
    }

    @Test
    fun tallyDoesNotCountDeclaredMediaAsIntercepted() = runTest {
        val catalog = MediaCatalog.empty()
        catalog.observeDeclared(declared(contentType = "video/mp4"))

        val tally = catalog.tally.value
        assertEquals(1, tally.declared)
        // A declaration is not a wire response: the header's "intercepted" must not include it.
        assertEquals(0, tally.intercepted)
        assertEquals(0, tally.downloadable)
    }

    @Test
    fun tallyDominantReasonPicksTheLargestRejection() = runTest {
        val catalog = MediaCatalog.empty()
        repeat(3) { index ->
            catalog.observe(
                observation(url = "https://media.example/seg-$index.ts", contentType = "video/mp2t"),
            )
        }
        catalog.observe(observation(url = "https://media.example/page.html", contentType = "text/html"))

        assertEquals(RejectReason.SEGMENT, catalog.tally.value.dominantReason())
        assertTrue(catalog.tally.value.hidesAnything)
    }

    @Test
    fun tallyOfEmptyCatalogReportsNoGap() = runTest {
        val catalog = MediaCatalog.empty()

        val tally = catalog.tally.value
        assertEquals(MediaTally.EMPTY, tally)
        assertFalse(tally.hidesAnything)
        assertEquals(null, tally.dominantReason())
    }
}
