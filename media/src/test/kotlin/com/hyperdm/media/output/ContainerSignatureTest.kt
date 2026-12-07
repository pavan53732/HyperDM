package com.hyperdm.media.output

import com.hyperdm.media.discovery.FormatSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContainerSignatureTest {

    private fun bytesOf(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private fun mp4Header(): ByteArray =
        bytesOf(0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x69, 0x73, 0x6F, 0x6D)

    private fun ebmlWithDocType(docType: String): ByteArray {
        val header = ByteArray(64)
        val magic = byteArrayOf(0x1A.toByte(), 0x45.toByte(), 0xDF.toByte(), 0xA3.toByte())
        System.arraycopy(magic, 0, header, 0, magic.size)
        val text = docType.toByteArray(Charsets.US_ASCII)
        System.arraycopy(text, 0, header, 24, text.size)
        return header
    }

    private fun tsHeader(): ByteArray {
        val header = ByteArray(377)
        header[0] = 0x47.toByte()
        header[188] = 0x47.toByte()
        header[376] = 0x47.toByte()
        return header
    }

    @Test
    fun `recognizes mp4 from ftyp box`() {
        assertEquals(ContainerKind.MP4, ContainerSignature.detect(mp4Header()))
    }

    @Test
    fun `recognizes webm from ebml doc type`() {
        assertEquals(ContainerKind.WEBM, ContainerSignature.detect(ebmlWithDocType("webm")))
    }

    @Test
    fun `recognizes matroska from ebml doc type`() {
        assertEquals(ContainerKind.MATROSKA, ContainerSignature.detect(ebmlWithDocType("matroska")))
    }

    @Test
    fun `recognizes ogg ogg mp3 and wav`() {
        assertEquals(ContainerKind.OGG, ContainerSignature.detect("OggS\u0000\u0002".toByteArray()))
        assertEquals(ContainerKind.MP3, ContainerSignature.detect("ID3\u0003\u0000\u0000".toByteArray()))
        assertEquals(ContainerKind.WAV, ContainerSignature.detect("RIFF\u0000\u0000\u0000\u0000WAVEfmt ".toByteArray()))
    }

    @Test
    fun `recognizes mpeg ts from repeated sync bytes`() {
        assertEquals(ContainerKind.MPEG_TS, ContainerSignature.detect(tsHeader()))
    }

    @Test
    fun `html and random bytes are unknown`() {
        assertEquals(ContainerKind.UNKNOWN, ContainerSignature.detect("<!DOCTYPE html><html><body>".toByteArray()))
        assertEquals(ContainerKind.UNKNOWN, ContainerSignature.detect(bytesOf(0x01, 0x02, 0x03, 0x04, 0x05)))
        assertEquals(ContainerKind.UNKNOWN, ContainerSignature.detect(ByteArray(0)))
        assertEquals(ContainerKind.UNKNOWN, ContainerSignature.detect(null))
    }

    @Test
    fun `short mp4 header without repeated ts sync stays unknown`() {
        // One sync byte alone is not enough evidence for MPEG-TS.
        val singleSync = ByteArray(189)
        singleSync[0] = 0x47.toByte()
        assertEquals(ContainerKind.UNKNOWN, ContainerSignature.detect(singleSync))
    }

    @Test
    fun `recognized containers also pass the existing discovery signature check`() {
        assertTrue(FormatSignature.hasKnownSignature(mp4Header()))
        assertTrue(FormatSignature.hasKnownSignature(ebmlWithDocType("webm")))
        assertTrue(FormatSignature.hasKnownSignature("OggS".toByteArray()))
        assertTrue(FormatSignature.hasKnownSignature("ID3".toByteArray()))
        assertTrue(FormatSignature.hasKnownSignature("RIFF\u0000\u0000\u0000\u0000WAVE".toByteArray()))
        // MPEG-TS is intentionally outside the discovery signature set (probe path).
        assertFalse(FormatSignature.hasKnownSignature(tsHeader()))
    }
}
