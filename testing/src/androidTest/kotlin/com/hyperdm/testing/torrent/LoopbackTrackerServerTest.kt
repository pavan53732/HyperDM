package com.hyperdm.testing.torrent

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL

/**
 * Instrumentation-side tests for the loopback fake HTTP tracker.
 *
 * The fake binds only `127.0.0.1` on an ephemeral port and speaks plain HTTP, so these
 * tests run offline against the device's own loopback interface (and the same tests
 * also run on a host JVM). All peers/trackers are synthetic loopback addresses.
 */
class LoopbackTrackerServerTest {

    private class HttpResult(val status: Int, val body: ByteArray)

    private fun httpGet(url: String, readTimeoutMs: Int = 5_000): HttpResult {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 5_000
        conn.readTimeout = readTimeoutMs
        conn.requestMethod = "GET"
        try {
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use { it.readBytes() } ?: ByteArray(0)
            return HttpResult(status, body)
        } finally {
            conn.disconnect()
        }
    }

    private fun awaitAnnounceCount(server: LoopbackTrackerServer, expected: Int, timeoutMs: Long = 3_000): List<LoopbackTrackerServer.AnnounceRecord> {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (server.announceCount() >= expected) return server.announces()
            Thread.sleep(20)
        }
        return server.announces()
    }

    @Test
    fun serverBindsLoopbackEphemeralPortAndBuildsUrls() {
        LoopbackTrackerServer.start().use { server ->
            assertTrue(server.port in 1..65535)
            assertEquals("http://127.0.0.1:${server.port}", server.baseUrl)
            assertEquals("${server.baseUrl}/announce", server.trackerUrl)

            // The live tracker URL is accepted by the fixture builder (loopback guardrail).
            val fixture = TorrentFixtureBuilder.singleFile(
                name = "live-tracker-fixture.bin",
                announce = server.trackerUrl,
                announceList = listOf(listOf(server.trackerUrl)),
            ).build()
            val info = (Bencode.decode(fixture.bytes()) as BencodeValue.BDict).dict("info")!!
            assertEquals("live-tracker-fixture.bin", info.stringValue("name"))
            assertEquals(server.trackerUrl, fixture.announce())
        }
    }

    @Test
    fun compactAnnounceReturnsBencodedPeersAndRecordsRequest() {
        LoopbackTrackerServer.start().use { server ->
            val fixture = TorrentFixtures.defaultSingleFile()
            val infoHash = TorrentHashes.parseHex(fixture.infoHashV1Hex!!)
            val peerId = "-HD0001-000000000001".toByteArray(Charsets.US_ASCII)

            val url = server.announceRequestUrl(
                infoHash = infoHash,
                peerId = peerId,
                port = 6881,
                compact = true,
                uploaded = 0,
                downloaded = 0,
                left = 40_000,
                event = "started",
                numWant = 50,
            )
            assertTrue(url.startsWith("${server.trackerUrl}?info_hash="))
            val result = httpGet(url)
            assertEquals(200, result.status)

            val response = Bencode.decode(result.body) as BencodeValue.BDict
            assertEquals(1800L, response.int("interval"))
            assertEquals(1L, response.int("complete"))
            assertEquals(0L, response.int("incomplete"))
            assertFalse(response.contains("failure reason"))
            val peers = response.string("peers")!!.bytes
            assertEquals(6, peers.size)
            assertArrayEquals(byteArrayOf(127, 0, 0, 1), peers.copyOfRange(0, 4))
            val port = ((peers[4].toInt() and 0xFF) shl 8) or (peers[5].toInt() and 0xFF)
            assertEquals(6881, port)

            val record = awaitAnnounceCount(server, 1)[0]
            assertEquals(fixture.infoHashV1Hex, record.infoHashHex)
            assertEquals(20, record.infoHashLength)
            assertArrayEquals(infoHash, record.infoHash())
            assertEquals(TorrentHashes.hex(peerId), record.peerIdHex)
            assertEquals(6881, record.port)
            assertEquals(0L, record.uploaded)
            assertEquals(0L, record.downloaded)
            assertEquals(40_000L, record.left)
            assertEquals("started", record.event)
            assertEquals(50, record.numWant)
            assertTrue(record.compact)
            assertTrue(record.succeeded)
            assertEquals(200, record.httpStatus)
            assertFalse(record.scripted)
            assertEquals(fixture.infoHashV1Hex, record.infoHashHex)
            assertTrue(record.rawQuery.contains("info_hash="))
        }
    }

    @Test
    fun nonCompactAnnounceReturnsPeerDictionaryList() {
        val config = LoopbackTrackerServer.Config().apply {
            peers = listOf(
                LoopbackTrackerServer.TrackerPeer("127.0.0.1", 6881),
                LoopbackTrackerServer.TrackerPeer("127.0.0.2", 51413),
            )
            intervalSeconds = 900
            minIntervalSeconds = 300
            trackerId = "hyperdm-test-tracker"
            complete = 7
            incomplete = 3
        }
        LoopbackTrackerServer.start(config).use { server ->
            val hash = SyntheticTorrentContent.bytes(20, 42L)
            val result = httpGet(server.announceRequestUrl(hash, compact = false))
            assertEquals(200, result.status)
            val response = Bencode.decode(result.body) as BencodeValue.BDict
            assertEquals(900L, response.int("interval"))
            assertEquals(300L, response.int("min interval"))
            assertEquals("hyperdm-test-tracker", response.stringValue("tracker id"))
            assertEquals(7L, response.int("complete"))
            assertEquals(3L, response.int("incomplete"))
            val peers = response.list("peers") ?: throw AssertionError("non-compact peers must be a list")
            assertEquals(2, peers.items.size)
            val first = peers.items[0] as BencodeValue.BDict
            assertEquals("127.0.0.1", first.stringValue("ip"))
            assertEquals(6881L, first.int("port"))
            assertEquals(20, first.string("peer id")!!.bytes.size)
            val second = peers.items[1] as BencodeValue.BDict
            assertEquals("127.0.0.2", second.stringValue("ip"))
            assertEquals(51413L, second.int("port"))
            assertTrue(server.announces()[0].compact.not())
        }
    }

    @Test
    fun configSwitchCanForceCompactFormat() {
        val config = LoopbackTrackerServer.Config().apply {
            honorCompact = false
            forceCompact = true
            peers = listOf(LoopbackTrackerServer.TrackerPeer("127.0.0.9", 12345))
        }
        LoopbackTrackerServer.start(config).use { server ->
            val result = httpGet(server.announceRequestUrl(SyntheticTorrentContent.bytes(20, 1L), compact = false))
            val response = Bencode.decode(result.body) as BencodeValue.BDict
            val peers = response.string("peers")!!.bytes
            assertEquals(6, peers.size)
            assertEquals(127.toByte(), peers[0])
            assertEquals(9.toByte(), peers[3])
            assertEquals(12345, ((peers[4].toInt() and 0xFF) shl 8) or (peers[5].toInt() and 0xFF))
        }
    }

    @Test
    fun binaryInfoHashWithPlusAndHighBytesSurvivesPercentEncoding() {
        LoopbackTrackerServer.start().use { server ->
            val hash = byteArrayOf(
                0x00, 0x2B, 0x20, 0x25, 0x26, 0x3D, 0xFF.toByte(), 0x7F,
                0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08,
                0x09, 0x0A, 0x0B, 0x0C,
            )
            assertEquals(20, hash.size)
            val result = httpGet(server.announceRequestUrl(hash, compact = true))
            assertEquals(200, result.status)
            val record = awaitAnnounceCount(server, 1)[0]
            assertArrayEquals(hash, record.infoHash())
            assertEquals(TorrentHashes.hex(hash), record.infoHashHex)
            assertTrue(record.succeeded)
        }
    }

    @Test
    fun invalidInfoHashGetsFailureResponse() {
        LoopbackTrackerServer.start().use { server ->
            val short = SyntheticTorrentContent.bytes(19, 3L)
            val result = httpGet(server.announceRequestUrl(short, compact = true))
            assertEquals(200, result.status)
            val response = Bencode.decode(result.body) as BencodeValue.BDict
            assertEquals("invalid info_hash", response.stringValue("failure reason"))
            assertFalse(response.contains("peers"))
            val firstRecord = awaitAnnounceCount(server, 1)[0]
            assertEquals(19, firstRecord.infoHashLength)
            assertEquals(LoopbackTrackerServer.AnnounceRecord.ResponseKind.FAILURE, firstRecord.responseKind)

            // Missing info_hash entirely.
            val noHash = httpGet("${server.trackerUrl}?port=6881&compact=1")
            val noHashResponse = Bencode.decode(noHash.body) as BencodeValue.BDict
            assertEquals("invalid info_hash", noHashResponse.stringValue("failure reason"))
            assertEquals(0, awaitAnnounceCount(server, 2)[1].infoHashLength)

            // The guard can be switched off for lenient tests.
            server.config.requireValidInfoHash = false
            val lenient = httpGet(server.announceRequestUrl(short, compact = true))
            val lenientResponse = Bencode.decode(lenient.body) as BencodeValue.BDict
            assertFalse(lenientResponse.contains("failure reason"))
            assertEquals(1800L, lenientResponse.int("interval"))
        }
    }

    @Test
    fun scriptedResponsesAreConsumedInOrder() {
        LoopbackTrackerServer.start().use { server ->
            server.enqueue(LoopbackTrackerServer.ScriptedResponse.Success(intervalSeconds = 42, minIntervalSeconds = 10, trackerId = "id-1", complete = 5, incomplete = 2))
            server.enqueue(LoopbackTrackerServer.ScriptedResponse.Failure("torrent not registered with this tracker"))
            server.enqueue(LoopbackTrackerServer.ScriptedResponse.HttpError(503, "busy"))
            server.enqueue(LoopbackTrackerServer.ScriptedResponse.Garbage("this is not bencode".toByteArray(Charsets.US_ASCII)))
            assertEquals(4, server.pendingScripted())

            val hash = SyntheticTorrentContent.bytes(20, 99L)

            val first = httpGet(server.announceRequestUrl(hash))
            assertEquals(200, first.status)
            val firstBody = Bencode.decode(first.body) as BencodeValue.BDict
            assertEquals(42L, firstBody.int("interval"))
            assertEquals(10L, firstBody.int("min interval"))
            assertEquals("id-1", firstBody.stringValue("tracker id"))
            assertEquals(5L, firstBody.int("complete"))
            assertEquals(2L, firstBody.int("incomplete"))

            val second = httpGet(server.announceRequestUrl(hash))
            assertEquals(200, second.status)
            assertEquals(
                "torrent not registered with this tracker",
                (Bencode.decode(second.body) as BencodeValue.BDict).stringValue("failure reason"),
            )

            val third = httpGet(server.announceRequestUrl(hash))
            assertEquals(503, third.status)
            assertEquals("busy", String(third.body, Charsets.UTF_8))

            val fourth = httpGet(server.announceRequestUrl(hash))
            assertEquals(200, fourth.status)
            assertNull(Bencode.decodeOrNull(fourth.body))

            assertEquals(0, server.pendingScripted())
            val records = awaitAnnounceCount(server, 4)
            assertEquals(4, records.size)
            assertTrue(records.all { it.scripted })
            assertEquals(LoopbackTrackerServer.AnnounceRecord.ResponseKind.SUCCESS, records[0].responseKind)
            assertEquals(LoopbackTrackerServer.AnnounceRecord.ResponseKind.FAILURE, records[1].responseKind)
            assertEquals(LoopbackTrackerServer.AnnounceRecord.ResponseKind.HTTP_ERROR, records[2].responseKind)
            assertEquals(503, records[2].httpStatus)
            assertEquals(LoopbackTrackerServer.AnnounceRecord.ResponseKind.GARBAGE, records[3].responseKind)

            // After the script is drained the configured default (success) applies again.
            val fifth = httpGet(server.announceRequestUrl(hash))
            assertEquals(200, fifth.status)
            assertEquals(1800L, (Bencode.decode(fifth.body) as BencodeValue.BDict).int("interval"))
            assertFalse(awaitAnnounceCount(server, 5)[4].scripted)
        }
    }

    @Test
    fun configurableFailureAndHttpStatusApplyWithoutScript() {
        val config = LoopbackTrackerServer.Config().apply {
            failureReason = "tracker is shutting down"
        }
        LoopbackTrackerServer.start(config).use { server ->
            val hash = SyntheticTorrentContent.bytes(20, 7L)
            val result = httpGet(server.announceRequestUrl(hash))
            assertEquals(200, result.status)
            val response = Bencode.decode(result.body) as BencodeValue.BDict
            assertEquals("tracker is shutting down", response.stringValue("failure reason"))
            assertFalse(response.contains("peers"))

            server.config.failureReason = null
            server.config.httpStatus = 500
            val error = httpGet(server.announceRequestUrl(hash))
            assertEquals(500, error.status)
            assertEquals("tracker error 500", String(error.body, Charsets.UTF_8))

            server.config.httpStatus = 200
            server.config.garbageBody = "oops not bencode".toByteArray(Charsets.US_ASCII)
            val garbage = httpGet(server.announceRequestUrl(hash))
            assertEquals(200, garbage.status)
            assertNull(Bencode.decodeOrNull(garbage.body))

            server.config.garbageBody = null
            val recovered = httpGet(server.announceRequestUrl(hash))
            assertEquals(1800L, (Bencode.decode(recovered.body) as BencodeValue.BDict).int("interval"))
        }
    }

    /** Plain socket GET used where HttpURLConnection's silent GET retry would mask a dropped connection. */
    private fun rawSocketGet(port: Int, pathAndQuery: String, readTimeoutMs: Int = 3_000): String {
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 3_000)
            socket.soTimeout = readTimeoutMs
            val request = "GET $pathAndQuery HTTP/1.0\r\nHost: 127.0.0.1\r\n\r\n"
            // Do not close the output stream: closing it closes the whole socket.
            val out = socket.getOutputStream()
            out.write(request.toByteArray(Charsets.US_ASCII))
            out.flush()
            return try {
                String(socket.getInputStream().readBytes(), Charsets.ISO_8859_1)
            } catch (_: IOException) {
                // A reset/aborted socket is also an observed dropped connection.
                ""
            }
        }
    }

    @Test
    fun droppedConnectionIsObservedByBothSides() {
        LoopbackTrackerServer.start().use { server ->
            val hash = SyntheticTorrentContent.bytes(20, 11L)
            server.enqueue(LoopbackTrackerServer.ScriptedResponse.DropConnection)
            // A raw socket avoids HttpURLConnection's silent retry of idempotent GETs,
            // which would otherwise consume the drop and then succeed on the retry.
            val dropped = rawSocketGet(
                server.port,
                server.announceRequestUrl(hash).substringAfter(server.baseUrl),
            )
            assertTrue("expected no HTTP response on a dropped connection, got: $dropped", dropped.isEmpty())
            val records = awaitAnnounceCount(server, 1)
            assertEquals(1, records.size)
            assertEquals(LoopbackTrackerServer.AnnounceRecord.ResponseKind.DROPPED, records[0].responseKind)
            assertEquals(0, records[0].responseBody().size)

            // Persistent drop via config.
            server.config.dropConnection = true
            val droppedAgain = rawSocketGet(
                server.port,
                server.announceRequestUrl(hash).substringAfter(server.baseUrl),
            )
            assertTrue("expected no HTTP response on a dropped connection, got: $droppedAgain", droppedAgain.isEmpty())
            assertEquals(LoopbackTrackerServer.AnnounceRecord.ResponseKind.DROPPED, awaitAnnounceCount(server, 2)[1].responseKind)
        }
    }

    @Test
    fun delayedResponseTriggersClientTimeout() {
        LoopbackTrackerServer.start().use { server ->
            val hash = SyntheticTorrentContent.bytes(20, 13L)
            server.enqueue(LoopbackTrackerServer.ScriptedResponse.Hang(600))
            try {
                httpGet(server.announceRequestUrl(hash), readTimeoutMs = 200)
                fail("expected SocketTimeoutException from the delayed tracker")
            } catch (expected: SocketTimeoutException) {
                // expected
            }
            // The server still records the request once its clamped sleep finishes.
            val records = awaitAnnounceCount(server, 1, timeoutMs = 3_000L)
            assertEquals(1, records.size)
            assertEquals(LoopbackTrackerServer.AnnounceRecord.ResponseKind.HANG, records[0].responseKind)

            // Config-driven delay with a responsive timeout still succeeds when the client waits.
            server.config.responseDelayMillis = 50
            val ok = httpGet(server.announceRequestUrl(hash), readTimeoutMs = 2_000)
            assertEquals(200, ok.status)
            assertEquals(1800L, (Bencode.decode(ok.body) as BencodeValue.BDict).int("interval"))
        }
    }

    @Test
    fun nonAnnouncePathsAndMethodsAreRejectedWithoutRecording() {
        LoopbackTrackerServer.start().use { server ->
            val notFound = httpGet("${server.baseUrl}/robots.txt")
            assertEquals(404, notFound.status)
            assertEquals("not a tracker endpoint", String(notFound.body, Charsets.UTF_8))

            val announceSlash = httpGet("${server.baseUrl}/announce/extra?port=6881")
            // /announce/... is routed to the announce handler; a missing info_hash fails validation.
            assertEquals(200, announceSlash.status)
            assertEquals(
                "invalid info_hash",
                (Bencode.decode(announceSlash.body) as BencodeValue.BDict).stringValue("failure reason"),
            )

            val conn = URL(server.trackerUrl).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 5_000
            conn.readTimeout = 5_000
            try {
                conn.outputStream.use { it.write("x".toByteArray()) }
                assertEquals(405, conn.responseCode)
            } finally {
                conn.disconnect()
            }
            // Only the /announce/extra request was recorded as an announce.
            assertEquals(1, awaitAnnounceCount(server, 1).size)
            // Give any stray background handler a moment to surface a wrongly recorded announce.
            Thread.sleep(100)
            assertEquals(1, server.announceCount())
        }
    }

    @Test
    fun stateCanBeClearedAndStopClosesThePort() {
        val server = LoopbackTrackerServer.start()
        val hash = SyntheticTorrentContent.bytes(20, 17L)
        server.config.peers = listOf(LoopbackTrackerServer.TrackerPeer("127.0.0.1", 6889))
        assertEquals(200, httpGet(server.announceRequestUrl(hash)).status)
        assertEquals(1, awaitAnnounceCount(server, 1).size)
        server.clearAnnounces()
        assertEquals(0, server.announceCount())
        assertTrue(server.announces().isEmpty())

        server.enqueue(LoopbackTrackerServer.ScriptedResponse.Success(intervalSeconds = 120))
        assertEquals(1, server.pendingScripted())
        server.clearScript()
        assertEquals(0, server.pendingScripted())
        val response = Bencode.decode(httpGet(server.announceRequestUrl(hash)).body) as BencodeValue.BDict
        assertEquals(1800L, response.int("interval"))
        val peers = response.string("peers")!!.bytes
        assertEquals(6889, ((peers[4].toInt() and 0xFF) shl 8) or (peers[5].toInt() and 0xFF))

        val port = server.port
        server.stop()
        server.stop() // idempotent
        try {
            httpGet("http://127.0.0.1:$port/announce?port=6881", readTimeoutMs = 500)
            fail("expected connection to the stopped tracker to fail")
        } catch (expected: IOException) {
            // expected: connection refused
        }
    }

    @Test
    fun trackerPeerRejectsNonLoopbackAddresses() {
        for (ip in listOf("8.8.8.8", "192.168.1.10", "10.0.0.1", "example.com", "127.0.0.1:80", "")) {
            try {
                LoopbackTrackerServer.TrackerPeer(ip, 6881)
                fail("expected non-loopback peer to be rejected: '$ip'")
            } catch (expected: IllegalArgumentException) {
                // expected
            }
        }
        LoopbackTrackerServer.TrackerPeer("127.0.0.1", 1)
        LoopbackTrackerServer.TrackerPeer("127.255.255.255", 65535)
        for (port in listOf(0, -1, 65_536)) {
            try {
                LoopbackTrackerServer.TrackerPeer("127.0.0.1", port)
                fail("expected invalid peer port to be rejected: $port")
            } catch (expected: IllegalArgumentException) {
                // expected
            }
        }
    }
}
