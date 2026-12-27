package com.hyperdm.testing.torrent

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Instrumentation-side tests for the synthetic `.torrent` fixtures.
 *
 * They only exercise pure-JDK fixture code (no Android APIs, no device state, no
 * network beyond 127.0.0.1), so they can also be compiled and run on a host JVM with
 * JUnit 4. They live in `:testing/src/androidTest/...` because the `:testing` module
 * configures no JVM unit-test source set or JUnit dependency.
 */
class TorrentFixtureTest {

    private fun decodeTorrent(fixture: TorrentFixture): BencodeValue.BDict =
        Bencode.decode(fixture.bytes()) as BencodeValue.BDict

    private fun decodeInfo(fixture: TorrentFixture): BencodeValue.BDict {
        val top = decodeTorrent(fixture)
        return top.dict("info") ?: throw AssertionError("fixture has no info dict")
    }

    /** Independently recomputes v1 piece hashes over the concatenated file payloads. */
    private fun expectedV1Pieces(fixture: TorrentFixture, pieceLength: Int): List<ByteArray> {
        val all = ByteArrayOutputStream()
        for (file in fixture.files) all.write(file.bytes())
        val data = all.toByteArray()
        val pieces = ArrayList<ByteArray>()
        var offset = 0
        while (offset < data.size) {
            val piece = ByteArray(pieceLength)
            val take = minOf(pieceLength, data.size - offset)
            System.arraycopy(data, offset, piece, 0, take)
            pieces.add(TorrentHashes.sha1(piece))
            offset += take
        }
        return pieces
    }

    @Test
    fun singleFileV1EncodesExpectedMetainfo() {
        val fixture = TorrentFixtures.defaultSingleFile()
        assertEquals(TorrentHashVersion.V1, fixture.hashVersion)
        assertFalse(fixture.multiFile)
        assertEquals(1, fixture.files.size)
        assertEquals(TorrentFixtures.DEFAULT_SINGLE_SIZE, fixture.files[0].length)
        assertEquals(TorrentFixtures.DEFAULT_SINGLE_SIZE.toLong(), fixture.totalLength())

        val top = decodeTorrent(fixture)
        assertEquals(TorrentFixtures.SYNTHETIC_ANNOUNCE_URL, top.stringValue("announce"))
        val announceList = top.list("announce-list") ?: throw AssertionError("announce-list missing")
        assertEquals(1, announceList.items.size)
        val tier = announceList.items[0] as BencodeValue.BList
        assertEquals(
            listOf(TorrentFixtures.SYNTHETIC_ANNOUNCE_URL, TorrentFixtures.SYNTHETIC_ANNOUNCE_URL_2),
            tier.items.map { (it as BencodeValue.BString).text },
        )
        assertEquals(TorrentFixtures.DEFAULT_COMMENT, top.stringValue("comment"))
        assertEquals(TorrentFixtures.DEFAULT_CREATED_BY, top.stringValue("created by"))
        assertEquals(TorrentFixtures.DEFAULT_CREATION_DATE, top.int("creation date"))

        val info = top.dict("info") ?: throw AssertionError("info missing")
        assertEquals(TorrentFixtures.DEFAULT_SINGLE_NAME, info.stringValue("name"))
        assertEquals(
            TorrentFixtureBuilder.DEFAULT_PIECE_LENGTH.toLong(),
            info.int("piece length"),
        )
        assertEquals(TorrentFixtures.DEFAULT_SINGLE_SIZE.toLong(), info.int("length"))
        assertFalse(info.contains("files"))
        assertFalse(info.contains("meta version"))
        assertNull(info["private"])
        assertEquals(3, fixture.pieceHashesV1().size)
        assertEquals(60, info.string("pieces")!!.bytes.size)
    }

    @Test
    fun singleFileV1PieceHashesMatchPayload() {
        val fixture = TorrentFixtures.defaultSingleFile()
        val expected = expectedV1Pieces(fixture, TorrentFixtureBuilder.DEFAULT_PIECE_LENGTH)
        assertEquals(3, expected.size)
        assertEquals(expected.size, fixture.pieceHashesV1().size)
        for (i in expected.indices) {
            assertArrayEquals(expected[i], fixture.pieceHashesV1()[i])
        }
        val pieces = decodeInfo(fixture).string("pieces")!!.bytes
        assertEquals(expected.size * 20, pieces.size)
        for (i in expected.indices) {
            assertArrayEquals(expected[i], pieces.copyOfRange(i * 20, (i + 1) * 20))
        }
        // Last piece is zero-padded: the hash covers 16,384 bytes with trailing zeros.
        val padCheck = ByteArray(TorrentFixtureBuilder.DEFAULT_PIECE_LENGTH)
        val content = fixture.files[0].bytes()
        System.arraycopy(content, 2 * TorrentFixtureBuilder.DEFAULT_PIECE_LENGTH, padCheck, 0, content.size - 2 * TorrentFixtureBuilder.DEFAULT_PIECE_LENGTH)
        assertArrayEquals(TorrentHashes.sha1(padCheck), expected[2])
    }

