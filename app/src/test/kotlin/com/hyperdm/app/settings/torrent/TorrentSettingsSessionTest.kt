package com.hyperdm.app.settings.torrent

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.torrent.IpFilterAction
import com.hyperdm.downloads.torrent.IpFilterLineError
import com.hyperdm.downloads.torrent.IpFilterLineRejection
import com.hyperdm.downloads.torrent.IpFilterRule
import com.hyperdm.downloads.torrent.TorrentErrorCode
import com.hyperdm.downloads.torrent.TrackerAddResult
import com.hyperdm.downloads.torrent.TrackerAnnouncePolicy
import com.hyperdm.downloads.torrent.TrackerFetchResult
import com.hyperdm.downloads.torrent.TrackerLineError
import com.hyperdm.downloads.torrent.TrackerLineRejection
import com.hyperdm.downloads.torrent.TrackerListFetcher
import com.hyperdm.downloads.torrent.TrackerSource
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * Tests for [TorrentSettingsSession]: tracker list editing, announce/PeX policy mapping, IP
 * filter parsing and the independent move-on-complete policy. Expectations come from the
 * frozen W11-01/W11-03 contracts (TrackerManager, IpFilterParser, TorrentModels).
 */
class TorrentSettingsSessionTest {

    private val trackerA = "udp://tracker-a.example:80/announce"
    private val trackerB = "udp://tracker-b.example:80/announce"

    // ---- Tracker list editing -------------------------------------------------------------

    @Test
    fun `default session is empty with engine default policy`() {
        val session = TorrentSettingsSession()
        assertThat(session.trackers).isEmpty()
        assertThat(session.enabledTrackerCount).isEqualTo(0)
        assertThat(session.announcePolicy).isEqualTo(TrackerAnnouncePolicy.DEFAULT)
        assertThat(session.announcePolicy.contactsAllTrackers).isFalse()
        assertThat(session.announcePolicy.enableIncomingPex).isTrue()
        assertThat(session.announcePolicy.enableOutgoingPex).isTrue()
        assertThat(session.ipFilterEnabled).isFalse()
        assertThat(session.ipFilterRules).isEmpty()
        assertThat(session.moveOnCompleteEnabled).isFalse()
        assertThat(session.moveDestination).isEmpty()
        assertThat(session.moveDestinationError()).isNull()
        assertThat(session.snapshot()).isEqualTo(TorrentSettingsSnapshot.DEFAULT)
    }

    @Test
    fun `addTracker accepts valid URLs with tier enabled and source`() {
        val session = TorrentSettingsSession()
        val outcome = session.addTracker(trackerA, tier = 2, enabled = false, source = TrackerSource.USER)
        assertThat(outcome).isInstanceOf(TrackerAddFeedback.Added::class.java)
        val added = (outcome as TrackerAddFeedback.Added).tracker
        assertThat(added.url).isEqualTo(trackerA)
        assertThat(added.tier).isEqualTo(2)
        assertThat(added.enabled).isFalse()
        assertThat(added.source).isEqualTo(TrackerSource.USER)
        assertThat(session.trackers).containsExactly(added)
        assertThat(session.enabledTrackerCount).isEqualTo(0)
    }

    @Test
    fun `addTracker reports duplicate entries without changing the list`() {
        val session = TorrentSettingsSession()
        session.addTracker(trackerA, tier = 1)
        // Dedupe key lowercases scheme and host only; path stays case-sensitive.
        val outcome = session.addTracker("UDP://TRACKER-A.EXAMPLE:80/announce", tier = 4)
        assertThat(outcome).isInstanceOf(TrackerAddFeedback.AlreadyPresent::class.java)
        val existing = (outcome as TrackerAddFeedback.AlreadyPresent).existing
        assertThat(existing.tier).isEqualTo(1)
        assertThat(existing.url).isEqualTo(trackerA)
        assertThat(session.trackers).hasSize(1)
    }

