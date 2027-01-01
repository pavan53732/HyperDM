package com.hyperdm.app.di

import com.hyperdm.app.downloads.PendingEditorRequest
import com.hyperdm.app.features.downloadeditor.DownloadEditorOrigin
import com.hyperdm.app.features.linkgrabber.GrabberLaunchRequest
import com.hyperdm.app.features.pageresources.PageResourceRow
import com.hyperdm.app.features.savedpages.PendingSavedPageRequest
import com.hyperdm.downloads.cloud.CloudLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Pure JVM tests for the Wave 1 handoff holders: one-shot consume semantics, caps, and instance
 * isolation. No Android, no Robolectric, no logging of the values under test.
 */
class HandoffStateTest {

    // --- PendingDestinationHolder -------------------------------------------------------------

    @Test
    fun destination_consume_returns_value_once() {
        val holder = PendingDestinationHolder()
        holder.set("hyperdm://downloads")

        assertEquals("hyperdm://downloads", holder.consume())
        assertNull(holder.consume())
    }

    @Test
    fun destination_set_null_clears() {
        val holder = PendingDestinationHolder()
        holder.set("hyperdm://downloads")
        holder.set(null)

        assertNull(holder.consume())
    }

    // --- PendingShareHolder -------------------------------------------------------------------

    @Test
    fun share_accept_trims_and_consumes_once() {
        val holder = PendingShareHolder()
        holder.accept("  https://example.test/shared  ")

        assertEquals("https://example.test/shared", holder.consume())
        assertNull(holder.consume())
    }

    @Test
    fun share_accept_ignores_blank() {
        val holder = PendingShareHolder()
        holder.accept("   ")

        assertNull(holder.consume())
    }

    // --- PendingEditorRequestHolder -----------------------------------------------------------

    @Test
    fun editorRequest_accept_consumes_once() {
        val holder = PendingEditorRequestHolder()
        val origin = DownloadEditorOrigin.values().first()
        holder.accept("https://example.test/file.bin", origin, tabId = "tab-1", documentId = "doc-1")

        val consumed = holder.consume()
        assertEquals("https://example.test/file.bin", consumed?.url)
        assertEquals(origin, consumed?.origin)
        assertEquals("tab-1", consumed?.tabId)
        assertEquals("doc-1", consumed?.documentId)
        assertNull(holder.consume())
    }

    @Test
    fun editorRequest_accept_ignores_blank_url() {
        val holder = PendingEditorRequestHolder()
        holder.accept("   ", DownloadEditorOrigin.values().first())

        assertNull(holder.consume())
    }

    // --- PendingOpenUrlHolder -----------------------------------------------------------------

    @Test
    fun openUrl_consume_returns_value_once() {
        val holder = PendingOpenUrlHolder()
        holder.set("https://example.test/open")

        assertEquals("https://example.test/open", holder.consume())
        assertNull(holder.consume())
    }

    // --- PendingUrlBurstHolder ----------------------------------------------------------------

    @Test
    fun urlBurst_consume_returns_value_once() {
        val holder = PendingUrlBurstHolder()
        holder.set(listOf("https://example.test/a", "https://example.test/b"))

        assertEquals(listOf("https://example.test/a", "https://example.test/b"), holder.consume())
        assertTrue(holder.consume().isEmpty())
    }

    @Test
    fun urlBurst_dedupes_and_caps_at_20() {
        val holder = PendingUrlBurstHolder()
        val values = (1..25).map { "https://example.test/$it" } + "https://example.test/1"
        holder.set(values)

        val consumed = holder.consume()
        assertEquals(PendingUrlBurstHolder.MAX_BURST, consumed.size)
        assertEquals(20, consumed.size)
        assertEquals(consumed.distinct(), consumed)
    }

    // --- PendingPageResourcesHolder -----------------------------------------------------------

    @Test
    fun pageResources_consume_returns_value_once() {
        val row = allocate(PageResourceRow::class.java)
        assumeTrue("PageResourceRow cannot be allocated on this JVM", row != null)

        val holder = PendingPageResourcesHolder()
        holder.set(listOf(row!!))

        assertEquals(1, holder.consume().size)
        assertTrue(holder.consume().isEmpty())
    }