    @Test
    fun multiFileV1FilesAndPiecesSpanBoundaries() {
        val fixture = TorrentFixtures.defaultMultiFile()
        assertTrue(fixture.multiFile)
        assertEquals(TorrentFixtures.DEFAULT_MULTI_NAME, fixture.name)
        assertEquals(3, fixture.files.size)
        assertEquals(56_864L, fixture.totalLength())

        val info = decodeInfo(fixture)
        assertFalse(info.contains("length"))
        val files = info.list("files") ?: throw AssertionError("files missing")
        assertEquals(3, files.items.size)
        val decodedFiles = files.items.map { it as BencodeValue.BDict }
        assertEquals(20_000L, decodedFiles[0].int("length"))
        assertEquals(
            listOf("notes", "readme.txt"),
            (decodedFiles[0].list("path")!!.items).map { (it as BencodeValue.BString).text },
        )
        assertEquals(32_768L, decodedFiles[1].int("length"))
        assertEquals(
            listOf("media", "clip.bin"),
            (decodedFiles[1].list("path")!!.items).map { (it as BencodeValue.BString).text },
        )
        assertEquals(4_096L, decodedFiles[2].int("length"))
        assertEquals(
            listOf("top-level.bin"),
            (decodedFiles[2].list("path")!!.items).map { (it as BencodeValue.BString).text },
        )

        // 56,864 bytes over 16 KiB pieces -> 4 pieces (the last shared by two files).
        assertEquals(4, fixture.pieceHashesV1().size)
        assertEquals(80, info.string("pieces")!!.bytes.size)
        val expected = expectedV1Pieces(fixture, TorrentFixtureBuilder.DEFAULT_PIECE_LENGTH)
        assertEquals(4, expected.size)
        for (i in expected.indices) assertArrayEquals(expected[i], fixture.pieceHashesV1()[i])
    }

    @Test
    fun customPieceLengthChangesPieceCount() {
        val fixture = TorrentFixtureBuilder.singleFile(
            name = "custom-piece.bin",
            pieceLength = 32_768,
            content = SyntheticTorrentContent.bytes(40_000, 0x5151L),
            announce = null,
            announceList = emptyList(),
        ).build()
        assertEquals(32_768, fixture.pieceLength)
        // 40,000 bytes at 32 KiB -> 2 pieces.
        assertEquals(2, fixture.pieceHashesV1().size)
        val info = decodeInfo(fixture)
        assertEquals(32_768L, info.int("piece length"))
        assertEquals(40, info.string("pieces")!!.bytes.size)
        val top = decodeTorrent(fixture)
        assertFalse(top.contains("announce"))
        assertFalse(top.contains("announce-list"))
        assertTrue(fixture.announceUrls.isEmpty())
    }

    @Test
    fun v2SingleFileHasMetaVersionAndFileTree() {
        val fixture = TorrentFixtures.defaultV2SingleFile()
        assertEquals(TorrentHashVersion.V2, fixture.hashVersion)
        assertNull(fixture.infoHashV1Hex)
        assertNotNull(fixture.infoHashV2Hex)
        assertTrue(fixture.pieceHashesV1().isEmpty())

        val top = decodeTorrent(fixture)
        val info = top.dict("info") ?: throw AssertionError("info missing")
        assertEquals(2L, info.int("meta version"))
        assertFalse(info.contains("pieces"))
        assertFalse(info.contains("length"))
        assertFalse(info.contains("files"))

        val tree = info.dict("file tree") ?: throw AssertionError("file tree missing")
        val fileNode = tree.dict(TorrentFixtures.DEFAULT_SINGLE_NAME)
            ?: throw AssertionError("file tree has no node for the torrent name")
        val leaf = fileNode.dict("") ?: throw AssertionError("file tree leaf missing")
        assertEquals(TorrentFixtures.DEFAULT_SINGLE_SIZE.toLong(), leaf.int("length"))
        val piecesRoot = leaf.string("pieces root")!!.bytes
        assertEquals(TorrentMerkleTree.HASH_SIZE, piecesRoot.size)
        val content = fixture.files[0].bytes()
        assertArrayEquals(
            TorrentMerkleTree.piecesRoot(content, fixture.pieceLength),
            piecesRoot,
        )

        // 40,000 bytes > 16 KiB piece length -> one piece-layers entry of 3 piece hashes.
        val layers = top.dict("piece layers") ?: throw AssertionError("piece layers missing")
        assertEquals(1, layers.entries.size)
        val layerBytes = layers.string(TorrentHashes.hex(piecesRoot))!!.bytes
        assertEquals(3 * TorrentMerkleTree.HASH_SIZE, layerBytes.size)
        assertArrayEquals(
            TorrentMerkleTree.pieceLayerBytes(content, fixture.pieceLength),
            layerBytes,
        )

        assertEquals(
            TorrentHashes.hex(TorrentHashes.sha256(fixture.infoDictBytes())),
            fixture.infoHashV2Hex,
        )
        assertArrayEquals(
            TorrentHashes.sha256(fixture.infoDictBytes()),
            TorrentHashes.parseHex(fixture.infoHashV2Hex!!),
        )
    }