    @Test
    fun `addTracker surfaces typed reasons for invalid input`() {
        val session = TorrentSettingsSession()
        assertThat(session.addTracker("ftp://tracker.example/announce"))
            .isEqualTo(TrackerAddFeedback.Invalid(TrackerLineError.UNSUPPORTED_SCHEME))
        assertThat(session.addTracker("http:///announce"))
            .isEqualTo(TrackerAddFeedback.Invalid(TrackerLineError.MISSING_HOST))
        assertThat(session.addTracker(""))
            .isEqualTo(TrackerAddFeedback.Invalid(TrackerLineError.EMPTY))
        assertThat(session.addTracker("http://user:pass@tracker.example/announce"))
            .isEqualTo(TrackerAddFeedback.Invalid(TrackerLineError.EMBEDDED_CREDENTIALS))
        assertThat(session.trackers).isEmpty()
    }

    @Test
    fun `addTracker rejects tiers outside 0 to MAX_TRACKER_TIER`() {
        val session = TorrentSettingsSession()
        assertThat(session.addTracker(trackerA, tier = -1))
            .isEqualTo(TrackerAddFeedback.Rejected(TorrentSettingsError.TRACKER_TIER_OUT_OF_RANGE))
        assertThat(session.addTracker(trackerA, tier = MAX_TRACKER_TIER + 1))
            .isEqualTo(TrackerAddFeedback.Rejected(TorrentSettingsError.TRACKER_TIER_OUT_OF_RANGE))
        assertThat(session.trackers).isEmpty()
        assertThat(session.addTracker(trackerA, tier = MAX_TRACKER_TIER))
            .isInstanceOf(TrackerAddFeedback.Added::class.java)
    }

    @Test
    fun `addTracker refuses entries beyond the list limit`() {
        val session = TorrentSettingsSession()
        for (index in 1..MAX_TRACKER_ENTRIES) {
            val result = session.addTracker("udp://tracker-$index.example:80/announce")
            assertThat(result).isInstanceOf(TrackerAddFeedback.Added::class.java)
        }
        assertThat(session.addTracker("udp://overflow.example:80/announce"))
            .isEqualTo(TrackerAddFeedback.Rejected(TorrentSettingsError.TRACKER_LIMIT_REACHED))
        assertThat(session.trackers).hasSize(MAX_TRACKER_ENTRIES)
    }

    @Test
    fun `enable remove and tier operations update the list`() {
        val session = TorrentSettingsSession()
        session.addTracker(trackerA, tier = 0)
        session.addTracker(trackerB, tier = 1)

        assertThat(session.setTrackerEnabled(trackerA, false)).isTrue()
        assertThat(session.trackers.first { it.url == trackerA }.enabled).isFalse()
        assertThat(session.setTrackerEnabled("udp://missing.example:80/announce", false)).isFalse()

        assertThat(session.moveTrackerToTier(trackerA, 5)).isTrue()
        val moved = session.trackers.first { it.url == trackerA }
        assertThat(moved.tier).isEqualTo(5)
        assertThat(session.trackers.map { it.url }).containsExactly(trackerB, trackerA).inOrder()

        assertThat(session.moveTrackerToTier(trackerA, -1)).isFalse()
        assertThat(session.moveTrackerToTier(trackerA, MAX_TRACKER_TIER + 1)).isFalse()
        assertThat(session.moveTrackerToTier("udp://missing.example:80/announce", 2)).isFalse()
        assertThat(session.trackers.first { it.url == trackerA }.tier).isEqualTo(5)

        assertThat(session.removeTracker(trackerB)).isTrue()
        assertThat(session.removeTracker(trackerB)).isFalse()
        assertThat(session.trackers.map { it.url }).containsExactly(trackerA)
    }

