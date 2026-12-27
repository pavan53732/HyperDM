package com.hyperdm.testing.torrent

/** Coarse grouping of malformed torrent fixtures, useful for parameterised negative tests. */
enum class MalformedCategory {
    /** Not decodable as bencode at all. */
    BENCODE,

    /** Decodable bencode, but not a torrent metainfo top-level dictionary. */
    TOP_LEVEL,

    /** Missing or wrongly typed mandatory `info` fields. */
    INFO_FIELD,

    /** `pieces` hash list missing, empty, mis-sized or inconsistent with the payload length. */
    PIECES,

    /** Invalid single-file/multi-file layout (`length` vs `files` entries). */
    V1_LAYOUT,

    /** Structurally valid bencode whose names/paths violate path safety rules. */
    PATH,

    /** BEP 52 v2 structure violations. */
    V2,
}

/**
 * Intentionally invalid synthetic `.torrent` payloads for negative tests.
 *
 * Each kind is derived from a valid fixture built in this module and broken in exactly
 * one documented way. They exercise bencode-level rejection, metainfo validation
 * (`INVALID_TORRENT_FILE` in W11-01 terms) and path-safety policy (dot segments,
 * absolute/backslash/drive/NUL paths). None of them contains real data or URLs.
 */
enum class MalformedTorrent(
    val category: MalformedCategory,
    val description: String,
) {
    // --- bencode-level corruption ------------------------------------------------
    EMPTY(MalformedCategory.BENCODE, "zero-length payload"),
    GARBAGE_TEXT(MalformedCategory.BENCODE, "plain ASCII text, not bencode"),
    TRUNCATED_INFO_BYTES(MalformedCategory.BENCODE, "valid torrent cut short inside the info dictionary"),
    TRAILING_BYTES(MalformedCategory.BENCODE, "valid torrent followed by trailing garbage bytes"),
    MALFORMED_INTEGER(MalformedCategory.BENCODE, "top-level dictionary containing an integer with leading zeros"),
    NON_STRING_DICT_KEY(MalformedCategory.BENCODE, "top-level dictionary with a non-string key"),

    // --- top-level shape ---------------------------------------------------------
    TOP_LEVEL_LIST(MalformedCategory.TOP_LEVEL, "top-level value is an empty bencode list"),
    TOP_LEVEL_STRING(MalformedCategory.TOP_LEVEL, "top-level value is a bencode string"),
    TOP_LEVEL_INT(MalformedCategory.TOP_LEVEL, "top-level value is a bencode integer"),
    MISSING_INFO(MalformedCategory.TOP_LEVEL, "dictionary has only announce, no info dictionary"),
    INFO_NOT_DICT(MalformedCategory.TOP_LEVEL, "info entry is a string instead of a dictionary"),

    // --- mandatory info fields ---------------------------------------------------
    MISSING_NAME(MalformedCategory.INFO_FIELD, "info dictionary without name"),
    BLANK_NAME(MalformedCategory.INFO_FIELD, "info dictionary with an empty name"),
    MISSING_PIECE_LENGTH(MalformedCategory.INFO_FIELD, "info dictionary without piece length"),
    ZERO_PIECE_LENGTH(MalformedCategory.INFO_FIELD, "piece length is zero"),
    NEGATIVE_PIECE_LENGTH(MalformedCategory.INFO_FIELD, "piece length is negative"),
    PIECE_LENGTH_WRONG_TYPE(MalformedCategory.INFO_FIELD, "piece length is a string instead of an integer"),

    // --- piece hashes ------------------------------------------------------------
    PIECES_BAD_LENGTH(MalformedCategory.PIECES, "pieces is 21 bytes, not a multiple of 20"),
    PIECES_WRONG_COUNT(MalformedCategory.PIECES, "one SHA-1 hash for a payload that needs three pieces"),
    PIECES_TOO_MANY(MalformedCategory.PIECES, "four SHA-1 hashes for a payload that needs three pieces"),
    EMPTY_PIECES(MalformedCategory.PIECES, "empty pieces string with a non-zero payload"),

    // --- v1 single/multi-file layout --------------------------------------------
    MISSING_LENGTH(MalformedCategory.V1_LAYOUT, "single-file info with neither length nor files"),
    BOTH_LENGTH_AND_FILES(MalformedCategory.V1_LAYOUT, "info carries both length and files"),
    NEGATIVE_LENGTH(MalformedCategory.V1_LAYOUT, "single-file length is negative"),
    LENGTH_WRONG_TYPE(MalformedCategory.V1_LAYOUT, "single-file length is a string"),
    EMPTY_FILES(MalformedCategory.V1_LAYOUT, "multi-file info with an empty files list"),
    FILE_MISSING_LENGTH(MalformedCategory.V1_LAYOUT, "a files entry without length"),
    FILE_MISSING_PATH(MalformedCategory.V1_LAYOUT, "a files entry without path"),
    FILE_NEGATIVE_LENGTH(MalformedCategory.V1_LAYOUT, "a files entry with negative length"),
    FILE_LENGTH_WRONG_TYPE(MalformedCategory.V1_LAYOUT, "a files entry whose length is a string"),
    FILE_DUPLICATE_PATH(MalformedCategory.V1_LAYOUT, "two files entries share the same path"),

    // --- path safety -------------------------------------------------------------
    NAME_DOT_DOT(MalformedCategory.PATH, "torrent name is '..'"),
    NAME_WITH_SLASH(MalformedCategory.PATH, "torrent name contains path separators and traversal"),
    FILE_EMPTY_PATH(MalformedCategory.PATH, "a files entry with an empty path list"),
    FILE_EMPTY_PATH_SEGMENT(MalformedCategory.PATH, "a files path containing an empty segment"),
    FILE_PATH_DOT_DOT(MalformedCategory.PATH, "a files path containing a '..' segment"),
    FILE_PATH_DOT(MalformedCategory.PATH, "a files path containing a '.' segment"),
    FILE_PATH_ABSOLUTE(MalformedCategory.PATH, "a files path segment begins with '/'"),
    FILE_PATH_BACKSLASH(MalformedCategory.PATH, "a files path segment contains a backslash"),
    FILE_PATH_DRIVE(MalformedCategory.PATH, "a files path segment is a drive-qualified Windows path"),
    FILE_PATH_NUL(MalformedCategory.PATH, "a files path segment contains a NUL byte"),

    // --- BEP 52 v2 structure -----------------------------------------------------
    V2_MISSING_META_VERSION(MalformedCategory.V2, "v2 file tree without meta version, and no v1 fields"),
    V2_MISSING_FILE_TREE(MalformedCategory.V2, "meta version 2 without file tree"),
    V2_FILE_TREE_NOT_DICT(MalformedCategory.V2, "meta version 2 whose file tree is a string"),
    V2_PIECE_LENGTH_TOO_SMALL(MalformedCategory.V2, "meta version 2 with piece length below 16 KiB"),
    V2_PIECE_LENGTH_NOT_POWER_OF_TWO(MalformedCategory.V2, "meta version 2 with piece length 24576 (not a power of two)"),
    V2_BAD_PIECES_ROOT_LENGTH(MalformedCategory.V2, "a v2 file tree leaf whose pieces root is 31 bytes"),
    V2_MISSING_PIECE_LAYERS(MalformedCategory.V2, "v2 multi-file torrent with multi-piece files but no piece layers"),
}