    @Test
    fun v2MultiFilePieceLayersCoverOnlyMultiPieceFiles() {
        val fixture = TorrentFixtures.defaultV2MultiFile()
        assertEquals(TorrentHashVersion.V2, fixture.hashVersion)
        val top = decodeTorrent(fixture)
        val layers = top.dict("piece layers") ?: throw AssertionError("piece layers missing")
        // notes/readme.txt (20,000 B) and media/clip.bin (32,768 B) span > 1 piece;
        // top-level.bin (4,096 B) fits in one piece and must not be listed.
        assertEquals(2, layers.entries.size)

        val info = top.dict("info")!!
        val tree = info.dict("file tree")!!
        val readmeLeaf = tree.dict("notes")!!.dict("readme.txt")!!.dict("")!!
        val clipLeaf = tree.dict("media")!!.dict("clip.bin")!!.dict("")!!
        val topLeaf = tree.dict("top-level.bin")!!.dict("")!!
        assertEquals(20_000L, readmeLeaf.int("length"))
        assertEquals(32_768L, clipLeaf.int("length"))
        assertEquals(4_096L, topLeaf.int("length"))
        val readmeRoot = readmeLeaf.string("pieces root")!!.bytes
        val clipRoot = clipLeaf.string("pieces root")!!.bytes
        val topRoot = topLeaf.string("pieces root")!!.bytes
        assertEquals(64, layers.string(TorrentHashes.hex(readmeRoot))!!.bytes.size)
        assertEquals(64, layers.string(TorrentHashes.hex(clipRoot))!!.bytes.size)
        assertNull(layers.string(TorrentHashes.hex(topRoot)))
        assertArrayEquals(
            TorrentMerkleTree.piecesRoot(fixture.file("notes/readme.txt")!!.bytes(), fixture.pieceLength),
            readmeRoot,
        )
        assertArrayEquals(
            TorrentMerkleTree.piecesRoot(fixture.file("media/clip.bin")!!.bytes(), fixture.pieceLength),
            clipRoot,
        )
        assertArrayEquals(
            TorrentMerkleTree.piecesRoot(fixture.file("top-level.bin")!!.bytes(), fixture.pieceLength),
            topRoot,
        )
    }

    @Test
    fun hybridCarriesBothHashVersions() {
        val fixture = TorrentFixtures.defaultHybridMultiFile()
        assertEquals(TorrentHashVersion.HYBRID, fixture.hashVersion)
        assertNotNull(fixture.infoHashV1Hex)
        assertNotNull(fixture.infoHashV2Hex)
        assertFalse(fixture.infoHashV1Hex == fixture.infoHashV2Hex)

        val info = decodeInfo(fixture)
        assertEquals(2L, info.int("meta version"))
        assertTrue(info.contains("file tree"))
        assertTrue(info.contains("pieces"))
        assertTrue(info.contains("files"))
        assertEquals(4, fixture.pieceHashesV1().size)
        assertEquals(80, info.string("pieces")!!.bytes.size)

        val top = decodeTorrent(fixture)
        assertNotNull(top.dict("piece layers"))

        // Both hashes are computed over the very same raw info dictionary bytes.
        assertEquals(
            TorrentHashes.hex(TorrentHashes.sha1(fixture.infoDictBytes())),
            fixture.infoHashV1Hex,
        )
        assertEquals(
            TorrentHashes.hex(TorrentHashes.sha256(fixture.infoDictBytes())),
            fixture.infoHashV2Hex,
        )
    }