    @Test
    fun `replaceTrackers keeps the first duplicate and sorts by tier`() {
        val session = TorrentSettingsSession()
        val first = com.hyperdm.downloads.torrent.TrackerConfig.parse(trackerA, tier = 3)!!
        val duplicate = com.hyperdm.downloads.torrent.TrackerConfig.parse("UDP://TRACKER-A.EXAMPLE:80/announce", tier = 0)!!
        val second = com.hyperdm.downloads.torrent.TrackerConfig.parse(trackerB, tier = 1)!!
        session.replaceTrackers(listOf(first, duplicate, second))
        assertThat(session.trackers.map { it.url }).containsExactly(trackerB, trackerA).inOrder()
        assertThat(session.trackers.first { it.url == trackerA }.tier).isEqualTo(3)
    }

    @Test
    fun `clearTrackers keeps the announce policy`() {
        val session = TorrentSettingsSession()
        session.addTracker(trackerA)
        session.setContactAllTrackers(true)
        session.clearTrackers()
        assertThat(session.trackers).isEmpty()
        assertThat(session.announcePolicy.contactsAllTrackers).isTrue()
    }

    // ---- Tracker list import / default merge / fetch --------------------------------------

    @Test
    fun `importTrackerText merges new lines and reports typed rejections with line numbers`() {
        val session = TorrentSettingsSession()
        val text = buildString {
            appendLine("# comment line")
            appendLine()
            appendLine(trackerA)
            appendLine("ftp://bad.example/announce")
            appendLine("http://user:pass@tracker-c.example/announce")
            appendLine(trackerA)
            appendLine(trackerB)
        }
        val summary = session.importTrackerText(text, tier = 1)
        assertThat(summary.origin).isEqualTo(TrackerImportOrigin.PASTED)
        assertThat(summary.error).isNull()
        assertThat(summary.added).isEqualTo(2)
        assertThat(summary.duplicates).isEqualTo(1)
        assertThat(summary.skippedLines).isEqualTo(2)
        assertThat(summary.rejected).containsExactly(
            TrackerLineRejection(4, TrackerLineError.UNSUPPORTED_SCHEME),
            TrackerLineRejection(5, TrackerLineError.EMBEDDED_CREDENTIALS),
        ).inOrder()
        assertThat(session.trackers.map { it.url }).containsExactly(trackerA, trackerB).inOrder()
        assertThat(session.trackers.all { it.tier == 1 && it.source == TrackerSource.USER }).isTrue()
    }

    @Test
    fun `importTrackerText rejects an out of range tier`() {
        val session = TorrentSettingsSession()
        val summary = session.importTrackerText(trackerA, tier = MAX_TRACKER_TIER + 1)
        assertThat(summary.error).isEqualTo(TorrentSettingsError.TRACKER_TIER_OUT_OF_RANGE)
        assertThat(summary.added).isEqualTo(0)
        assertThat(session.trackers).isEmpty()
    }

    @Test
    fun `importTrackerText refuses oversized pastes by characters and by lines`() {
        val session = TorrentSettingsSession()
        val hugeChars = "x".repeat(MAX_PASTED_TRACKER_TEXT_CHARS + 1)
        assertThat(session.importTrackerText(hugeChars).error)
            .isEqualTo(TorrentSettingsError.TRACKER_TEXT_TOO_LARGE)

        val tooManyLines = List(MAX_PASTED_TRACKER_LINES + 1) { "#" }.joinToString("\n")
        assertThat(session.importTrackerText(tooManyLines).error)
            .isEqualTo(TorrentSettingsError.TRACKER_TEXT_TOO_LARGE)
        assertThat(session.trackers).isEmpty()
    }

