package com.hyperdm.downloads.torrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentInfoHashTest {

    @Test
    fun factoriesNormalizeCaseAndRejectInvalidParts() {
        val upper = "ABCDEF0123456789ABCDEF0123456789ABCDEF01"
        assertEquals(upper.lowercase(), TorrentInfoHash.v1(upper)!!.v1)
        assertEquals("01".repeat(32), TorrentInfoHash.v2("01".repeat(32).uppercase())!!.v2)
        assertNull(TorrentInfoHash.v1("abc"))
        assertNull(TorrentInfoHash.v2("abc"))
        assertNull(TorrentInfoHash.of(null, null))
        assertNull(TorrentInfoHash.of("short", "01".repeat(32)))
        assertNull(TorrentInfoHash.of(V1_A, "short"))
        val hybrid = TorrentInfoHash.of(V1_A.uppercase(), V2_A)!!
        assertEquals(V1_A, hybrid.v1)
        assertEquals(V2_A, hybrid.v2)
        assertTrue(hybrid.isHybrid)
    }

    @Test
    fun constructorRejectsNonCanonicalHashes() {
        assertThrows(IllegalArgumentException::class.java) { TorrentInfoHash() }
        assertThrows(IllegalArgumentException::class.java) { TorrentInfoHash(v1 = V1_A.uppercase()) }
        assertThrows(IllegalArgumentException::class.java) { TorrentInfoHash(v1 = "a".repeat(39)) }
        assertThrows(IllegalArgumentException::class.java) { TorrentInfoHash(v2 = "1".repeat(63)) }
        assertThrows(IllegalArgumentException::class.java) { TorrentInfoHash(v2 = "G".repeat(64)) }
    }

    @Test
    fun canonicalKeysDistinguishHashVersions() {
        val v1 = TorrentInfoHash(v1 = V1_A)
        val v2 = TorrentInfoHash(v2 = V2_A)
        val hybrid = TorrentInfoHash(v1 = V1_A, v2 = V2_A)
        assertEquals("v1:$V1_A", v1.canonicalKey)
        assertEquals("v2:$V2_A", v2.canonicalKey)
        assertEquals("v1:$V1_A|v2:$V2_A", hybrid.canonicalKey)
        assertEquals(3, setOf(v1, v2, hybrid).map { it.canonicalKey }.distinct().size)
        assertTrue(v1.isV1 && !v1.isV2 && !v1.isHybrid)
        assertTrue(v2.isV2 && !v2.isV1 && !v2.isHybrid)
    }

    @Test
    fun overlapsFollowsSharedV1OrV2Hash() {
        val v1 = TorrentInfoHash(v1 = V1_A)
        val otherV1 = TorrentInfoHash(v1 = V1_B)
        val v2 = TorrentInfoHash(v2 = V2_A)
        val hybrid = TorrentInfoHash(v1 = V1_A, v2 = V2_A)
        val otherHybrid = TorrentInfoHash(v1 = V1_B, v2 = V2_B)

        assertTrue(v1.overlaps(v1))
        assertTrue(v1.overlaps(hybrid))
        assertTrue(hybrid.overlaps(v1))
        assertTrue(v2.overlaps(hybrid))
        assertTrue(hybrid.overlaps(v2))
        assertFalse(v1.overlaps(otherV1))
        assertFalse(v1.overlaps(v2))
        assertFalse(v2.overlaps(TorrentInfoHash(v2 = V2_B)))
        assertFalse(hybrid.overlaps(otherHybrid))
    }

    @Test
    fun duplicateDetectionFindsAnySharedHashInCreationOrder() {
        val existing = listOf(
            sampleState(id = "job-1", infoHash = TorrentInfoHash(v1 = V1_A), addedAt = 10L),
            sampleState(id = "job-2", infoHash = TorrentInfoHash(v1 = V1_B, v2 = V2_B), addedAt = 20L),
        )

        assertEquals("job-1", TorrentDuplicateDetection.findDuplicate(TorrentInfoHash(v1 = V1_A), existing)!!.id)
        assertEquals("job-1", TorrentDuplicateDetection.findDuplicate(TorrentInfoHash(v1 = V1_A, v2 = V2_A), existing)!!.id)
        assertEquals("job-2", TorrentDuplicateDetection.findDuplicate(TorrentInfoHash(v2 = V2_B), existing)!!.id)
        assertNull(TorrentDuplicateDetection.findDuplicate(TorrentInfoHash(v1 = V1_C), existing))
        assertNull(TorrentDuplicateDetection.findDuplicate(TorrentInfoHash(v2 = V2_A), existing))
        assertTrue(TorrentDuplicateDetection.isDuplicate(TorrentInfoHash(v1 = V1_B), existing))
        assertFalse(TorrentDuplicateDetection.isDuplicate(TorrentInfoHash(v2 = V2_A), existing))
        assertNull(TorrentDuplicateDetection.findDuplicate(TorrentInfoHash(v1 = V1_A), emptyList()))
    }

    @Test
    fun duplicateDetectionOfFirstMatchingJobWinsWhenTwoOverlap() {
        val existing = listOf(
            sampleState(id = "first", infoHash = TorrentInfoHash(v1 = V1_A, v2 = V2_A)),
            sampleState(id = "second", infoHash = TorrentInfoHash(v1 = V1_A)),
        )
        assertEquals(
            "first",
            TorrentDuplicateDetection.findDuplicate(TorrentInfoHash(v2 = V2_A), existing)!!.id,
        )
    }
}
