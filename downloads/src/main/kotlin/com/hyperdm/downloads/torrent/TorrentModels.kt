package com.hyperdm.downloads.torrent

import java.net.URI
import java.net.URISyntaxException

/** Placeholder printed by redacted `toString()` overrides (W11-10 F-01). */
private const val REDACTED = "<redacted>"

/**
 * Pure torrent domain models, invariants and input parsing for Wave 11 catalog items
 * 2.10.1 (magnet / `.torrent` / info-hash input), 2.10.2 (duplicate detection by info hash),
 * 2.10.6 (first/last piece priority inputs) and 2.10.7 (auto-save `.torrent`, off by default).
 *
 * No torrent engine library, Android UI or persistence type appears here. `:storage`
 * persists these values, the Compose UI (W11-07) renders them, and the engine adapter
 * (W11-02) maps them to whichever engine H3 approves.
 */

/** Lifecycle state of a torrent job. Persist by name; never renumber or repurpose a value. */
enum class TorrentJobStatus {
    /** Added and waiting for an engine slot. */
    QUEUED,

    /** Magnet or info-hash added; waiting for the info dictionary from peers (2.10.1, 2.10.3). */
    FETCHING_METADATA,

    /** Verifying existing data (Force Check, 2.10.9). */
    CHECKING,

    DOWNLOADING,

    PAUSED,

    COMPLETED,

    FAILED,
}

/**
 * Allowed lifecycle transitions for [TorrentJobStatus]. Same-state updates are always allowed
 * (they represent progress refreshes). [TorrentJobStatus.COMPLETED] and
 * [TorrentJobStatus.FAILED] are terminal for automatic progress, but explicit user actions
 * (Force Check, resume/retry) may still leave them.
 */
object TorrentStateMachine {
    private val transitions: Map<TorrentJobStatus, Set<TorrentJobStatus>> = mapOf(
        TorrentJobStatus.QUEUED to setOf(
            TorrentJobStatus.FETCHING_METADATA,
            TorrentJobStatus.CHECKING,
            TorrentJobStatus.DOWNLOADING,
            TorrentJobStatus.COMPLETED,
            TorrentJobStatus.PAUSED,
            TorrentJobStatus.FAILED,
        ),
        TorrentJobStatus.FETCHING_METADATA to setOf(
            TorrentJobStatus.CHECKING,
            TorrentJobStatus.DOWNLOADING,
            TorrentJobStatus.PAUSED,
            TorrentJobStatus.FAILED,
        ),
        TorrentJobStatus.CHECKING to setOf(
            TorrentJobStatus.DOWNLOADING,
            TorrentJobStatus.COMPLETED,
            TorrentJobStatus.PAUSED,
            TorrentJobStatus.FAILED,
        ),
        TorrentJobStatus.DOWNLOADING to setOf(
            TorrentJobStatus.CHECKING,
            TorrentJobStatus.COMPLETED,
            TorrentJobStatus.PAUSED,
            TorrentJobStatus.FAILED,
        ),
        TorrentJobStatus.PAUSED to setOf(
            TorrentJobStatus.QUEUED,
            TorrentJobStatus.DOWNLOADING,
            TorrentJobStatus.CHECKING,
            TorrentJobStatus.FAILED,
        ),
        TorrentJobStatus.COMPLETED to setOf(
            TorrentJobStatus.CHECKING,
            TorrentJobStatus.DOWNLOADING,
        ),
        TorrentJobStatus.FAILED to setOf(
            TorrentJobStatus.QUEUED,
            TorrentJobStatus.CHECKING,
        ),
    )

    fun canTransition(from: TorrentJobStatus, to: TorrentJobStatus): Boolean =
        from == to || to in transitions.getValue(from)

    /** A state in which transfer work is expected to make progress. */
    fun isActive(status: TorrentJobStatus): Boolean = when (status) {
        TorrentJobStatus.QUEUED,
        TorrentJobStatus.FETCHING_METADATA,
        TorrentJobStatus.CHECKING,
        TorrentJobStatus.DOWNLOADING -> true
        TorrentJobStatus.PAUSED,
        TorrentJobStatus.COMPLETED,
        TorrentJobStatus.FAILED -> false
    }

    /** A resting state; only an explicit user action moves a job out of it. */
    fun isTerminal(status: TorrentJobStatus): Boolean =
        status == TorrentJobStatus.COMPLETED || status == TorrentJobStatus.FAILED
}

