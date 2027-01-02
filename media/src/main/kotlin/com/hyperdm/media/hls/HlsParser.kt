package com.hyperdm.media.hls

import java.net.URI
import java.net.URISyntaxException
import kotlin.math.roundToLong

/**
 * Pure, line-based HLS playlist parser (RFC 8216). It produces a syntactic model only;
 * authorization is applied separately by [HlsAnalyzer]. Relative references are resolved
 * against the playlist's own URI. Malformed content is rejected with a typed
 * [HlsRejectedException]; unknown tags are ignored per the RFC.
 */
object HlsParser {

    /**
     * Parses a master playlist. [uri] is the absolute URI the text was fetched from, used to
     * resolve variant/rendition references; when null, every reference must be absolute.
     */
    fun parseMaster(text: String, uri: String? = null): HlsMasterPlaylist {
        val lines = normalize(text)
        var i = 0
        while (i < lines.size && lines[i].isBlank()) i++
        if (i >= lines.size) throw reject(HlsRejectionReason.NOT_HLS, "empty playlist")
        if (!lines[i].trim().startsWith(SIGNATURE)) {
            throw reject(HlsRejectionReason.NOT_HLS, "missing #EXTM3U header")
        }
        i++

        var version: Int? = null
        var independentSegments = false
        val variants = mutableListOf<HlsVariant>()
        val renditions = mutableListOf<HlsRendition>()
        val sessionKeys = mutableListOf<HlsKeyInfo>()
        var pendingStreamInf: Map<String, String>? = null

        while (i < lines.size) {
            val line = lines[i].trim()
            i++
            if (line.isEmpty() || line == SIGNATURE) continue

            if (line.startsWith("#")) {
                when {
                    line.startsWith("#EXT-X-STREAM-INF:") -> {
                        if (pendingStreamInf != null) {
                            throw reject(HlsRejectionReason.MALFORMED, "STREAM-INF is not followed by a URI")
                        }
                        pendingStreamInf = attributeList(line.removePrefix("#EXT-X-STREAM-INF:"))
                    }

                    line == "#EXT-X-INDEPENDENT-SEGMENTS" -> independentSegments = true

                    line.startsWith("#EXT-X-MEDIA:") -> {
                        renditions += rendition(attributeList(line.removePrefix("#EXT-X-MEDIA:")), uri)
                    }

                    line.startsWith("#EXT-X-SESSION-KEY:") -> {
                        sessionKeys += keyInfo(attributeList(line.removePrefix("#EXT-X-SESSION-KEY:")), uri)
                    }

                    line.startsWith("#EXT-X-VERSION:") -> {
                        version = intValue(line.removePrefix("#EXT-X-VERSION:"), "EXT-X-VERSION")
                    }
                    // All other tags and comments are ignored.
                }
            } else {
                val attrs = pendingStreamInf
                    ?: throw reject(HlsRejectionReason.MALFORMED, "URI line appears outside a STREAM-INF")
                variants += variant(attrs, resolve(uri, line, "variant URI"))
                pendingStreamInf = null
            }
        }

        if (pendingStreamInf != null) {
            throw reject(HlsRejectionReason.MALFORMED, "STREAM-INF is not followed by a URI")
        }
        return HlsMasterPlaylist(uri, version, variants, renditions, sessionKeys, independentSegments)
    }

