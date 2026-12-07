package com.hyperdm.media.discovery

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FormatSignatureTest {

    private fun bytesOf(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun `mp4 ftyp signature is recognized`() {
        val bytes = bytesOf(0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x69, 0x73, 0x6F, 0x6D)
        assertTrue(FormatSignature.hasKnownSignature(bytes))
    }

    @Test
    fun `webm and mkv ebml signature is recognized`() {
        val bytes = bytesOf(0x1A, 0x45, 0xDF, 0xA3, 0x9F, 0x42, 0x86, 0x81)
        assertTrue(FormatSignature.hasKnownSignature(bytes))
    }

    @Test
    fun `ogg signature is recognized`() {
        assertTrue(FormatSignature.hasKnownSignature("OggS\u0000\u0002".toByteArray()))
    }

    @Test
    fun `mp3 id3 signature is recognized`() {
        assertTrue(FormatSignature.hasKnownSignature("ID3\u0003\u0000\u0000".toByteArray()))
    }

    @Test
    fun `wav riff-wave signature is recognized`() {
        val bytes = "RIFF\u0000\u0000\u0000\u0000WAVEfmt ".toByteArray()
        assertTrue(FormatSignature.hasKnownSignature(bytes))
    }

    @Test
    fun `hls and dash manifest markers are recognized`() {
        assertTrue(FormatSignature.hasKnownSignature("#EXTM3U\n#EXT-X-VERSION:3\n".toByteArray()))
        assertTrue(FormatSignature.hasKnownSignature("""<?xml version="1.0"?><MPD xmlns="urn:mpeg:dash:schema:mpd:2011">""".toByteArray()))
    }

    @Test
    fun `html and random bytes are not recognized`() {
        assertFalse(FormatSignature.hasKnownSignature("<!DOCTYPE html><html><body>".toByteArray()))
        assertFalse(FormatSignature.hasKnownSignature(bytesOf(0x01, 0x02, 0x03, 0x04, 0x05)))
        assertFalse(FormatSignature.hasKnownSignature(ByteArray(0)))
    }

    @Test
    fun `media content type passes without magic bytes`() {
        assertTrue(FormatSignature.looksLikeSupportedMedia("video/mp4", null))
        assertTrue(FormatSignature.looksLikeSupportedMedia("audio/mpeg", null))
        assertTrue(FormatSignature.looksLikeSupportedMedia("application/vnd.apple.mpegurl", null))
        assertTrue(FormatSignature.looksLikeSupportedMedia("application/dash+xml", null))
    }

    @Test
    fun `non-media content type requires a valid signature`() {
        assertFalse(FormatSignature.looksLikeSupportedMedia("text/html", null))
        assertFalse(FormatSignature.looksLikeSupportedMedia("text/html", "<html>".toByteArray()))
        assertTrue(FormatSignature.looksLikeSupportedMedia("text/html", "OggS".toByteArray()))
    }
}