/** Typed, user-safe torrent error categories. */
enum class TorrentErrorCode {
    NOT_A_MAGNET_URI,
    MALFORMED_MAGNET_URI,
    MISSING_INFO_HASH,
    UNSUPPORTED_MAGNET_TOPIC,
    INVALID_V1_INFO_HASH,
    INVALID_V2_INFO_HASH,
    INVALID_INFO_HASH_INPUT,
    INVALID_TORRENT_FILE,
    INVALID_TRACKER_URL,
    UNSUPPORTED_HASH_VERSION,
    DUPLICATE_TORRENT,
    ENGINE_UNAVAILABLE,
    ENGINE_ERROR,
    JOB_NOT_FOUND,
    INVALID_STATE,
    INVALID_FILE_INDEX,
    STORAGE_ERROR,
    PERMISSION_DENIED,
    NETWORK_UNAVAILABLE,
}

/**
 * A typed failure. [message] is short, user-facing text and must never contain raw magnet
 * URIs, tracker URLs (they may carry passkeys), page contents or credentials.
 */
data class TorrentError(
    val code: TorrentErrorCode,
    val message: String,
    val retryable: Boolean = false,
) {
    init {
        require(message.isNotBlank()) { "TorrentError message must not be blank" }
    }

    /**
     * Redacted text form (W11-10 F-01): the message is omitted so a hostile/buggy engine text
     * (which could carry a raw magnet URI) can never leak through a log line or crash report.
     */
    override fun toString(): String =
        "TorrentError(code=$code, retryable=$retryable, message=$REDACTED)"
}

/** Result of parsing untrusted torrent text input. */
sealed interface TorrentParseResult<out T> {
    data class Success<out T>(val value: T) : TorrentParseResult<T>
    data class Invalid(val error: TorrentError) : TorrentParseResult<Nothing>

    val isValid: Boolean get() = this is Success
    fun getOrNull(): T? = (this as? Success)?.value
    fun errorOrNull(): TorrentError? = (this as? Invalid)?.error
}

/**
 * Canonical BitTorrent info hash. [v1] is the 40-character lowercase SHA-1 hex digest;
 * [v2] is the 64-character lowercase SHA-256 hex digest (BEP 52). A hybrid torrent carries
 * both. At least one hash is always present.
 */
data class TorrentInfoHash(val v1: String? = null, val v2: String? = null) {
    init {
        require(v1 != null || v2 != null) { "At least one info hash is required" }
        require(v1 == null || V1_PATTERN.matches(v1)) {
            "v1 info hash must be 40 lowercase hex characters"
        }
        require(v2 == null || V2_PATTERN.matches(v2)) {
            "v2 info hash must be 64 lowercase hex characters"
        }
    }

    val isV1: Boolean get() = v1 != null
    val isV2: Boolean get() = v2 != null
    val isHybrid: Boolean get() = v1 != null && v2 != null

    /** Redacted text form (W11-10 F-01): raw info hashes never appear in `toString()`. */
    override fun toString(): String =
        "TorrentInfoHash(v1=${if (v1 != null) REDACTED else "null"}, " +
            "v2=${if (v2 != null) REDACTED else "null"})"

    /** Stable app-local key for maps and persistence; never a magnet URI. */
    val canonicalKey: String
        get() = when {
            v1 != null && v2 != null -> "v1:$v1|v2:$v2"
            v1 != null -> "v1:$v1"
            else -> "v2:$v2"
        }

    /**
     * True when [other] describes the same torrent through any shared info hash. This is the
     * identity rule for duplicate detection (2.10.2): a hybrid magnet matches both its v1-only
     * and its v2-only forms.
     */
    fun overlaps(other: TorrentInfoHash): Boolean =
        (v1 != null && v1 == other.v1) || (v2 != null && v2 == other.v2)

    companion object {
        const val V1_HEX_LENGTH = 40
        const val V2_HEX_LENGTH = 64

        private val V1_PATTERN = Regex("^[0-9a-f]{40}$")
        private val V2_PATTERN = Regex("^[0-9a-f]{64}$")

        /** Builds a hash from hex strings, normalizing case; null when a supplied part is invalid. */
        fun of(v1Hex: String?, v2Hex: String?): TorrentInfoHash? {
            val v1 = v1Hex?.trim()?.lowercase()?.takeIf { V1_PATTERN.matches(it) }
            val v2 = v2Hex?.trim()?.lowercase()?.takeIf { V2_PATTERN.matches(it) }
            if (v1Hex != null && v1 == null) return null
            if (v2Hex != null && v2 == null) return null
            if (v1 == null && v2 == null) return null
            return TorrentInfoHash(v1, v2)
        }

        fun v1(hex: String): TorrentInfoHash? = of(hex, null)

        fun v2(hex: String): TorrentInfoHash? = of(null, hex)
    }
}

