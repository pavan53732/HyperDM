package com.hyperdm.testing.torrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Instrumentation-side tests for the malformed `.torrent` fixtures.
 *
 * The suite asserts shape/category invariants only; the actual rejection behaviour is
 * owned by the production metainfo validator tests (W11-01). These fixtures are the
 * negative inputs those tests consume.
 */
class MalformedTorrentFixturesTest {

    @Test
    fun everyDeclaredKindProducesACase() {
        val cases = MalformedTorrentFixtures.allCases()
        assertEquals(MalformedTorrent.values().size, cases.size)
        assertEquals(MalformedTorrent.values().toList(), cases.map { it.kind })
        for (case in cases) {
            assertEquals(case.kind.category, case.category)
            assertEquals(case.kind.description, case.description)
            if (case.kind == MalformedTorrent.EMPTY) {
                assertEquals(0, case.sizeBytes)
            } else {
                assertTrue("${case.kind} produced no bytes", case.sizeBytes > 0)
            }
        }
        val map = MalformedTorrentFixtures.all()
        assertEquals(MalformedTorrent.values().size, map.size)
        for (kind in MalformedTorrent.values()) {
            assertTrue("missing bytes for $kind", map.getValue(kind).contentEquals(MalformedTorrentFixtures.bytes(kind)))
        }
    }

    @Test
    fun categoryCoverageIncludesAllDeclaredCategories() {
        val counts = MalformedTorrentFixtures.allCases().groupingBy { it.category }.eachCount()
        for (category in MalformedCategory.values()) {
            assertTrue("no malformed fixture for $category", (counts[category] ?: 0) > 0)
        }
        assertEquals(MalformedCategory.BENCODE, MalformedTorrent.GARBAGE_TEXT.category)
        assertEquals(MalformedCategory.TOP_LEVEL, MalformedTorrent.MISSING_INFO.category)
        assertEquals(MalformedCategory.INFO_FIELD, MalformedTorrent.ZERO_PIECE_LENGTH.category)
        assertEquals(MalformedCategory.PIECES, MalformedTorrent.PIECES_BAD_LENGTH.category)
        assertEquals(MalformedCategory.V1_LAYOUT, MalformedTorrent.BOTH_LENGTH_AND_FILES.category)
        assertEquals(MalformedCategory.PATH, MalformedTorrent.FILE_PATH_DOT_DOT.category)
        assertEquals(MalformedCategory.V2, MalformedTorrent.V2_BAD_PIECES_ROOT_LENGTH.category)
    }

    @Test
    fun bencodeLevelFixturesAreNotDecodable() {
        val undecodable = listOf(
            MalformedTorrent.EMPTY,
            MalformedTorrent.GARBAGE_TEXT,
            MalformedTorrent.TRUNCATED_INFO_BYTES,
            MalformedTorrent.TRAILING_BYTES,
            MalformedTorrent.MALFORMED_INTEGER,
            MalformedTorrent.NON_STRING_DICT_KEY,
        )
        for (kind in undecodable) {
            assertEquals("$kind should be invalid bencode", MalformedCategory.BENCODE, kind.category)
            assertNull(MalformedTorrentFixtures.bytes(kind).let { Bencode.decodeOrNull(it) })
            try {
                Bencode.decode(MalformedTorrentFixtures.bytes(kind))
                fail("expected BencodeException for $kind")
            } catch (expected: BencodeException) {
                // expected
            }
        }
    }

    @Test
    fun allNonBencodeFixturesDecodeAsBencode() {
        for (case in MalformedTorrentFixtures.allCases()) {
            if (case.category == MalformedCategory.BENCODE) continue
            assertNotNull(
                "${case.kind} should stay structurally decodable bencode",
                Bencode.decodeOrNull(case.bytes()),
            )
        }
    }

    @Test
    fun topLevelShapeFixturesAreNotInfoDictionaries() {
        for (kind in listOf(
            MalformedTorrent.TOP_LEVEL_LIST,
            MalformedTorrent.TOP_LEVEL_STRING,
            MalformedTorrent.TOP_LEVEL_INT,
        )) {
            val decoded = Bencode.decode(MalformedTorrentFixtures.bytes(kind))
            assertFalse("$kind must not decode to a dictionary", decoded is BencodeValue.BDict)
        }
        val missingInfo = Bencode.decode(MalformedTorrentFixtures.bytes(MalformedTorrent.MISSING_INFO))
            as BencodeValue.BDict
        assertFalse(missingInfo.contains("info"))
        assertTrue(missingInfo.contains("announce"))

        val infoNotDict = Bencode.decode(MalformedTorrentFixtures.bytes(MalformedTorrent.INFO_NOT_DICT))
            as BencodeValue.BDict
        assertTrue(infoNotDict["info"] is BencodeValue.BString)
    }

