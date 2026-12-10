package com.hyperdm.media.discovery

/**
 * Format signature checks for the bounded probe path. An inferred candidate is confirmed by a
 * probe only when the returned content type identifies supported media **or** the first bytes
 * match a known media container/manifest signature (ARCHITECTURE.md: content type and format
 * signature bytes are validated; HTML, a filename extension, or HTTP success alone are
 * insufficient). Manifest stream-eligibility analysis (HLS/DASH parsing) is a later stage.
 */
object FormatSignature {

    private const val MP4_FTYP_OFFSET = 4
    private val EBML_MAGIC = byteArrayOf(0x1A.toByte(), 0x45.toByte(), 0xDF.toByte(), 0xA3.toByte())
    private val OGG_MAGIC = "OggS".toByteArray()
    private val MP3_ID3_MAGIC = "ID3".toByteArray()
    private val RIFF_MAGIC = "RIFF".toByteArray()
    private val WAVE_MAGIC = "WAVE".toByteArray()
    private val HLS_MARKER = "#EXTM3U".toByteArray()
    private val DASH_MARKER = "<MPD".toByteArray()

    /**
     * True when the response looks like supported media: either the content type is a media type,
     * or the leading bytes match a known container or manifest signature (does not itself decide
     * download eligibility — that requires the manifest/eligibility stage).
     */
    fun looksLikeSupportedMedia(contentType: String?, bytes: ByteArray?): Boolean {
        val base = contentType?.substringBefore(';')?.trim()?.lowercase()
        if (base != null && (base.startsWith("video/") || base.startsWith("audio/"))) return true
        if (base == "application/vnd.apple.mpegurl" || base == "application/x-mpegurl" ||
            base == "application/dash+xml"
        ) {
            return true
        }
        return bytes != null && hasKnownSignature(bytes)
    }

    /**
     * True when the response is a manifest (HLS/DASH) rather than direct media. A manifest is
     * supported but is not confirmation: stream eligibility still has to be parsed before a
     * download is offered.
     */
    fun looksLikeManifest(contentType: String?, bytes: ByteArray?): Boolean {
        val base = contentType?.substringBefore(';')?.trim()?.lowercase()
        if (base == "application/vnd.apple.mpegurl" || base == "application/x-mpegurl" ||
            base == "application/dash+xml"
        ) {
            return true
        }
        if (bytes == null) return false
        return startsAt(bytes, HLS_MARKER) || containsAscii(bytes, DASH_MARKER)
    }

    /** True when [bytes] begins with a recognizable media container or manifest signature. */
    fun hasKnownSignature(bytes: ByteArray): Boolean {
        if (bytes.size >= 12 && at(bytes, MP4_FTYP_OFFSET, "ftyp".toByteArray())) return true
        if (startsAt(bytes, EBML_MAGIC)) return true // webm / mkv
        if (startsAt(bytes, OGG_MAGIC)) return true
        if (startsAt(bytes, MP3_ID3_MAGIC)) return true
        if (bytes.size >= 12 && startsAt(bytes, RIFF_MAGIC) && at(bytes, 8, WAVE_MAGIC)) return true
        if (startsAt(bytes, HLS_MARKER)) return true
        if (containsAscii(bytes, DASH_MARKER)) return true
        return false
    }

    private fun startsAt(bytes: ByteArray, magic: ByteArray): Boolean = at(bytes, 0, magic)

    private fun at(bytes: ByteArray, offset: Int, magic: ByteArray): Boolean {
        if (offset + magic.size > bytes.size) return false
        for (k in magic.indices) if (bytes[offset + k] != magic[k]) return false
        return true
    }

    private fun containsAscii(bytes: ByteArray, marker: ByteArray): Boolean {
        if (bytes.size < marker.size) return false
        for (start in 0..bytes.size - marker.size) {
            var ok = true
            for (k in marker.indices) {
                if (bytes[start + k] != marker[k]) {
                    ok = false
                    break
                }
            }
            if (ok) return true
        }
        return false
    }
}