/** A parsed magnet link. The raw URI is deliberately not retained (trackers may carry passkeys). */
data class MagnetLink(
    val infoHash: TorrentInfoHash,
    val displayName: String? = null,
    val trackers: List<String> = emptyList(),
    val webSeeds: List<String> = emptyList(),
    val exactLength: Long? = null,
) {
    init {
        require(displayName == null || displayName.isNotBlank()) { "Display name must not be blank" }
        require(exactLength == null || exactLength >= 0L) { "Exact length must not be negative" }
        require(trackers.all { TrackerUrlPolicy.isSupported(it) }) { "Tracker URLs must be supported" }
    }

    /**
     * Redacted text form (W11-10 F-01): tracker and web-seed URLs (which may carry passkeys)
     * are reduced to counts, and the info hash prints only its redacted form.
     */
    override fun toString(): String =
        "MagnetLink(infoHash=$infoHash, displayName=$displayName, " +
            "trackers=${trackers.size}, webSeeds=${webSeeds.size}, exactLength=$exactLength)"
}

/** Text typed, pasted or scanned into the torrent add field (2.10.1). */
sealed interface TorrentTextInput {
    data class Magnet(val link: MagnetLink) : TorrentTextInput
    data class InfoHash(val infoHash: TorrentInfoHash) : TorrentTextInput
}

/**
 * Pure parser for magnet URIs and info-hash input. Tolerant of unknown magnet parameters and
 * of malformed `tr`/`ws` entries (they are dropped so DHT/trackerless magnets still add), but
 * strict about the exact-topic info hash itself.
 *
 * v2 handling is honest: this parser validates the BEP 52 `urn:btmh:1220<sha256>` form and
 * hybrid magnets carrying both `btih` and `btmh`. Whether a pure-v2 torrent can actually
 * transfer depends on the engine chosen under H3; the adapter reports
 * [TorrentErrorCode.UNSUPPORTED_HASH_VERSION] when its engine cannot serve it.
 */
object TorrentInputParser {
    private const val MAGNET_SCHEME = "magnet:"
    private const val BTIH_PREFIX = "urn:btih:"
    private const val BTMH_PREFIX = "urn:btmh:"
    private const val V2_SHA256_MULTIHASH_PREFIX = "1220"
    private const val BASE32_V1_LENGTH = 32
    private const val HEX_DIGITS = "0123456789abcdef"

