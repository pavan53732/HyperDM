package com.hyperdm.app.downloads

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.DownloadOptions
import com.hyperdm.downloads.EffectiveTransferOptions
import com.hyperdm.downloads.TransferPreferencesModel
import org.junit.Test

class EffectiveTransferOptionsTest {
    @Test
    fun `per download options override globals without weakening caps`() {
        val global = TransferPreferencesModel(
            maxConcurrent = 99,
            segments = 4,
            downloadLimitKbps = 100,
            useProxy = false,
            retryOnFailure = true,
            wifiOnly = false,
        )
        val effective = EffectiveTransferOptions.resolve(
            global,
            DownloadOptions(parts = 64, downloadLimitKbps = 25, useProxy = true, wifiOnly = true),
        )
        assertThat(effective.maxConcurrent).isEqualTo(10)
        assertThat(effective.segments).isEqualTo(32)
        assertThat(effective.downloadLimitKbps).isEqualTo(25)
        assertThat(effective.useProxy).isTrue()
        assertThat(effective.wifiOnly).isTrue()
        assertThat(effective.retryOnFailure).isTrue()
        assertThat(effective.allowPartialMerge).isFalse()
    }

    @Test
    fun `unspecified options inherit global safe defaults`() {
        val effective = EffectiveTransferOptions.resolve(
            TransferPreferencesModel(segments = 8, downloadLimitKbps = 55),
            DownloadOptions(),
        )
        assertThat(effective.segments).isEqualTo(8)
        assertThat(effective.downloadLimitKbps).isEqualTo(55)
        assertThat(effective.allowPartialMerge).isFalse()
        assertThat(effective.useProxy).isFalse()
    }
}
