package com.hyperdm.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Covers the GeckoView-free part of page-declared media: the `pageMedia` extension message
 * mapper. The JSON extraction in [HyperDMBrowser] is a thin wrapper around [PageMediaMapper],
 * which uses only JVM types so it can run as a plain unit test.
 */
class HyperDMPageMediaTest {

    private fun map(
        url: String? = "https://media.example/video.mp4",
        contentType: String? = null,
        element: String? = "video",
        documentId: String? = "doc-a",
        tabId: String? = "tab-1",
    ) = PageMediaMapper.map(
        url = url,
        contentType = contentType,
        element = element,
        documentId = documentId,
        tabId = tabId,
    )

    @Test
    fun `http and https media urls are accepted`() {
        assertEquals("https://media.example/v.mp4", map(url = "https://media.example/v.mp4")?.url)
        assertEquals("http://media.example/v.mp4", map(url = "http://media.example/v.mp4")?.url)
    }

    @Test
    fun `non http schemes are rejected`() {
        listOf(
            "blob:https://media.example/2c9e",
            "data:video/mp4;base64,AAAA",
            "javascript:alert(1)",
            "ftp://media.example/v.mp4",
            "file:///tmp/v.mp4",
        ).forEach { url -> assertNull("expected reject: $url", map(url = url)) }
    }

    @Test
    fun `relative and blank urls are rejected`() {
        // The content script resolves relative references; the mapper only sees absolute URLs.
        assertNull(map(url = "video.mp4"))
        assertNull(map(url = "/media/video.mp4"))
        assertNull(map(url = "   "))
        assertNull(map(url = null))
    }

    @Test
    fun `url without a host is rejected`() {
        assertNull(map(url = "https:///video.mp4"))
    }

    @Test
    fun `overlong urls are rejected`() {
        val long = "https://media.example/" + "a".repeat(2100)
        assertNull(map(url = long))
    }

    @Test
    fun `declared media carries no response status`() {
        val observation = map()

        assertEquals(PageMediaMapper.NO_RESPONSE_STATUS, observation?.statusCode)
        assertNull(observation?.contentLength)
        assertNull(observation?.contentDisposition)
    }

    @Test
    fun `content type element tab and document are carried`() {
        val observation = map(
            url = "https://media.example/v.mp4",
            contentType = "video/mp4",
            element = "source",
            documentId = "doc-7",
            tabId = "tab-7",
        )

        assertEquals("video/mp4", observation?.contentType)
        assertEquals("source", observation?.resourceType)
        assertEquals("doc-7", observation?.documentId)
        assertEquals("tab-7", observation?.tabId)
    }

    @Test
    fun `blank optional fields become null and the url is trimmed`() {
        val observation = map(
            url = "  https://media.example/v.mp4  ",
            contentType = "  ",
            element = "",
        )

        assertEquals("https://media.example/v.mp4", observation?.url)
        assertNull(observation?.contentType)
        assertNull(observation?.resourceType)
    }
}
