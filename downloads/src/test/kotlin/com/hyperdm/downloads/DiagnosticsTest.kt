package com.hyperdm.downloads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsTest {
    @Test fun offByDefault() { assertFalse(Diagnostics.enabled(false)) }
    @Test fun onWhenEnabled() { assertTrue(Diagnostics.enabled(true)) }
    @Test fun redactsUrl() { assertTrue(Diagnostics.sanitizeLine("see https://example.com/secret").contains("[redacted-url]")) }
}