    @Test
    fun infoFieldFixturesKeepAValidTopLevelDictionary() {
        for (kind in listOf(
            MalformedTorrent.MISSING_NAME,
            MalformedTorrent.BLANK_NAME,
            MalformedTorrent.MISSING_PIECE_LENGTH,
            MalformedTorrent.ZERO_PIECE_LENGTH,
            MalformedTorrent.NEGATIVE_PIECE_LENGTH,
            MalformedTorrent.PIECE_LENGTH_WRONG_TYPE,
        )) {
            val top = Bencode.decode(MalformedTorrentFixtures.bytes(kind)) as BencodeValue.BDict
            val info = top.dict("info")
            assertNotNull("$kind lost its info dict", info)
            assertNotNull(top.string("announce"))
        }
        val missingName = (Bencode.decode(MalformedTorrentFixtures.bytes(MalformedTorrent.MISSING_NAME)) as BencodeValue.BDict).dict("info")!!
        assertFalse(missingName.contains("name"))
        val blankName = (Bencode.decode(MalformedTorrentFixtures.bytes(MalformedTorrent.BLANK_NAME)) as BencodeValue.BDict).dict("info")!!
        assertEquals("", blankName.stringValue("name"))
        val zeroPiece = (Bencode.decode(MalformedTorrentFixtures.bytes(MalformedTorrent.ZERO_PIECE_LENGTH)) as BencodeValue.BDict).dict("info")!!
        assertEquals(0L, zeroPiece.int("piece length"))
        val negativePiece = (Bencode.decode(MalformedTorrentFixtures.bytes(MalformedTorrent.NEGATIVE_PIECE_LENGTH)) as BencodeValue.BDict).dict("info")!!
        assertTrue(negativePiece.int("piece length")!! < 0)
        val wrongType = (Bencode.decode(MalformedTorrentFixtures.bytes(MalformedTorrent.PIECE_LENGTH_WRONG_TYPE)) as BencodeValue.BDict).dict("info")!!
        assertNull(wrongType.int("piece length"))
        assertNotNull(wrongType.string("piece length"))
    }

    @Test
    fun pieceHashFixturesMismatchPayloadSize() {
        val payload = TorrentFixtures.DEFAULT_SINGLE_SIZE
        val pieceLength = TorrentFixtureBuilder.DEFAULT_PIECE_LENGTH
        val expectedPieces = (payload + pieceLength - 1) / pieceLength
        val expectedBytes = expectedPieces * 20

        fun piecesSize(kind: MalformedTorrent): Int {
            val info = (Bencode.decode(MalformedTorrentFixtures.bytes(kind)) as BencodeValue.BDict).dict("info")!!
            return info.string("pieces")!!.bytes.size
        }
        assertEquals(21, piecesSize(MalformedTorrent.PIECES_BAD_LENGTH))
        assertEquals(20, piecesSize(MalformedTorrent.PIECES_WRONG_COUNT))
        assertEquals(80, piecesSize(MalformedTorrent.PIECES_TOO_MANY))
        assertEquals(0, piecesSize(MalformedTorrent.EMPTY_PIECES))
        assertEquals(expectedBytes, TorrentFixtures.defaultSingleFile().pieceHashesV1().size * 20)
        assertTrue(piecesSize(MalformedTorrent.PIECES_WRONG_COUNT) < expectedBytes)
        assertTrue(piecesSize(MalformedTorrent.PIECES_TOO_MANY) > expectedBytes)
        assertEquals(1, piecesSize(MalformedTorrent.PIECES_BAD_LENGTH) % 20)
    }

    @Test
    fun v1LayoutFixturesBreakLengthOrFilesRules() {
        fun info(kind: MalformedTorrent): BencodeValue.BDict =
            (Bencode.decode(MalformedTorrentFixtures.bytes(kind)) as BencodeValue.BDict).dict("info")!!

        val missingLength = info(MalformedTorrent.MISSING_LENGTH)
        assertFalse(missingLength.contains("length"))
        assertFalse(missingLength.contains("files"))

        val both = info(MalformedTorrent.BOTH_LENGTH_AND_FILES)
        assertTrue(both.contains("length"))
        assertEquals(1, both.list("files")!!.items.size)

        assertEquals(-1L, info(MalformedTorrent.NEGATIVE_LENGTH).int("length"))
        assertNull(info(MalformedTorrent.LENGTH_WRONG_TYPE).int("length"))

        val emptyFiles = info(MalformedTorrent.EMPTY_FILES)
        assertEquals(0, emptyFiles.list("files")!!.items.size)

        val fileMissingLength = info(MalformedTorrent.FILE_MISSING_LENGTH).list("files")!!.items[0] as BencodeValue.BDict
        assertFalse(fileMissingLength.contains("length"))
        assertTrue(fileMissingLength.contains("path"))

        val fileMissingPath = info(MalformedTorrent.FILE_MISSING_PATH).list("files")!!.items[0] as BencodeValue.BDict
        assertTrue(fileMissingPath.contains("length"))
        assertFalse(fileMissingPath.contains("path"))

        assertEquals(-5L, (info(MalformedTorrent.FILE_NEGATIVE_LENGTH).list("files")!!.items[0] as BencodeValue.BDict).int("length"))
        val wrongLengthType = info(MalformedTorrent.FILE_LENGTH_WRONG_TYPE).list("files")!!.items[0] as BencodeValue.BDict
        assertNull(wrongLengthType.int("length"))
        assertNotNull(wrongLengthType.string("length"))

        val duplicates = info(MalformedTorrent.FILE_DUPLICATE_PATH).list("files")!!.items.map { it as BencodeValue.BDict }
        assertEquals(2, duplicates.size)
        assertEquals(
            duplicates[0].list("path")!!.items.map { (it as BencodeValue.BString).text },
            duplicates[1].list("path")!!.items.map { (it as BencodeValue.BString).text },
        )
    }

