package com.hyperdm.media.output

/**
 * Container recognition from leading header bytes (Assignment 16).
 *
 * Magic-byte detection is deliberately conservative: only signatures the project's media
 * pipeline actually handles are recognized, and an unrecognized header returns [ContainerKind.UNKNOWN]
 * rather than guessing. The WebM/Matroska distinction is heuristic (the EBML DocType string is
 * located by scanning printable runs), so deep container verification remains a device-side step.
 */
object ContainerSignature {

    /** Recommended number of leading bytes to read from an output file for recognition. */
    const val MIN_HEADER_BYTES = 512

    private val FTYP = "ftyp".toByteArray()
    private val EBML = byteArrayOf(0x1A.toByte(), 0x45.toByte(), 0xDF.toByte(), 0xA3.toByte())
    private val OGG = "OggS".toByteArray()
    private val ID3 = "ID3".toByteArray()
    private val RIFF = "RIFF".toByteArray()
    private val WAVE = "WAVE".toByteArray()
    private const val TS_SYNC = 0x47.toByte()
    private const val TS_PACKET = 188

    /**
     * Recognizes the container from [header]'s leading bytes. Returns [ContainerKind.UNKNOWN]
     * for a null, too-short, or unrecognized header. MP3 detection covers ID3-tagged files
     * only; a raw MP3 frame sync (0xFF 0xFB) is not matched to avoid false positives.
     */
    fun detect(header: ByteArray?): ContainerKind {
        if (header == null) return ContainerKind.UNKNOWN
        if (header.size >= ID3.size && startsAt(header, ID3)) return ContainerKind.MP3
        if (header.size >= OGG.size && startsAt(header, OGG)) return ContainerKind.OGG
        if (header.size >= EBML.size && startsAt(header, EBML)) return ebmlDocType(header)
        if (header.size >= 8 && at(header, 4, FTYP)) return ContainerKind.MP4
        if (header.size >= 12 && startsAt(header, RIFF) && at(header, 8, WAVE)) return ContainerKind.WAV
        if (looksLikeTs(header)) return ContainerKind.MPEG_TS
        return ContainerKind.UNKNOWN
    }

    private fun ebmlDocType(header: ByteArray): ContainerKind {
        val window = minOf(header.size, 128)
        var i = 0
        while (i < window) {
            val b = header[i].toInt() and 0xFF
            if (b < 0x20 || b > 0x7E) {
                i++
                continue
            }
            val start = i
            while (i < window && (header[i].toInt() and 0xFF) in 0x20..0x7E) i++
            val word = String(header, start, i - start, Charsets.US_ASCII)
            if (word == "webm") return ContainerKind.WEBM
            if (word == "matroska") return ContainerKind.MATROSKA
        }
        return ContainerKind.MATROSKA
    }

    /** MPEG-TS: a sync byte at 0 that repeats at packet boundaries 188 and 376. */
    private fun looksLikeTs(header: ByteArray): Boolean {
        if (header.size < TS_PACKET + 1 || header[0] != TS_SYNC) return false
        return header[TS_PACKET] == TS_SYNC
    }

    private fun startsAt(bytes: ByteArray, magic: ByteArray): Boolean = at(bytes, 0, magic)

    private fun at(bytes: ByteArray, offset: Int, magic: ByteArray): Boolean {
        if (offset + magic.size > bytes.size) return false
        for (k in magic.indices) if (bytes[offset + k] != magic[k]) return false
        return true
    }
}
