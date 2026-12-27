package com.hyperdm.downloads

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

/** The opt-in escape hatch for a VOD whose last segment fetches failed. */
object PartialMergePolicy {
    const val MAX_MISSING_PARTS = 25

    fun shouldAllow(
        totalParts: Int,
        completedParts: Int,
        optionEnabled: Boolean = false,
        forceMerge: Boolean = false,
    ): Boolean {
        if (totalParts <= 0 || completedParts <= 0 || completedParts > totalParts) return false
        if (completedParts == totalParts) return true
        if (!optionEnabled && !forceMerge) return false
        val missing = totalParts - completedParts
        // Integer arithmetic is intentional: exactly 95% is not enough.
        return missing <= MAX_MISSING_PARTS && completedParts.toLong() * 100L > totalParts.toLong() * 95L
    }
}

/** Filename rules shared by add-link, duplicate resolution, and storage adapters. */
object DownloadFilename {
    private val forbidden = setOf('\\', '/', ':', '*', '?', '"', '<', '>', '|')
    private val reserved = buildSet {
        addAll(listOf("CON", "PRN", "AUX", "NUL"))
        for (index in 1..9) {
            add("COM$index")
            add("LPT$index")
        }
    }
    private const val MAX_UTF8_BYTES = 255

    fun sanitize(raw: String, fallback: String = "download"): String {
        val cleaned = removeInvisibleFormatting(raw).map { char ->
            if (char in forbidden || char.isISOControl()) ' ' else char
        }.joinToString("").replace(Regex("\\s+"), " ").trim(' ', '.')
        if (cleaned.isEmpty()) {
            return if (raw == fallback) "download" else sanitize(fallback, "download")
        }
        val limited = limitBytes(cleaned) ?: return sanitize(fallback, "download")
        val stem = splitNameExtension(limited).first
        return if (stem.uppercase(Locale.ROOT) in reserved) "_$limited" else limited
    }

    fun autoRename(requested: String, taken: Collection<String>): String {
        val occupied = taken.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        val safe = sanitize(requested)
        if (safe.lowercase(Locale.ROOT) !in occupied) return safe
        val (stem, extension) = splitNameExtension(safe)
        val suffix = if (extension.isEmpty()) "" else ".$extension"
        var index = 2
        while (true) {
            val candidate = sanitize("$stem ($index)$suffix")
            if (candidate.lowercase(Locale.ROOT) !in occupied) return candidate
            index++
        }
    }

    fun splitNameExtension(name: String): Pair<String, String> {
        val dot = name.lastIndexOf('.')
        return if (dot <= 0) name to "" else name.substring(0, dot) to name.substring(dot + 1)
    }

    fun naturalComparator(): Comparator<String> = Comparator { left, right ->
        var a = 0
        var b = 0
        while (a < left.length && b < right.length) {
            val ca = left[a]
            val cb = right[b]
            if (ca.isDigit() && cb.isDigit()) {
                val endA = (a until left.length).firstOrNull { !left[it].isDigit() } ?: left.length
                val endB = (b until right.length).firstOrNull { !right[it].isDigit() } ?: right.length
                val numberA = left.substring(a, endA).trimStart('0').ifEmpty { "0" }
                val numberB = right.substring(b, endB).trimStart('0').ifEmpty { "0" }
                val byDigits = numberA.length.compareTo(numberB.length)
                if (byDigits != 0) return@Comparator byDigits
                val byNumber = numberA.compareTo(numberB)
                if (byNumber != 0) return@Comparator byNumber
                a = endA
                b = endB
            } else {
                val byCharacter = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (byCharacter != 0) return@Comparator byCharacter
                a++
                b++
            }
        }
        -(a - left.length).compareTo(b - right.length)
    }

    private fun limitBytes(name: String): String? {
        if (name.toByteArray(Charsets.UTF_8).size <= MAX_UTF8_BYTES) return name
        val (stem, extension) = splitNameExtension(name)
        val suffix = if (extension.isEmpty()) "" else ".$extension"
        val budget = MAX_UTF8_BYTES - suffix.toByteArray(Charsets.UTF_8).size
        if (budget <= 0) return null
        val kept = StringBuilder()
        var used = 0
        var index = 0
        while (index < stem.length) {
            val codePoint = stem.codePointAt(index)
            // A surrogate here can only be unpaired: never copy an invalid code point.
            if (Character.getType(codePoint) == Character.SURROGATE.toInt()) break
            val size = utf8Size(codePoint)
            if (used + size > budget) break
            kept.appendCodePoint(codePoint)
            used += size
            index += Character.charCount(codePoint)
        }
        val trimmed = kept.toString().trimEnd(' ', '.')
        return trimmed.takeIf { it.isNotEmpty() }?.plus(suffix)
    }

    /** UTF-8 length of one valid Unicode code point. */
    private fun utf8Size(codePoint: Int): Int = when {
        codePoint < 0x80 -> 1
        codePoint < 0x800 -> 2
        codePoint < 0x10000 -> 3
        else -> 4
    }

