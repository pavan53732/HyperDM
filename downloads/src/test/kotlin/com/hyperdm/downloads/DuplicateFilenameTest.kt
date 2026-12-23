package com.hyperdm.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class DuplicateFilenameTest {
    @Test fun autoRename() {
        assertEquals("v (2).mp4", DuplicateFilename.resolve("v.mp4", setOf("v.mp4"), false))
    }
    @Test fun overwriteKeepsName() {
        assertEquals("v.mp4", DuplicateFilename.resolve("v.mp4", setOf("v.mp4"), true))
    }
    @Test fun noCollision() {
        assertEquals("v.mp4", DuplicateFilename.resolve("v.mp4", setOf("other.mp4"), false))
    }
}
