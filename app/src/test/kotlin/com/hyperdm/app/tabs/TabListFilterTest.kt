package com.hyperdm.app.tabs

import com.google.common.truth.Truth.assertThat
import com.hyperdm.browser.tabs.TabEntry
import org.junit.Test

/**
 * Plain JUnit tests for the pure [filterAndSort] helper in TabsViewModel.kt. The helper is
 * top-level so these tests never load the Hilt/ViewModel class.
 */
class TabListFilterTest {

    private fun tab(
        id: String,
        title: String = "",
        url: String = "https://example.com/$id",
        selected: Boolean = false,
    ) = TabEntry(tabId = id, url = url, title = title, selected = selected)

    @Test
    fun `empty query keeps every tab in manager order`() {
        val tabs = listOf(tab("c"), tab("a"), tab("b"))

        val result = filterAndSort(tabs, query = "", keepSelectedFirst = false)

        assertThat(result).containsExactlyElementsIn(tabs).inOrder()
    }

    @Test
    fun `blank query is treated as empty`() {
        val tabs = listOf(tab("a"), tab("b"))

        val result = filterAndSort(tabs, query = "   ", keepSelectedFirst = false)

        assertThat(result).containsExactlyElementsIn(tabs).inOrder()
    }

    @Test
    fun `title match is case insensitive`() {
        val tabs = listOf(tab("a", title = "Android Docs"), tab("b", title = "Kotlin Docs"))

        val result = filterAndSort(tabs, query = "ANDROID", keepSelectedFirst = false)

        assertThat(result.map { it.tabId }).containsExactly("a")
    }

    @Test
    fun `url match is case insensitive`() {
        val tabs = listOf(
            tab("a", url = "https://Example.com/Watch"),
            tab("b", url = "https://other.test/"),
        )

        val result = filterAndSort(tabs, query = "example.COM/watch", keepSelectedFirst = false)

        assertThat(result.map { it.tabId }).containsExactly("a")
    }

    @Test
    fun `matches either title or url`() {
        val tabs = listOf(
            tab("a", title = "alpha", url = "https://one.test/"),
            tab("b", title = "beta", url = "https://two.test/alpha"),
        )

        val result = filterAndSort(tabs, query = "alpha", keepSelectedFirst = false)

        assertThat(result.map { it.tabId }).containsExactly("a", "b").inOrder()
    }

    @Test
    fun `selected tab moves to the front when asked`() {
        val tabs = listOf(tab("a"), tab("b", selected = true), tab("c"))

        val result = filterAndSort(tabs, query = "", keepSelectedFirst = true)

        assertThat(result.map { it.tabId }).containsExactly("b", "a", "c").inOrder()
    }

    @Test
    fun `manager order is preserved when not keeping the selected first`() {
        val tabs = listOf(tab("a"), tab("b", selected = true), tab("c"))

        val result = filterAndSort(tabs, query = "", keepSelectedFirst = false)

        assertThat(result.map { it.tabId }).containsExactly("a", "b", "c").inOrder()
    }

    @Test
    fun `selected tab that does not match is filtered out`() {
        val tabs = listOf(tab("a", title = "match", selected = true), tab("b", title = "other"))

        val result = filterAndSort(tabs, query = "match", keepSelectedFirst = true)

        assertThat(result.map { it.tabId }).containsExactly("a")
    }

    @Test
    fun `no match returns an empty list`() {
        val tabs = listOf(tab("a", title = "one"), tab("b", title = "two"))

        val result = filterAndSort(tabs, query = "zzz", keepSelectedFirst = true)

        assertThat(result).isEmpty()
    }

    @Test
    fun `does not cap the result for a thousand tabs`() {
        val tabs = (1..1000).map { tab("tab-$it", title = "Page $it") }

        val result = filterAndSort(tabs, query = "page", keepSelectedFirst = true)

        assertThat(result).hasSize(1000)
        assertThat(result.first().tabId).isEqualTo("tab-1")
        assertThat(result.last().tabId).isEqualTo("tab-1000")
    }

    @Test
    fun `rows with the same url stay distinct`() {
        val tabs = listOf(
            tab("tab-1", url = "https://same.test/"),
            tab("tab-2", url = "https://same.test/"),
        )

        val result = filterAndSort(tabs, query = "same.test", keepSelectedFirst = false)

        assertThat(result.map { it.tabId }).containsExactly("tab-1", "tab-2").inOrder()
    }

    @Test
    fun `reverse flips the drawer order for bottom bar mode`() {
        val tabs = listOf(tab("a"), tab("b"), tab("c"))

        val result = filterAndSort(tabs, query = "", keepSelectedFirst = false, reverse = true)

        assertThat(result.map { it.tabId }).containsExactly("c", "b", "a").inOrder()
    }

    @Test
    fun `reverse still filters and keeps the selected tab first when asked`() {
        val tabs = listOf(
            tab("a", title = "match"),
            tab("b", title = "match", selected = true),
            tab("c", title = "other"),
        )

        val result = filterAndSort(tabs, query = "match", keepSelectedFirst = true, reverse = true)

        assertThat(result.map { it.tabId }).containsExactly("b", "a").inOrder()
    }

    @Test
    fun `display and manager indexes round trip in both orders`() {
        assertThat(displayIndexToManagerIndex(0, 5, reversed = false)).isEqualTo(0)
        assertThat(displayIndexToManagerIndex(4, 5, reversed = false)).isEqualTo(4)
        assertThat(displayIndexToManagerIndex(0, 5, reversed = true)).isEqualTo(4)
        assertThat(displayIndexToManagerIndex(4, 5, reversed = true)).isEqualTo(0)
        assertThat(managerIndexToDisplayIndex(4, 5, reversed = true)).isEqualTo(0)
        assertThat(managerIndexToDisplayIndex(0, 5, reversed = true)).isEqualTo(4)
        for (total in 1..10) {
            for (index in 0 until total) {
                for (reversed in listOf(false, true)) {
                    val display = managerIndexToDisplayIndex(index, total, reversed)
                    assertThat(displayIndexToManagerIndex(display, total, reversed)).isEqualTo(index)
                }
            }
        }
    }
}
