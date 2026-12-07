package com.hyperdm.app.manage

import com.hyperdm.browser.protection.SiteKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManageCoordinatorTest {

    @Test
    fun `history records only ordinary committed visits through the registry`() {
        val c = ManageCoordinator()
        val tab = c.openTab()
        tab.onTopLevelNavigationCommitted("https://example.com/a")
        tab.onTitleChanged("Example A")

        val priv = c.openPrivateTab()
        priv.onTopLevelNavigationCommitted("https://secret.example.com")

        assertEquals(1, c.recentHistory().size)
        assertEquals("example.com/…", c.recentHistory().single().urlLabel)
        assertEquals(1, c.privateTabIds.size)
        assertTrue(c.privateSessionActive)
    }

    @Test
    fun `bookmarks are created from tab metadata and listed newest first`() {
        val c = ManageCoordinator()
        val tab = c.openTab()
        tab.onTopLevelNavigationCommitted("https://example.com/a")
        tab.onTitleChanged("Example A")

        val b = c.addBookmark(tab.tabId)
        assertNotNull(b)
        assertEquals("Example A", b!!.title)
        assertEquals("example.com/…", b.urlLabel)
        assertEquals(1, c.bookmarks().size)

        assertTrue(c.removeBookmark(b.id))
        assertTrue(c.bookmarks().isEmpty())
        assertNull(c.addBookmark("missing-tab"))
    }

    @Test
    fun `closing the private session revokes download consents`() {
        val c = ManageCoordinator()
        val priv = c.openPrivateTab()

        val consent = c.requestDownloadConsent()
        assertTrue(c.durableDownloadAllowed(priv.tabId, consent))
        assertFalse(c.durableDownloadAllowed(priv.tabId, consent))

        val priv2 = c.openPrivateTab()
        val consent2 = c.requestDownloadConsent()
        c.closePrivateSession()
        assertFalse(c.durableDownloadAllowed(priv2.tabId, consent2))
        assertFalse(c.privateSessionActive)
    }

    @Test
    fun `import sanitizes and export is url-free and round-trips`() {
        val c = ManageCoordinator()

        val link = c.importLink("https://user:pw@example.com/video.mp4")
        assertNotNull(link)
        assertEquals("https://example.com/video.mp4", link!!.url)
        assertTrue(link.likelyDirectFile)

        val tab = c.openTab()
        tab.onTopLevelNavigationCommitted("https://example.com/a")
        c.addBookmark(tab.tabId)

        val exported = c.exportBookmarks()
        assertFalse(exported.contains("://"))
        assertFalse(exported.contains("@"))
        assertEquals(1, c.importBookmarks(exported).size)
    }

    @Test
    fun `batch selection is bounded and confirm is explicit`() {
        val c = ManageCoordinator()
        val sel = c.batchSelection()

        for (i in 1..20) {
            assertTrue(sel.select("link-$i"))
        }
        assertFalse(sel.select("link-21"))

        val confirmed = c.confirmBatch()
        assertEquals(20, confirmed.ids.size)
        assertEquals(20, sel.count)
    }

    @Test
    fun `site controls toggle per site`() {
        val c = ManageCoordinator()
        val site = SiteKey("example.com")

        assertEquals(com.hyperdm.browser.protection.ProtectionLevel.STANDARD, c.siteControlState(site).protectionLevel)
        val relaxed = c.toggleSiteProtection(site)
        assertEquals(com.hyperdm.browser.protection.ProtectionLevel.RELAXED, relaxed.protectionLevel)
        assertEquals(
            com.hyperdm.browser.protection.ProtectionLevel.STANDARD,
            c.siteControlState(SiteKey("other.example")).protectionLevel,
        )
    }
}
