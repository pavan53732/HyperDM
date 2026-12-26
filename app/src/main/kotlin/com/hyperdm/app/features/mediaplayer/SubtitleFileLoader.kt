package com.hyperdm.app.features.mediaplayer

/**
 * Turns an external subtitle file into UTF-8 WebVTT for Media3 (2.12.6).
 *
 * Media3's text renderer consumes WebVTT natively, so SRT/SSA/ASS files are converted first
 * through [SubtitleCodec] rather than pulling a second parser into the player. The conversion is
 * pure, which keeps it testable without a phone.
 *
 * Nothing here logs or returns the file path: subtitle file names can carry site tokens.
 */
object SubtitleFileLoader {

    /**
     * Decodes [bytes] using the user's forced encoding (or autodetection), detects the format and
     * returns WebVTT text ready for Media3.
     *
     * Returns null when the file holds no usable cues, so the caller can report a read failure
     * instead of attaching an empty track that silently shows nothing.
     */
    fun toWebVtt(
        bytes: ByteArray,
        fileName: String,
        forced: SubtitleEncoding = SubtitleEncoding.AUTO,
        offsetMs: Long = 0L,
    ): Conversion? {
        if (bytes.isEmpty()) return null
        val decoded = SubtitleCodec.decode(bytes, forced)
        val format = SubtitleCodec.detectFormat(fileName, decoded.text)
        val webVtt = runCatching {
            SubtitleCodec.toWebVtt(decoded.text, format, offsetMs)
        }.getOrNull() ?: return null
        if (SubtitleCodec.countCues(webVtt) <= 0) return null
        return Conversion(
            webVtt = webVtt,
            format = format,
            passThrough = format == SubtitleFormat.WEBVTT,
        )
    }

    /** Result of a successful conversion. [passThrough] tells the caller nothing was rewritten. */
    data class Conversion(
        val webVtt: String,
        val format: SubtitleFormat,
        val passThrough: Boolean,
    )
}
