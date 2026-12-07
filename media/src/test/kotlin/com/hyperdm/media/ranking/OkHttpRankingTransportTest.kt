package com.hyperdm.media.ranking

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket

class OkHttpRankingTransportTest {

    // ---------- Endpoint policy (no network needed) ----------

    @Test
    fun `rejects non-loopback cleartext endpoints`() = runBlocking {
        val transport = OkHttpRankingTransport(baseUrl = "http://model.example.com/v1")
        val result = runCatching { transport.postChatCompletion(ModelRequest("m", "", "{}")) }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is TransportException)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("HTTPS"))
    }

    @Test
    fun `rejects keyed cleartext loopback endpoints`() = runBlocking {
        val transport = OkHttpRankingTransport(baseUrl = "http://127.0.0.1:8080/v1", apiKey = "secret")
        val result = runCatching { transport.postChatCompletion(ModelRequest("m", "", "{}")) }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("keyless"))
    }

    @Test
    fun `rejects an invalid base URL`() = runBlocking {
        val transport = OkHttpRankingTransport(baseUrl = "not a url")
        val result = runCatching { transport.postChatCompletion(ModelRequest("m", "", "{}")) }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is TransportException)
    }

    @Test
    fun `keyless loopback endpoint proceeds to a network attempt`() = runBlocking {
        // Bind a real loopback listener to prove the policy permits the request and the client
        // actually attempts the call; a missing /chat/completions route yields 404, which must
        // surface as a TransportException (not a raw IOException).
        ServerSocket(0).use { server ->
            val port = server.localPort
            val responder = Thread {
                runCatching {
                    server.accept().use { socket ->
                        val request = ByteArray(1024)
                        socket.getInputStream().read(request)
                        socket.getOutputStream().write(
                            "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                .toByteArray(),
                        )
                        socket.getOutputStream().flush()
                    }
                }
            }
            responder.start()
            val transport = OkHttpRankingTransport(baseUrl = "http://127.0.0.1:$port/v1")
            val result = runCatching { transport.postChatCompletion(ModelRequest("m", "", "{}")) }
            responder.join(5000)
            assertTrue(result.isFailure)
            assertTrue("expected TransportException, got ${result.exceptionOrNull()}", result.exceptionOrNull() is TransportException)
        }
    }

    // ---------- Envelope extraction ----------

    private val transport = OkHttpRankingTransport(baseUrl = "https://model.example.com/v1")

    @Test
    fun `extracts content from a chat completion envelope`() {
        val envelope = StrictJson.parse(
            """{"choices":[{"message":{"role":"assistant","content":"{\"rankedCandidateIds\":[\"c2\",\"c1\"]}"}}]}""",
        )
        assertEquals("""{"rankedCandidateIds":["c2","c1"]}""", transport.extractContent(envelope))
    }

    @Test
    fun `returns null when the envelope lacks content`() {
        assertEquals(null, transport.extractContent(StrictJson.parse("""{"choices":[{"message":{}}]}""")))
        assertEquals(null, transport.extractContent(StrictJson.parse("""{"choices":[]}""")))
        assertEquals(null, transport.extractContent(StrictJson.parse("""{}""")))
        assertEquals(null, transport.extractContent(StrictJson.parse("""{"error":"x"}""")))
    }
}
