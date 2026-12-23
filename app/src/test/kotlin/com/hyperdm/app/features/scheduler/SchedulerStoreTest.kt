package com.hyperdm.app.features.scheduler

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** `cleanUrl` is the last validation before a scheduled link reaches the browser. */
@RunWith(RobolectricTestRunner::class)
class SchedulerStoreTest {

    private val store = SchedulerStore(ApplicationProvider.getApplicationContext())

    @Test
    fun `cleanUrl strips credentials and fragment and keeps path and query`() {
        assertEquals(
            "https://example.com/video.mp4?a=1",
            store.cleanUrl("https://user:pw@example.com/video.mp4?a=1#t=3"),
        )
    }

    @Test
    fun `cleanUrl keeps an explicit port`() {
        assertEquals("http://example.com:8080/a", store.cleanUrl("http://example.com:8080/a#x"))
    }

    @Test
    fun `cleanUrl rejects non-http hostless blank and pipe input`() {
        assertNull(store.cleanUrl("javascript:alert(1)"))
        assertNull(store.cleanUrl("https:///path"))
        assertNull(store.cleanUrl("   "))
        assertNull(store.cleanUrl("https://example.com/a|b"))
    }
}
