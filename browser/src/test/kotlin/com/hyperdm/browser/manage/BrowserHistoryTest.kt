package com.hyperdm.browser.manage

import com.hyperdm.browser.session.IdGenerator
import com.hyperdm.browser.session.PrivacyMode
import com.hyperdm.browser.session.TabSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserHistoryTest {

    private fun recorder(
        clock: () -> Long = { 0L },
        maxEntries: Int = BrowserHistory.MAX_ENTRIES,
    ): BrowserHistory = BrowserHistory(IdGenerator.sequential("h"), clock, maxEntries)

    private fun tab(
        id: String,
        isPrivate: Boolean = false,
        url: String = "https://example.com",
    ): TabSession {
        val t = TabSession.create(
            tabId = id,
            privacyMode = if (isPrivate) PrivacyMode.PRIVATE else PrivacyMode.NORMAL,
        )
        t.onTopLevelNavigationCommitted(url)
        t.onTitleChanged("Title")
        return t
    }

    @Test
    fun `records ordinary commits newest first`() {
        val r = recorder()
        r.recordCommittedVisit(tab("t1", url = "https://a.example.com"), "https://a.example.com")
        r.recordCommittedVisit(tab("t2", url = "https://b.example.com"), "https://b.example.com")

        val recent = r.recent()
        assertEquals(2, recent.size)
        assertEquals("t2", recent[0].tabId)
        assertEquals("b.example.com/…", recent[0].urlLabel)
        assertEquals("https://b.example.com", recent[0].sourceUrl)
        assertEquals("t2", recent[0].tabId)
    }

    @Test
    fun `private tabs are never recorded`() {
        val r = recorder()
        r.recordCommittedVisit(
            tab("p", isPrivate = true, url = "https://secret.example.com"),
            "https://secret.example.com",
        )
        assertTrue(r.recent().isEmpty())
    }

    @Test
    fun `non-http or unparseable visits are skipped`() {
        val r = recorder()
        r.recordCommittedVisit(tab("t1"), "intent://launch")
        r.recordCommittedVisit(tab("t2"), "not a url")
        r.recordCommittedVisit(tab("t3"), "")
        assertTrue(r.recent().isEmpty())
    }

    @Test
    fun `keeps only the most recent bound`() {
        val r = recorder(maxEntries = 3)
        repeat(5) { i ->
            r.recordCommittedVisit(tab("t$i", url = "https://$i.example.com"), "https://$i.example.com")
        }
        assertEquals(3, r.size())
        assertEquals(listOf("t4", "t3", "t2"), r.recent().map { it.tabId })
    }

    @Test
    fun `remove and clear work`() {
        val r = recorder()
        r.recordCommittedVisit(tab("t1", url = "https://a.example.com"), "https://a.example.com")
        val e = r.recent().single()
        assertTrue(r.remove(e.id))
        assertFalse(r.remove(e.id))
        r.recordCommittedVisit(tab("t2", url = "https://b.example.com"), "https://b.example.com")
        r.clear()
        assertTrue(r.recent().isEmpty())
    }

    @Test
    fun `filter matches title and label`() {
        val r = recorder()
        r.recordCommittedVisit(tab("t1", url = "https://a.example.com"), "https://a.example.com")
        r.recordCommittedVisit(tab("t2", url = "https://b.example.com"), "https://b.example.com")

        assertEquals(listOf("t1"), r.recent("a.example").map { it.tabId })
        assertEquals(listOf("t2"), r.recent("b.example").map { it.tabId })
        assertEquals(2, r.recent("title").size)
    }
}
