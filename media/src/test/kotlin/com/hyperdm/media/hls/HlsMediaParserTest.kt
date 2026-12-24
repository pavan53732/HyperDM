package com.hyperdm.media.hls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class HlsMediaParserTest {

    private val BASE = "https://cdn.example.com/hls/"
    private val MEDIA_URL = BASE + "media.m3u8"

    private fun mustReject(text: String, reason: HlsRejectionReason, uri: String? = MEDIA_URL) {
        try {
            HlsParser.parseMedia(text, uri)
            fail("Expected rejection $reason")
        } catch (e: HlsRejectedException) {
            assertEquals(reason, e.reason)
        }
    }

    @Test
    fun `parses segments in order with durations and metadata`() {
        val media = HlsParser.parseMedia(HlsTestFixtures.MEDIA_VOD, MEDIA_URL)

        assertTrue(media.endList)
        assertEquals("VOD", media.playlistType)
        assertEquals(10.0, media.targetDurationSec, 0.001)
        assertEquals(0L, media.mediaSequence)
        assertEquals(3, media.segments.size)

        val s0 = media.segments[0]
        assertEquals(0, s0.index)
        assertEquals("https://cdn.example.com/hls/seg-0.ts", s0.uri)
        assertEquals(9009L, s0.durationMs)
        assertNull(s0.byteRange)
        assertFalse(s0.discontinuity)

        assertEquals(6006L, media.segments[2].durationMs)
        assertEquals(24_024L, media.durationMs)
    }

    @Test
    fun `parses byteranges with and without offsets`() {
        val media = HlsParser.parseMedia(HlsTestFixtures.MEDIA_BYTERANGE, MEDIA_URL)

        val init = media.initSegment
        assertNotNull(init)
        assertEquals("https://cdn.example.com/hls/init.mp4", init!!.uri)
        assertEquals(0L, init.byteRange!!.offset)
        assertEquals(720L, init.byteRange!!.length)

        val first = media.segments[0]
        assertEquals("https://cdn.example.com/hls/file.mp4", first.uri)
        assertEquals(0L, first.byteRange!!.offset)
        assertEquals(500_000L, first.byteRange!!.length)

        // Second segment omits the offset: it continues after the previous range.
        val second = media.segments[1]
        assertEquals(500_000L, second.byteRange!!.offset)
        assertEquals(500_100L, second.byteRange!!.length)
    }

    @Test
    fun `parses AES-128 keys and assigns them to segments`() {
        val media = HlsParser.parseMedia(HlsTestFixtures.MEDIA_AES128, MEDIA_URL)
        val key = media.keys.single()
        assertEquals("AES-128", key.method)
        assertEquals("https://cdn.example.com/hls/key.bin", key.uri)
        assertTrue(key.isIdentityKeyFormat)
        assertEquals(2, media.segments.size)
        assertTrue(media.segments.all { it.key == key })
        assertNull(media.encryptionSignal())
    }

    @Test
    fun `detects DRM key formats`() {
        val media = HlsParser.parseMedia(HlsTestFixtures.MEDIA_DRM, MEDIA_URL)
        assertTrue(media.keys.single().isDrm)
        assertEquals(HlsUnsupportedReason.DRM, media.encryptionSignal())
    }

    @Test
    fun `key NONE clears a previous key`() {
        val text = """
            #EXTM3U
            #EXT-X-TARGETDURATION:10
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
            #EXTINF:10.000,
            enc.ts
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:10.000,
            clear.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val media = HlsParser.parseMedia(text, MEDIA_URL)
        assertNotNull(media.segments[0].key)
        assertNull(media.segments[1].key)
        assertEquals(1, media.keys.size)
        assertNull(media.encryptionSignal())
    }

    @Test
    fun `media without ENDLIST is live`() {
        val media = HlsParser.parseMedia(HlsTestFixtures.MEDIA_LIVE, MEDIA_URL)
        assertFalse(media.endList)
        assertEquals(100L, media.mediaSequence)
        assertEquals(2, media.segments.size)
        assertNull(media.encryptionSignal())
    }

    @Test
    fun `rejects missing header or empty content`() {
        mustReject("", HlsRejectionReason.NOT_HLS)
        mustReject("just a line", HlsRejectionReason.NOT_HLS)
    }

    @Test
    fun `rejects a STREAM-INF tag inside a media playlist`() {
        mustReject(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:10
                #EXT-X-STREAM-INF:BANDWIDTH=1000
            """.trimIndent(),
            HlsRejectionReason.MALFORMED,
        )
    }

    @Test
    fun `rejects missing TARGETDURATION`() {
        mustReject(
            """
                #EXTM3U
                #EXTINF:10.000,
                seg.ts
                #EXT-X-ENDLIST
            """.trimIndent(),
            HlsRejectionReason.MALFORMED,
        )
    }

    @Test
    fun `rejects a segment URI without a preceding EXTINF`() {
        mustReject(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:10
                seg.ts
                #EXT-X-ENDLIST
            """.trimIndent(),
            HlsRejectionReason.MALFORMED,
        )
    }

    @Test
    fun `rejects an EXTINF without a following URI`() {
        mustReject(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:10
                #EXTINF:10.000,
                #EXT-X-ENDLIST
            """.trimIndent(),
            HlsRejectionReason.MALFORMED,
        )
    }

    @Test
    fun `rejects negative EXTINF durations`() {
        mustReject(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:10
                #EXTINF:-1.000,
                seg.ts
                #EXT-X-ENDLIST
            """.trimIndent(),
            HlsRejectionReason.MALFORMED,
        )
    }

    @Test
    fun `rejects malformed BYTERANGE values`() {
        mustReject(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:10
                #EXTINF:10.000,
                #EXT-X-BYTERANGE:lots
                seg.ts
                #EXT-X-ENDLIST
            """.trimIndent(),
            HlsRejectionReason.MALFORMED,
        )
        mustReject(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:10
                #EXTINF:10.000,
                #EXT-X-BYTERANGE:0
                seg.ts
                #EXT-X-ENDLIST
            """.trimIndent(),
            HlsRejectionReason.MALFORMED,
        )
    }

    @Test
    fun `rejects an invalid PLAYLIST-TYPE`() {
        mustReject(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:10
                #EXT-X-PLAYLIST-TYPE:ONDEMAND
                #EXTINF:10.000,
                seg.ts
                #EXT-X-ENDLIST
            """.trimIndent(),
            HlsRejectionReason.MALFORMED,
        )
    }

    @Test
    fun `rejects a finite playlist with no segments`() {
        mustReject(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:10
                #EXT-X-ENDLIST
            """.trimIndent(),
            HlsRejectionReason.EMPTY_PLAYLIST,
        )
    }

    @Test
    fun `a live playlist with no segments yet is not rejected`() {
        val media = HlsParser.parseMedia(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:10
            """.trimIndent(),
            MEDIA_URL,
        )
        assertFalse(media.endList)
        assertTrue(media.segments.isEmpty())
    }

    @Test
    fun `rejects a relative segment when the playlist URI is unknown`() {
        mustReject(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:10
                #EXTINF:10.000,
                seg.ts
                #EXT-X-ENDLIST
            """.trimIndent(),
            HlsRejectionReason.MALFORMED,
            uri = null,
        )
    }

    @Test
    fun `resolves query-prefixed references against the playlist URI`() {
        val text = """
            #EXTM3U
            #EXT-X-TARGETDURATION:10
            #EXTINF:10.000,
            ?token=abc&exp=1
            #EXT-X-ENDLIST
        """.trimIndent()
        val media = HlsParser.parseMedia(text, MEDIA_URL)
        assertEquals("https://cdn.example.com/hls/media.m3u8?token=abc&exp=1", media.segments.single().uri)
    }

    @Test
    fun `AES encrypted initialization map carries the active key`() {
        val media = HlsParser.parseMedia("""
            #EXTM3U
            #EXT-X-TARGETDURATION:10
            #EXT-X-MEDIA-SEQUENCE:7
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin",IV=0x0102030405060708090a0b0c0d0e0f10
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:10,
            encrypted.m4s
            #EXT-X-ENDLIST
        """.trimIndent(), MEDIA_URL)
        val key = media.keys.single()
        assertEquals(key, media.initSegment?.key)
        assertEquals(key, media.segments.single().key)
        assertEquals(7, media.mediaSequence)
    }

}