    @Test
    fun `mergeDefaultTrackers adds missing entries with DEFAULT_LIST source`() {
        val session = TorrentSettingsSession()
        session.addTracker(trackerA, tier = 0)
        val summary = session.mergeDefaultTrackers(
            listOf(
                trackerA,
                "# comment",
                "UDP://TRACKER-A.EXAMPLE:80/announce",
                "ftp://bad.example/announce",
                trackerB,
            ),
            tier = 2,
        )
        assertThat(summary.origin).isEqualTo(TrackerImportOrigin.DEFAULT_LIST)
        assertThat(summary.error).isNull()
        assertThat(summary.added).isEqualTo(1)
        assertThat(summary.duplicates).isEqualTo(2)
        assertThat(summary.skippedLines).isEqualTo(1)
        assertThat(summary.rejected).containsExactly(TrackerLineRejection(4, TrackerLineError.UNSUPPORTED_SCHEME))
        val defaultAdded = session.trackers.first { it.url == trackerB }
        assertThat(defaultAdded.source).isEqualTo(TrackerSource.DEFAULT_LIST)
        assertThat(defaultAdded.tier).isEqualTo(2)
        // Existing user entry is not overwritten.
        val existing = session.trackers.first { it.url == trackerA }
        assertThat(existing.source).isEqualTo(TrackerSource.USER)
        assertThat(existing.tier).isEqualTo(0)
    }

    @Test
    fun `mergeDefaultTrackers refuses an out of range tier`() {
        val session = TorrentSettingsSession()
        val summary = session.mergeDefaultTrackers(listOf(trackerA), tier = -1)
        assertThat(summary.error).isEqualTo(TorrentSettingsError.TRACKER_TIER_OUT_OF_RANGE)
        assertThat(session.trackers).isEmpty()
    }

    @Test
    fun `fetchTrackers merges the fetched list through the fetcher port`() = runTest {
        val session = TorrentSettingsSession()
        val body = "$trackerA\nftp://bad.example/announce\n$trackerA\n"
        val fetcher = TrackerListFetcher { url ->
            assertThat(url).isEqualTo("https://list.example/trackers.txt")
            body
        }
        val result = session.fetchTrackers("https://list.example/trackers.txt", fetcher)
        assertThat(result).isInstanceOf(TrackerFetchResult.Success::class.java)
        val success = result as TrackerFetchResult.Success
        assertThat(success.added.map { it.url }).containsExactly(trackerA)
        assertThat(success.added.single().source).isEqualTo(TrackerSource.FETCHED)
        assertThat(success.skippedDuplicates).isEqualTo(1)
        assertThat(success.rejectedLines).containsExactly(TrackerLineRejection(2, TrackerLineError.UNSUPPORTED_SCHEME))
        assertThat(session.trackers.map { it.url }).containsExactly(trackerA)
    }

    @Test
    fun `fetchTrackers maps fetcher failures to a typed error without the url`() = runTest {
        val session = TorrentSettingsSession()
        val listUrl = "https://list.example/private-token/trackers.txt"
        val fetcher = TrackerListFetcher { throw IllegalStateException("boom") }
        val result = session.fetchTrackers(listUrl, fetcher)
        assertThat(result).isInstanceOf(TrackerFetchResult.Failure::class.java)
        val error = (result as TrackerFetchResult.Failure).error
        assertThat(error.code).isEqualTo(TorrentErrorCode.NETWORK_UNAVAILABLE)
        assertThat(error.retryable).isTrue()
        assertThat(error.message).doesNotContain("private-token")
        assertThat(session.trackers).isEmpty()
    }

    @Test
    fun `fetchTrackers refuses unsupported list urls and embedded credentials`() = runTest {
        val session = TorrentSettingsSession()
        val calls = ArrayList<String>()
        val fetcher = TrackerListFetcher { calls += it; trackerA }

        val ftp = session.fetchTrackers("ftp://list.example/trackers.txt", fetcher)
        assertThat((ftp as TrackerFetchResult.Failure).error.code)
            .isEqualTo(TorrentErrorCode.INVALID_TRACKER_URL)

        val credentials = session.fetchTrackers("https://user:pass@list.example/trackers.txt", fetcher)
        assertThat((credentials as TrackerFetchResult.Failure).error.code)
            .isEqualTo(TorrentErrorCode.INVALID_TRACKER_URL)

        assertThat(calls).isEmpty()
        assertThat(session.trackers).isEmpty()
    }

    // ---- Announce and PeX policy ----------------------------------------------------------

