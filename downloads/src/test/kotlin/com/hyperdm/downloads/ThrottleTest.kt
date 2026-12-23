package com.hyperdm.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThrottleTest {
    @Test fun unlimited() { assertEquals(0L, Throttle.delayMsForBytes(1000, 0)) }
    @Test fun limited() { assertTrue(Throttle.delayMsForBytes(1024, 1) > 0) }
}
