package com.hyperdm.browser.observation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaObservationMapperTest {

    private fun map(
        kind: String? = "media",
        url: String? = "https://cdn.example/videos/main.mp4?token=SECRET",
        contentType: String? = "video/mp4",
        statusCode: Int? = 200,
        contentLength: Long? = 230_400L,
        contentRange: String? = null,
        totalLength: Long? = null,
        isSegment: Boolean = false,
    ) = MediaObservationMapper.map(
        kind = kind,
        url = url,
        contentType = contentType,
        statusCode = statusCode,
        tabId = "tab-1",
        documentId = "doc-1",
        contentLength = contentLength,
        contentRange = contentRange,
        totalLength = totalLength,
        isSegment = isSegment,
        contentDisposition = null,
        resourceType = "media",
    )

    @Test
    fun `carries content range total length and segment flag`() {
        val observation = map(
            statusCode = 206,
            contentLength = 230_400L,
            contentRange = "bytes 0-230399/104857600",
            totalLength = 104_857_600L,
            isSegment = true,
        )
        requireNotNull(observation)
        assertEquals(230_400L, observation.contentLength)
        assertEquals("bytes 0-230399/104857600", observation.contentRange)
        assertEquals(104_857_600L, observation.totalLength)
        assertTrue(observation.isSegment)
    }

    @Test
    fun `derives total length from content range when extension omits it`() {
        assertEquals(104_857_600L, map(contentRange = "bytes 0-230399/104857600")?.totalLength)
        assertNull(map(contentRange = "bytes 0-230399/*")?.totalLength)
    }

    @Test
    fun `ignores non media messages and negative sizes`() {
        assertNull(map(kind = "pageMedia"))
        assertNull(map(statusCode = null))
        assertNull(map(url = "blob:https://cdn.example/videos/main.mp4"))
        assertNull(map(contentLength = -5L)?.contentLength)
        assertFalse(map()!!.isSegment)
    }
}
