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
}