    /**
     * Parses a media playlist. [uri] is the absolute URI the text was fetched from, used to
     * resolve segment/init/key references; when null, every reference must be absolute.
     * A playlist with no `#EXT-X-ENDLIST` is live (kept in the model; see [HlsAnalyzer]).
     */
    fun parseMedia(text: String, uri: String? = null): HlsMediaPlaylist {
        val lines = normalize(text)
        var i = 0
        while (i < lines.size && lines[i].isBlank()) i++
        if (i >= lines.size) throw reject(HlsRejectionReason.NOT_HLS, "empty playlist")
        if (!lines[i].trim().startsWith(SIGNATURE)) {
            throw reject(HlsRejectionReason.NOT_HLS, "missing #EXTM3U header")
        }
        i++

        var version: Int? = null
        var targetDuration: Double? = null
        var mediaSequence: Long = 0L
        var playlistType: String? = null
        var endList = false
        var initSegment: HlsInitSegment? = null

        val segments = mutableListOf<HlsSegment>()
        val keys = mutableListOf<HlsKeyInfo>()
        var currentKey: HlsKeyInfo? = null

        var pendingExtInf: Double? = null
        var pendingByteRange: HlsByteRange? = null
        var pendingDiscontinuity = false
        var lastRangeEnd = 0L

        while (i < lines.size) {
            val line = lines[i].trim()
            i++
            if (line.isEmpty() || line == SIGNATURE) continue

            if (line.startsWith("#")) {
                when {
                    line.startsWith("#EXT-X-STREAM-INF") -> {
                        throw reject(HlsRejectionReason.MALFORMED, "media playlist contains a STREAM-INF tag")
                    }

                    line.startsWith("#EXT-X-TARGETDURATION:") -> {
                        val value = line.removePrefix("#EXT-X-TARGETDURATION:").trim().toDoubleOrNull()
                        if (value == null || value <= 0.0) {
                            throw reject(HlsRejectionReason.MALFORMED, "TARGETDURATION must be a positive number")
                        }
                        targetDuration = value
                    }

                    line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                        mediaSequence = longValue(line.removePrefix("#EXT-X-MEDIA-SEQUENCE:"), "MEDIA-SEQUENCE")
                    }

                    line.startsWith("#EXT-X-PLAYLIST-TYPE:") -> {
                        val value = line.removePrefix("#EXT-X-PLAYLIST-TYPE:").trim().uppercase()
                        if (value != "EVENT" && value != "VOD") {
                            throw reject(HlsRejectionReason.MALFORMED, "PLAYLIST-TYPE must be EVENT or VOD")
                        }
                        playlistType = value
                    }

                    line == "#EXT-X-ENDLIST" -> endList = true

                    line.startsWith("#EXT-X-KEY:") -> {
                        val key = keyInfo(attributeList(line.removePrefix("#EXT-X-KEY:")), uri)
                        currentKey = key.takeIf { it.method != "NONE" }
                        if (key.method != "NONE" && keys.none { it == key }) keys += key
                    }

                    line.startsWith("#EXT-X-MAP:") -> {
                        val attrs = attributeList(line.removePrefix("#EXT-X-MAP:"))
                        val mapUri = attrs["URI"]
                            ?: throw reject(HlsRejectionReason.MALFORMED, "MAP is missing its URI attribute")
                        initSegment = HlsInitSegment(
                            uri = resolve(uri, mapUri, "MAP URI"),
                            byteRange = attrs["BYTERANGE"]?.let { byteRange(it) },
                            key = currentKey,
                        )
                    }

                    line.startsWith("#EXTINF:") -> {
                        if (pendingExtInf != null) {
                            throw reject(HlsRejectionReason.MALFORMED, "EXTINF without a segment URI")
                        }
                        val seconds = line.removePrefix("#EXTINF:").substringBefore(',')
                            .trim().toDoubleOrNull()
                        if (seconds == null || seconds < 0.0) {
                            throw reject(HlsRejectionReason.MALFORMED, "EXTINF duration must be a non-negative number")
                        }
                        pendingExtInf = seconds
                    }

                    line.startsWith("#EXT-X-BYTERANGE:") -> {
                        pendingByteRange = byteRange(line.removePrefix("#EXT-X-BYTERANGE:"))
                    }

                    line == "#EXT-X-DISCONTINUITY" -> pendingDiscontinuity = true
                    // All other tags, comments, and date/time metadata are ignored.
                }
            } else {
                val duration = pendingExtInf
                    ?: throw reject(HlsRejectionReason.MALFORMED, "segment URI appears without a preceding EXTINF")
                val range = pendingByteRange
                val offset = range?.offset ?: if (range != null) lastRangeEnd else null
                if (range != null && offset != null) {
                    lastRangeEnd = offset + range.length
                    if (offset < 0) throw reject(HlsRejectionReason.MALFORMED, "BYTERANGE has a negative offset")
                }
                segments += HlsSegment(
                    index = segments.size,
                    uri = resolve(uri, line, "segment URI"),
                    durationMs = (duration * 1000.0).roundToLong(),
                    byteRange = range?.copy(offset = offset),
                    discontinuity = pendingDiscontinuity,
                    key = currentKey,
                )
                pendingExtInf = null
                pendingByteRange = null
                pendingDiscontinuity = false
            }
        }

