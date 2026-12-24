package com.hyperdm.downloads.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HttpTransportScopePolicyTest {
    @Test
    fun `206 totals are validated across the complete Long range without addition overflow`() {
        assertEquals(4096L, HttpTransportScopePolicy.totalFromContentRange("bytes 0-1023/4096"))
        assertEquals(Long.MAX_VALUE, HttpTransportScopePolicy.totalFromContentRange("bytes 0-0/${Long.MAX_VALUE}"))
        assertNull(HttpTransportScopePolicy.totalFromContentRange("bytes 0-1023/not-a-size"))
        assertNull(HttpTransportScopePolicy.totalFromContentRange("bytes 100-99/999"))
        assertNull(HttpTransportScopePolicy.totalFromContentRange("bytes 0-99/99"))
        assertEquals(100L, HttpTransportScopePolicy.totalFromContentRange("bytes 0-99/100"))
        assertNull(HttpTransportScopePolicy.totalFromContentRange("bytes 1-${Long.MAX_VALUE}/${Long.MAX_VALUE}"))
        assertNull(HttpTransportScopePolicy.totalFromContentRange("bytes 0-9223372036854775807/${Long.MAX_VALUE}"))
    }

    @Test
    fun `range synthesis caps sizes rather than overflowing at Long unit boundary`() {
        assertEquals("bytes=0-99", HttpTransportScopePolicy.rangeHeader(0, 100))
        assertEquals("bytes=1-99", HttpTransportScopePolicy.rangeHeader(1, 99))
        // An open-ended suffix is admitted only by DirectTransfer's validator path, not this helper.
        assertNull(HttpTransportScopePolicy.rangeHeader(1, 0))
        assertNull(HttpTransportScopePolicy.rangeHeader(-1, 100))
        assertNull(HttpTransportScopePolicy.rangeHeader(100, 0))
        assertNull(HttpTransportScopePolicy.rangeHeader(Long.MAX_VALUE, 2))
    }
}
