package com.hyperdm.downloads

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.PushbackInputStream
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** The response payload encodings that a full transfer can decode transparently. */
internal enum class ContentEncoding { IDENTITY, GZIP, DEFLATE, UNSUPPORTED }

/**
 * Maps `Content-Encoding` values onto [ContentEncoding] and wraps compressed bodies in decoders.
 *
 * Only full (HTTP 200) bodies are decoded; byte-range resumes stay on raw identity bytes. The
 * deflate reader distinguishes zlib-wrapped streams from raw deflate with a two-byte header sniff,
 * so a multi-gigabyte body is never buffered, rewritten, or re-fetched.
 */
internal object ContentDecoding {

    /** An absent or blank header means the body is not encoded. */
    fun encodingOf(headerValue: String?): ContentEncoding {
        val token = headerValue?.trim()?.lowercase()
        return when {
            token.isNullOrEmpty() || token == "identity" -> ContentEncoding.IDENTITY
            token == "gzip" || token == "x-gzip" -> ContentEncoding.GZIP
            token == "deflate" -> ContentEncoding.DEFLATE
            else -> ContentEncoding.UNSUPPORTED
        }
    }

    /** Wraps [stream] in a decoder for [encoding]. [ContentEncoding.UNSUPPORTED] is rejected by the caller. */
    fun wrap(stream: InputStream, encoding: ContentEncoding): InputStream = when (encoding) {
        ContentEncoding.IDENTITY -> stream
        ContentEncoding.GZIP -> GZIPInputStream(stream)
        ContentEncoding.DEFLATE -> deflateWrapped(stream)
        ContentEncoding.UNSUPPORTED -> error("unsupported content encoding")
    }

    /**
     * Sniffs a two-byte zlib header to choose zlib-wrapped or raw deflate. The consumed bytes are
     * pushed back, and a body shorter than the header completes as an empty stream instead of failing.
     */
    fun deflateWrapped(raw: InputStream): InputStream {
        val pushback = PushbackInputStream(BufferedInputStream(raw), 2)
        val header = ByteArray(2)
        var read = 0
        while (read < header.size) {
            val count = pushback.read(header, read, header.size - read)
            if (count < 0) break
            read += count
        }
        if (read < header.size) return ByteArrayInputStream(ByteArray(0))
        pushback.unread(header, 0, header.size)
        val zlibWrapped = isZlibHeader(header[0], header[1])
        return InflaterInputStream(pushback, Inflater(!zlibWrapped))
    }

    /** RFC 1950 check: the method is deflate and the 16-bit header is a multiple of 31. */
    private fun isZlibHeader(first: Byte, second: Byte): Boolean {
        val cmf = first.toInt() and 0xFF
        val flg = second.toInt() and 0xFF
        return (cmf and 0x0F) == 8 && ((cmf shl 8) + flg) % 31 == 0
    }
}