/** One malformed fixture: its kind, description and exact bytes. */
class MalformedTorrentCase internal constructor(
    val kind: MalformedTorrent,
    val category: MalformedCategory,
    val description: String,
    data: ByteArray,
) {
    private val raw: ByteArray = data.copyOf()

    val sizeBytes: Int get() = raw.size

    fun bytes(): ByteArray = raw.copyOf()
}

/** Builders for every [MalformedTorrent] kind. */
object MalformedTorrentFixtures {
    private val validSingleTop: BencodeValue.BDict by lazy {
        Bencode.decode(TorrentFixtures.defaultSingleFile().bytes()) as BencodeValue.BDict
    }
    private val validSingleInfo: BencodeValue.BDict by lazy {
        validSingleTop.dict("info") ?: error("default single fixture has no info dict")
    }
    private val validMultiTop: BencodeValue.BDict by lazy {
        Bencode.decode(TorrentFixtures.defaultMultiFile().bytes()) as BencodeValue.BDict
    }
    private val validMultiInfo: BencodeValue.BDict by lazy {
        validMultiTop.dict("info") ?: error("default multi fixture has no info dict")
    }
    private val validV2SingleTop: BencodeValue.BDict by lazy {
        Bencode.decode(TorrentFixtures.defaultV2SingleFile().bytes()) as BencodeValue.BDict
    }
    private val validV2SingleInfo: BencodeValue.BDict by lazy {
        validV2SingleTop.dict("info") ?: error("default v2 single fixture has no info dict")
    }
    private val validV2MultiTop: BencodeValue.BDict by lazy {
        Bencode.decode(TorrentFixtures.defaultV2MultiFile().bytes()) as BencodeValue.BDict
    }
    /** All malformed kinds in declaration order. */
    fun allCases(): List<MalformedTorrentCase> =
        MalformedTorrent.values().map { kind ->
            MalformedTorrentCase(kind, kind.category, kind.description, bytes(kind))
        }