    /** Parses user-entered text as either a magnet URI or a bare/prefixed info hash. */
    fun parseTextInput(raw: String): TorrentParseResult<TorrentTextInput> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return invalid(TorrentErrorCode.INVALID_INFO_HASH_INPUT, "Enter a magnet link or info hash.")
        }
        if (trimmed.startsWith(MAGNET_SCHEME, ignoreCase = true)) {
            return when (val parsed = parseMagnet(trimmed)) {
                is TorrentParseResult.Success -> TorrentParseResult.Success(TorrentTextInput.Magnet(parsed.value))
                is TorrentParseResult.Invalid -> parsed
            }
        }
        return when (val parsed = parseInfoHash(trimmed)) {
            is TorrentParseResult.Success -> TorrentParseResult.Success(TorrentTextInput.InfoHash(parsed.value))
            is TorrentParseResult.Invalid -> parsed
        }
    }

    /** Parses a `magnet:?xt=...` URI. */
    fun parseMagnet(raw: String): TorrentParseResult<MagnetLink> {
        val trimmed = raw.trim()
        if (!trimmed.startsWith(MAGNET_SCHEME, ignoreCase = true)) {
            return invalid(TorrentErrorCode.NOT_A_MAGNET_URI, "That is not a magnet link.")
        }
        val remainder = trimmed.substring(MAGNET_SCHEME.length)
        if (!remainder.startsWith("?")) {
            return invalid(TorrentErrorCode.MALFORMED_MAGNET_URI, "The magnet link has no query.")
        }

        var v1Hex: String? = null
        var v2Hex: String? = null
        var displayName: String? = null
        var exactLength: Long? = null
        val trackers = LinkedHashSet<String>()
        val webSeeds = LinkedHashSet<String>()

        for (part in remainder.substring(1).split('&')) {
            if (part.isEmpty()) continue
            val separator = part.indexOf('=')
            if (separator <= 0) {
                return invalid(TorrentErrorCode.MALFORMED_MAGNET_URI, "The magnet link has a malformed parameter.")
            }
            val key = percentDecode(part.substring(0, separator))?.lowercase()
                ?: return invalid(TorrentErrorCode.MALFORMED_MAGNET_URI, "The magnet link has malformed encoding.")
            val value = percentDecode(part.substring(separator + 1))
                ?: return invalid(TorrentErrorCode.MALFORMED_MAGNET_URI, "The magnet link has malformed encoding.")
            when (key) {
                "xt" -> when (val topic = parseExactTopic(value.trim())) {
                    is ExactTopic.V1 -> {
                        if (v1Hex == null) {
                            v1Hex = topic.hex
                        } else if (v1Hex != topic.hex) {
                            return invalid(
                                TorrentErrorCode.INVALID_V1_INFO_HASH,
                                "The magnet link has conflicting v1 info hashes.",
                            )
                        }
                    }
                    is ExactTopic.V2 -> {
                        if (v2Hex == null) {
                            v2Hex = topic.hex
                        } else if (v2Hex != topic.hex) {
                            return invalid(
                                TorrentErrorCode.INVALID_V2_INFO_HASH,
                                "The magnet link has conflicting v2 info hashes.",
                            )
                        }
                    }
                    is ExactTopic.ParseError -> return TorrentParseResult.Invalid(topic.error)
                }
                "dn" -> {
                    val decoded = value.trim()
                    if (decoded.isNotEmpty() && displayName == null) displayName = decoded
                }
                "tr" -> {
                    val tracker = value.trim()
                    if (TrackerUrlPolicy.isSupported(tracker)) trackers.add(tracker)
                }
                "ws" -> {
                    val seed = value.trim()
                    if (isHttpUrl(seed)) webSeeds.add(seed)
                }
                "xl" -> if (exactLength == null) {
                    exactLength = value.trim().toLongOrNull()?.takeIf { it >= 0L }
                }
            }
        }

        if (v1Hex == null && v2Hex == null) {
            return invalid(TorrentErrorCode.MISSING_INFO_HASH, "The magnet link has no BitTorrent info hash.")
        }
        val infoHash = TorrentInfoHash.of(v1Hex, v2Hex)
            ?: return invalid(TorrentErrorCode.INVALID_V1_INFO_HASH, "The magnet link has an invalid info hash.")
        return TorrentParseResult.Success(
            MagnetLink(
                infoHash = infoHash,
                displayName = displayName,
                trackers = trackers.toList(),
                webSeeds = webSeeds.toList(),
                exactLength = exactLength,
            ),
        )
    }

    /**
     * Parses an info-hash input (2.10.1): 40-char hex or 32-char base32 for v1, 64-char hex for v2,
     * and the `urn:btih:` / `urn:btmh:` prefixed forms.
     */
    fun parseInfoHash(raw: String): TorrentParseResult<TorrentInfoHash> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return invalid(TorrentErrorCode.INVALID_INFO_HASH_INPUT, "Enter an info hash.")
        }
        if (trimmed.startsWith("urn:", ignoreCase = true)) {
            return when (val topic = parseExactTopic(trimmed)) {
                is ExactTopic.V1 -> TorrentParseResult.Success(TorrentInfoHash(v1 = topic.hex))
                is ExactTopic.V2 -> TorrentParseResult.Success(TorrentInfoHash(v2 = topic.hex))
                is ExactTopic.ParseError -> TorrentParseResult.Invalid(topic.error)
            }
        }
        val v1 = parseV1Digest(trimmed)
        if (v1 != null) return TorrentParseResult.Success(TorrentInfoHash(v1 = v1))
        if (trimmed.length == TorrentInfoHash.V2_HEX_LENGTH && isHex(trimmed)) {
            return TorrentParseResult.Success(TorrentInfoHash(v2 = trimmed.lowercase()))
        }
        return invalid(TorrentErrorCode.INVALID_INFO_HASH_INPUT, "That is not a valid BitTorrent info hash.")
    }

    private sealed interface ExactTopic {
        data class V1(val hex: String) : ExactTopic
        data class V2(val hex: String) : ExactTopic
        data class ParseError(val error: TorrentError) : ExactTopic
    }

    private fun parseExactTopic(value: String): ExactTopic {
        if (value.startsWith(BTIH_PREFIX, ignoreCase = true)) {
            val digest = value.substring(BTIH_PREFIX.length)
            val hex = parseV1Digest(digest)
                ?: return ExactTopic.ParseError(
                    TorrentError(TorrentErrorCode.INVALID_V1_INFO_HASH, "The v1 info hash is not valid."),
                )
            return ExactTopic.V1(hex)
        }
        if (value.startsWith(BTMH_PREFIX, ignoreCase = true)) {
            val multihash = value.substring(BTMH_PREFIX.length)
            val valid = multihash.length == 4 + TorrentInfoHash.V2_HEX_LENGTH &&
                multihash.startsWith(V2_SHA256_MULTIHASH_PREFIX, ignoreCase = true) &&
                isHex(multihash)
            if (!valid) {
                return ExactTopic.ParseError(
                    TorrentError(TorrentErrorCode.INVALID_V2_INFO_HASH, "The v2 info hash is not valid."),
                )
            }
            return ExactTopic.V2(multihash.substring(4).lowercase())
        }
        return ExactTopic.ParseError(
            TorrentError(TorrentErrorCode.UNSUPPORTED_MAGNET_TOPIC, "The info-hash format is not supported."),
        )
    }

    /** 40-char hex or 32-char RFC 4648 base32 SHA-1 digest to lowercase hex; null when invalid. */
    private fun parseV1Digest(digest: String): String? = when {
        digest.length == TorrentInfoHash.V1_HEX_LENGTH ->
            if (isHex(digest)) digest.lowercase() else null
        digest.length == BASE32_V1_LENGTH -> decodeBase32(digest)
        else -> null
    }

    private fun decodeBase32(input: String): String? {
        val bytes = ByteArray(20)
        var buffer = 0
        var bitsInBuffer = 0
        var outputIndex = 0
        for (ch in input) {
            val value = when (ch) {
                in 'A'..'Z' -> ch - 'A'
                in 'a'..'z' -> ch - 'a'
                in '2'..'7' -> ch - '2' + 26
                else -> return null
            }
            buffer = (buffer shl 5) or value
            bitsInBuffer += 5
            if (bitsInBuffer >= 8) {
                bitsInBuffer -= 8
                bytes[outputIndex++] = ((buffer shr bitsInBuffer) and 0xFF).toByte()
            }
        }
        // 32 base32 characters carry exactly 160 bits = 20 bytes, so both loops finish aligned.
        return if (outputIndex == bytes.size) bytes.toLowerHex() else null
    }

    private fun ByteArray.toLowerHex(): String {
        val out = StringBuilder(size * 2)
        for (byte in this) {
            val value = byte.toInt() and 0xFF
            out.append(HEX_DIGITS[value ushr 4]).append(HEX_DIGITS[value and 0x0F])
        }
        return out.toString()
    }

    private fun isHex(value: String): Boolean = value.isNotEmpty() && value.all { hexValue(it) >= 0 }

    private fun hexValue(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }

    /** Percent-decodes query text as UTF-8; `+` stays literal (unlike form encoding). */
    private fun percentDecode(input: String): String? {
        if ('%' !in input) return input
        val out = java.io.ByteArrayOutputStream(input.length)
        var index = 0
        while (index < input.length) {
            val ch = input[index]
            if (ch == '%') {
                if (index + 2 >= input.length) return null
                val high = hexValue(input[index + 1])
                val low = hexValue(input[index + 2])
                if (high < 0 || low < 0) return null
                out.write((high shl 4) or low)
                index += 3
            } else {
                val codePoint = input.codePointAt(index)
                out.write(String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8))
                index += Character.charCount(codePoint)
            }
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun isHttpUrl(raw: String): Boolean {
        val uri = try {
            URI(raw)
        } catch (_: URISyntaxException) {
            return false
        }
        val scheme = uri.scheme?.lowercase()
        return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
    }

    private fun invalid(code: TorrentErrorCode, message: String): TorrentParseResult.Invalid =
        TorrentParseResult.Invalid(TorrentError(code, message))
}

