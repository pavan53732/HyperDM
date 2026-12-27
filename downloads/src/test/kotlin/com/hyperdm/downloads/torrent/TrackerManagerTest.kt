package com.hyperdm.downloads.torrent

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TrackerManagerTest {

    private val udpA = "udp://tracker-a.example:1337/announce"
    private val httpsB = "https://tracker-b.example/announce"
    private val httpC = "http://tracker-c.example/announce"

    @Test
    fun announcePolicyDefaultsMirrorEngineDefaultsAndToggles() {
        val defaults = TrackerAnnouncePolicy()
        assertFalse(defaults.announceToAllTrackers)
        assertFalse(defaults.announceToAllTiers)
        assertTrue(defaults.enableIncomingPex)
        assertTrue(defaults.enableOutgoingPex)
        assertFalse(defaults.contactsAllTrackers)
        assertTrue(defaults.isPexEnabled)
        assertEquals(defaults, TrackerAnnouncePolicy.DEFAULT)

        val contactAll = defaults.withContactAllTrackers(true)
        assertTrue(contactAll.announceToAllTrackers)
        assertTrue(contactAll.announceToAllTiers)
        assertTrue(contactAll.contactsAllTrackers)
        assertEquals(contactAll, TrackerAnnouncePolicy.CONTACT_ALL_TRACKERS)
        assertFalse(contactAll.withContactAllTrackers(false).contactsAllTrackers)

        val noPex = defaults.withPex(false)
        assertFalse(noPex.enableIncomingPex)
        assertFalse(noPex.enableOutgoingPex)
        assertFalse(noPex.isPexEnabled)
        assertEquals(noPex, TrackerAnnouncePolicy.PEX_DISABLED)

        val outboundOnly = defaults.copy(enableIncomingPex = false)
        assertTrue(outboundOnly.isPexEnabled)
        assertFalse(outboundOnly.enableIncomingPex)
    }

    @Test
    fun announcePolicyMapsToVerifiedEngineSettingNames() {
        val settings = TrackerAnnouncePolicy().withContactAllTrackers(true).withPex(false).engineSettings()
        assertEquals(
            listOf(
                "announce_to_all_trackers",
                "announce_to_all_tiers",
                "enable_incoming_pex",
                "enable_outgoing_pex",
            ),
            settings.keys.toList(),
        )
        assertTrue(settings.getValue("announce_to_all_trackers"))
        assertTrue(settings.getValue("announce_to_all_tiers"))
        assertFalse(settings.getValue("enable_incoming_pex"))
        assertFalse(settings.getValue("enable_outgoing_pex"))
    }

    @Test
    fun managerUpdatesAnnouncePolicy() {
        val manager = TrackerManager()
        assertEquals(TrackerAnnouncePolicy.DEFAULT, manager.announcePolicy)
        manager.setContactAllTrackers(true)
        assertTrue(manager.announcePolicy.contactsAllTrackers)
        manager.setPex(false)
        assertEquals(TrackerAnnouncePolicy.CONTACT_ALL_TRACKERS.withPex(false), manager.announcePolicy)
        manager.updateAnnouncePolicy(TrackerAnnouncePolicy.DEFAULT)
        assertEquals(TrackerAnnouncePolicy.DEFAULT, manager.announcePolicy)
    }

    @Test
    fun initialListIsDeduplicatedAndSortedByTierStably() {
        val manager = TrackerManager(
            listOf(
                TrackerConfig(httpC, tier = 2),
                TrackerConfig(udpA, tier = 0),
                TrackerConfig("UDP://Tracker-A.Example:1337/announce", tier = 1),
                TrackerConfig("https://tracker-b.example/announce", tier = 0),
                TrackerConfig(httpsB, tier = 2),
            ),
        )
        assertEquals(listOf(udpA, httpsB, httpC), manager.trackers.map { it.url })
        assertEquals(listOf(0, 2), manager.tiers)
        assertEquals(listOf(udpA, httpsB), manager.trackersByTier.getValue(0).map { it.url })
        assertEquals(listOf(httpC), manager.trackersByTier.getValue(2).map { it.url })
        assertEquals(listOf(0, 2), manager.trackersByTier.keys.toList())
    }

    @Test
    fun addValidatesTrimsAndDetectsDuplicates() {
        val manager = TrackerManager()
        val added = manager.add("  $udpA  ", tier = 1)
        assertTrue(added is TrackerAddResult.Added)
        val tracker = (added as TrackerAddResult.Added).tracker
        assertEquals(udpA, tracker.url)
        assertEquals(1, tracker.tier)
        assertTrue(tracker.enabled)
        assertEquals(TrackerSource.USER, tracker.source)

        val duplicate = manager.add("UDP://TRACKER-A.EXAMPLE:1337/announce")
        assertTrue(duplicate is TrackerAddResult.AlreadyPresent)
        assertEquals(udpA, (duplicate as TrackerAddResult.AlreadyPresent).existing.url)
        assertEquals(1, manager.trackers.size)

        assertEquals(TrackerAddResult.Invalid(TrackerLineError.EMPTY), manager.add("   "))
        assertEquals(TrackerAddResult.Invalid(TrackerLineError.UNSUPPORTED_SCHEME), manager.add("ftp://tracker.example/announce"))
        assertEquals(TrackerAddResult.Invalid(TrackerLineError.MISSING_HOST), manager.add("udp:///announce"))
        assertEquals(TrackerAddResult.Invalid(TrackerLineError.MALFORMED_URL), manager.add("not a tracker"))
        assertEquals(
            TrackerAddResult.Invalid(TrackerLineError.TOO_LONG),
            manager.add("udp://tracker.example/" + "a".repeat(MAX_TRACKER_URL_LENGTH)),
        )
        assertEquals(1, manager.trackers.size)

        val disabled = manager.add(httpsB, tier = 0, enabled = false, source = TrackerSource.FETCHED)
        assertEquals(httpsB, (disabled as TrackerAddResult.Added).tracker.url)
        assertFalse(disabled.tracker.enabled)
        assertEquals(TrackerSource.FETCHED, disabled.tracker.source)

        assertThrows(IllegalArgumentException::class.java) { manager.add(httpC, tier = -1) }
    }

    @Test
    fun tierOrderingEnabledStateMoveAndRemove() {
        val manager = TrackerManager()
        manager.add(udpA, tier = 0)
        manager.add(httpsB, tier = 0)
        manager.add(httpC, tier = 1)
        val tierZeroLater = "udp://tracker-d.example:80/announce"
        manager.add(tierZeroLater, tier = 0)
        assertEquals(listOf(udpA, httpsB, tierZeroLater, httpC), manager.trackers.map { it.url })

        // Moving appends to the end of the target tier.
        assertTrue(manager.moveToTier(udpA, 1))
        assertEquals(listOf(httpsB, tierZeroLater, httpC, udpA), manager.trackers.map { it.url })
        assertEquals(listOf(0, 1), manager.tiers)
        assertFalse(manager.moveToTier("udp://missing.example/announce", 0))
        assertThrows(IllegalArgumentException::class.java) { manager.moveToTier(udpA, -1) }

        assertTrue(manager.setEnabled(httpsB, false))
        assertTrue(manager.setEnabled(httpsB, false))
        assertEquals(listOf(tierZeroLater, httpC, udpA), manager.enabledTrackers.map { it.url })
        assertEquals(listOf(tierZeroLater, httpC, udpA), manager.enabledAnnounceUrls)
        assertFalse(manager.setEnabled("udp://missing.example/announce", true))
        assertTrue(manager.setEnabled(httpsB, true))
        assertTrue(manager.trackers.first { it.url == httpsB }.enabled)

        assertTrue(manager.remove(httpsB))
        assertFalse(manager.remove(httpsB))
        assertEquals(listOf(tierZeroLater, httpC, udpA), manager.trackers.map { it.url })

        manager.replaceAll(listOf(TrackerConfig(httpC, tier = 3)))
        assertEquals(listOf(httpC), manager.trackers.map { it.url })
        assertEquals(3, manager.trackers.single().tier)

        manager.clear()
        assertTrue(manager.trackers.isEmpty())
        assertTrue(manager.enabledAnnounceUrls.isEmpty())
    }

    @Test
    fun mergeDefaultsAddsOnlyMissingEntriesAndReportsRejections() {
        val manager = TrackerManager()
        manager.add(udpA, tier = 0, source = TrackerSource.TORRENT)
        val result = manager.mergeDefaults(
            listOf(
                "# default list",
                udpA,
                httpsB,
                "ftp://bad.example/announce",
                "https://tracker-b.example/announce",
                "",
                httpC,
            ),
            tier = 2,
            enabled = false,
        )
        assertEquals(listOf(httpsB, httpC), result.added.map { it.url })
        assertTrue(result.added.all { it.source == TrackerSource.DEFAULT_LIST })
        assertTrue(result.added.all { it.tier == 2 })
        assertTrue(result.added.all { !it.enabled })
        assertEquals(2, result.skippedDuplicates)
        assertEquals(listOf(TrackerLineRejection(4, TrackerLineError.UNSUPPORTED_SCHEME)), result.rejected)

        val existing = manager.trackers.first { it.url == udpA }
        assertEquals(TrackerSource.TORRENT, existing.source)
        assertEquals(0, existing.tier)
        assertTrue(existing.enabled)
        assertEquals(listOf(udpA, httpsB, httpC), manager.trackers.map { it.url })
        assertEquals(listOf(0, 2), manager.tiers)

        val repeated = manager.mergeDefaults(listOf(httpsB))
        assertTrue(repeated.added.isEmpty())
        assertEquals(1, repeated.skippedDuplicates)
        assertTrue(repeated.rejected.isEmpty())
    }

    @Test
    fun listParserHandlesCommentsBlanksDuplicatesAndRejections() {
        val body = "\uFEFF# fetched list\r\n" +
            "\r\n" +
            "  $udpA  \r\n" +
            "$httpsB\r\n" +
            "ftp://bad.example/announce\r\n" +
            "http:///announce\r\n" +
            "not a url\r\n" +
            "UDP://TRACKER-A.EXAMPLE:1337/announce\r\n" +
            "// another comment\r\n"
        val result = TrackerListParser.parse(body, tier = 1, enabled = false, source = TrackerSource.FETCHED)
        assertEquals(listOf(udpA, httpsB), result.accepted.map { it.url })
        assertTrue(result.accepted.all { it.tier == 1 && !it.enabled && it.source == TrackerSource.FETCHED })
        assertEquals(listOf(udpA, httpsB), result.accepted.map { it.url })
        assertEquals(3, result.skippedLines)
        assertEquals(1, result.duplicateLines)
        assertEquals(
            listOf(
                TrackerLineRejection(5, TrackerLineError.UNSUPPORTED_SCHEME),
                TrackerLineRejection(6, TrackerLineError.MISSING_HOST),
                TrackerLineRejection(7, TrackerLineError.MALFORMED_URL),
            ),
            result.rejected,
        )
    }

    @Test
    fun listParserHandlesEmptyInputLimitsAndLongLines() {
        val empty = TrackerListParser.parse("")
        assertTrue(empty.accepted.isEmpty())
        assertTrue(empty.rejected.isEmpty())
        assertEquals(0, empty.skippedLines)
        assertEquals(0, empty.duplicateLines)

        val commentsOnly = TrackerListParser.parse("   \n# one\n// two")
        assertTrue(commentsOnly.accepted.isEmpty())
        assertEquals(3, commentsOnly.skippedLines)

        val cascade = TrackerListParser.parse("$udpA\n$httpsB\n$httpC\n", maxEntries = 1)
        assertEquals(listOf(udpA), cascade.accepted.map { it.url })
        assertEquals(
            listOf(
                TrackerLineRejection(2, TrackerLineError.ENTRY_LIMIT_REACHED),
                TrackerLineRejection(3, TrackerLineError.ENTRY_LIMIT_REACHED),
            ),
            cascade.rejected,
        )

        val longLine = "udp://tracker.example/" + "p".repeat(MAX_TRACKER_URL_LENGTH)
        val rejectedLong = TrackerListParser.parse(longLine)
        assertTrue(rejectedLong.accepted.isEmpty())
        assertEquals(listOf(TrackerLineRejection(1, TrackerLineError.TOO_LONG)), rejectedLong.rejected)

        val pathCase = TrackerListParser.parse("udp://tracker.example/PassKeyOne\nudp://tracker.example/passkeyone\n")
        assertEquals(2, pathCase.accepted.size)
        assertEquals(0, pathCase.duplicateLines)
    }

    @Test
    fun fetchMergesNewTrackersAndSkipsExistingOnes() = runTest {
        val manager = TrackerManager()
        manager.add(httpsB, tier = 0, source = TrackerSource.TORRENT)
        var requested: String? = null
        val body = """
            # remote list
            $udpA
            $httpsB
            ftp://bad.example/announce
            $udpA
            $httpC
        """.trimIndent() + "\n"
        val result = manager.fetchAndMerge(
            listUrl = "  https://lists.example/trackers.txt  ",
            fetcher = TrackerListFetcher { url ->
                requested = url
                body
            },
            tier = 1,
        )
        assertEquals("https://lists.example/trackers.txt", requested)
        assertTrue(result is TrackerFetchResult.Success)
        result as TrackerFetchResult.Success
        assertEquals(listOf(udpA, httpC), result.added.map { it.url })
        assertTrue(result.added.all { it.source == TrackerSource.FETCHED && it.tier == 1 && it.enabled })
        assertEquals(2, result.skippedDuplicates)
        assertEquals(listOf(TrackerLineRejection(4, TrackerLineError.UNSUPPORTED_SCHEME)), result.rejectedLines)
        assertEquals(listOf(httpsB, udpA, httpC), result.trackers.map { it.url })
        assertEquals(result.trackers, manager.trackers)
    }

    @Test
    fun fetchRefusesUnsupportedListUrlsWithoutCallingFetcher() = runTest {
        val manager = TrackerManager()
        var calls = 0
        val fetcher = TrackerListFetcher {
            calls++
            udpA
        }
        val invalidUrls = listOf(
            "",
            "udp://tracker.example/announce",
            "ftp://lists.example/trackers.txt",
            "https:///trackers.txt",
            "https://user:supersecret@lists.example/trackers.txt?token=passkey123",
            "not a url",
        )
        for (url in invalidUrls) {
            val outcome = manager.fetchAndMerge(url, fetcher)
            assertTrue("expected failure for [$url]", outcome is TrackerFetchResult.Failure)
            val failure = outcome as TrackerFetchResult.Failure
            assertEquals(TorrentErrorCode.INVALID_TRACKER_URL, failure.error.code)
            assertFalse(failure.error.message.contains("supersecret"))
            assertFalse(failure.error.message.contains("passkey123"))
            assertFalse(failure.error.message.contains("lists.example"))
        }
        assertEquals(0, calls)
        assertTrue(manager.trackers.isEmpty())
    }

    @Test
    fun fetchFailureReturnsSafeTypedErrorWithoutUrl() = runTest {
        val manager = TrackerManager()
        val secretUrl = "https://lists.example/private/token-abc123.txt"
        val fetcher = TrackerListFetcher { throw IOException("connect failed for $secretUrl") }
        val outcome = manager.fetchAndMerge(secretUrl, fetcher)
        assertTrue(outcome is TrackerFetchResult.Failure)
        val error = (outcome as TrackerFetchResult.Failure).error
        assertEquals(TorrentErrorCode.NETWORK_UNAVAILABLE, error.code)
        assertTrue(error.retryable)
        assertFalse(error.message.contains("lists.example"))
        assertFalse(error.message.contains("token-abc123"))
        assertTrue(manager.trackers.isEmpty())
    }

    @Test
    fun fetchRejectsOversizedBody() = runTest {
        val manager = TrackerManager()
        val fetcher = TrackerListFetcher { " ".repeat(TrackerManager.MAX_LIST_BODY_CHARS + 1) }
        val outcome = manager.fetchAndMerge("https://lists.example/trackers.txt", fetcher)
        assertTrue(outcome is TrackerFetchResult.Failure)
        assertEquals(TorrentErrorCode.ENGINE_ERROR, (outcome as TrackerFetchResult.Failure).error.code)
        assertTrue(manager.trackers.isEmpty())
    }

    @Test
    fun fetchCancellationPropagatesAndLeavesStateUnchanged() = runTest {
        val manager = TrackerManager()
        val gate = CompletableDeferred<String>()
        val fetcher = TrackerListFetcher { gate.await() }
        var result: TrackerFetchResult? = null
        val job = launch {
            result = manager.fetchAndMerge("https://lists.example/trackers.txt", fetcher)
        }
        runCurrent()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertNull(result)
        assertTrue(manager.trackers.isEmpty())
    }

    @Test
    fun fetchRethrowsCancellationFromFetcher() = runTest {
        val manager = TrackerManager()
        val fetcher = TrackerListFetcher { throw CancellationException("cancelled") }
        var caught = false
        try {
            manager.fetchAndMerge("https://lists.example/trackers.txt", fetcher)
        } catch (_: CancellationException) {
            caught = true
        }
        assertTrue(caught)
        assertTrue(manager.trackers.isEmpty())
    }
}
