package com.hyperdm.media.hls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class HlsMasterParserTest {

    private fun mustReject(text: String, reason: HlsRejectionReason, uri: String? = HlsTestFixtures.MASTER_URL) {
        try {
            HlsParser.parseMaster(text, uri)
            fail("Expected rejection $reason")
        } catch (e: HlsRejectedException) {
            assertEquals(reason, e.reason)
        }
    }

    @Test
    fun `parses variants, attributes, and relative URI resolution`() {
        val master = HlsParser.parseMaster(HlsTestFixtures.MASTER, HlsTestFixtures.MASTER_URL)

        assertEquals(6, master.version)
        assertTrue(master.independentSegments)
        assertEquals(3, master.variants.size)

        val v360 = master.variants[0]
        assertEquals("https://cdn.example.com/hls/video-360.m3u8", v360.uri)
        assertEquals(800_000L, v360.bandwidth)
        assertNull(v360.averageBandwidth)
        assertEquals(640, v360.resolutionWidth)
        assertEquals(360, v360.resolutionHeight)
        assertEquals("avc1.4d401f,mp4a.40.2", v360.codecs)
        assertEquals(29.97, v360.frameRate!!, 0.001)

        val v720 = master.variants[1]
        assertEquals(1_500_000L, v720.bandwidth)
        assertEquals(1_250_000L, v720.averageBandwidth)
        assertEquals(720, v720.resolutionHeight)

        val v1080 = master.variants[2]
        assertEquals("https://cdn.example.com/hls/video-1080.m3u8", v1080.uri)
        assertEquals(3_200_000L, v1080.bandwidth)
        assertEquals(1080, v1080.resolutionHeight)
    }

    @Test
    fun `parses EXT-X-MEDIA renditions`() {
        val master = HlsParser.parseMaster(HlsTestFixtures.MASTER, HlsTestFixtures.MASTER_URL)
        assertEquals(2, master.renditions.size)

        val audio = master.renditions[0]
        assertEquals("AUDIO", audio.type)
        assertEquals("aud1", audio.groupId)
        assertEquals("English", audio.name)
        assertEquals("https://cdn.example.com/hls/audio/en.m3u8", audio.uri)
        assertEquals("en", audio.language)
        assertTrue(audio.isDefault)
        assertTrue(audio.autoselect)

        val subs = master.renditions[1]
        assertEquals("SUBTITLES", subs.type)
        assertEquals("https://cdn.example.com/hls/subs/en.m3u8", subs.uri)
    }

    @Test
    fun `resolves absolute variant URIs unchanged`() {
        val text = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=1500000
            https://cdn2.example.com/playlist.m3u8
        """.trimIndent()
        val master = HlsParser.parseMaster(text, HlsTestFixtures.MASTER_URL)
        assertEquals("https://cdn2.example.com/playlist.m3u8", master.variants.single().uri)
    }

    @Test
    fun `rejects missing header`() {
        mustReject("BANDWIDTH=1000", HlsRejectionReason.NOT_HLS)
        mustReject("", HlsRejectionReason.NOT_HLS)
        mustReject("   \n\t ", HlsRejectionReason.NOT_HLS)
    }

    @Test
    fun `rejects STREAM-INF without a following URI`() {
        mustReject(
            """
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=1000
            """.trimIndent(),
            HlsRejectionReason.MALFORMED,
        )
        mustReject(
            """
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=1000
                #EXT-X-VERSION:4
            """.trimIndent(),
            HlsRejectionReason.MALFORMED,
        )
    }

    @Test
    fun `rejects a bare URI line without STREAM-INF`() {
        mustReject(
            """
                #EXTM3U
                video.m3u8
            """.trimIndent(),
            HlsRejectionReason.MALFORMED,
        )
    }

    @Test
    fun `rejects STREAM-INF without BANDWIDTH`() {
        mustReject(
            """
                #EXTM3U
                #EXT-X-STREAM-INF:RESOLUTION=640x360
                video.m3u8
            """.trimIndent(),
            HlsRejectionReason.MALFORMED,
        )
    }

    @Test
    fun `rejects non-numeric BANDWIDTH and bad RESOLUTION`() {
        mustReject(
            """
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=fast,RESOLUTION=1920x1080
                video.m3u8
            """.trimIndent(),
            HlsRejectionReason.MALFORMED,
        )
        mustReject(
            """
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=1000,RESOLUTION=wide
                video.m3u8
            """.trimIndent(),
            HlsRejectionReason.MALFORMED,
        )
    }

    @Test
    fun `rejects unterminated quoted attribute value`() {
        mustReject(
            """
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=1000,CODECS="avc1
                video.m3u8
            """.trimIndent(),
            HlsRejectionReason.MALFORMED,
        )
    }

    @Test
    fun `rejects a relative variant URI when the master URI is unknown`() {
        mustReject(
            """
                #EXTM3U
                #EXT-X-STREAM-INF:BANDWIDTH=1000
                video.m3u8
            """.trimIndent(),
            HlsRejectionReason.MALFORMED,
            uri = null,
        )
    }

    @Test
    fun `ignores unknown tags and comments`() {
        val text = """
            #EXTM3U
            #EXT-X-PREFIXED-WITH-JUNK:whatever
            # a comment
            #EXT-X-STREAM-INF:BANDWIDTH=1000
            video.m3u8
            #EXT-X-SOMETHING-ELSE
        """.trimIndent()
        val master = HlsParser.parseMaster(text, HlsTestFixtures.MASTER_URL)
        assertEquals(1, master.variants.size)
        assertEquals("https://cdn.example.com/hls/video.m3u8", master.variants.single().uri)
    }

    @Test
    fun `quoted attribute values may contain commas`() {
        val text = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=1000,CODECS="avc1.4d401f,mp4a.40.2",RESOLUTION=1920x1080
            video.m3u8
        """.trimIndent()
        val master = HlsParser.parseMaster(text, HlsTestFixtures.MASTER_URL)
        assertEquals("avc1.4d401f,mp4a.40.2", master.variants.single().codecs)
        assertEquals(1080, master.variants.single().resolutionHeight)
    }

    @Test
    fun `parses session keys`() {
        val master = HlsParser.parseMaster(HlsTestFixtures.MASTER_SESSION_KEY_DRM, HlsTestFixtures.MASTER_URL)
        val key = master.sessionKeys.single()
        assertEquals("SAMPLE-AES", key.method)
        assertTrue(key.isDrm)
        assertEquals("com.apple.streamingkeydelivery", key.keyFormat)
    }
}