    /** Map of kind -> malformed bytes. */
    fun all(): Map<MalformedTorrent, ByteArray> =
        MalformedTorrent.values().associateWith { bytes(it) }

    /** Malformed `.torrent` bytes for [kind]. */
    fun bytes(kind: MalformedTorrent): ByteArray = when (kind) {
        MalformedTorrent.EMPTY -> ByteArray(0)
        MalformedTorrent.GARBAGE_TEXT -> "this is not a bencoded torrent".toByteArray(Charsets.US_ASCII)
        MalformedTorrent.TRUNCATED_INFO_BYTES -> {
            val valid = TorrentFixtures.defaultSingleFile().bytes()
            valid.copyOf(valid.size - 5)
        }
        MalformedTorrent.TRAILING_BYTES ->
            TorrentFixtures.defaultSingleFile().bytes() + "trailing".toByteArray(Charsets.US_ASCII)
        MalformedTorrent.MALFORMED_INTEGER ->
            "d1:ai01ee".toByteArray(Charsets.US_ASCII)
        MalformedTorrent.NON_STRING_DICT_KEY ->
            "di1e1:ae".toByteArray(Charsets.US_ASCII)
        MalformedTorrent.TOP_LEVEL_LIST -> "le".toByteArray(Charsets.US_ASCII)
        MalformedTorrent.TOP_LEVEL_STRING -> "3:abc".toByteArray(Charsets.US_ASCII)
        MalformedTorrent.TOP_LEVEL_INT -> "i42e".toByteArray(Charsets.US_ASCII)
        MalformedTorrent.MISSING_INFO ->
            Bencode.encode(
                Bencode.dict(
                    linkedMapOf("announce" to Bencode.string(TorrentFixtures.SYNTHETIC_ANNOUNCE_URL))
                )
            )
        MalformedTorrent.INFO_NOT_DICT ->
            Bencode.encode(validSingleTop.with("info", Bencode.string("not a dictionary")))
        MalformedTorrent.MISSING_NAME -> singleInfo(validSingleInfo.without("name"))
        MalformedTorrent.BLANK_NAME -> singleInfo(validSingleInfo.with("name", Bencode.string("")))
        MalformedTorrent.MISSING_PIECE_LENGTH -> singleInfo(validSingleInfo.without("piece length"))
        MalformedTorrent.ZERO_PIECE_LENGTH -> singleInfo(validSingleInfo.with("piece length", Bencode.int(0)))
        MalformedTorrent.NEGATIVE_PIECE_LENGTH ->
            singleInfo(validSingleInfo.with("piece length", Bencode.int(-16_384)))
        MalformedTorrent.PIECE_LENGTH_WRONG_TYPE ->
            singleInfo(validSingleInfo.with("piece length", Bencode.string("16384")))
        MalformedTorrent.PIECES_BAD_LENGTH ->
            singleInfo(validSingleInfo.with("pieces", Bencode.string(ByteArray(21))))
        MalformedTorrent.PIECES_WRONG_COUNT ->
            singleInfo(validSingleInfo.with("pieces", Bencode.string(ByteArray(20))))
        MalformedTorrent.PIECES_TOO_MANY ->
            singleInfo(validSingleInfo.with("pieces", Bencode.string(ByteArray(80))))
        MalformedTorrent.EMPTY_PIECES ->
            singleInfo(validSingleInfo.with("pieces", Bencode.string(ByteArray(0))))
        MalformedTorrent.MISSING_LENGTH -> singleInfo(validSingleInfo.without("length"))
        MalformedTorrent.BOTH_LENGTH_AND_FILES -> singleInfo(
            validSingleInfo.with(
                "files",
                Bencode.list(
                    listOf(
                        Bencode.dict(
                            linkedMapOf(
                                "length" to Bencode.int(TorrentFixtures.DEFAULT_SINGLE_SIZE),
                                "path" to Bencode.list(listOf(Bencode.string("copy.bin"))),
                            )
                        )
                    )
                ),
            )
        )
        MalformedTorrent.NEGATIVE_LENGTH -> singleInfo(validSingleInfo.with("length", Bencode.int(-1)))
        MalformedTorrent.LENGTH_WRONG_TYPE ->
            singleInfo(validSingleInfo.with("length", Bencode.string("40000")))
        MalformedTorrent.EMPTY_FILES ->
            multiInfo(validMultiInfo.with("files", Bencode.list(emptyList())))
        MalformedTorrent.FILE_MISSING_LENGTH -> multiInfo(
            validMultiInfo.with("files", filesList(listOf(Bencode.dict(linkedMapOf("path" to path("a.bin"))))))
        )
        MalformedTorrent.FILE_MISSING_PATH -> multiInfo(
            validMultiInfo.with("files", filesList(listOf(Bencode.dict(linkedMapOf("length" to Bencode.int(10))))))
        )
        MalformedTorrent.FILE_NEGATIVE_LENGTH -> multiInfo(
            validMultiInfo.with(
                "files",
                filesList(
                    listOf(
                        Bencode.dict(
                            linkedMapOf("length" to Bencode.int(-5), "path" to path("a.bin"))
                        )
                    )
                ),
            )
        )
        MalformedTorrent.FILE_LENGTH_WRONG_TYPE -> multiInfo(
            validMultiInfo.with(
                "files",
                filesList(
                    listOf(
                        Bencode.dict(
                            linkedMapOf("length" to Bencode.string("10"), "path" to path("a.bin"))
                        )
                    )
                ),
            )
        )
        MalformedTorrent.FILE_DUPLICATE_PATH -> multiInfo(
            validMultiInfo.with(
                "files",
                filesList(
                    listOf(
                        Bencode.dict(linkedMapOf("length" to Bencode.int(10), "path" to path("dup.bin"))),
                        Bencode.dict(linkedMapOf("length" to Bencode.int(20), "path" to path("dup.bin"))),
                    )
                ),
            )
        )
        MalformedTorrent.NAME_DOT_DOT -> singleInfo(validSingleInfo.with("name", Bencode.string("..")))
        MalformedTorrent.NAME_WITH_SLASH ->
            singleInfo(validSingleInfo.with("name", Bencode.string("evil/../../escape.bin")))
        MalformedTorrent.FILE_EMPTY_PATH -> multiInfo(
            validMultiInfo.with(
                "files",
                filesList(listOf(Bencode.dict(linkedMapOf("length" to Bencode.int(10), "path" to Bencode.list(emptyList()))))),
            )
        )
        MalformedTorrent.FILE_EMPTY_PATH_SEGMENT -> multiInfo(
            validMultiInfo.with("files", filesList(listOf(fileEntry(10, listOf("dir", "", "a.bin")))))
        )
        MalformedTorrent.FILE_PATH_DOT_DOT -> multiInfo(
            validMultiInfo.with("files", filesList(listOf(fileEntry(10, listOf("..", "evil.bin")))))
        )
        MalformedTorrent.FILE_PATH_DOT -> multiInfo(
            validMultiInfo.with("files", filesList(listOf(fileEntry(10, listOf(".", "a.bin")))))
        )
        MalformedTorrent.FILE_PATH_ABSOLUTE -> multiInfo(
            validMultiInfo.with("files", filesList(listOf(fileEntry(10, listOf("/etc/passwd")))))
        )
        MalformedTorrent.FILE_PATH_BACKSLASH -> multiInfo(
            validMultiInfo.with("files", filesList(listOf(fileEntry(10, listOf("dir\\evil.bin")))))
        )
        MalformedTorrent.FILE_PATH_DRIVE -> multiInfo(
            validMultiInfo.with("files", filesList(listOf(fileEntry(10, listOf("C:\\evil.bin")))))
        )
        MalformedTorrent.FILE_PATH_NUL -> multiInfo(
            validMultiInfo.with("files", filesList(listOf(fileEntry(10, listOf("evil\u0000.bin")))))
        )
        MalformedTorrent.V2_MISSING_META_VERSION ->
            v2SingleInfo(validV2SingleInfo.without("meta version"))
        MalformedTorrent.V2_MISSING_FILE_TREE ->
            v2SingleInfo(validV2SingleInfo.without("file tree"))
        MalformedTorrent.V2_FILE_TREE_NOT_DICT ->
            v2SingleInfo(validV2SingleInfo.with("file tree", Bencode.string("nope")))
        MalformedTorrent.V2_PIECE_LENGTH_TOO_SMALL ->
            v2SingleInfo(validV2SingleInfo.with("piece length", Bencode.int(8_192)))
        MalformedTorrent.V2_PIECE_LENGTH_NOT_POWER_OF_TWO ->
            v2SingleInfo(validV2SingleInfo.with("piece length", Bencode.int(24_576)))
        MalformedTorrent.V2_BAD_PIECES_ROOT_LENGTH ->
            v2SingleInfo(mutateSingleFileLeaf(validV2SingleInfo) {
                it.with("pieces root", Bencode.string(ByteArray(31)))
            })
        MalformedTorrent.V2_MISSING_PIECE_LAYERS ->
            Bencode.encode(validV2MultiTop.without("piece layers"))
    }

