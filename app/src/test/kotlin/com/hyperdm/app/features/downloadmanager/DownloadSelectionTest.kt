package com.hyperdm.app.features.downloadmanager

import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadState
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadSelectionTest {
    @Test
    fun `long press toggles membership and stale ids are removed`() {
        val selected = DownloadSelection()
            .toggle("one")
            .toggle("two")
            .toggle("one")

        assertEquals(setOf("two"), selected.ids)

        val remaining = selected.retain(listOf(job("one")))

        assertEquals(emptySet<String>(), remaining.ids)
    }

    @Test
    fun `selection size ignores unknown sizes and saturates on overflow`() {
        val known = selectedSize(listOf(job("one", total = 100), job("two", total = 201)))
        val unknown = selectedSize(listOf(job("one", total = 0)))
        val overflow = selectedSize(listOf(job("one", total = Long.MAX_VALUE), job("two", total = 1)))

        assertEquals(SelectionSize(301, 2), known)
        assertEquals(SelectionSize(0, 0), unknown)
        assertEquals(SelectionSize(Long.MAX_VALUE, 2), overflow)
    }
}

private fun job(id: String, total: Long = 0) = DownloadJob(
    id = id, url = "https://example.com/$id", hostLabel = "example.com", fileName = "$id.mp4",
    state = DownloadState.PAUSED, totalBytes = total, downloadedBytes = 0, tempPath = null,
    publishedUri = null, destination = null, errorReason = null, createdAt = 0, updatedAt = 0,
)
