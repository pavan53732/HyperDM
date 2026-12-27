package com.hyperdm.downloads.torrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentInputParserTest {

    private val v1Lower = "0123456789abcdef0123456789abcdef01234567"
    private val v1Upper = v1Lower.uppercase()
    private val v2Lower = "ab".repeat(32)

    private fun invalidCode(raw: String): TorrentErrorCode {
        val result = TorrentInputParser.parseMagnet(raw)
        assertFalse("expected invalid magnet: $raw", result.isValid)
        val error = result.errorOrNull()
        assertTrue("missing typed error", error != null)
        return error!!.code
    }

    private fun invalidHashCode(raw: String): TorrentErrorCode {
        val result = TorrentInputParser.parseInfoHash(raw)
        assertFalse("expected invalid hash: $raw", result.isValid)
        return result.errorOrNull()!!.code
    }

    @Test
    fun validHexMagnetParsesNameTrackersLengthAndWebSeeds() {
        val raw = "magnet:?xt=urn:btih:$v1Upper" +
            "&dn=Ubuntu%2024.04" +
            "&tr=udp%3A%2F%2Ftracker.example.org%3A1337%2Fannounce" +
            "&tr=http://tracker2.example/announce" +
            "&tr=http://tracker2.example/announce" +
            "&tr=not-a-tracker" +
            "&tr=ftp://wrong.example/announce" +
            "&xl=12345" +
            "&ws=https%3A%2F%2Fseed.example%2Ffile" +
            "&ws=ftp%3A%2F%2Fbad.example%2Ffile"

        val result = TorrentInputParser.parseMagnet(raw)
        assertTrue(result.isValid)
        val link = result.getOrNull()!!
        assertEquals(v1Lower, link.infoHash.v1)
        assertNull(link.infoHash.v2)
        assertFalse(link.infoHash.isV2)
        assertEquals("Ubuntu 24.04", link.displayName)
        assertEquals(
            listOf("udp://tracker.example.org:1337/announce", "http://tracker2.example/announce"),
            link.trackers,
        )
        assertEquals(listOf("https://seed.example/file"), link.webSeeds)
        assertEquals(12345L, link.exactLength)
    }

    @Test
    fun base32V1DecodesToHex() {
        val allOnes = TorrentInputParser.parseMagnet("magnet:?xt=urn:btih:${"7".repeat(32)}").getOrNull()!!
        assertEquals("f".repeat(40), allOnes.infoHash.v1)

        val allZeros = TorrentInputParser.parseMagnet("magnet:?xt=urn:btih:${"A".repeat(32)}").getOrNull()!!
        assertEquals("0".repeat(40), allZeros.infoHash.v1)

        val lowercase = TorrentInputParser.parseMagnet("magnet:?xt=urn:btih:${"a".repeat(32)}").getOrNull()!!
        assertEquals("0".repeat(40), lowercase.infoHash.v1)
    }

    @Test
    fun v2MagnetParsesMultihash() {
        val result = TorrentInputParser.parseMagnet("magnet:?xt=urn:btmh:1220${v2Lower.uppercase()}")
        assertTrue(result.isValid)
        val hash = result.getOrNull()!!.infoHash
        assertNull(hash.v1)
        assertEquals(v2Lower, hash.v2)
        assertTrue(hash.isV2)
        assertFalse(hash.isV1)
        assertFalse(hash.isHybrid)
    }

    @Test
    fun hybridMagnetCarriesBothInfoHashes() {
        val result = TorrentInputParser.parseMagnet(
            "magnet:?xt=urn:btih:$v1Upper&xt=urn:btmh:1220$v2Lower&xt=urn:btih:$v1Lower",
        )
        assertTrue(result.isValid)
        val hash = result.getOrNull()!!.infoHash
        assertEquals(v1Lower, hash.v1)
        assertEquals(v2Lower, hash.v2)
        assertTrue(hash.isHybrid)
        assertTrue(hash.overlaps(TorrentInfoHash(v1 = v1Lower)))
        assertTrue(hash.overlaps(TorrentInfoHash(v2 = v2Lower)))
    }

    @Test
    fun magnetSchemeKeysAndTopicPrefixAreCaseInsensitive() {
        val result = TorrentInputParser.parseMagnet(
            "  MAGNET:?XT=URN:BTIH:$v1Upper&TR=UDP://tracker.example:80/announce  ",
        )
        assertTrue(result.isValid)
        val link = result.getOrNull()!!
        assertEquals(v1Lower, link.infoHash.v1)
        assertEquals(listOf("UDP://tracker.example:80/announce"), link.trackers)
    }

    @Test
    fun blankDisplayNameAndNegativeExactLengthAreDropped() {
        val link = TorrentInputParser.parseMagnet(
            "magnet:?xt=urn:btih:$v1Lower&dn=%20%20&xl=-5",
        ).getOrNull()!!
        assertNull(link.displayName)
        assertNull(link.exactLength)
        assertTrue(link.trackers.isEmpty())
    }

    @Test
    fun malformedAndInvalidMagnetsMapToTypedErrors() {
        assertEquals(
            TorrentErrorCode.NOT_A_MAGNET_URI,
            invalidCode("https://example.com/file.torrent"),
        )
        assertEquals(
            TorrentErrorCode.MALFORMED_MAGNET_URI,
            invalidCode("magnet:xt=urn:btih:$v1Lower"),
        )
        assertEquals(
            TorrentErrorCode.MALFORMED_MAGNET_URI,
            invalidCode("magnet:?xt=urn:btih:$v1Lower&dn=%ZZ"),
        )
        assertEquals(
            TorrentErrorCode.MALFORMED_MAGNET_URI,
            invalidCode("magnet:?xt=urn:btih:$v1Lower&flag"),
        )
        assertEquals(
            TorrentErrorCode.MALFORMED_MAGNET_URI,
            invalidCode("magnet:?xt=urn:btih:$v1Lower&dn=%2"),
        )
        assertEquals(
            TorrentErrorCode.MISSING_INFO_HASH,
            invalidCode("magnet:?"),
        )
        assertEquals(
            TorrentErrorCode.MISSING_INFO_HASH,
            invalidCode("magnet:?dn=no-hash-here"),
        )
        assertEquals(
            TorrentErrorCode.INVALID_V1_INFO_HASH,
            invalidCode("magnet:?xt=urn:btih:abc"),
        )
        assertEquals(
            TorrentErrorCode.INVALID_V1_INFO_HASH,
            invalidCode("magnet:?xt=urn:btih:${"g".repeat(40)}"),
        )
        assertEquals(
            TorrentErrorCode.INVALID_V1_INFO_HASH,
            invalidCode("magnet:?xt=urn:btih:${"0".repeat(31)}1"),
        )
        assertEquals(
            TorrentErrorCode.UNSUPPORTED_MAGNET_TOPIC,
            invalidCode("magnet:?xt=urn:sha1:${"a".repeat(40)}"),
        )
        assertEquals(
            TorrentErrorCode.INVALID_V2_INFO_HASH,
            invalidCode("magnet:?xt=urn:btmh:1220${"z".repeat(64)}"),
        )
        assertEquals(
            TorrentErrorCode.INVALID_V2_INFO_HASH,
            invalidCode("magnet:?xt=urn:btmh:1120${"a".repeat(64)}"),
        )
        assertEquals(
            TorrentErrorCode.INVALID_V2_INFO_HASH,
            invalidCode("magnet:?xt=urn:btmh:1220${"a".repeat(62)}"),
        )
        assertEquals(
            TorrentErrorCode.INVALID_V1_INFO_HASH,
            invalidCode("magnet:?xt=urn:btih:$V1_A&xt=urn:btih:$V1_B"),
        )
        assertEquals(
            TorrentErrorCode.INVALID_V2_INFO_HASH,
            invalidCode("magnet:?xt=urn:btmh:1220$V2_A&xt=urn:btmh:1220$V2_B"),
        )
    }

    @Test
    fun parseInfoHashAcceptsHexBase32AndPrefixedForms() {
        assertEquals(v1Lower, TorrentInputParser.parseInfoHash(v1Upper).getOrNull()!!.v1)
        assertEquals(v1Lower, TorrentInputParser.parseInfoHash("  $v1Lower  ").getOrNull()!!.v1)
        assertEquals("f".repeat(40), TorrentInputParser.parseInfoHash("7".repeat(32)).getOrNull()!!.v1)
        assertEquals(v2Lower, TorrentInputParser.parseInfoHash(v2Lower.uppercase()).getOrNull()!!.v2)
        assertEquals(v1Lower, TorrentInputParser.parseInfoHash("urn:btih:$v1Upper").getOrNull()!!.v1)
        assertEquals(v2Lower, TorrentInputParser.parseInfoHash("urn:btmh:1220$v2Lower").getOrNull()!!.v2)
    }

    @Test
    fun parseInfoHashRejectsInvalidInputWithTypedErrors() {
        assertEquals(TorrentErrorCode.INVALID_INFO_HASH_INPUT, invalidHashCode(""))
        assertEquals(TorrentErrorCode.INVALID_INFO_HASH_INPUT, invalidHashCode("   "))
        assertEquals(TorrentErrorCode.INVALID_INFO_HASH_INPUT, invalidHashCode("not-a-hash"))
        assertEquals(TorrentErrorCode.INVALID_INFO_HASH_INPUT, invalidHashCode("a".repeat(39)))
        assertEquals(TorrentErrorCode.INVALID_INFO_HASH_INPUT, invalidHashCode("g".repeat(40)))
        assertEquals(TorrentErrorCode.INVALID_INFO_HASH_INPUT, invalidHashCode("g".repeat(64)))
        assertEquals(TorrentErrorCode.INVALID_INFO_HASH_INPUT, invalidHashCode("a".repeat(63)))
        assertEquals(TorrentErrorCode.INVALID_V1_INFO_HASH, invalidHashCode("urn:btih:bad"))
        assertEquals(TorrentErrorCode.INVALID_V2_INFO_HASH, invalidHashCode("urn:btmh:1220xyz"))
        assertEquals(TorrentErrorCode.UNSUPPORTED_MAGNET_TOPIC, invalidHashCode("urn:sha256:${"a".repeat(64)}"))
    }

    @Test
    fun parseTextInputClassifiesMagnetAndHash() {
        val magnet = TorrentInputParser.parseTextInput("magnet:?xt=urn:btih:$v1Lower").getOrNull()
        assertTrue(magnet is TorrentTextInput.Magnet)
        assertEquals(v1Lower, (magnet as TorrentTextInput.Magnet).link.infoHash.v1)

        val hash = TorrentInputParser.parseTextInput("  $V1_A  ").getOrNull()
        assertTrue(hash is TorrentTextInput.InfoHash)
        assertEquals(V1_A, (hash as TorrentTextInput.InfoHash).infoHash.v1)

        val empty = TorrentInputParser.parseTextInput("   ")
        assertEquals(TorrentErrorCode.INVALID_INFO_HASH_INPUT, empty.errorOrNull()!!.code)

        val badMagnet = TorrentInputParser.parseTextInput("magnet:oops")
        assertEquals(TorrentErrorCode.MALFORMED_MAGNET_URI, badMagnet.errorOrNull()!!.code)
    }

    @Test
    fun magnetLinkAndErrorInvariants() {
        assertThrows(IllegalArgumentException::class.java) {
            MagnetLink(infoHash = TorrentInfoHash(v1 = V1_A), displayName = " ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            MagnetLink(infoHash = TorrentInfoHash(v1 = V1_A), exactLength = -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MagnetLink(infoHash = TorrentInfoHash(v1 = V1_A), trackers = listOf("ftp://tracker.example/announce"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            TorrentError(TorrentErrorCode.ENGINE_ERROR, "  ")
        }
        val error = TorrentError(TorrentErrorCode.STORAGE_ERROR, "Storage is full.", retryable = true)
        assertTrue(error.retryable)
    }

    @Test
    fun trackerUrlPolicyChecksSchemesAndHosts() {
        assertTrue(TrackerUrlPolicy.isSupported("udp://tracker.example:1337/announce"))
        assertTrue(TrackerUrlPolicy.isSupported("http://tracker.example/announce"))
        assertTrue(TrackerUrlPolicy.isSupported("https://tracker.example/announce?passkey=abc"))
        assertTrue(TrackerUrlPolicy.isSupported("  https://tracker.example/announce  "))
        assertFalse(TrackerUrlPolicy.isSupported(""))
        assertFalse(TrackerUrlPolicy.isSupported("ftp://tracker.example/announce"))
        assertFalse(TrackerUrlPolicy.isSupported("udp://"))
        assertFalse(TrackerUrlPolicy.isSupported("not a url"))
        assertFalse(TrackerUrlPolicy.isSupported("http:///no-host"))
    }
}