/** Accepted tracker URL shapes for [TrackerConfig] (2.10.8). */
object TrackerUrlPolicy {
    private val SUPPORTED_SCHEMES = setOf("udp", "http", "https")

    fun isSupported(raw: String): Boolean {
        val url = raw.trim()
        if (url.isEmpty()) return false
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            return false
        }
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme !in SUPPORTED_SCHEMES) return false
        return !uri.host.isNullOrBlank()
    }
}

/** Where a tracker entry came from, so the editor can show and reset overrides. */
enum class TrackerSource {
    /** Announced by the magnet link or `.torrent` metainfo. */
    TORRENT,

    /** Typed or pasted by the user. */
    USER,

    /** Built-in default tracker list. */
    DEFAULT_LIST,

    /** Fetched from the user-configured tracker list URL (2.10.8). */
    FETCHED,
}

/** One tracker announce URL with tier and enabled state. */
data class TrackerConfig(
    val url: String,
    val tier: Int = 0,
    val enabled: Boolean = true,
    val source: TrackerSource = TrackerSource.TORRENT,
) {
    init {
        require(tier >= 0) { "Tracker tier must not be negative" }
        require(url == url.trim() && TrackerUrlPolicy.isSupported(url)) { "Unsupported tracker URL" }
    }

    /** Redacted text form (W11-10 F-01): the announce URL (possible passkey) is never printed. */
    override fun toString(): String =
        "TrackerConfig(url=$REDACTED, tier=$tier, enabled=$enabled, source=$source)"

    companion object {
        /** Trims and validates [raw]; null when the URL is not a supported tracker. */
        fun parse(
            raw: String,
            tier: Int = 0,
            enabled: Boolean = true,
            source: TrackerSource = TrackerSource.USER,
        ): TrackerConfig? {
            val trimmed = raw.trim()
            if (!TrackerUrlPolicy.isSupported(trimmed)) return null
            return TrackerConfig(trimmed, tier, enabled, source)
        }
    }
}

