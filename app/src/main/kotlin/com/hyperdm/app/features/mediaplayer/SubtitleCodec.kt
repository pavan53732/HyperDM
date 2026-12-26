package com.hyperdm.app.features.mediaplayer

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale

enum class SubtitleFormat { SRT, WEBVTT, ASS, SSA }

/** Supported subtitle character encodings (2.12.6 subtitle encoding options). */
enum class SubtitleEncoding(val charsetName: String) {
    AUTO("UTF-8"),
    UTF_8("UTF-8"),
    UTF_16LE("UTF-16LE"),
    UTF_16BE("UTF-16BE"),
    UTF_32LE("UTF-32LE"),
    UTF_32BE("UTF-32BE"),
    WINDOWS_1252("windows-1252"),
    WINDOWS_1256("windows-1256"),
    WINDOWS_1251("windows-1251"),
    ISO_8859_1("ISO-8859-1"),
    SHIFT_JIS("Shift_JIS"),
    GB18030("GB18030"),
    EUC_KR("EUC-KR"),
    ;

    fun charset(): Charset = Charset.forName(charsetName)

    companion object {
        fun fromName(name: String?): SubtitleEncoding =
            entries.firstOrNull { it.name == name } ?: AUTO
    }
}

data class SubtitleDecodeResult(
    val text: String,
    val encoding: SubtitleEncoding,
    val format: SubtitleFormat,
)

/**
 * Pure-JVM subtitle encoding detection/decoding, format detection, and conversion to UTF-8
 * WebVTT with millisecond timing offset support for SRT, VTT, ASS, and SSA (2.12.6).
 */
object SubtitleCodec {

    private val ASS_OVERRIDE_BLOCK = Regex("""\{[^{}]*\}""")
    private val TIMING_LINE = Regex("""^(\S+)\s*-->\s*(\S+)(?:\s+(.*))?$""")

    fun decode(bytes: ByteArray, forced: SubtitleEncoding = SubtitleEncoding.AUTO): SubtitleDecodeResult {
        val chosen = if (forced != SubtitleEncoding.AUTO) forced else detectEncoding(bytes)
        val text = decodeWith(bytes, chosen)
        val format = detectFormat("", text)
        return SubtitleDecodeResult(text = text.removePrefix("\uFEFF"), encoding = chosen, format = format)
    }

    fun decode(bytes: ByteArray, forced: SubtitleEncoding, fileName: String): SubtitleDecodeResult {
        val chosen = if (forced != SubtitleEncoding.AUTO) forced else detectEncoding(bytes)
        val text = decodeWith(bytes, chosen).removePrefix("\uFEFF")
        return SubtitleDecodeResult(text = text, encoding = chosen, format = detectFormat(fileName, text))
    }

