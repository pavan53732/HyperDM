package com.hyperdm.app.settings.torrent

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.torrent.TrackerLineError
import org.junit.Test

/**
 * Pure-JVM validation tests for the torrent settings model. Expectations come from the frozen
 * W11-01 TrackerUrlPolicy / W11-03 tracker URL checks plus the settings-only rules layered here
 * (embedded-credential refusal, tier bounds, independent move destination).
 */
class TorrentSettingsValidatorTest {

    // ---- Tracker URL candidate checks -----------------------------------------------------

    @Test
    fun `accepts supported tracker schemes`() {
        assertThat(TorrentSettingsValidator.trackerCandidateIssue("udp://tracker.example:80/announce")).isNull()
        assertThat(TorrentSettingsValidator.trackerCandidateIssue("http://tracker.example/announce")).isNull()
        assertThat(TorrentSettingsValidator.trackerCandidateIssue("https://tracker.example/announce?k=v")).isNull()
        assertThat(TorrentSettingsValidator.trackerCandidateIssue("  udp://tracker.example:6969/announce  ")).isNull()
    }

    @Test
    fun `blank tracker url is EMPTY`() {
        assertThat(TorrentSettingsValidator.trackerCandidateIssue("")).isEqualTo(TrackerLineError.EMPTY)
        assertThat(TorrentSettingsValidator.trackerCandidateIssue("   ")).isEqualTo(TrackerLineError.EMPTY)
    }

    @Test
    fun `oversized tracker url is TOO_LONG`() {
        val long = "https://tracker.example/" + "a".repeat(MAX_TRACKER_URL_LENGTH_FOR_TEST)
        assertThat(TorrentSettingsValidator.trackerCandidateIssue(long)).isEqualTo(TrackerLineError.TOO_LONG)
    }

    @Test
    fun `whitespace and malformed urls are MALFORMED_URL`() {
        assertThat(TorrentSettingsValidator.trackerCandidateIssue("http://tracker.example/ann ounce"))
            .isEqualTo(TrackerLineError.MALFORMED_URL)
        assertThat(TorrentSettingsValidator.trackerCandidateIssue("not-a-url"))
            .isEqualTo(TrackerLineError.MALFORMED_URL)
        assertThat(TorrentSettingsValidator.trackerCandidateIssue("http://[bad"))
            .isEqualTo(TrackerLineError.MALFORMED_URL)
    }

    @Test
    fun `non http(s) or udp schemes are UNSUPPORTED_SCHEME`() {
        assertThat(TorrentSettingsValidator.trackerCandidateIssue("ftp://tracker.example/announce"))
            .isEqualTo(TrackerLineError.UNSUPPORTED_SCHEME)
        assertThat(TorrentSettingsValidator.trackerCandidateIssue("ws://tracker.example/announce"))
            .isEqualTo(TrackerLineError.UNSUPPORTED_SCHEME)
    }

    @Test
    fun `url without host is MISSING_HOST`() {
        assertThat(TorrentSettingsValidator.trackerCandidateIssue("http:///announce"))
            .isEqualTo(TrackerLineError.MISSING_HOST)
    }

    @Test
    fun `embedded credentials are refused`() {
        assertThat(TorrentSettingsValidator.trackerCandidateIssue("http://user:pass@tracker.example/announce"))
            .isEqualTo(TrackerLineError.EMBEDDED_CREDENTIALS)
        assertThat(TorrentSettingsValidator.trackerCandidateIssue("udp://token@tracker.example:80/announce"))
            .isEqualTo(TrackerLineError.EMBEDDED_CREDENTIALS)
        assertThat(TorrentSettingsValidator.hasEmbeddedCredentials("http://user:pass@tracker.example/announce")).isTrue()
        assertThat(TorrentSettingsValidator.hasEmbeddedCredentials("http://tracker.example/announce")).isFalse()
        assertThat(TorrentSettingsValidator.hasEmbeddedCredentials("")).isFalse()
    }

    // ---- Tier bounds ----------------------------------------------------------------------

    @Test
    fun `tier bounds accept 0 through 9 and reject the rest`() {
        assertThat(TorrentSettingsValidator.validateTrackerTier(0)).isNull()
        assertThat(TorrentSettingsValidator.validateTrackerTier(MAX_TRACKER_TIER)).isNull()
        assertThat(TorrentSettingsValidator.validateTrackerTier(-1))
            .isEqualTo(TorrentSettingsError.TRACKER_TIER_OUT_OF_RANGE)
        assertThat(TorrentSettingsValidator.validateTrackerTier(MAX_TRACKER_TIER + 1))
            .isEqualTo(TorrentSettingsError.TRACKER_TIER_OUT_OF_RANGE)
    }

