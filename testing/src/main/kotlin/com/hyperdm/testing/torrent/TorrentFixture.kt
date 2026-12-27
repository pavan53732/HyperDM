package com.hyperdm.testing.torrent

/** BitTorrent info-hash flavour produced by a fixture. */
enum class TorrentHashVersion {
    /** BEP 3 v1 only: SHA-1 piece hashes, 20-byte `pieces`, `length` or `files`. */
    V1,

    /** BEP 52 v2 only: SHA-256 merkle `file tree`, `meta version = 2`, `piece layers`. */
    V2,

    /** Hybrid: both the v1 fields and the v2 fields in the same `info` dictionary. */
    HYBRID,
}

/**
 * One synthetic file inside a torrent fixture: its relative path (for single-file
 * fixtures this is `[name]`), its deterministic payload and the seed that produced it.
 */
class TorrentFixtureFile(
    val path: List<String>,
    data: ByteArray,
    val seed: Long = 0L,
) {
    private val raw: ByteArray = data.copyOf()

    val length: Int get() = raw.size

    /** Returns a copy of the file payload. */
    fun bytes(): ByteArray = raw.copyOf()

    internal fun rawBytes(): ByteArray = raw

    /** Slash-joined relative path, e.g. `notes/readme.txt`. */
    fun relativePath(): String = path.joinToString("/")

    override fun toString(): String = "TorrentFixtureFile(${relativePath()}, $length bytes)"
}

/**
 * Immutable result of [TorrentFixtureBuilder.build]: the bencoded `.torrent` bytes plus
 * the derived values tests assert against (info-hashes, piece hashes, file payloads).
 *
 * Everything is synthetic and loopback-only; see [TorrentFixtures].
 */
class TorrentFixture internal constructor(
    val name: String,
    val multiFile: Boolean,
    val pieceLength: Int,
    val hashVersion: TorrentHashVersion,
    rawBytes: ByteArray,
    val files: List<TorrentFixtureFile>,
    trackerUrlsIn: List<String>,
    infoBytes: ByteArray,
    val infoHashV1Hex: String?,
    val infoHashV2Hex: String?,
    pieceHashesV1: List<ByteArray>,
) {
    private val raw: ByteArray = rawBytes.copyOf()
    private val infoBytes: ByteArray = infoBytes.copyOf()
    private val v1Hashes: List<ByteArray> = pieceHashesV1.map { it.copyOf() }
    val announceUrls: List<String> = trackerUrlsIn.toList()

    /** Size of the complete bencoded `.torrent` file. */
    val sizeBytes: Int get() = raw.size

    /** Copy of the complete bencoded `.torrent` metainfo bytes. */
    fun bytes(): ByteArray = raw.copyOf()

    /** Copy of the exact bencoded `info` dictionary the info-hashes are computed over. */
    fun infoDictBytes(): ByteArray = infoBytes.copyOf()

    /** Copies of the v1 SHA-1 piece hashes; empty for [TorrentHashVersion.V2]. */
    fun pieceHashesV1(): List<ByteArray> = v1Hashes.map { it.copyOf() }

    /** Total payload length across all files. */
    fun totalLength(): Long = files.fold(0L) { acc, file -> acc + file.length.toLong() }

    /** Looks up a file by slash-joined relative path. */
    fun file(relativePath: String): TorrentFixtureFile? =
        files.firstOrNull { it.relativePath() == relativePath }

    /** First `announce` URL, when the fixture declares one. */
    fun announce(): String? = announceUrls.firstOrNull()

    /** Distinct tracker URLs from `announce` plus flattened `announce-list`. */
    fun trackerUrls(): List<String> = announceUrls.distinct()

    /**
     * Builds a magnet URI for this fixture using the same conventions as W11-01's
     * `TorrentInputParser`: `xt=urn:btih:<v1 hex>`, `xt=urn:btmh:1220<v2 hex>`,
     * percent-encoded `dn` and `tr` parameters.
     */
    fun magnetUri(
        includeDisplayName: Boolean = true,
        includeTrackers: Boolean = true,
    ): String {
        val parts = ArrayList<String>()
        infoHashV1Hex?.let { parts.add("xt=urn:btih:$it") }
        infoHashV2Hex?.let { parts.add("xt=urn:btmh:1220$it") }
        if (includeDisplayName) {
            parts.add("dn=" + TorrentHashes.percentEncode(name.toByteArray(Charsets.UTF_8)))
        }
        if (includeTrackers) {
            for (url in trackerUrls()) {
                parts.add("tr=" + TorrentHashes.percentEncode(url.toByteArray(Charsets.UTF_8)))
            }
        }
        return "magnet:?" + parts.joinToString("&")
    }

    override fun toString(): String =
        "TorrentFixture(name=$name, version=$hashVersion, pieceLength=$pieceLength, " +
            "files=${files.size}, bytes=$sizeBytes)"
}
