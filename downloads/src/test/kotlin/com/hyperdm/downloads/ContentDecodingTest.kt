package com.hyperdm.downloads

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/** Header mapping and deflate flavour detection for [ContentDecoding]. */
class ContentDecodingTest {

    private val payload = "hyperdm-compressed-media-payload".toByteArray()

    private fun deflate(bytes: ByteArray, nowrap: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        DeflaterOutputStream(out, Deflater(Deflater.DEFAULT_COMPRESSION, nowrap)).use { it.write(bytes) }
        return out.toByteArray()
    }

    @Test
    fun `zlib wrapped deflate is detected from its two byte header`() {
        val zlib = deflate(payload, nowrap = false)
        assertThat(zlib[0].toInt() and 0x0F).isEqualTo(8)
        val decoded = ContentDecoding.deflateWrapped(ByteArrayInputStream(zlib)).use { it.readBytes() }
        assertThat(decoded).isEqualTo(payload)
    }

    @Test
    fun `raw deflate without a zlib header still decodes`() {
        val raw = deflate(payload, nowrap = true)
        val decoded = ContentDecoding.deflateWrapped(ByteArrayInputStream(raw)).use { it.readBytes() }
        assertThat(decoded).isEqualTo(payload)
    }

    @Test
    fun `body shorter than two bytes completes as empty without throwing`() {
        val decoded = ContentDecoding.deflateWrapped(ByteArrayInputStream(byteArrayOf(0x08))).use { it.readBytes() }
        assertThat(decoded).isEmpty()
    }

    @Test
    fun `absent header means identity`() {
        assertThat(ContentDecoding.encodingOf(null)).isEqualTo(ContentEncoding.IDENTITY)
    }

    @Test
    fun `blank header means identity`() {
        assertThat(ContentDecoding.encodingOf("   ")).isEqualTo(ContentEncoding.IDENTITY)
    }

    @Test
    fun `explicit identity header means identity`() {
        assertThat(ContentDecoding.encodingOf("identity")).isEqualTo(ContentEncoding.IDENTITY)
    }

    @Test
    fun `x gzip alias maps to gzip`() {
        assertThat(ContentDecoding.encodingOf("x-gzip")).isEqualTo(ContentEncoding.GZIP)
    }

    @Test
    fun `mixed case and surrounding whitespace header still maps to gzip`() {
        assertThat(ContentDecoding.encodingOf("  GZip ")).isEqualTo(ContentEncoding.GZIP)
    }

    @Test
    fun `brotli is unsupported`() {
        assertThat(ContentDecoding.encodingOf("br")).isEqualTo(ContentEncoding.UNSUPPORTED)
    }

    @Test
    fun `zstd is unsupported`() {
        assertThat(ContentDecoding.encodingOf("zstd")).isEqualTo(ContentEncoding.UNSUPPORTED)
    }
}
