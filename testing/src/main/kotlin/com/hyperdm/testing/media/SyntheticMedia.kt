package com.hyperdm.testing.media

import java.io.ByteArrayOutputStream
import java.util.Random

/**
 * Deterministic synthetic media generated entirely in code.
 *
 * No real media files, credentials, or signed URLs are ever produced. Every byte is
 * derived from fixed seeds so tests can rely on stable output across runs.
 *
 * Formats:
 *  - [wav]: a structurally valid RIFF/WAVE PCM audio file (sine tone).
 *  - [gif]: a structurally valid animated GIF89a (procedural frames, LZW-compressed).
 *  - HLS: master/media playlists plus opaque segment payloads used to exercise
 *    manifest/segment cases (downloaded, blocked, starved).
 *
 * Playable video codecs (H.264/VP9) are deliberately out of scope here: encoding them
 * requires an encoder pipeline. The fixture server additionally serves the tiny
 * pre-existing 3s MP4 asset (`media.mp4`) as the playable clip endpoint. See
 * `testing/README.md` for what each format is for.
 */
object SyntheticMedia {

    // ---------------------------------------------------------------------
    // WAV (RIFF / PCM)
    // ---------------------------------------------------------------------

    /**
     * Builds a little-endian RIFF/WAVE file with [seconds] of a [frequencyHz] sine
     * tone at [sampleRate] Hz, 16-bit PCM, mono.
     */
    fun wav(
        seconds: Double = 1.0,
        sampleRate: Int = 8000,
        frequencyHz: Int = 440,
    ): ByteArray {
        require(seconds > 0.0 && seconds <= 60.0) { "seconds must be in (0, 60]" }
        require(sampleRate > 0)
        require(frequencyHz > 0 && frequencyHz < sampleRate / 2) {
            "frequency must satisfy 0 < f < sampleRate/2"
        }

        val channels = 1
        val bitsPerSample = 16
        val blockAlign = channels * bitsPerSample / 8
        val byteRate = sampleRate * blockAlign
        val sampleCount = (seconds * sampleRate).toInt()
        val dataLen = sampleCount * blockAlign

        val out = ByteArrayOutputStream()
        fun writeAscii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        fun writeLe32(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        fun writeLe16(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }

        writeAscii("RIFF")
        writeLe32(36 + dataLen)
        writeAscii("WAVE")
        writeAscii("fmt ")
        writeLe32(16)                     // fmt chunk size
        writeLe16(1)                      // PCM
        writeLe16(channels)
        writeLe32(sampleRate)
        writeLe32(byteRate)
        writeLe16(blockAlign)
        writeLe16(bitsPerSample)
        writeAscii("data")
        writeLe32(dataLen)

        val twoPiF = 2.0 * Math.PI * frequencyHz
        for (i in 0 until sampleCount) {
            val t = i.toDouble() / sampleRate
            val sample = (0.3 * Math.sin(twoPiF * t) * 32767.0).toInt()
            writeLe16(sample)
        }
        return out.toByteArray()
    }

    // ---------------------------------------------------------------------
    // GIF89a
    // ---------------------------------------------------------------------

    private val DEFAULT_PALETTE = intArrayOf(
        0x101010, 0xE8E8E8, 0xCC3333, 0x33AA66,
        0x3355CC, 0xEECC33, 0xAA66CC, 0x33CCCC,
    )

    /**
     * Builds an animated GIF89a with [frames] procedural frames. The first frame is a
     * dark gradient; subsequent frames move a light square across it, giving the file
     * a visible, verifiable animation.
     */
    fun gif(
        width: Int = 64,
        height: Int = 64,
        frames: Int = 2,
        palette: IntArray = DEFAULT_PALETTE,
    ): ByteArray {
        require(width in 1..512 && height in 1..512)
        require(frames in 1..64)
        require(palette.size == 8) { "palette must have exactly 8 RGB entries" }

        val out = ByteArrayOutputStream()
        fun u8(v: Int) = out.write(v and 0xFF)
        fun le16(v: Int) {
            u8(v); u8(v ushr 8)
        }

        // Header.
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        le16(width); le16(height)
        // Packed: GCT flag=1, color resolution=3, sort=0, GCT size=3 (2^3=8).
        u8(0x80 or 0x30 or 0x07)
        u8(0) // background color index
        u8(0) // pixel aspect ratio
        for (rgb in palette) {
            u8((rgb ushr 16) and 0xFF); u8((rgb ushr 8) and 0xFF); u8(rgb and 0xFF)
        }

        // Netscape looping extension (loop forever).
        u8(0x21); u8(0xFF); u8(0x0B)
        out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        u8(0x03); u8(0x01); le16(0); u8(0x00)

        for (frame in 0 until frames) {
            // Graphic control extension: no disposal, no transparency, 10/100s delay.
            u8(0x21); u8(0xF9); u8(0x04)
            u8(0x00); le16(10); u8(0x00); u8(0x00)

            // Image descriptor: no local color table, no interlace.
            u8(0x2C); le16(0); le16(0); le16(width); le16(height); u8(0x00)

            val indices = frameIndices(width, height, frames, frame)
            val compressed = lzwEncode(indices, 2)

            u8(2) // LZW minimum code size
            var pos = 0
            while (pos < compressed.size) {
                val chunk = minOf(255, compressed.size - pos)
                u8(chunk)
                out.write(compressed, pos, chunk)
                pos += chunk
            }
            u8(0x00) // end of sub-blocks
        }
        u8(0x3B) // trailer
        return out.toByteArray()
    }

    private fun frameIndices(width: Int, height: Int, frames: Int, frame: Int): ByteArray {
        val indices = ByteArray(width * height)
        val block = maxOf(4, width / 8)
        val step = (width - block) / maxOf(1, frames - 1)
        val x0 = if (frames == 1) 0 else frame * step
        for (y in 0 until height) {
            val vert = (255 * y) / maxOf(1, height - 1) // vertical gradient 0..255
            for (x in 0 until width) {
                var color = if (vert < 128) 0 else 1
                // Moving square in the light color.
                if (x >= x0 && x < x0 + block && y >= height / 4 && y < 3 * height / 4) {
                    color = 4
                }
                indices[y * width + x] = color.toByte()
            }
        }
        return indices
    }

    /**
     * LZW-encodes an indexed image for GIF, returning sub-block payload bytes (no
     * length prefixes, no terminator).
     */
    private fun lzwEncode(indices: ByteArray, minCodeSize: Int): ByteArray {
        val clearCode = 1 shl minCodeSize
        val endCode = clearCode + 1
        var nextCode = endCode + 1
        val dictionary = HashMap<String, Int>()
        var codeWidth = minCodeSize + 1
        var limit = 1 shl codeWidth

        val emitted = ArrayList<Pair<Int, Int>>() // (code, width at emission time)
        val addEntry: (String) -> Unit = { key ->
            if (nextCode < 4096) {
                dictionary[key] = nextCode
                nextCode++
                if (nextCode >= limit && codeWidth < 12) {
                    codeWidth++
                    limit = 1 shl codeWidth
                }
            }
        }

        emitted.add(clearCode to codeWidth)
        var current = ""
        for (i in indices.indices) {
            val k = indices[i].toInt() and 0xFF
            val candidate = current + k.toChar()
            if (dictionary.containsKey(candidate)) {
                current = candidate
            } else {
                emitted.add(
                    if (current.isEmpty()) k to codeWidth else (dictionary.getValue(current) to codeWidth)
                )
                if (nextCode < 4096) {
                    addEntry(candidate)
                } else {
                    // Dictionary full: clear and restart.
                    emitted.add(clearCode to codeWidth)
                    dictionary.clear()
                    nextCode = endCode + 1
                    codeWidth = minCodeSize + 1
                    limit = 1 shl codeWidth
                }
                current = k.toChar().toString()
            }
        }
        if (current.isNotEmpty()) {
            emitted.add(
                if (current.length == 1) current[0].code to codeWidth
                else dictionary.getValue(current) to codeWidth
            )
        }
        emitted.add(endCode to codeWidth)
        return packBits(emitted)
    }

    private fun packBits(codes: List<Pair<Int, Int>>): ByteArray {
        val out = ByteArrayOutputStream()
        var acc = 0L
        var nbits = 0
        for ((code, width) in codes) {
            acc = acc or ((code.toLong() and ((1L shl width) - 1)) shl nbits)
            nbits += width
            while (nbits >= 8) {
                out.write((acc and 0xFF).toInt())
                acc = acc ushr 8
                nbits -= 8
            }
        }
        if (nbits > 0) out.write((acc and 0xFF).toInt())
        return out.toByteArray()
    }

    // ---------------------------------------------------------------------
    // HLS (manifest + segments)
    // ---------------------------------------------------------------------

    /** Master playlist referencing the media playlist [mediaPlaylistName]. */
    fun hlsMasterPlaylist(mediaPlaylistName: String = "index.m3u8"): String = """
        |#EXTM3U
        |#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,CODECS="avc1.42c01e,mp4a.40.2"
        |$mediaPlaylistName
        |""".trimMargin()

    /** Media playlist with [segmentCount] segments and an ENDLIST marker (finite). */
    fun hlsMediaPlaylist(segmentCount: Int = 5): String {
        require(segmentCount in 1..64)
        val sb = StringBuilder()
        sb.append("#EXTM3U\n")
        sb.append("#EXT-X-VERSION:3\n")
        sb.append("#EXT-X-TARGETDURATION:2\n")
        sb.append("#EXT-X-MEDIA-SEQUENCE:0\n")
        for (i in 0 until segmentCount) {
            sb.append("#EXTINF:2.0,\n")
            sb.append("seg-").append(i).append(".ts\n")
        }
        sb.append("#EXT-X-ENDLIST\n")
        return sb.toString()
    }

    /** Opaque, deterministic TS-shaped segment payload (48 KiB, marker-prefixed). */
    fun segment(index: Int): ByteArray {
        require(index in 0..255)
        val rng = Random(0x5EEDL xor index.toLong())
        val size = 48 * 1024
        val bytes = ByteArray(size)
        rng.nextBytes(bytes)
        // Marker so tests can identify synthetic segments without parsing TS.
        // Written after randomization so it is not overwritten.
        val marker = "HDMFSEG".toByteArray(Charsets.US_ASCII)
        marker.copyInto(bytes, 0, 0, marker.size)
        bytes[8] = index.toByte()
        bytes[9] = (index ushr 8).toByte()
        bytes[10] = (index ushr 16).toByte()
        bytes[11] = (index ushr 24).toByte()
        return bytes
    }

    const val HLS_CONTENT_TYPE = "application/vnd.apple.mpegurl"
    const val SEGMENT_CONTENT_TYPE = "video/mp2t"

    // ---------------------------------------------------------------------
    // Self-check
    // ---------------------------------------------------------------------

    /**
     * Structural sanity checks for the generated formats. Returns an empty list when
     * everything looks well-formed. Usable from a JVM unit test or a `main` probe.
     */
    fun verify(): List<String> {
        val problems = mutableListOf<String>()

        val w = wav()
        if (w.size < 44 || String(w, 0, 4, Charsets.US_ASCII) != "RIFF" ||
            String(w, 8, 4, Charsets.US_ASCII) != "WAVE"
        ) {
            problems += "WAV header invalid (size=${w.size})"
        }

        val g = gif()
        if (g.size < 16 || String(g, 0, 6, Charsets.US_ASCII) != "GIF89a") {
            problems += "GIF header invalid (size=${g.size})"
        } else if (g.last() != 0x3B.toByte()) {
            problems += "GIF trailer missing"
        }

        val master = hlsMasterPlaylist()
        if (!master.startsWith("#EXTM3U")) problems += "HLS master missing #EXTM3U"
        val media = hlsMediaPlaylist()
        if (!media.startsWith("#EXTM3U") || "EXT-X-ENDLIST" !in media) {
            problems += "HLS media playlist missing marker/ENDLIST"
        }
        val seg = segment(0)
        if (seg.size != 48 * 1024 || seg[0] != 'H'.code.toByte()) {
            problems += "HLS segment shape wrong"
        }
        return problems
    }
}