    private fun singleInfo(info: BencodeValue.BDict): ByteArray =
        Bencode.encode(validSingleTop.with("info", info))

    private fun multiInfo(info: BencodeValue.BDict): ByteArray =
        Bencode.encode(validMultiTop.with("info", info))

    private fun v2SingleInfo(info: BencodeValue.BDict): ByteArray =
        Bencode.encode(validV2SingleTop.with("info", info))

    private fun filesList(entries: List<BencodeValue>): BencodeValue.BList = Bencode.list(entries)

    private fun path(vararg segments: String): BencodeValue.BList =
        Bencode.list(segments.map { Bencode.string(it) })

    private fun fileEntry(length: Int, segments: List<String>): BencodeValue.BDict =
        Bencode.dict(
            linkedMapOf(
                "length" to Bencode.int(length),
                "path" to Bencode.list(segments.map { Bencode.string(it) }),
            )
        )

    private fun mutateSingleFileLeaf(
        info: BencodeValue.BDict,
        mutate: (BencodeValue.BDict) -> BencodeValue.BDict,
    ): BencodeValue.BDict {
        val tree = info.dict("file tree") ?: error("v2 fixture has no file tree")
        val name = info.stringValue("name") ?: error("v2 fixture has no name")
        val fileNode = tree.dict(name) ?: error("v2 file tree has no entry for '$name'")
        val leaf = fileNode.dict("") ?: error("v2 file tree entry '$name' has no leaf dictionary")
        return info.with("file tree", tree.with(name, fileNode.with("", mutate(leaf))))
    }
}