    @Test
    fun `contact all trackers flips both announce flags`() {
        val session = TorrentSettingsSession()
        session.setContactAllTrackers(true)
        val on = session.announcePolicy
        assertThat(on.announceToAllTrackers).isTrue()
        assertThat(on.announceToAllTiers).isTrue()
        assertThat(on.contactsAllTrackers).isTrue()
        val settings = on.engineSettings()
        assertThat(settings).containsEntry("announce_to_all_trackers", true)
        assertThat(settings).containsEntry("announce_to_all_tiers", true)
        assertThat(settings).containsEntry("enable_incoming_pex", true)
        assertThat(settings).containsEntry("enable_outgoing_pex", true)
        assertThat(session.announcePolicy).isEqualTo(TrackerAnnouncePolicy.CONTACT_ALL_TRACKERS)
        session.setContactAllTrackers(false)
        assertThat(session.announcePolicy).isEqualTo(TrackerAnnouncePolicy.DEFAULT)
    }

    @Test
    fun `PeX directions toggle independently and together`() {
        val session = TorrentSettingsSession()
        session.setPexIncoming(false)
        assertThat(session.announcePolicy.enableIncomingPex).isFalse()
        assertThat(session.announcePolicy.enableOutgoingPex).isTrue()
        assertThat(session.announcePolicy.isPexEnabled).isTrue()

        session.setPexOutgoing(false)
        assertThat(session.announcePolicy.isPexEnabled).isFalse()
        assertThat(session.announcePolicy).isEqualTo(TrackerAnnouncePolicy.PEX_DISABLED)

        session.setPex(true)
        assertThat(session.announcePolicy).isEqualTo(TrackerAnnouncePolicy.DEFAULT)

        session.setPex(false)
        assertThat(session.announcePolicy.enableIncomingPex).isFalse()
        assertThat(session.announcePolicy.enableOutgoingPex).isFalse()
    }

    // ---- IP filter ------------------------------------------------------------------------

    @Test
    fun `importIpFilterText parses and stores rules`() {
        val session = TorrentSettingsSession()
        val summary = session.importIpFilterText("1.2.3.4\n10.0.0.0/24\n")
        assertThat(summary.error).isNull()
        assertThat(summary.importedRuleCount).isEqualTo(2)
        assertThat(summary.totalRuleCount).isEqualTo(2)
        assertThat(summary.mergedRuleCount).isEqualTo(0)
        assertThat(summary.skippedLines).isEqualTo(0)
        assertThat(summary.rejected).isEmpty()
        assertThat(session.ipFilterRules).containsExactly(
            IpFilterRule("1.2.3.4", "1.2.3.4", IpFilterAction.BLOCK),
            IpFilterRule("10.0.0.0", "10.0.0.255", IpFilterAction.BLOCK),
        ).inOrder()
        assertThat(session.snapshot().ipFilterRules).isEqualTo(session.ipFilterRules)
    }

    @Test
    fun `importIpFilterText merges overlapping ranges`() {
        val session = TorrentSettingsSession()
        val summary = session.importIpFilterText("10.0.0.1-10.0.0.5\n10.0.0.4-10.0.0.9\n")
        assertThat(summary.error).isNull()
        assertThat(summary.importedRuleCount).isEqualTo(1)
        assertThat(summary.mergedRuleCount).isEqualTo(1)
        assertThat(session.ipFilterRules).containsExactly(
            IpFilterRule("10.0.0.1", "10.0.0.9", IpFilterAction.BLOCK),
        )
    }

    @Test
    fun `importIpFilterText reports malformed lines with line numbers and typed reasons`() {
        val session = TorrentSettingsSession()
        val text = "1.1.1.1\nnot-an-ip\n2001:db8::1\n10.0.0.9-10.0.0.1\n10.0.0.0/33\n# comment\n"
        val summary = session.importIpFilterText(text)
        assertThat(summary.error).isNull()
        assertThat(summary.importedRuleCount).isEqualTo(1)
        assertThat(summary.totalRuleCount).isEqualTo(1)
        assertThat(summary.skippedLines).isEqualTo(1)
        assertThat(summary.rejected).containsExactly(
            IpFilterLineRejection(2, IpFilterLineError.INVALID_ADDRESS),
            IpFilterLineRejection(3, IpFilterLineError.IPV6_UNSUPPORTED),
            IpFilterLineRejection(4, IpFilterLineError.REVERSED_RANGE),
            IpFilterLineRejection(5, IpFilterLineError.INVALID_CIDR_PREFIX),
        ).inOrder()
        assertThat(session.ipFilterRules).containsExactly(IpFilterRule("1.1.1.1"))
    }

