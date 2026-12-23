package com.hyperdm.browser.chrome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlStackTest {

    @Test
    fun `commits append and move the current marker`() {
        val stack = UrlStack()
            .commit("https://a.test", "A")
            .commit("https://b.test", "B")

        assertEquals(listOf("https://a.test", "https://b.test"), stack.entries.map { it.url })
        assertEquals(1, stack.currentIndex)
        assertEquals("B", stack.current?.title)
        assertTrue(stack.canGoBack)
        assertFalse(stack.canGoForward)
    }

    @Test
    fun `committing after a jump drops forward entries`() {
        val stack = UrlStack()
            .commit("https://a.test")
            .commit("https://b.test")
            .commit("https://c.test")
            .jump(0)
            .commit("https://d.test")

        assertEquals(listOf("https://a.test", "https://d.test"), stack.entries.map { it.url })
        assertEquals(1, stack.currentIndex)
        assertFalse(stack.canGoForward)
    }

    @Test
    fun `committing the current url keeps position and refreshes title`() {
        val stack = UrlStack()
            .commit("https://a.test", "old")
            .commit("https://a.test", "new")

        assertEquals(1, stack.entries.size)
        assertEquals("new", stack.current?.title)
    }

    @Test
    fun `title updates only the current entry`() {
        val stack = UrlStack()
            .commit("https://a.test", "A")
            .commit("https://b.test", "")
            .updateTitle("B page")

        assertEquals(listOf("A", "B page"), stack.entries.map { it.title })
        assertEquals(UrlStack(), UrlStack().updateTitle("ignored"))
    }

    @Test
    fun `blank urls are ignored`() {
        val stack = UrlStack().commit("   ")

        assertTrue(stack.entries.isEmpty())
        assertEquals(-1, stack.currentIndex)
        assertNull(stack.current)
    }

    @Test
    fun `history is bounded by dropping the oldest entry`() {
        var stack = UrlStack()
        repeat(UrlStack.MAX_ENTRIES + 5) { index ->
            stack = stack.commit("https://$index.test")
        }

        assertEquals(UrlStack.MAX_ENTRIES, stack.entries.size)
        assertEquals("https://5.test", stack.entries.first().url)
        assertEquals((UrlStack.MAX_ENTRIES + 4).toString(), stack.current?.url?.substringAfter("https://")?.substringBefore(".test"))
    }

    @Test
    fun `newestFirst lists the most recent pages first`() {
        val stack = UrlStack()
            .commit("https://a.test")
            .commit("https://b.test")
            .commit("https://c.test")

        assertEquals(
            listOf("https://c.test", "https://b.test", "https://a.test"),
            stack.newestFirst().map { it.url },
        )
    }

    @Test
    fun `out of range jumps are ignored`() {
        val stack = UrlStack().commit("https://a.test")

        assertEquals(0, stack.jump(5).currentIndex)
        assertEquals(0, stack.jump(-1).currentIndex)
    }
}