    @Test
    fun pathSafetyFixturesCarryTraversalOrUnsafeCharacters() {
        fun info(kind: MalformedTorrent): BencodeValue.BDict =
            (Bencode.decode(MalformedTorrentFixtures.bytes(kind)) as BencodeValue.BDict).dict("info")!!

        assertEquals("..", info(MalformedTorrent.NAME_DOT_DOT).stringValue("name"))
        val slashName = info(MalformedTorrent.NAME_WITH_SLASH).stringValue("name")!!
        assertTrue(slashName.contains('/'))
        assertTrue(slashName.contains(".."))

        fun firstPath(kind: MalformedTorrent): List<String> {
            val file = info(kind).list("files")!!.items[0] as BencodeValue.BDict
            return file.list("path")!!.items.map { (it as BencodeValue.BString).text }
        }
        assertEquals(emptyList<String>(), firstPath(MalformedTorrent.FILE_EMPTY_PATH))
        assertEquals(listOf("dir", "", "a.bin"), firstPath(MalformedTorrent.FILE_EMPTY_PATH_SEGMENT))
        assertEquals(listOf("..", "evil.bin"), firstPath(MalformedTorrent.FILE_PATH_DOT_DOT))
        assertEquals(listOf(".", "a.bin"), firstPath(MalformedTorrent.FILE_PATH_DOT))
        assertEquals(listOf("/etc/passwd"), firstPath(MalformedTorrent.FILE_PATH_ABSOLUTE))
        assertTrue(firstPath(MalformedTorrent.FILE_PATH_BACKSLASH)[0].contains('\\'))
        assertTrue(firstPath(MalformedTorrent.FILE_PATH_DRIVE)[0].startsWith("C:"))
        assertTrue(firstPath(MalformedTorrent.FILE_PATH_NUL)[0].contains('\u0000'))
    }

    @Test
    fun v2FixturesViolateBep52Structure() {
        fun top(kind: MalformedTorrent): BencodeValue.BDict =
            Bencode.decode(MalformedTorrentFixtures.bytes(kind)) as BencodeValue.BDict
        fun info(kind: MalformedTorrent): BencodeValue.BDict = top(kind).dict("info")!!

        assertNull(info(MalformedTorrent.V2_MISSING_META_VERSION).int("meta version"))
        assertFalse(info(MalformedTorrent.V2_MISSING_META_VERSION).contains("pieces"))

        assertEquals(2L, info(MalformedTorrent.V2_MISSING_FILE_TREE).int("meta version"))
        assertFalse(info(MalformedTorrent.V2_MISSING_FILE_TREE).contains("file tree"))

        assertEquals(2L, info(MalformedTorrent.V2_FILE_TREE_NOT_DICT).int("meta version"))
        assertNull(info(MalformedTorrent.V2_FILE_TREE_NOT_DICT).dict("file tree"))
        assertNotNull(info(MalformedTorrent.V2_FILE_TREE_NOT_DICT).string("file tree"))

        assertEquals(8_192L, info(MalformedTorrent.V2_PIECE_LENGTH_TOO_SMALL).int("piece length"))
        assertEquals(24_576L, info(MalformedTorrent.V2_PIECE_LENGTH_NOT_POWER_OF_TWO).int("piece length"))

        val tree = info(MalformedTorrent.V2_BAD_PIECES_ROOT_LENGTH).dict("file tree")!!
        val leaf = tree.dict(TorrentFixtures.DEFAULT_SINGLE_NAME)!!.dict("")!!
        assertEquals(31, leaf.string("pieces root")!!.bytes.size)

        val fullV2Multi = top(MalformedTorrent.V2_MISSING_PIECE_LAYERS)
        val validV2Multi = Bencode.decode(TorrentFixtures.defaultV2MultiFile().bytes()) as BencodeValue.BDict
        assertNotNull(validV2Multi.dict("piece layers"))
        assertFalse(fullV2Multi.contains("piece layers"))
        assertEquals(2L, fullV2Multi.dict("info")!!.int("meta version"))
    }
}