    @Test
    fun magnetUrisFollowW11Conventions() {
        val v1 = TorrentFixtures.defaultSingleFile()
        val v1Magnet = v1.magnetUri()
        assertTrue(v1Magnet.startsWith("magnet:?xt=urn:btih:${v1.infoHashV1Hex}"))
        assertFalse(v1Magnet.contains("urn:btmh"))
        assertTrue(v1Magnet.contains("dn=hyperdm-sample.bin"))
        assertTrue(v1Magnet.contains("tr=http%3A%2F%2F127.0.0.1%3A45999%2Fannounce"))

        val v2 = TorrentFixtures.defaultV2SingleFile()
        val v2Magnet = v2.magnetUri(includeDisplayName = false, includeTrackers = false)
        assertEquals("magnet:?xt=urn:btmh:1220${v2.infoHashV2Hex}", v2Magnet)

        val hybrid = TorrentFixtures.defaultHybridSingleFile()
        val hybridMagnet = hybrid.magnetUri()
        assertTrue(hybridMagnet.contains("xt=urn:btih:${hybrid.infoHashV1Hex}"))
        assertTrue(hybridMagnet.contains("xt=urn:btmh:1220${hybrid.infoHashV2Hex}"))
        // Both announce and announce-list URLs are distinct trackers in tr=.
        assertTrue(hybridMagnet.contains("tr=http%3A%2F%2F127.0.0.1%3A45999%2Fannounce"))
        assertTrue(hybridMagnet.contains("tr=http%3A%2F%2F127.0.0.1%3A45998%2Fannounce"))
    }

    @Test
    fun fixtureIsDeterministic() {
        val a = TorrentFixtures.defaultMultiFile()
        val b = TorrentFixtures.defaultMultiFile()
        assertArrayEquals(a.bytes(), b.bytes())
        assertEquals(a.infoHashV1Hex, b.infoHashV1Hex)
        assertArrayEquals(a.infoDictBytes(), b.infoDictBytes())

        val c = TorrentFixtures.defaultV2MultiFile()
        val d = TorrentFixtures.defaultV2MultiFile()
        assertArrayEquals(c.bytes(), d.bytes())
        assertEquals(c.infoHashV2Hex, d.infoHashV2Hex)

        val content = SyntheticTorrentContent.bytes(1_000, 7L)
        val contentAgain = SyntheticTorrentContent.bytes(1_000, 7L)
        assertArrayEquals(content, contentAgain)
        assertEquals(SyntheticTorrentContent.MARKER, String(content.copyOf(8), Charsets.US_ASCII))
        val different = SyntheticTorrentContent.bytes(1_000, 8L)
        assertFalse(content.contentEquals(different))
    }

    @Test
    fun privateFlagAndOptionalMetadataEncodeCorrectly() {
        val fixture = TorrentFixtureBuilder.singleFile(
            name = "private.bin",
            content = SyntheticTorrentContent.bytes(20_000, 0xA1L),
            isPrivate = true,
            comment = null,
            createdBy = null,
            creationDate = null,
            announce = null,
            announceList = emptyList(),
        ).build()
        val top = decodeTorrent(fixture)
        assertFalse(top.contains("comment"))
        assertFalse(top.contains("created by"))
        assertFalse(top.contains("creation date"))
        val info = top.dict("info")!!
        assertEquals(1L, info.int("private"))
        // Genuine v1 single-file fixture without trackers still hashes correctly.
        assertEquals(
            TorrentHashes.hex(TorrentHashes.sha1(fixture.infoDictBytes())),
            fixture.infoHashV1Hex,
        )
    }

    @Test
    fun v1InfoHashIsOverRawInfoDictionarySlice() {
        val fixture = TorrentFixtures.defaultMultiFile()
        val rawInfo = Bencode.rawTopLevelValue(fixture.bytes(), "info")
            ?: throw AssertionError("raw info slice missing")
        assertArrayEquals(fixture.infoDictBytes(), rawInfo)
        assertEquals(
            TorrentHashes.hex(TorrentHashes.sha1(rawInfo)),
            fixture.infoHashV1Hex,
        )
        assertEquals(40, fixture.infoHashV1Hex!!.length)
    }