    @Test
    fun `importIpFilterText rejects blank and oversized pastes keeping stored rules`() {
        val session = TorrentSettingsSession()
        session.importIpFilterText("1.2.3.4")

        val blank = session.importIpFilterText("   \n  ")
        assertThat(blank.error).isEqualTo(TorrentSettingsError.IP_FILTER_TEXT_BLANK)
        assertThat(blank.totalRuleCount).isEqualTo(1)
        assertThat(session.ipFilterRules).hasSize(1)

        val huge = session.importIpFilterText("x".repeat(MAX_IP_FILTER_TEXT_CHARS + 1))
        assertThat(huge.error).isEqualTo(TorrentSettingsError.IP_FILTER_TEXT_TOO_LARGE)
        assertThat(session.ipFilterRules).hasSize(1)
    }

    @Test
    fun `importIpFilterText with no valid rules reports a typed error keeping stored rules`() {
        val session = TorrentSettingsSession()
        session.importIpFilterText("1.2.3.4")
        val summary = session.importIpFilterText("# only comments\n# still comments\n")
        assertThat(summary.error).isEqualTo(TorrentSettingsError.IP_FILTER_NO_VALID_RULES)
        assertThat(summary.importedRuleCount).isEqualTo(0)
        assertThat(summary.skippedLines).isEqualTo(2)
        assertThat(summary.totalRuleCount).isEqualTo(1)
        assertThat(session.ipFilterRules).containsExactly(IpFilterRule("1.2.3.4"))
    }

    @Test
    fun `ip filter enable toggle and clear`() {
        val session = TorrentSettingsSession()
        session.importIpFilterText("1.2.3.4")
        assertThat(session.clearIpFilter()).isTrue()
        assertThat(session.ipFilterRules).isEmpty()
        assertThat(session.clearIpFilter()).isFalse()
        session.setIpFilterEnabled(true)
        assertThat(session.ipFilterEnabled).isTrue()
        assertThat(session.snapshot().ipFilterEnabled).isTrue()
    }

    // ---- Independent move-on-complete path ------------------------------------------------

    @Test
    fun `move on complete needs a valid destination before it is active`() {
        val session = TorrentSettingsSession()
        session.setMoveOnCompleteEnabled(true)
        assertThat(session.moveDestinationError()).isEqualTo(TorrentSettingsError.MOVE_DESTINATION_BLANK)
        assertThat(session.movePolicy().enabled).isFalse()
        assertThat(session.snapshot().moveOnCompleteEnabled).isFalse()

        session.setMoveDestination("/storage/emulated/0/Movies")
        assertThat(session.moveDestinationError()).isNull()
        assertThat(session.movePolicy()).isEqualTo(
            TorrentMovePolicy(enabled = true, destination = "/storage/emulated/0/Movies"),
        )
        val snapshot = session.snapshot()
        assertThat(snapshot.moveOnCompleteEnabled).isTrue()
        assertThat(snapshot.moveDestination).isEqualTo("/storage/emulated/0/Movies")
    }