enum class IpFilterAction {
    BLOCK,
    ALLOW,
}

/**
 * One inclusive address range for the IP filter (2.10.8). Address literals are validated and
 * normalized by `IpFilterParser` (W11-03); the engine adapter (W11-02) maps the range to its
 * engine representation. `startIp == endIp` describes a single address.
 */
data class IpFilterRule(
    val startIp: String,
    val endIp: String = startIp,
    val action: IpFilterAction = IpFilterAction.BLOCK,
) {
    init {
        require(startIp.isNotBlank() && endIp.isNotBlank()) { "IP filter addresses must not be blank" }
        require(startIp == startIp.trim() && endIp == endIp.trim()) {
            "IP filter addresses must not have surrounding whitespace"
        }
    }
}

/** Per-file transfer priority. [SKIP] excludes a file from the download (2.10.4, 2.10.5). */
enum class TorrentPriority {
    SKIP,
    LOW,
    NORMAL,
    HIGH,
    MAXIMUM,
}

/** Relative-path guard for torrent file entries; scoped deletion itself is W11-04's job. */
object TorrentPathPolicy {
    /**
     * True when [path] is a relative torrent path with no root marker, drive letter, backslash,
     * NUL, or empty / `.` / `..` segment.
     */
    fun isSafeRelative(path: String): Boolean {
        if (path.isEmpty() || path.contains('\u0000') || path.contains('\\')) return false
        if (path.startsWith("/")) return false
        if (path.length >= 2 && path[1] == ':') return false
        return path.split('/').all { it.isNotEmpty() && it != "." && it != ".." }
    }
}

/** One file inside a torrent, as listed in the file-selection view (2.10.4). */
data class TorrentFileEntry(
    val index: Int,
    val path: String,
    val sizeBytes: Long,
    val downloadedBytes: Long = 0L,
    val priority: TorrentPriority = TorrentPriority.NORMAL,
) {
    init {
        require(index >= 0) { "File index must not be negative" }
        require(sizeBytes >= 0L) { "File size must not be negative" }
        require(downloadedBytes >= 0L) { "Downloaded bytes must not be negative" }
        require(TorrentPathPolicy.isSafeRelative(path)) {
            "Torrent file path must be relative and free of traversal"
        }
    }

    val isSelected: Boolean get() = priority != TorrentPriority.SKIP
    val isComplete: Boolean get() = sizeBytes == 0L || downloadedBytes >= sizeBytes
    val progress: Float
        get() = when {
            sizeBytes > 0L -> (downloadedBytes.toDouble() / sizeBytes.toDouble()).coerceIn(0.0, 1.0).toFloat()
            downloadedBytes > 0L -> 1f
            else -> 0f
        }
}