    /** BOM first, then strict UTF-8 validation, else Windows-1252 fallback. */
    fun detectEncoding(bytes: ByteArray): SubtitleEncoding {
        if (bytes.size >= 4) {
            if (bytes[0] == 0x00.toByte() && bytes[1] == 0x00.toByte() &&
                bytes[2] == 0xFE.toByte() && bytes[3] == 0xFF.toByte()
            ) return SubtitleEncoding.UTF_32BE
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() &&
                bytes[2] == 0x00.toByte() && bytes[3] == 0x00.toByte()
            ) return SubtitleEncoding.UTF_32LE
        }
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return SubtitleEncoding.UTF_8
        }
        if (bytes.size >= 2) {
            if (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return SubtitleEncoding.UTF_16BE
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return SubtitleEncoding.UTF_16LE
        }
        return if (isValidUtf8(bytes)) SubtitleEncoding.UTF_8 else SubtitleEncoding.WINDOWS_1252
    }

    fun isValidUtf8(bytes: ByteArray): Boolean = try {
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        decoder.decode(ByteBuffer.wrap(bytes))
        true
    } catch (_: CharacterCodingException) {
        false
    }

    private fun decodeWith(bytes: ByteArray, encoding: SubtitleEncoding): String {
        when (encoding) {
            SubtitleEncoding.UTF_32BE -> return decodeUtf32(bytes, bigEndian = true)
            SubtitleEncoding.UTF_32LE -> return decodeUtf32(bytes, bigEndian = false)
            else -> Unit
        }
        val bomLength = when (encoding) {
            SubtitleEncoding.UTF_8 ->
                if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) 3 else 0
            SubtitleEncoding.UTF_16LE ->
                if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) 2 else 0
            SubtitleEncoding.UTF_16BE ->
                if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) 2 else 0
            else -> 0
        }
        val body = if (bomLength > 0) bytes.copyOfRange(bomLength, bytes.size) else bytes
        val decoder = encoding.charset().newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        return try {
            decoder.decode(ByteBuffer.wrap(body)).toString()
        } catch (_: CharacterCodingException) {
            String(body, encoding.charset())
        }
    }

    private fun decodeUtf32(bytes: ByteArray, bigEndian: Boolean): String {
        var offset = 0
        if (bytes.size >= 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            if ((bigEndian && b0 == 0 && b1 == 0 && b2 == 0xFE && b3 == 0xFF) ||
                (!bigEndian && b0 == 0xFF && b1 == 0xFE && b2 == 0 && b3 == 0)
            ) offset = 4
        }
        val sb = StringBuilder(bytes.size / 4)
        while (offset + 3 < bytes.size) {
            val cp = if (bigEndian) {
                ((bytes[offset].toInt() and 0xFF) shl 24) or
                    ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                    ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                    (bytes[offset + 3].toInt() and 0xFF)
            } else {
                ((bytes[offset + 3].toInt() and 0xFF) shl 24) or
                    ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                    ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                    (bytes[offset].toInt() and 0xFF)
            }
            if (Character.isValidCodePoint(cp)) sb.appendCodePoint(cp) else sb.append('�')
            offset += 4
        }
        return sb.toString()
    }

    /** Detects subtitle format from content first, falling back to file extension. */
    fun detectFormat(fileName: String, content: String): SubtitleFormat {
        val sample = content.removePrefix("\uFEFF").trimStart().take(8192)
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (sample.startsWith("WEBVTT", ignoreCase = false)) return SubtitleFormat.WEBVTT
        val upper = sample.uppercase(Locale.ROOT)
        if (upper.contains("[SCRIPT INFO]") || upper.contains("[EVENTS]") || upper.contains("\nDIALOGUE:") || upper.startsWith("DIALOGUE:")) {
            val v4Plain = upper.contains("SCRIPTTYPE: V4.00\r") || upper.contains("SCRIPTTYPE: V4.00\n") ||
                upper.contains("SCRIPTTYPE: V4.00") && !upper.contains("V4.00+")
            return if (v4Plain || ext == "ssa") SubtitleFormat.SSA else SubtitleFormat.ASS
        }
        if (ext == "ass") return SubtitleFormat.ASS
        if (ext == "ssa") return SubtitleFormat.SSA
        if (ext == "vtt") return SubtitleFormat.WEBVTT
        if (sample.contains("-->")) {
            val timing = sample.lineSequence().firstOrNull { "-->" in it }.orEmpty()
            val leftTime = timing.substringBefore("-->").trim()
            if ('.' in leftTime && ',' !in leftTime) return SubtitleFormat.WEBVTT
            return SubtitleFormat.SRT
        }
        return SubtitleFormat.SRT
    }

    /** Converts decoded subtitle text to UTF-8 WebVTT, applying [offsetMs] and clamping at 0. */
    fun toWebVtt(content: String, format: SubtitleFormat, offsetMs: Long = 0L): String = when (format) {
        SubtitleFormat.SRT -> srtToWebVtt(content, offsetMs)
        SubtitleFormat.ASS, SubtitleFormat.SSA -> assToWebVtt(content, offsetMs)
        SubtitleFormat.WEBVTT -> shiftWebVtt(content, offsetMs)
    }

    fun srtToWebVtt(content: String, offsetMs: Long = 0L): String {
        val normalized = content.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val blocks = normalized.trim().split(Regex("\n[ \t]*\n+"))
        val out = StringBuilder("WEBVTT\n\n")
        for (block in blocks) {
            val lines = block.lines().map { it.trimEnd() }
            val timingIndex = lines.indexOfFirst { "-->" in it }
            if (timingIndex < 0) continue
            val timing = parseTimingLine(lines[timingIndex]) ?: continue
            val (startMs, endMs) = shiftPair(timing.first, timing.second, offsetMs) ?: continue
            val payload = lines.drop(timingIndex + 1).filter { it.isNotBlank() }
            if (payload.isEmpty()) continue
            out.append(formatVttTime(startMs)).append(" --> ").append(formatVttTime(endMs)).append('\n')
            payload.forEach { out.append(stripAssTags(it)).append('\n') }
            out.append('\n')
        }
        return out.toString()
    }

    fun assToWebVtt(content: String, offsetMs: Long = 0L): String {
        val normalized = content.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val out = StringBuilder("WEBVTT\n\n")
        for (rawLine in normalized.lines()) {
            val line = rawLine.trimStart()
            if (!line.startsWith("Dialogue:", ignoreCase = true)) continue
            val payload = line.substringAfter(':').trimStart()
            val fields = payload.split(',', limit = 10)
            if (fields.size < 10) continue
            val startMs = parseAssTimeMs(fields[1].trim()) ?: continue
            val endMs = parseAssTimeMs(fields[2].trim()) ?: continue
            val pair = shiftPair(startMs, endMs, offsetMs) ?: continue
            val text = cleanAssText(fields[9])
            if (text.isBlank()) continue
            out.append(formatVttTime(pair.first)).append(" --> ").append(formatVttTime(pair.second)).append('\n')
            out.append(text).append("\n\n")
        }
        return out.toString()
    }

    fun shiftWebVtt(content: String, offsetMs: Long = 0L): String {
        val lines = content.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').lines().toMutableList()
        val out = StringBuilder("WEBVTT\n\n")
        var started = false
        var skipCueBody = false
        for (line in lines) {
            if (!started) {
                if (line.trim().startsWith("WEBVTT")) { started = true; continue }
                if (line.isBlank()) continue
                started = true
            }
            if (skipCueBody) {
                if (line.isBlank()) {
                    skipCueBody = false
                    out.append('\n')
                }
                continue
            }
            if ("-->" in line) {
                val parsed = parseTimingLine(line)
                if (parsed != null) {
                    val pair = shiftPair(parsed.first, parsed.second, offsetMs)
                    if (pair == null) {
                        skipCueBody = true
                        continue
                    }
                    val rest = line.substringAfter("-->").trim().split(Regex("\\s+")).drop(1)
                    val suffix = if (rest.isNotEmpty()) " " + rest.joinToString(" ") else ""
                    out.append(formatVttTime(pair.first)).append(" --> ").append(formatVttTime(pair.second)).append(suffix).append('\n')
                    continue
                }
            }
            out.append(line).append('\n')
        }
        return out.toString()
    }

    fun parseSrtTimeMs(token: String): Long? {
        val clean = token.trim()
        val parts = clean.split(':')
        return when (parts.size) {
            3 -> {
                val h = parts[0].toLongOrNull() ?: return null
                val m = parts[1].toLongOrNull() ?: return null
                val secParts = parts[2].split(',', '.')
                val s = secParts[0].toLongOrNull() ?: return null
                val ms = (secParts.getOrNull(1) ?: "0").padEnd(3, '0').take(3).toLongOrNull() ?: 0L
                (h * 3600 + m * 60 + s) * 1000 + ms
            }
            2 -> {
                val m = parts[0].toLongOrNull() ?: return null
                val secParts = parts[1].split(',', '.')
                val s = secParts[0].toLongOrNull() ?: return null
                val ms = (secParts.getOrNull(1) ?: "0").padEnd(3, '0').take(3).toLongOrNull() ?: 0L
                (m * 60 + s) * 1000 + ms
            }
            else -> null
        }
    }

    /** ASS time format `h:mm:ss.cc` where cc is centiseconds. */
    fun parseAssTimeMs(token: String): Long? {
        val parts = token.trim().split(':')
        if (parts.size != 3) return null
        val h = parts[0].toLongOrNull() ?: return null
        val m = parts[1].toLongOrNull() ?: return null
        val secParts = parts[2].split('.', ',')
        val s = secParts[0].toLongOrNull() ?: return null
        val fraction = secParts.getOrNull(1) ?: "0"
        val ms = when (fraction.length) {
            1 -> fraction.toLongOrNull()?.times(100)
            2 -> fraction.toLongOrNull()?.times(10)
            else -> fraction.padEnd(3, '0').take(3).toLongOrNull()
        } ?: return null
        return (h * 3600 + m * 60 + s) * 1000 + ms
    }

    fun parseAssTimeOrNull(token: String): Long? = parseAssTimeMs(token)

    fun formatVttTime(ms: Long): String {
        val totalMs = ms.coerceAtLeast(0L)
        val hours = totalMs / 3_600_000L
        val minutes = (totalMs % 3_600_000L) / 60_000L
        val seconds = (totalMs % 60_000L) / 1000L
        val millis = totalMs % 1000L
        return String.format(Locale.US, "%02d:%02d:%02d.%03d", hours, minutes, seconds, millis)
    }

    fun countCues(webVtt: String): Int =
        webVtt.lineSequence().count { it.contains("-->") }

    private fun parseTimingLine(line: String): Pair<Long, Long>? {
        val parts = line.split("-->")
        if (parts.size < 2) return null
        val startToken = parts[0].trim().split(Regex("\\s+")).last()
        val endToken = parts[1].trim().split(Regex("\\s+")).firstOrNull() ?: return null
        val start = parseSrtTimeMs(startToken) ?: return null
        val end = parseSrtTimeMs(endToken) ?: return null
        return start to end
    }

    private fun shiftPair(startMs: Long, endMs: Long, offsetMs: Long): Pair<Long, Long>? {
        val s = startMs + offsetMs
        val e = endMs + offsetMs
        if (e <= 0L) return null // Entire cue shifted before start of media; drop cleanly.
        val clampedStart = s.coerceAtLeast(0L)
        val clampedEnd = e.coerceAtLeast(clampedStart + 1L)
        return clampedStart to clampedEnd
    }

    private fun stripAssTags(text: String): String =
        text.replace(ASS_OVERRIDE_BLOCK, "").replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ")

    private fun cleanAssText(text: String): String =
        stripAssTags(text)
            .replace(Regex("""\\[Nn]"""), "\n")
            .lines()
            .map { it.trim() }
            .joinToString("\n")
            .trim()
}
