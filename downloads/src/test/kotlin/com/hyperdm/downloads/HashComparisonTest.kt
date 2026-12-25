package com.hyperdm.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HashComparisonTest {
    @Test fun sha256Matches() {
        val f = File(System.getProperty("java.io.tmpdir"), "hd-hash-${System.nanoTime()}.bin").apply { writeText("abc"); deleteOnExit() }
        val h = HashComparison.sha256(f)!!
        assertTrue(HashComparison.matches(h, h))
    }
    @Test fun sha256Mismatch() {
        assertFalse(HashComparison.matches("aaa", "bbb"))
    }
    @Test fun sha256NullForMissing() {
        assertEquals(null, HashComparison.sha256(File(System.getProperty("java.io.tmpdir"), "hd-missing-${System.nanoTime()}")))
    }
    @Test fun matchesHandlesBlankAndCase() {
        val h = HashComparison.sha256("abc".byteInputStream())!!
        assertTrue(HashComparison.matches("  ${h.uppercase()}  ", h))
        assertFalse(HashComparison.matches("  ", h))
        assertFalse(HashComparison.matches(h, null))
        assertFalse(HashComparison.matches(null, h))
    }
    @Test fun downloadHashCompareOutcomes() {
        val f = File(System.getProperty("java.io.tmpdir"), "hd-hash-cmp-${System.nanoTime()}.bin").apply { writeText("abc"); deleteOnExit() }
        val h = DownloadHash.sha256(f)
        assertEquals(HashMatchResult.MATCH, DownloadHash.compare(f, "SHA-256:${h.uppercase()}"))
        assertEquals(HashMatchResult.MISMATCH, DownloadHash.compare(f, "00".repeat(32)))
        assertEquals(HashMatchResult.NO_REFERENCE, DownloadHash.compare(f, "   "))
        assertEquals(HashMatchResult.NO_REFERENCE, DownloadHash.compare(f, "not-a-sha256"))
    }
}