/**
 * Inputs for 2.10.6 "Prioritise first and last pieces".
 *
 * [boundaryPieceCount] leading and trailing pieces of the torrent are raised to [priority] by
 * the engine adapter (W11-02) so container metadata and playback can start before the whole
 * transfer finishes. Defaults prioritise the single first and the single last piece.
 */
data class TorrentBoundaryPriorityPolicy(
    val prioritizeFirstPiece: Boolean = true,
    val prioritizeLastPiece: Boolean = true,
    val boundaryPieceCount: Int = 1,
    val priority: TorrentPriority = TorrentPriority.MAXIMUM,
) {
    init {
        require(boundaryPieceCount >= 1) { "boundaryPieceCount must be at least 1" }
        require(priority != TorrentPriority.SKIP) { "Boundary pieces cannot be skipped" }
    }

    val isActive: Boolean get() = prioritizeFirstPiece || prioritizeLastPiece

    /** Ascending piece indices that receive boundary priority, clamped to [pieceCount]. */
    fun prioritizedPieceIndices(pieceCount: Int): Set<Int> {
        require(pieceCount >= 0) { "pieceCount must not be negative" }
        if (pieceCount == 0 || !isActive) return emptySet()
        val count = minOf(boundaryPieceCount, pieceCount)
        val indices = sortedSetOf<Int>()
        if (prioritizeFirstPiece) for (offset in 0 until count) indices.add(offset)
        if (prioritizeLastPiece) for (offset in 0 until count) indices.add(pieceCount - 1 - offset)
        return indices
    }
}

/**
 * 2.10.7 auto-save `.torrent` metainfo to a user-chosen folder. Off by default; enabling it
 * requires a folder URI granted through the system folder picker (W11-07) and written by
 * `TorrentAutoSave` (W11-04).
 */
data class TorrentAutoSavePolicy(
    val enabled: Boolean = false,
    val folderUri: String? = null,
) {
    init {
        require(!enabled || !folderUri.isNullOrBlank()) { "Auto-save requires a folder when enabled" }
        require(folderUri == null || folderUri.isNotBlank()) { "Auto-save folder must not be blank" }
    }

    val isActive: Boolean get() = enabled && !folderUri.isNullOrBlank()

    /** Redacted text form (W11-10 F-01): the chosen SAF folder URI is never printed. */
    override fun toString(): String =
        "TorrentAutoSavePolicy(enabled=$enabled, " +
            "folderUri=${if (folderUri != null) REDACTED else "null"})"

    companion object {
        val OFF = TorrentAutoSavePolicy()
    }
}

/** Caller-supplied options for adding a torrent (2.10.1, 2.10.5, 2.10.6, 2.10.7). */
data class TorrentAddRequest(
    /** App-local destination folder identifier; null uses the configured default folder. */
    val saveDirectory: String? = null,
    /** Optional display-name override; null keeps the torrent name / magnet `dn`. */
    val displayName: String? = null,
    /** When true the job is added in [TorrentJobStatus.PAUSED] and does not transfer yet. */
    val startPaused: Boolean = false,
    /** Initial per-file priorities; missing indices stay selected at [TorrentPriority.NORMAL]. */
    val filePriorities: Map<Int, TorrentPriority> = emptyMap(),
    /** First/last piece priority inputs (2.10.6). */
    val boundaryPriority: TorrentBoundaryPriorityPolicy = TorrentBoundaryPriorityPolicy(),
    /** Auto-save `.torrent` metainfo; off by default (2.10.7). */
    val autoSave: TorrentAutoSavePolicy = TorrentAutoSavePolicy.OFF,
) {
    init {
        require(saveDirectory == null || saveDirectory.isNotBlank()) { "Save directory must not be blank" }
        require(displayName == null || displayName.isNotBlank()) { "Display name must not be blank" }
        require(filePriorities.keys.all { it >= 0 }) { "File priority indices must not be negative" }
    }

    /** Redacted text form (W11-10 F-01): the save-directory URI is never printed. */
    override fun toString(): String =
        "TorrentAddRequest(saveDirectory=${if (saveDirectory != null) REDACTED else "null"}, " +
            "displayName=$displayName, startPaused=$startPaused, " +
            "filePriorities=${filePriorities.size} entries, boundaryPriority=$boundaryPriority, " +
            "autoSave=$autoSave)"
}

/**
 * Immutable snapshot of one torrent job. Every field is a HyperDM model type; engine handles
 * never cross this boundary.
 */
