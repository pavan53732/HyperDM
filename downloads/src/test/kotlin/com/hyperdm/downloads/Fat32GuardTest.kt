package com.hyperdm.downloads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Fat32GuardTest {
    @Test fun exceeds() {
        assertTrue(Fat32Guard.exceedsFat32Limit(5L * 1024 * 1024 * 1024))
        assertNotNull(Fat32Guard.errorMessage(5L * 1024 * 1024 * 1024))
    }
    @Test fun ok() {
        assertNull(Fat32Guard.errorMessage(1000L))
    }
    @Test fun boundaryAtFourGiB() {
        val fourGiB = 4L * 1024 * 1024 * 1024
        assertFalse(Fat32Guard.exceedsFat32Limit(fourGiB - 1))
        assertNull(Fat32Guard.errorMessage(fourGiB - 1))
        assertTrue(Fat32Guard.exceedsFat32Limit(fourGiB))
        assertNotNull(Fat32Guard.errorMessage(fourGiB))
    }
}
