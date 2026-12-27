package com.hyperdm.app.settings.torrent

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.torrent.IpFilterLineError
import com.hyperdm.downloads.torrent.TorrentError
import com.hyperdm.downloads.torrent.TorrentErrorCode
import com.hyperdm.downloads.torrent.TrackerLineError
import com.hyperdm.downloads.torrent.TrackerSource
import org.junit.Test

/**
 * Guards the string-resource mapping that the screen uses: every typed enum value the model
 * can produce must map to its own dedicated `torrent_settings_` resource, so no error falls
 * back to a blank or unrelated label.
 */
class TorrentSettingsStringMappingTest {

    @Test
    fun `every tracker line error maps to a distinct resource`() {
        val ids = TrackerLineError.values().map { trackerLineErrorRes(it) }
        assertThat(ids).doesNotContain(0)
        assertThat(ids.toSet()).hasSize(TrackerLineError.values().size)
    }

    @Test
    fun `every ip filter line error maps to a distinct resource`() {
        val ids = IpFilterLineError.values().map { ipFilterLineErrorRes(it) }
        assertThat(ids).doesNotContain(0)
        assertThat(ids.toSet()).hasSize(IpFilterLineError.values().size)
    }

    @Test
    fun `every settings error maps to a distinct resource`() {
        val ids = TorrentSettingsError.values().map { torrentSettingsErrorRes(it) }
        assertThat(ids).doesNotContain(0)
        assertThat(ids.toSet()).hasSize(TorrentSettingsError.values().size)
    }

    @Test
    fun `every tracker source maps to a distinct resource`() {
        val ids = TrackerSource.values().map { trackerSourceRes(it) }
        assertThat(ids).doesNotContain(0)
        assertThat(ids.toSet()).hasSize(TrackerSource.values().size)
    }

    @Test
    fun `fetch errors keep a dedicated invalid-url message and a generic fallback`() {
        val invalid = fetchErrorRes(TorrentError(TorrentErrorCode.INVALID_TRACKER_URL, "nope"))
        val network = fetchErrorRes(TorrentError(TorrentErrorCode.NETWORK_UNAVAILABLE, "offline"))
        assertThat(invalid).isNotEqualTo(0)
        assertThat(network).isNotEqualTo(0)
        assertThat(invalid).isNotEqualTo(network)
    }
}