data class TorrentJobState(
    val id: String,
    val infoHash: TorrentInfoHash,
    val displayName: String,
    val status: TorrentJobStatus,
    val saveDirectory: String? = null,
    /** Total selected bytes; 0 until metadata is known. */
    val totalBytes: Long = 0L,
    val downloadedBytes: Long = 0L,
    val uploadedBytes: Long = 0L,
    val pieceCount: Int = 0,
    val pieceSizeBytes: Long = 0L,
    val files: List<TorrentFileEntry> = emptyList(),
    val trackers: List<TrackerConfig> = emptyList(),
    val downloadRateBytesPerSec: Long = 0L,
    val uploadRateBytesPerSec: Long = 0L,
    val peerCount: Int = 0,
    val seedCount: Int = 0,
    /** Present only when [status] is [TorrentJobStatus.FAILED]. */
    val error: TorrentError? = null,
    val addedAt: Long = 0L,
    val updatedAt: Long = 0L,
) {
    init {
        require(id.isNotBlank()) { "Job id must not be blank" }
        require(displayName.isNotBlank()) { "Display name must not be blank" }
        require(saveDirectory == null || saveDirectory.isNotBlank()) { "Save directory must not be blank" }
        require(totalBytes >= 0L) { "Total bytes must not be negative" }
        require(downloadedBytes >= 0L) { "Downloaded bytes must not be negative" }
        require(uploadedBytes >= 0L) { "Uploaded bytes must not be negative" }
        require(downloadRateBytesPerSec >= 0L && uploadRateBytesPerSec >= 0L) {
            "Transfer rates must not be negative"
        }
        require(pieceCount >= 0) { "Piece count must not be negative" }
        require(pieceSizeBytes >= 0L) { "Piece size must not be negative" }
        require(pieceCount == 0 || pieceSizeBytes > 0L) {
            "A torrent with pieces must have a positive piece size"
        }
        require(peerCount >= 0 && seedCount >= 0) { "Peer and seed counts must not be negative" }
        require(files.map { it.index }.distinct().size == files.size) { "File indices must be unique" }
        if (status == TorrentJobStatus.FAILED) {
            require(error != null) { "A failed job must carry a TorrentError" }
        } else {
            require(error == null) { "Only a failed job may carry an error" }
        }
    }

    val hasMetadata: Boolean get() = pieceCount > 0 && pieceSizeBytes > 0L

    val progress: Float
        get() = when {
            totalBytes > 0L ->
                (downloadedBytes.toDouble() / totalBytes.toDouble()).coerceIn(0.0, 1.0).toFloat()
            status == TorrentJobStatus.COMPLETED -> 1f
            else -> 0f
        }

    val selectedFiles: List<TorrentFileEntry> get() = files.filter { it.isSelected }
    val isActive: Boolean get() = TorrentStateMachine.isActive(status)
    val isTerminal: Boolean get() = TorrentStateMachine.isTerminal(status)

    /**
     * Redacted text form (W11-10 F-01): the info hash, save-directory URI, file paths/tracker
     * URLs and error message text are never printed; counts and the error code stand in.
     */
    override fun toString(): String =
        "TorrentJobState(id=$id, infoHash=$infoHash, displayName=$displayName, status=$status, " +
            "saveDirectory=${if (saveDirectory != null) REDACTED else "null"}, " +
            "totalBytes=$totalBytes, downloadedBytes=$downloadedBytes, " +
            "uploadedBytes=$uploadedBytes, pieceCount=$pieceCount, pieceSizeBytes=$pieceSizeBytes, " +
            "files=${files.size}, trackers=${trackers.size}, " +
            "downloadRateBytesPerSec=$downloadRateBytesPerSec, " +
            "uploadRateBytesPerSec=$uploadRateBytesPerSec, peerCount=$peerCount, " +
            "seedCount=$seedCount, errorCode=${error?.code}, addedAt=$addedAt, " +
            "updatedAt=$updatedAt)"
}

/** Duplicate detection by info hash (2.10.2). */
object TorrentDuplicateDetection {
    /**
     * First job in [existing] that shares a v1 or v2 info hash with [candidate], or null.
     * Callers pass the jobs that still exist (removed jobs are absent), usually in creation order.
     */
    fun findDuplicate(candidate: TorrentInfoHash, existing: Collection<TorrentJobState>): TorrentJobState? =
        existing.firstOrNull { it.infoHash.overlaps(candidate) }

    fun isDuplicate(candidate: TorrentInfoHash, existing: Collection<TorrentJobState>): Boolean =
        findDuplicate(candidate, existing) != null
}
