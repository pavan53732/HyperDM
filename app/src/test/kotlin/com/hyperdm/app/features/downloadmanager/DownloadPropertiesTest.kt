package com.hyperdm.app.features.downloadmanager

import com.hyperdm.downloads.DownloadState
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream

class DownloadFileDigestTest {
    @Test
    fun `sha256 reads published file bytes`() {
        val reader = DownloadFileDigest { ByteArrayInputStream("hello".toByteArray()) }
        assertEquals(
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
            reader.sha256("content://downloads/one"),
        )
    }

    @Test
    fun `unavailable content returns null without pretending it was checked`() {
        assertNull(DownloadFileDigest { null }.sha256("content://downloads/missing"))
    }

    @Test
    fun `digest failure is unavailable instead of crashing`() {
        assertThat(DownloadFileDigest { error("permission lost") }.sha256("content:gone")).isNull()
    }
}

class DownloadMetricsTest {
    @Test
    fun `accumulates active time only while running and computes average across it`() {
        val metrics = DownloadMetrics()
            .sample("job", DownloadState.RUNNING, atMs = 1_000, bytes = 0)
            .sample("job", DownloadState.RUNNING, atMs = 3_000, bytes = 2_000)
            .sample("job", DownloadState.PAUSED, atMs = 5_000, bytes = 2_000)
            .sample("job", DownloadState.PAUSED, atMs = 15_000, bytes = 2_000)
            .sample("job", DownloadState.RUNNING, atMs = 15_000, bytes = 2_000)
            .sample("job", DownloadState.COMPLETED, atMs = 16_000, bytes = 3_000)
        assertEquals(5_000, metrics.forJob("job").activeMs)
        assertEquals(600, metrics.forJob("job").averageBytesPerSecond)
    }
}