        if (pendingExtInf != null) {
            throw reject(HlsRejectionReason.MALFORMED, "EXTINF is not followed by a segment URI")
        }
        if (targetDuration == null) {
            throw reject(HlsRejectionReason.MALFORMED, "missing #EXT-X-TARGETDURATION")
        }
        if (segments.isEmpty() && endList) {
            throw reject(HlsRejectionReason.EMPTY_PLAYLIST, "finite playlist contains no segments")
        }
        return HlsMediaPlaylist(
            uri = uri,
            version = version,
            targetDurationSec = targetDuration,
            mediaSequence = mediaSequence,
            playlistType = playlistType,
            segments = segments,
            initSegment = initSegment,
            keys = keys,
            endList = endList,
        )
    }

    // ------------------------------------------------------------------ internals

    private fun variant(attrs: Map<String, String>, uri: String): HlsVariant {
        val bandwidth = attrs["BANDWIDTH"]?.trim()?.toLongOrNull()
            ?: throw reject(HlsRejectionReason.MALFORMED, "STREAM-INF is missing a numeric BANDWIDTH")
        var width: Int? = null
        var height: Int? = null
        attrs["RESOLUTION"]?.trim()?.takeIf { it.isNotEmpty() }?.let { res ->
            val parts = res.split('x')
            if (parts.size != 2) {
                throw reject(HlsRejectionReason.MALFORMED, "RESOLUTION must be WIDTHxHEIGHT")
            }
            width = parts[0].trim().toIntOrNull()
                ?: throw reject(HlsRejectionReason.MALFORMED, "RESOLUTION width must be an integer")
            height = parts[1].trim().toIntOrNull()
                ?: throw reject(HlsRejectionReason.MALFORMED, "RESOLUTION height must be an integer")
        }
        return HlsVariant(
            uri = uri,
            bandwidth = bandwidth,
            averageBandwidth = attrs["AVERAGE-BANDWIDTH"]?.trim()?.toLongOrNull(),
            resolutionWidth = width,
            resolutionHeight = height,
            codecs = attrs["CODECS"],
            frameRate = attrs["FRAME-RATE"]?.trim()?.toDoubleOrNull(),
            audioGroup = attrs["AUDIO"],
            score = attrs["SCORE"]?.trim()?.toDoubleOrNull(),
        )
    }

    private fun rendition(attrs: Map<String, String>, base: String?): HlsRendition {
        val type = attrs["TYPE"]?.uppercase()
            ?: throw reject(HlsRejectionReason.MALFORMED, "MEDIA is missing its TYPE attribute")
        val groupId = attrs["GROUP-ID"]
            ?: throw reject(HlsRejectionReason.MALFORMED, "MEDIA is missing its GROUP-ID attribute")
        val name = attrs["NAME"]
            ?: throw reject(HlsRejectionReason.MALFORMED, "MEDIA is missing its NAME attribute")
        return HlsRendition(
            type = type,
            groupId = groupId,
            name = name,
            uri = attrs["URI"]?.let { resolve(base, it, "rendition URI") },
            language = attrs["LANGUAGE"],
            isDefault = attrs["DEFAULT"]?.equals("YES", ignoreCase = true) == true,
            autoselect = attrs["AUTOSELECT"]?.equals("YES", ignoreCase = true) == true,
            forced = attrs["FORCED"]?.equals("YES", ignoreCase = true) == true,
        )
    }

    private fun keyInfo(attrs: Map<String, String>, base: String?): HlsKeyInfo {
        val method = attrs["METHOD"]?.uppercase()
            ?: throw reject(HlsRejectionReason.MALFORMED, "KEY is missing its METHOD attribute")
        if (method != "NONE" && method != "AES-128" && method != "SAMPLE-AES") {
            throw reject(HlsRejectionReason.MALFORMED, "KEY declares an unknown METHOD")
        }
        return HlsKeyInfo(
            method = method,
            uri = attrs["URI"]?.let { resolve(base, it, "key URI") },
            iv = attrs["IV"],
            keyFormat = attrs["KEYFORMAT"],
            keyFormatVersions = attrs["KEYFORMATVERSIONS"],
        )
    }

    private fun byteRange(raw: String): HlsByteRange {
        val trimmed = raw.trim()
        val (lenPart, offPart) = trimmed.split('@', limit = 2).let { it[0] to it.getOrNull(1) }
        val length = lenPart.trim().toLongOrNull()
            ?: throw reject(HlsRejectionReason.MALFORMED, "BYTERANGE length must be an integer")
        if (length <= 0L) throw reject(HlsRejectionReason.MALFORMED, "BYTERANGE length must be positive")
        val offset = offPart?.trim()?.toLongOrNull()
        if (offPart != null && offset == null) {
            throw reject(HlsRejectionReason.MALFORMED, "BYTERANGE offset must be an integer")
        }
        if (offset != null && offset < 0L) {
            throw reject(HlsRejectionReason.MALFORMED, "BYTERANGE offset must be non-negative")
        }
        return HlsByteRange(offset = offset, length = length)
    }

    /**
     * Resolves [ref] against [base]. Absolute HTTP(S) references pass through unchanged,
     * including their query strings and fragments. A null base requires absolute references.
     */
    private fun resolve(base: String?, ref: String, what: String): String {
        if (ref.isEmpty()) throw reject(HlsRejectionReason.MALFORMED, "$what is empty")
        // Query- and fragment-only references keep the base path and replace only that part,
        // per RFC 3986 (java.net.URI does not preserve the path for these).
        if (ref.startsWith("?")) return (base ?: throw reject(HlsRejectionReason.MALFORMED, "$what is relative but the playlist URI is unknown")).substringBefore('?') + ref
        if (ref.startsWith("#")) return (base ?: throw reject(HlsRejectionReason.MALFORMED, "$what is relative but the playlist URI is unknown")).substringBefore('#') + ref
        val parsed = try {
            URI(ref)
        } catch (_: URISyntaxException) {
            throw reject(HlsRejectionReason.MALFORMED, "$what is not a valid URI")
        }
        if (parsed.isAbsolute) return ref
        val baseUri = base?.let {
            try {
                URI(it)
            } catch (_: URISyntaxException) {
                throw reject(HlsRejectionReason.MALFORMED, "playlist URI is invalid")
            }
        } ?: throw reject(HlsRejectionReason.MALFORMED, "$what is relative but the playlist URI is unknown")
        val resolved = try {
            baseUri.resolve(parsed)
        } catch (_: IllegalArgumentException) {
            throw reject(HlsRejectionReason.MALFORMED, "$what cannot be resolved")
        }
        return resolved.toString()
    }

    /** Splits a tag's attribute list into a map, honoring quoted values that contain commas. */
    private fun attributeList(raw: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        var i = 0
        while (i < raw.length) {
            while (i < raw.length && (raw[i] == ',' || raw[i].isWhitespace())) i++
            if (i >= raw.length) break
            val eq = raw.indexOf('=', i)
            if (eq < 0) {
                // Tolerate a stray token; the next attribute is not required.
                break
            }
            val name = raw.substring(i, eq).trim()
            var value: String
            var next = eq + 1
            if (next < raw.length && raw[next] == '"') {
                val close = raw.indexOf('"', next + 1)
                if (close < 0) {
                    throw reject(HlsRejectionReason.MALFORMED, "unterminated quoted attribute value")
                }
                value = raw.substring(next + 1, close)
                next = close + 1
            } else {
                val comma = raw.indexOf(',', next)
                val end = if (comma < 0) raw.length else comma
                value = raw.substring(next, end).trim()
                next = end
            }
            if (name.isNotEmpty()) out[name] = value
            i = next
        }
        return out
    }

    private fun longValue(raw: String, what: String): Long =
        raw.trim().toLongOrNull()
            ?: throw reject(HlsRejectionReason.MALFORMED, "$what must be an integer")

    private fun intValue(raw: String, what: String): Int =
        raw.trim().toIntOrNull()
            ?: throw reject(HlsRejectionReason.MALFORMED, "$what must be an integer")

    private fun normalize(text: String): List<String> {
        val noBom = text.removePrefix("\uFEFF")
        return noBom.split('\n').map { it.removeSuffix("\r") }
    }

    private fun reject(reason: HlsRejectionReason, detail: String) = HlsRejectedException(reason, detail)

    private const val SIGNATURE = "#EXTM3U"
}