    /**
     * Removes Unicode format controls (Cf: bidi overrides, zero-width and isolate characters,
     * soft hyphen, BOM, language tags) and line/paragraph separators, plus any unpaired UTF-16
     * surrogate. Ordinary letters, digits, emoji and other legal filename characters are kept.
     */
    private fun removeInvisibleFormatting(raw: String): String {
        val out = StringBuilder(raw.length)
        var index = 0
        while (index < raw.length) {
            val codePoint = raw.codePointAt(index)
            val type = Character.getType(codePoint)
            val hidden = type == Character.FORMAT.toInt() ||
                type == Character.SURROGATE.toInt() ||
                type == Character.LINE_SEPARATOR.toInt() ||
                type == Character.PARAGRAPH_SEPARATOR.toInt()
            if (!hidden) out.appendCodePoint(codePoint)
            index += Character.charCount(codePoint)
        }
        return out.toString()
    }
}

const val FAT32_MAX_FILE_BYTES: Long = 4_294_967_295L

enum class DownloadVolumeKind { FAT32, OTHER, UNKNOWN }

object DownloadStoragePolicy {
    fun oversizeReason(volume: DownloadVolumeKind, expectedBytes: Long): String? =
        if (volume == DownloadVolumeKind.FAT32 && expectedBytes > FAT32_MAX_FILE_BYTES) {
            "This file is larger than 4 GB and cannot be saved on the FAT32 destination. Choose an exFAT or internal-storage folder."
        } else {
            null
        }
}

enum class HashMatchResult { MATCH, MISMATCH, NO_REFERENCE }

object DownloadHash {
    private val sha256Pattern = Regex("^[0-9a-fA-F]{64}$")

    fun sha256(file: File): String = file.inputStream().use(::sha256)

    fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count > 0) digest.update(buffer, 0, count)
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun compare(file: File, reference: String?): HashMatchResult {
        val normalized = reference?.trim()?.removePrefix("SHA-256:")?.trim()
        if (normalized.isNullOrEmpty() || !sha256Pattern.matches(normalized)) return HashMatchResult.NO_REFERENCE
        return if (sha256(file).equals(normalized, ignoreCase = true)) HashMatchResult.MATCH else HashMatchResult.MISMATCH
    }

    fun compare(actualHex: String, reference: String?): HashMatchResult {
        val normalized = reference?.trim()?.removePrefix("SHA-256:")?.trim()
        if (normalized.isNullOrEmpty() || !sha256Pattern.matches(normalized) || !sha256Pattern.matches(actualHex)) {
            return HashMatchResult.NO_REFERENCE
        }
        return if (actualHex.equals(normalized, ignoreCase = true)) HashMatchResult.MATCH else HashMatchResult.MISMATCH
    }
}

/** Coroutine-friendly pacing for each instrumented transfer independently. */
class TransferThrottle(
    private val bytesPerSecond: Long,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private var nextWriteMs: Long? = null

    suspend fun beforeWrite(byteCount: Int) {
        if (bytesPerSecond <= 0L || byteCount <= 0) return
        val now = nowMillis()
        val scheduled = nextWriteMs?.let { maxOf(it, now) } ?: now
        val durationMs = (byteCount.toLong() * 1_000L + bytesPerSecond - 1L) / bytesPerSecond
        nextWriteMs = scheduled + durationMs
        val wait = scheduled - now
        if (wait > 0L) sleep(wait)
    }
}

interface DownloadDiagnostics {
    val enabled: StateFlow<Boolean>
    fun setEnabled(enabled: Boolean)
    fun record(category: String, message: String)
    fun shareText(): String
}

/** A bounded, process-local sink. Persistence/sharing adapters live in `:storage`/`:app`. */
class InMemoryDownloadDiagnostics(
    private val capacity: Int = 500,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : DownloadDiagnostics {
    private val lock = Any()
    private val records = ArrayDeque<String>()
    private val _enabled = MutableStateFlow(false)
    override val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    override fun setEnabled(enabled: Boolean) = synchronized(lock) {
        _enabled.value = enabled
        records.clear()
    }

    override fun record(category: String, message: String): Unit = synchronized(lock) {
        if (!_enabled.value) return@synchronized
        val safeCategory = category.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.take(32)
        records += "${clock()} [${safeCategory.ifEmpty { "download" }}] ${DiagnosticRedactor.sanitize(message)}"
        while (records.size > capacity) records.removeFirst()
    }

    override fun shareText(): String {
        return synchronized(lock) {
            if (!_enabled.value) "" else DiagnosticRedactor.sanitize(records.joinToString("\n"))
        }
    }
}

/** Defense in depth for every diagnostics adapter, including legacy or third-party lines. */
object DiagnosticRedactor {
    private val url = Regex("(?i)\\b(?:https?|wss?)://[^\\s\"']+")
    private val sensitiveHeader = Regex("(?i)(?:proxy-authorization|authorization|set-cookie|cookie)\\s*[:=][^\\r\\n]*")
    private val bearer = Regex("(?i)bearer\\s+[a-z0-9._~+/=-]+")
    private val credential = Regex("(?i)(?:token|signature|sig|session|password|passwd|api[_-]?key|secret)=[^&\\s]+")

    fun sanitize(text: String): String = text
        .replace(url, "[url]")
        .replace(sensitiveHeader, "[credentials]")
        .replace(bearer, "Bearer [redacted]")
        .replace(credential, "[redacted]")
}