    @Test
    fun builderRejectsNonLoopbackTrackers() {
        val bad = listOf(
            "http://tracker.example.com/announce",
            "https://8.8.8.8/announce",
            "udp://open.tracker.example:1337/announce",
            "http://127.0.0.1.evil.example/announce",
            "ftp://127.0.0.1/announce",
        )
        for (url in bad) {
            val builder = TorrentFixtureBuilder.singleFile(announce = url, announceList = emptyList())
            try {
                builder.build()
                fail("expected non-loopback tracker to be rejected: $url")
            } catch (expected: IllegalArgumentException) {
                // expected
            }
        }
        // announce-list is validated too.
        try {
            TorrentFixtureBuilder.singleFile(
                announce = null,
                announceList = listOf(listOf("http://tracker.example.com/announce")),
            ).build()
            fail("expected non-loopback announce-list entry to be rejected")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        // Loopback variants are accepted.
        for (url in listOf("http://127.0.0.1:6881/announce", "http://localhost:6881/announce", "udp://127.0.0.1:6881/announce")) {
            TorrentFixtureBuilder.singleFile(announce = url, announceList = emptyList()).build()
        }
    }

    @Test
    fun builderRejectsUnsafeNamesAndPaths() {
        val badNames = listOf("", "   ", ".", "..", "evil/escape.bin", "evil\\escape.bin", "a\u0000b", "C:evil.bin")
        for (name in badNames) {
            try {
                TorrentFixtureBuilder.singleFile(name = name, announce = null, announceList = emptyList()).build()
                fail("expected unsafe name to be rejected: '$name'")
            } catch (expected: IllegalArgumentException) {
                // expected
            }
        }
        val badPaths = listOf(
            emptyList<String>(),
            listOf("..", "evil.bin"),
            listOf(".", "evil.bin"),
            listOf("dir", "", "evil.bin"),
            listOf("/etc/passwd"),
            listOf("dir\\evil.bin"),
            listOf("C:\\evil.bin"),
            listOf("evil\u0000.bin"),
        )
        for (path in badPaths) {
            val files = listOf(TorrentFixtureFile(path, SyntheticTorrentContent.bytes(32), 1L))
            try {
                TorrentFixtureBuilder.multiFile(
                    name = "bad-path-fixture",
                    files = files,
                    announce = null,
                    announceList = emptyList(),
                ).build()
                fail("expected unsafe path to be rejected: $path")
            } catch (expected: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun builderRejectsDuplicatePathsAndInvalidV2PieceLength() {
        val duplicateFiles = listOf(
            TorrentFixtureFile(listOf("dir", "same.bin"), SyntheticTorrentContent.bytes(100), 1L),
            TorrentFixtureFile(listOf("dir", "same.bin"), SyntheticTorrentContent.bytes(100), 2L),
        )
        try {
            TorrentFixtureBuilder.multiFile(files = duplicateFiles, announce = null, announceList = emptyList()).build()
            fail("expected duplicate path rejection")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        for (badLength in listOf(8_192, 24_576, 0, -16_384)) {
            try {
                TorrentFixtureBuilder.singleFile(
                    hashVersion = TorrentHashVersion.V2,
                    pieceLength = badLength,
                    announce = null,
                    announceList = emptyList(),
                ).build()
                fail("expected invalid v2 piece length rejection: $badLength")
            } catch (expected: IllegalArgumentException) {
                // expected
            }
        }
        // Piece length must be positive for v1 as well.
        try {
            TorrentFixtureBuilder.singleFile(
                pieceLength = 0,
                announce = null,
                announceList = emptyList(),
            ).build()
            fail("expected zero piece length rejection")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun fixtureFilesExposeDefensiveCopiesAndLookup() {
        val fixture = TorrentFixtures.defaultMultiFile()
        val readme = fixture.file("notes/readme.txt") ?: throw AssertionError("notes/readme.txt missing")
        assertEquals(20_000, readme.length)
        val bytes = readme.bytes()
        bytes[0] = 0
        assertFalse(fixture.file("notes/readme.txt")!!.bytes()[0].toInt() == 0)
        assertNull(fixture.file("missing.bin"))
        val infoCopy = fixture.infoDictBytes()
        infoCopy[0] = 0
        assertEquals('d'.code, fixture.infoDictBytes()[0].toInt())
        assertEquals(
            listOf(
                TorrentFixtures.SYNTHETIC_ANNOUNCE_URL,
                TorrentFixtures.SYNTHETIC_ANNOUNCE_URL,
                TorrentFixtures.SYNTHETIC_ANNOUNCE_URL_2,
            ),
            fixture.announceUrls,
        )
        assertEquals(2, fixture.trackerUrls().size)
    }
}
