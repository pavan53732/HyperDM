package com.hyperdm.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionPortAttributionTest {
    private val sessions = SessionTabIdMap<String>()

    @Test fun `exact sender session resolves its currently leased controller`() {
        val first = Any()
        val replacement = Any()
        sessions.register("renderer", "first")
        sessions.register("other-renderer", "other")
        fun resolve(session: String?) = sessionPortConnection(session, sessions) { id ->
            if (id == "first") first else replacement
        }
        assertEquals(first, resolve("renderer"))
        sessions.register("renderer", "replacement")
        assertEquals(replacement, resolve("renderer"))
        assertEquals(replacement, resolve("other-renderer"))
    }

    @Test fun `unknown or absent sender fails open without consulting the selected tab`() {
        sessions.register("renderer", "selected")
        var consulted = false
        fun resolve(session: String?) = sessionPortConnection(session, sessions) { consulted = true; Any() }
        assertNull(resolve(null))
        assertNull(resolve("unknown"))
        assertEquals(false, consulted)
    }

    @Test fun `lease release disconnects attribution for the exact previous renderer`() {
        sessions.register("renderer", "tab")
        sessions.register("other-renderer", "other")
        assertEquals("tab", sessions.unregister("renderer"))
        assertNull(sessions.tabIdFor("renderer"))
        assertEquals("other", sessions.tabIdFor("other-renderer"))
        assertNull(sessions.unregister("renderer"))
    }
}
