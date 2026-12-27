package com.hyperdm.testing.torrent

import java.io.ByteArrayOutputStream

/**
 * Builds synthetic `.torrent` metainfo (bencoded) for tests.
 *
 * Supports:
 *  - single-file and multi-file v1 (BEP 3) torrents with SHA-1 piece hashes;
 *  - v2 (BEP 52) torrents with a SHA-256 merkle `file tree` and `piece layers`;
 *  - hybrid v1+v2 torrents carrying both field sets;
 *  - configurable piece length, announce / announce-list (loopback only),
 *    comment, created-by, creation date and the BEP 27 `private` flag.
 *
 * Piece hashes are derived from the deterministic synthetic payloads in
 * [SyntheticTorrentContent] (or caller-provided data). Announce URLs are validated to
 * point at loopback hosts only, so a fixture can never reference a real tracker.
 *
 * Builder methods throw [IllegalArgumentException] for invalid input (unsafe names or
 * paths, non-positive or non-power-of-two v2 piece lengths, duplicate file paths,
 * non-loopback trackers). Use [MalformedTorrentFixtures] for intentionally invalid
 * `.torrent` bytes.
 */
class TorrentFixtureBuilder private constructor(
    private val name: String,
    private val files: List<TorrentFixtureFile>,
    private val multiFile: Boolean,
    private val pieceLength: Int,
    private val hashVersion: TorrentHashVersion,
    private val announce: String?,
    private val announceList: List<List<String>>,
    private val comment: String?,
    private val createdBy: String?,
    private val isPrivate: Boolean,
    private val creationDate: Long?,
) {
    /** Produces the immutable [TorrentFixture]. */
    fun build(): TorrentFixture {
        validateName(name)
        require(files.isNotEmpty()) { "a torrent fixture needs at least one file" }
        require(pieceLength > 0) { "piece length must be positive (was $pieceLength)" }
        if (hashVersion != TorrentHashVersion.V1) {
            require(pieceLength >= TorrentMerkleTree.BLOCK_SIZE && pieceLength and (pieceLength - 1) == 0) {
                "BEP 52 piece length must be a power of two >= ${TorrentMerkleTree.BLOCK_SIZE} (was $pieceLength)"
            }
            require(files.all { it.length > 0 }) {
                "v2/hybrid fixtures require non-empty files (empty-file pieces roots are not modelled)"
            }
        }
        if (multiFile) {
            val seen = HashSet<String>()
            for (file in files) {
                require(file.path.isNotEmpty()) { "multi-file torrent entries need a non-empty path" }
                for (segment in file.path) validatePathSegment(segment)
                require(seen.add(file.relativePath())) { "duplicate file path '${file.relativePath()}'" }
            }
        } else {
            require(files.size == 1) { "single-file fixtures need exactly one file" }
        }
        require(files.sumOf { it.length.toLong() } > 0) { "total torrent payload must not be empty" }

        val normalizedAnnounce = announce?.also { requireLoopbackTracker(it) }
        for (tier in announceList) {
            require(tier.isNotEmpty()) { "announce-list tiers must not be empty" }
            for (url in tier) requireLoopbackTracker(url)
        }

        val v1PieceHashes: List<ByteArray> =
            if (hashVersion != TorrentHashVersion.V2) computeV1PieceHashes(files, pieceLength) else emptyList()

        val infoEntries = LinkedHashMap<String, BencodeValue>()
        infoEntries["name"] = Bencode.string(name)
        infoEntries["piece length"] = Bencode.int(pieceLength)
        if (isPrivate) infoEntries["private"] = Bencode.int(1)
        if (hashVersion != TorrentHashVersion.V2) {
            val pieces = ByteArrayOutputStream()
            for (hash in v1PieceHashes) pieces.write(hash)
            infoEntries["pieces"] = Bencode.string(pieces.toByteArray())
            if (multiFile) {
                infoEntries["files"] = Bencode.list(
                    files.map { file ->
                        Bencode.dict(
                            linkedMapOf(
                                "length" to Bencode.int(file.length),
                                "path" to Bencode.list(file.path.map { segment -> Bencode.string(segment) }),
                            )
                        )
                    }
                )
            } else {
                infoEntries["length"] = Bencode.int(files[0].length)
            }
        }

        val pieceLayers = LinkedHashMap<String, BencodeValue>()
        if (hashVersion != TorrentHashVersion.V1) {
            infoEntries["meta version"] = Bencode.int(2)
            infoEntries["file tree"] = buildFileTree(files, pieceLength, pieceLayers)
        }

        val infoRaw = Bencode.encode(Bencode.dict(infoEntries))

        val top = LinkedHashMap<String, BencodeValue>()
        top["info"] = Bencode.dict(infoEntries)
        if (!normalizedAnnounce.isNullOrEmpty()) top["announce"] = Bencode.string(normalizedAnnounce)
        if (announceList.isNotEmpty()) {
            top["announce-list"] = Bencode.list(
                announceList.map { tier -> Bencode.list(tier.map { url -> Bencode.string(url) }) }
            )
        }
        comment?.let { top["comment"] = Bencode.string(it) }
        createdBy?.let { top["created by"] = Bencode.string(it) }
        creationDate?.let { top["creation date"] = Bencode.int(it) }
        if (pieceLayers.isNotEmpty()) top["piece layers"] = Bencode.dict(pieceLayers)

        val torrentBytes = Bencode.encode(Bencode.dict(top))
        val extractedInfo = Bencode.rawTopLevelValue(torrentBytes, "info")
            ?: error("built torrent is missing its info dictionary")
        check(extractedInfo.contentEquals(infoRaw)) {
            "info dictionary slice does not match the encoded info dictionary"
        }

        val v1Hex = if (hashVersion != TorrentHashVersion.V2) {
            TorrentHashes.hex(TorrentHashes.sha1(infoRaw))
        } else {
            null
        }
        val v2Hex = if (hashVersion != TorrentHashVersion.V1) {
            TorrentHashes.hex(TorrentHashes.sha256(infoRaw))
        } else {
            null
        }

        val announceUrls = ArrayList<String>()
        if (!normalizedAnnounce.isNullOrEmpty()) announceUrls.add(normalizedAnnounce)
        for (tier in announceList) announceUrls.addAll(tier)

        val normalizedFiles = if (multiFile) {
            files.map { TorrentFixtureFile(it.path.toList(), it.rawBytes(), it.seed) }
        } else {
            // Single-file torrents carry their name as the sole path component.
            listOf(TorrentFixtureFile(listOf(name), files[0].rawBytes(), files[0].seed))
        }

        return TorrentFixture(
            name = name,
            multiFile = multiFile,
            pieceLength = pieceLength,
            hashVersion = hashVersion,
            rawBytes = torrentBytes,
            files = normalizedFiles,
            trackerUrlsIn = announceUrls,
            infoBytes = infoRaw,
            infoHashV1Hex = v1Hex,
            infoHashV2Hex = v2Hex,
            pieceHashesV1 = v1PieceHashes,
        )
    }

    private class TreeNode {
        val children = LinkedHashMap<String, TreeNode>()
        var leaf: BencodeValue.BDict? = null
    }

    private fun buildFileTree(
        files: List<TorrentFixtureFile>,
        pieceLength: Int,
        pieceLayers: MutableMap<String, BencodeValue>,
    ): BencodeValue.BDict {
        val root = TreeNode()
        for (file in files) {
            val data = file.rawBytes()
            val pieceHashes = TorrentMerkleTree.pieceHashes(data, pieceLength)
            val piecesRoot = TorrentMerkleTree.root(pieceHashes)
            if (file.length > pieceLength) {
                val layer = ByteArrayOutputStream()
                for (hash in pieceHashes) layer.write(hash)
                pieceLayers[TorrentHashes.hex(piecesRoot)] = Bencode.string(layer.toByteArray())
            }
            val leafEntries = LinkedHashMap<String, BencodeValue>()
            leafEntries["length"] = Bencode.int(file.length)
            leafEntries["pieces root"] = Bencode.string(piecesRoot)
            val leafDict = Bencode.dict(linkedMapOf("" to Bencode.dict(leafEntries)))

            var node = root
            for (segment in file.path) {
                node = node.children.getOrPut(segment) { TreeNode() }
            }
            check(node.leaf == null) { "conflicting file tree entry at ${file.relativePath()}" }
            node.leaf = leafDict
        }
        return toDict(root)
    }

    private fun toDict(node: TreeNode): BencodeValue.BDict {
        val entries = LinkedHashMap<String, BencodeValue>()
        for ((segment, child) in node.children) {
            val leaf = child.leaf
            entries[segment] = leaf ?: toDict(child)
        }
        return Bencode.dict(entries)
    }

    companion object {
        /** Default piece length for v1 fixtures: 16 KiB (also valid for v2/hybrid). */
        const val DEFAULT_PIECE_LENGTH = 16_384

        /**
         * Builder for a single-file torrent. [content] becomes the single file's payload
         * and its length goes into `info.length` / the v2 `file tree` leaf.
         */
        fun singleFile(
            name: String = TorrentFixtures.DEFAULT_SINGLE_NAME,
            content: ByteArray = SyntheticTorrentContent.bytes(
                TorrentFixtures.DEFAULT_SINGLE_SIZE,
                TorrentFixtures.SEED_SINGLE,
            ),
            pieceLength: Int = DEFAULT_PIECE_LENGTH,
            hashVersion: TorrentHashVersion = TorrentHashVersion.V1,
            announce: String? = TorrentFixtures.SYNTHETIC_ANNOUNCE_URL,
            announceList: List<List<String>> = emptyList(),
            comment: String? = TorrentFixtures.DEFAULT_COMMENT,
            createdBy: String? = TorrentFixtures.DEFAULT_CREATED_BY,
            isPrivate: Boolean = false,
            creationDate: Long? = TorrentFixtures.DEFAULT_CREATION_DATE,
        ): TorrentFixtureBuilder = TorrentFixtureBuilder(
            name = name,
            files = listOf(
                TorrentFixtureFile(
                    path = listOf(name),
                    data = content,
                    seed = TorrentFixtures.SEED_SINGLE,
                )
            ),
            multiFile = false,
            pieceLength = pieceLength,
            hashVersion = hashVersion,
            announce = announce,
            announceList = announceList,
            comment = comment,
            createdBy = createdBy,
            isPrivate = isPrivate,
            creationDate = creationDate,
        )

        /**
         * Builder for a multi-file torrent. [files] are relative to the torrent name
         * directory; `info.files` lists them in the given order and v1 pieces are
         * computed over their concatenated payloads.
         */
        fun multiFile(
            name: String = TorrentFixtures.DEFAULT_MULTI_NAME,
            files: List<TorrentFixtureFile> = TorrentFixtures.defaultFiles(),
            pieceLength: Int = DEFAULT_PIECE_LENGTH,
            hashVersion: TorrentHashVersion = TorrentHashVersion.V1,
            announce: String? = TorrentFixtures.SYNTHETIC_ANNOUNCE_URL,
            announceList: List<List<String>> = emptyList(),
            comment: String? = TorrentFixtures.DEFAULT_COMMENT,
            createdBy: String? = TorrentFixtures.DEFAULT_CREATED_BY,
            isPrivate: Boolean = false,
            creationDate: Long? = TorrentFixtures.DEFAULT_CREATION_DATE,
        ): TorrentFixtureBuilder = TorrentFixtureBuilder(
            name = name,
            files = files,
            multiFile = true,
            pieceLength = pieceLength,
            hashVersion = hashVersion,
            announce = announce,
            announceList = announceList,
            comment = comment,
            createdBy = createdBy,
            isPrivate = isPrivate,
            creationDate = creationDate,
        )

        private fun computeV1PieceHashes(files: List<TorrentFixtureFile>, pieceLength: Int): List<ByteArray> {
            val out = ArrayList<ByteArray>()
            val buffer = ByteArray(pieceLength)
            var filled = 0
            fun flushPiece() {
                if (filled == 0) return
                if (filled < pieceLength) buffer.fill(0, filled, pieceLength)
                out.add(TorrentHashes.sha1(buffer.copyOf()))
                filled = 0
            }
            for (file in files) {
                val data = file.rawBytes()
                var offset = 0
                while (offset < data.size) {
                    val take = minOf(pieceLength - filled, data.size - offset)
                    System.arraycopy(data, offset, buffer, filled, take)
                    filled += take
                    offset += take
                    if (filled == pieceLength) flushPiece()
                }
            }
            flushPiece()
            return out
        }

        private fun validateName(name: String) {
            require(name.isNotBlank()) { "torrent name must not be blank" }
            require(name != "." && name != "..") { "torrent name must not be a dot segment" }
            require(!name.contains('/') && !name.contains('\\') && !name.contains('\u0000')) {
                "torrent name '$name' must be a single safe path segment"
            }
            require(!(name.length >= 2 && name[1] == ':' && name[0].isLetter())) {
                "torrent name '$name' must not be a drive-qualified path"
            }
        }

        private fun validatePathSegment(segment: String) {
            require(segment.isNotEmpty()) { "path segments must not be empty" }
            require(segment != "." && segment != "..") { "path segments must not be '.' or '..'" }
            require(!segment.contains('/') && !segment.contains('\\') && !segment.contains('\u0000')) {
                "path segment '$segment' contains an unsafe character"
            }
            require(!(segment.length >= 2 && segment[1] == ':' && segment[0].isLetter())) {
                "path segment '$segment' must not be a drive-qualified path"
            }
        }

        /**
         * Guardrail: test fixtures may only reference loopback trackers
         * (`127.0.0.1`, `localhost`, `[::1]`), never a real external tracker.
         */
        fun requireLoopbackTracker(url: String) {
            require(url.isNotEmpty() && url == url.trim()) { "tracker URL must be non-empty and untrimmed" }
            val lower = url.lowercase()
            val schemeLength = when {
                lower.startsWith("http://") -> 7
                lower.startsWith("https://") -> 8
                lower.startsWith("udp://") -> 6
                else -> throw IllegalArgumentException(
                    "tracker URL scheme must be http, https or udp (got '$url')"
                )
            }
            val authority = url.substring(schemeLength)
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
            require(authority.isNotEmpty()) { "tracker URL must include a host (got '$url')" }
            val host = if (authority.startsWith("[")) {
                authority.substringAfter('[').substringBefore(']')
            } else {
                authority.substringBefore(':')
            }.lowercase()
            require(host == "127.0.0.1" || host == "localhost" || host == "::1") {
                "test fixtures may only reference loopback trackers; host '$host' in '$url' is not loopback"
            }
        }
    }
}
