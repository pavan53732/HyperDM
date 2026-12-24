package com.hyperdm.browser.search

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteSuggestClientTest {

    @Test
    fun `requests engine suggest endpoint and parses response`() = runTest {
        var requestedUrl: String? = null
        val client = RemoteSuggestClient { url ->
            requestedUrl = url
            """["cat",["cat videos","cat food"]]"""
        }

        val result = client.suggest("google", "cat")

        assertEquals(listOf("cat videos", "cat food"), result)
        assertTrue(requestedUrl!!.contains("suggestqueries.google.com"))
        assertTrue(requestedUrl!!.endsWith("q=cat"))
    }

    @Test
    fun `short queries do not hit the network`() = runTest {
        var calls = 0
        val client = RemoteSuggestClient { calls++; "[]" }

        assertTrue(client.suggest("google", "c").isEmpty())
        assertEquals(0, calls)
    }

    @Test
    fun `failure or malformed response yields empty suggestions`() = runTest {
        val throwing = RemoteSuggestClient { throw RuntimeException("offline") }
        val malformed = RemoteSuggestClient { "not-json" }

        assertTrue(throwing.suggest("google", "cats").isEmpty())
        assertTrue(malformed.suggest("google", "cats").isEmpty())
    }

    @Test
    fun `retired ask engine requests google suggestions`() = runTest {
        var requestedUrl: String? = null
        val client = RemoteSuggestClient { url ->
            requestedUrl = url
            """["q",["x"]]"""
        }

        client.suggest("ask", "xy")

        assertTrue(requestedUrl!!.contains("google.com"))
    }
}