    @Test
    fun pageResources_caps_at_40() {
        val row = allocate(PageResourceRow::class.java)
        assumeTrue("PageResourceRow cannot be allocated on this JVM", row != null)

        val holder = PendingPageResourcesHolder()
        holder.set(List(50) { row!! })

        assertEquals(PendingPageResourcesHolder.MAX_ROWS, holder.consume().size)
        assertEquals(40, PendingPageResourcesHolder.MAX_ROWS)
    }

    // --- PendingPlayerUrlHolder ---------------------------------------------------------------

    @Test
    fun playerUrl_consume_returns_value_once() {
        val holder = PendingPlayerUrlHolder()
        holder.set("https://example.test/video.mp4")

        assertEquals("https://example.test/video.mp4", holder.consume())
        assertNull(holder.consume())
    }

    // --- PendingCloudLinkHolder ---------------------------------------------------------------

    @Test
    fun cloudLink_consume_returns_value_once() {
        val link = allocate(CloudLink::class.java)
        assumeTrue("CloudLink cannot be allocated on this JVM", link != null)

        val holder = PendingCloudLinkHolder()
        holder.set(link)

        assertSame(link, holder.consume())
        assertNull(holder.consume())
    }

    @Test
    fun cloudLink_clear_drops_value() {
        val link = allocate(CloudLink::class.java)
        assumeTrue("CloudLink cannot be allocated on this JVM", link != null)

        val holder = PendingCloudLinkHolder()
        holder.set(link)
        holder.clear()

        assertNull(holder.consume())
    }

    // --- PendingSavedPageHolder ---------------------------------------------------------------

    @Test
    fun savedPage_consume_returns_value_once() {
        val request = PendingSavedPageRequest(
            title = "Example",
            url = "https://example.test/page",
            html = "<html></html>",
            asPdf = false,
        )
        val holder = PendingSavedPageHolder()
        holder.set(request)

        assertSame(request, holder.consume())
        assertNull(holder.consume())
    }

    // --- PendingLinkGrabberLaunchHolder -------------------------------------------------------

    @Test
    fun linkGrabberLaunch_consume_returns_value_once() {
        val request = GrabberLaunchRequest(
            tabUrls = listOf("https://example.test/page"),
            autoStartScan = true,
        )
        val holder = PendingLinkGrabberLaunchHolder()
        holder.set(request)

        assertSame(request, holder.consume())
        assertNull(holder.consume())
    }

    // --- Instance isolation -------------------------------------------------------------------

    @Test
    fun holders_are_isolated_per_instance() {
        val first = PendingDestinationHolder()
        val second = PendingDestinationHolder()
        first.set("hyperdm://first")

        assertNull(second.consume())
        assertEquals("hyperdm://first", first.consume())
    }

    @Test
    fun urlBurstHolders_are_isolated_per_instance() {
        val first = PendingUrlBurstHolder()
        val second = PendingUrlBurstHolder()
        first.set(listOf("https://example.test/a"))

        assertTrue(second.consume().isEmpty())
        assertEquals(1, first.consume().size)
    }

    @Test
    fun editorRequestHolders_are_isolated_per_instance() {
        val first = PendingEditorRequestHolder()
        val second = PendingEditorRequestHolder()
        first.accept("https://example.test/file.bin", DownloadEditorOrigin.values().first())

        assertNull(second.consume())
        assertEquals("https://example.test/file.bin", first.consume()?.url)
    }

    @Test
    fun facade_objects_delegate_to_their_holder() {
        com.hyperdm.app.PendingDestination.resetForTest()
        com.hyperdm.app.PendingDestination.set("hyperdm://facade")

        assertEquals("hyperdm://facade", com.hyperdm.app.PendingDestination.consume())
        assertNull(com.hyperdm.app.PendingDestination.consume())
    }

    /**
     * Allocates an instance without running a constructor. Used only for types whose definitions
     * are not part of this change set; the tests never read a field of the allocated object.
     */
    private fun <T : Any> allocate(type: Class<T>): T? =
        unsafe?.let { runCatching { it.allocateInstance(type) as T }.getOrNull() }

    private companion object {
        val unsafe: sun.misc.Unsafe? = runCatching {
            val field = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
            field.isAccessible = true
            field.get(null) as sun.misc.Unsafe
        }.getOrNull()
    }
}
