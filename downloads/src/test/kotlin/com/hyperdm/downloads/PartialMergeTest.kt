package com.hyperdm.downloads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PartialMergeTest {
    @Test fun allows95PlusUnder25Missing() {
        assertTrue(PartialMerge.allowed(totalParts = 100, completedParts = 96, missingParts = 4))
    }
    @Test fun rejectsTooManyMissing() {
        assertFalse(PartialMerge.allowed(totalParts = 100, completedParts = 80, missingParts = 26))
    }
    @Test fun rejectsLowRatio() {
        assertFalse(PartialMerge.allowed(totalParts = 100, completedParts = 90, missingParts = 10))
    }
}