    // ---- Independent move destination -----------------------------------------------------

    @Test
    fun `move destination accepts absolute paths and folder uris`() {
        assertThat(TorrentSettingsValidator.validateMoveDestination("/storage/emulated/0/Movies")).isNull()
        assertThat(TorrentSettingsValidator.validateMoveDestination("  /storage/emulated/0/Movies  ")).isNull()
        assertThat(TorrentSettingsValidator.validateMoveDestination("file:///storage/emulated/0/Movies")).isNull()
        assertThat(
            TorrentSettingsValidator.validateMoveDestination(
                "content://com.android.externalstorage.documents/tree/primary%3AMovies",
            ),
        ).isNull()
    }

    @Test
    fun `move destination rejects blank`() {
        assertThat(TorrentSettingsValidator.validateMoveDestination(""))
            .isEqualTo(TorrentSettingsError.MOVE_DESTINATION_BLANK)
        assertThat(TorrentSettingsValidator.validateMoveDestination("   "))
            .isEqualTo(TorrentSettingsError.MOVE_DESTINATION_BLANK)
    }

    @Test
    fun `move destination rejects oversized value`() {
        val long = "/" + "a".repeat(MAX_MOVE_DESTINATION_LENGTH)
        assertThat(TorrentSettingsValidator.validateMoveDestination(long))
            .isEqualTo(TorrentSettingsError.MOVE_DESTINATION_TOO_LONG)
    }

    @Test
    fun `move destination rejects parent traversal including percent encoding`() {
        assertThat(TorrentSettingsValidator.validateMoveDestination("/storage/emulated/../etc"))
            .isEqualTo(TorrentSettingsError.MOVE_DESTINATION_TRAVERSAL)
        assertThat(TorrentSettingsValidator.validateMoveDestination("/storage/%2E%2E/etc"))
            .isEqualTo(TorrentSettingsError.MOVE_DESTINATION_TRAVERSAL)
        assertThat(TorrentSettingsValidator.validateMoveDestination("/storage/%2e%2e/etc"))
            .isEqualTo(TorrentSettingsError.MOVE_DESTINATION_TRAVERSAL)
        assertThat(TorrentSettingsValidator.validateMoveDestination("/storage/.."))
            .isEqualTo(TorrentSettingsError.MOVE_DESTINATION_TRAVERSAL)
    }

    @Test
    fun `move destination rejects control characters backslashes and relative paths`() {
        assertThat(TorrentSettingsValidator.validateMoveDestination("/storage/Mov\u0001ies"))
            .isEqualTo(TorrentSettingsError.MOVE_DESTINATION_INVALID)
        assertThat(TorrentSettingsValidator.validateMoveDestination("/storage\\Movies"))
            .isEqualTo(TorrentSettingsError.MOVE_DESTINATION_INVALID)
        assertThat(TorrentSettingsValidator.validateMoveDestination("Movies/HyperDM"))
            .isEqualTo(TorrentSettingsError.MOVE_DESTINATION_NOT_ABSOLUTE)
    }

    @Test
    fun `move destination rejects unsupported schemes and credentials`() {
        assertThat(TorrentSettingsValidator.validateMoveDestination("http://example.com/movies"))
            .isEqualTo(TorrentSettingsError.MOVE_DESTINATION_UNSUPPORTED_SCHEME)
        assertThat(TorrentSettingsValidator.validateMoveDestination("file://user:pass@localhost/storage"))
            .isEqualTo(TorrentSettingsError.MOVE_DESTINATION_CREDENTIALS)
        assertThat(TorrentSettingsValidator.validateMoveDestination("content:///no-authority"))
            .isEqualTo(TorrentSettingsError.MOVE_DESTINATION_INVALID)
        assertThat(TorrentSettingsValidator.validateMoveDestination("file://localhost"))
            .isEqualTo(TorrentSettingsError.MOVE_DESTINATION_INVALID)
    }

    // ---- TorrentMovePolicy invariant ------------------------------------------------------

    @Test
    fun `move policy requires a destination when enabled`() {
        val off = TorrentMovePolicy.OFF
        assertThat(off.enabled).isFalse()
        assertThat(off.isActive).isFalse()

        val failure = runCatching { TorrentMovePolicy(enabled = true, destination = null) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IllegalArgumentException::class.java)

        val blankFailure = runCatching { TorrentMovePolicy(enabled = true, destination = "  ") }.exceptionOrNull()
        assertThat(blankFailure).isInstanceOf(IllegalArgumentException::class.java)

        val active = TorrentMovePolicy(enabled = true, destination = "/storage/Movies")
        assertThat(active.isActive).isTrue()
    }

    private companion object {
        const val MAX_TRACKER_URL_LENGTH_FOR_TEST = 2_048
    }
}
