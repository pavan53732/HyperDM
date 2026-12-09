package com.hyperdm.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Covers the GeckoView-free part of media attribution. The JSON message parser stays in
 * [HyperDMBrowser] because it depends on `android.net.Uri`, so these tests exercise the
 * session-to-HyperDM-tab lookup that stamps an observation.
 */
class HyperDMTabAttributionTest {

    @Test
    fun `registered session maps to its HyperDM tab id`() {
        val sessions = SessionTabIdMap<String>()

        sessions.register("gecko-session-1", "tab-1")

        assertEquals("tab-1", sessions.tabIdFor("gecko-session-1"))
    }

    @Test
    fun `unknown session maps to null instead of an engine id`() {
        val sessions = SessionTabIdMap<String>()
        sessions.register("gecko-session-1", "tab-1")

        assertNull(sessions.tabIdFor("gecko-session-2"))
    }

    @Test
    fun `null session maps to null`() {
        val sessions = SessionTabIdMap<String>()

        assertNull(sessions.tabIdFor(null))
    }

    @Test
    fun `unregistered session no longer maps`() {
        val sessions = SessionTabIdMap<String>()
        sessions.register("gecko-session-1", "tab-1")

        sessions.unregister("gecko-session-1")

        assertNull(sessions.tabIdFor("gecko-session-1"))
    }

    @Test
    fun `sessions map independently`() {
        val sessions = SessionTabIdMap<String>()
        sessions.register("gecko-session-1", "tab-1")
        sessions.register("gecko-session-2", "tab-2")

        assertEquals("tab-1", sessions.tabIdFor("gecko-session-1"))
        assertEquals("tab-2", sessions.tabIdFor("gecko-session-2"))
    }
}