    @Test
    fun `invalid move destination is surfaced and never active or saved as enabled`() {
        val session = TorrentSettingsSession()
        session.setMoveOnCompleteEnabled(true)
        session.setMoveDestination("/storage/../etc")
        assertThat(session.moveDestinationError()).isEqualTo(TorrentSettingsError.MOVE_DESTINATION_TRAVERSAL)
        assertThat(session.movePolicy().enabled).isFalse()
        val snapshot = session.snapshot()
        assertThat(snapshot.moveOnCompleteEnabled).isFalse()
        assertThat(snapshot.moveDestination).isEqualTo("/storage/../etc")

        session.setMoveDestination("relative/folder")
        assertThat(session.moveDestinationError()).isEqualTo(TorrentSettingsError.MOVE_DESTINATION_NOT_ABSOLUTE)
        session.setMoveDestination("https://example.com/movies")
        assertThat(session.moveDestinationError())
            .isEqualTo(TorrentSettingsError.MOVE_DESTINATION_UNSUPPORTED_SCHEME)
        session.setMoveDestination("file:///storage/emulated/0/Movies")
        assertThat(session.moveDestinationError()).isNull()
        assertThat(session.movePolicy().enabled).isTrue()
    }

    @Test
    fun `traversal is reported even when move is off while a blank destination is fine`() {
        val session = TorrentSettingsSession()
        assertThat(session.moveDestinationError()).isNull()
        session.setMoveDestination("")
        assertThat(session.moveDestinationError()).isNull()
        session.setMoveDestination("/storage/..")
        assertThat(session.moveDestinationError()).isEqualTo(TorrentSettingsError.MOVE_DESTINATION_TRAVERSAL)
        assertThat(session.movePolicy().enabled).isFalse()
    }

    @Test
    fun `move on complete is independent of trackers and ip filter`() {
        val session = TorrentSettingsSession()
        session.setMoveOnCompleteEnabled(true)
        session.setMoveDestination("content://com.example.documents/tree/primary%3AMovies")
        assertThat(session.trackers).isEmpty()
        assertThat(session.ipFilterEnabled).isFalse()
        assertThat(session.announcePolicy).isEqualTo(TrackerAnnouncePolicy.DEFAULT)
        assertThat(session.movePolicy().isActive).isTrue()
    }

    // ---- Snapshot round trip --------------------------------------------------------------

    @Test
    fun `snapshot round trips every setting`() {
        val original = TorrentSettingsSession()
        original.addTracker(trackerA, tier = 1, enabled = false)
        original.addTracker(trackerB, tier = 0)
        original.setContactAllTrackers(true)
        original.setPexOutgoing(false)
        original.importIpFilterText("10.0.0.0/24\n192.168.1.1\n")
        original.setIpFilterEnabled(true)
        original.setMoveOnCompleteEnabled(true)
        original.setMoveDestination("/storage/emulated/0/Movies")

        val snapshot = original.snapshot()
        val restored = TorrentSettingsSession(snapshot)

        assertThat(restored.trackers).isEqualTo(original.trackers)
        assertThat(restored.announcePolicy).isEqualTo(original.announcePolicy)
        assertThat(restored.ipFilterEnabled).isTrue()
        assertThat(restored.ipFilterRules).isEqualTo(original.ipFilterRules)
        assertThat(restored.moveOnCompleteEnabled).isTrue()
        assertThat(restored.moveDestination).isEqualTo("/storage/emulated/0/Movies")
        assertThat(restored.movePolicy()).isEqualTo(original.movePolicy())
        assertThat(restored.snapshot()).isEqualTo(snapshot)
    }

    @Test
    fun `tracker add result from the frozen manager is passed through unchanged`() {
        val session = TorrentSettingsSession()
        val feedback = session.addTracker(trackerA)
        val added = feedback as TrackerAddFeedback.Added
        assertThat(added.tracker.url).isEqualTo(trackerA)
        assertThat(added.tracker.source).isEqualTo(TrackerSource.USER)
        assertThat(added.tracker.enabled).isTrue()
        val duplicate = session.addTracker(trackerA) as TrackerAddFeedback.AlreadyPresent
        assertThat(duplicate.existing).isEqualTo(added.tracker)
        // The manager's own result type remains the source of truth for the add outcome.
        val manager = com.hyperdm.downloads.torrent.TrackerManager()
        assertThat(manager.add(trackerA)).isInstanceOf(TrackerAddResult.Added::class.java)
    }
}
