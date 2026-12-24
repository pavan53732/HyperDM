package com.hyperdm.browser.search

import com.hyperdm.browser.manage.Bookmark
import com.hyperdm.browser.manage.HistoryEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AddressSuggestionEngineTest {

    private val engine = AddressSuggestionEngine()

    private fun history(
        id: String,
        title: String,
        url: String,
        visitedAt: Long = 100L,
    ) = HistoryEntry(
        id = id,
        tabId = "t1",
        urlLabel = "label",
        title = title,
        visitedAtEpochMs = visitedAt,
        sourceUrl = url,
    )

    private fun bookmark(
        id: String,
        title: String,
        url: String,
        savedAt: Long = 50L,
    ) = Bookmark(
        id = id,
        tabId = "t1",
        title = title,
        urlLabel = "label",
        savedAtEpochMs = savedAt,
        sourceUrl = url,
    )

    private val index = LocalSuggestionIndex.from(
        history = listOf(
            history("h1", "Kotlin Documentation", "https://kotlinlang.org/docs/home.html", 300L),
            history("h2", "Kotlin News", "https://news.example.com/kotlin", 200L),
            history("h3", "Unrelated Page", "https://other.example.com/page", 100L),
            history("h4", "Bookmarklet", "javascript:alert(1)", 400L),
        ),
        bookmarks = listOf(
            bookmark("b1", "Kotlin Blog", "https://blog.jetbrains.com/kotlin/", 150L),
            bookmark("b2", "Kotlin Lang", "https://kotlinlang.org/", 250L),
        ),
    )

    private val normal = SearchProfileSettings()

    @Test
    fun `local index keeps only http pages and strips scheme for display`() {
        val displayUrls = index.all.map { it.displayUrl }

        assertTrue(displayUrls.none { it.startsWith("http") || it.startsWith("www.") })
        assertTrue(index.all.none { it.url.startsWith("javascript:") })
        assertTrue(displayUrls.contains("kotlinlang.org/docs/home.html"))
        assertTrue(displayUrls.contains("blog.jetbrains.com/kotlin/"))
    }

    @Test
    fun `blank query lists recent history and bookmarks by time`() {
        val rows = engine.suggestions("", normal, index)

        assertEquals(
            listOf("history:h1", "bookmark:b2", "history:h2", "bookmark:b1", "history:h3"),
            rows.map { it.id },
        )
        assertTrue(rows.all { it.kind == SuggestionKind.HISTORY || it.kind == SuggestionKind.BOOKMARK })
        assertTrue(rows.all { it.action is SuggestionAction.OpenUrl })
    }

    @Test
    fun `text query gives search row first then local matches`() {
        val rows = engine.suggestions("kotlin", normal, index)

        val first = rows.first()
        assertEquals(SuggestionKind.SEARCH, first.kind)
        assertEquals("kotlin", first.title)
        assertEquals("Google", first.displayUrl)
        assertEquals(
            SuggestionAction.Search("kotlin", "google"),
            first.action,
        )
        assertTrue(rows.drop(1).any { it.id == "history:h1" })
        assertTrue(rows.any { it.id == "history:h2" })
        assertTrue(rows.any { it.id == "bookmark:b1" })
        assertTrue(rows.none { it.id == "history:h3" })
        assertTrue(rows.drop(1).all { it.displayUrl.isNotBlank() && !it.displayUrl.startsWith("http") })
    }

    @Test
    fun `remote suggestions follow search row with search action`() {
        val rows = engine.suggestions(
            query = "kotlin",
            settings = normal,
            index = index,
            remoteSuggestions = listOf("kotlin coroutines", "kotlin flow"),
        )

        val kinds = rows.map { it.kind }
        assertEquals(SuggestionKind.SEARCH, kinds[0])
        assertEquals(SuggestionKind.REMOTE, kinds[1])
        assertEquals(SuggestionKind.REMOTE, kinds[2])
        assertEquals(
            SuggestionAction.Search("kotlin flow", "google"),
            rows[2].action,
        )
        assertEquals("kotlin flow", rows[2].title)
        assertEquals("Google", rows[2].displayUrl)
    }

    @Test
    fun `url input opens direct row first and search row last`() {
        val rows = engine.suggestions("https://www.example.com/kotlin", normal, index)

        val first = rows.first()
        assertEquals(SuggestionKind.OPEN_URL, first.kind)
        assertEquals("example.com/kotlin", first.title)
        assertEquals(
            SuggestionAction.OpenUrl("https://www.example.com/kotlin"),
            first.action,
        )
        assertEquals(SuggestionKind.SEARCH, rows.last().kind)
    }

    @Test
    fun `bare host input suggests https open row with display form`() {
        val rows = engine.suggestions("kotlinlang.org", normal, index)

        val open = rows.first()
        assertEquals(SuggestionKind.OPEN_URL, open.kind)
        assertEquals("kotlinlang.org", open.title)
        assertEquals(SuggestionAction.OpenUrl("https://kotlinlang.org"), open.action)
        assertTrue(rows.any { it.id == "history:h1" || it.id == "bookmark:b2" })
    }

    @Test
    fun `disabling history or bookmarks removes those sources`() {
        val noHistory = engine.suggestions(
            "kotlin",
            normal.copy(includeHistory = false),
            index,
        )
        assertTrue(noHistory.none { it.kind == SuggestionKind.HISTORY })
        assertTrue(noHistory.any { it.kind == SuggestionKind.BOOKMARK })

        val noBookmarks = engine.suggestions(
            "kotlin",
            normal.copy(includeBookmarks = false),
            index,
        )
        assertTrue(noBookmarks.none { it.kind == SuggestionKind.BOOKMARK })
        assertTrue(noBookmarks.any { it.kind == SuggestionKind.HISTORY })

        val recent = engine.suggestions(
            "",
            normal.copy(includeHistory = false, includeBookmarks = false),
            index,
        )
        assertTrue(recent.isEmpty())
    }

    @Test
    fun `ranking prefers prefix then host then recency and dedupes urls`() {
        val duplicateIndex = LocalSuggestionIndex.from(
            history = listOf(
                history("old", "Example Page", "https://www.example.com/a", 10L),
                history("new", "Example Page", "https://example.com/a", 20L),
                history("sub", "Page", "https://example.com/a/b", 30L),
                history("title", "Example Guide", "https://guide.example.org/", 5L),
            ),
            bookmarks = emptyList(),
        )
        val rows = engine.suggestions("example", normal, duplicateIndex)

        // Search row is first, local matches follow.
        val local = rows.filter { it.kind != SuggestionKind.SEARCH }
        assertEquals(
            listOf(
                "https://example.com/a",
                "https://example.com/a/b",
                "https://guide.example.org/",
            ),
            local.map { (it.action as SuggestionAction.OpenUrl).url },
        )
        assertEquals(1, local.count { it.displayUrl == "example.com/a" })
    }

    @Test
    fun `bookmark title wins over lower history recency when match quality is higher`() {
        val rows = engine.suggestions("kotlin blog", normal, index)

        val local = rows.filter { it.kind != SuggestionKind.SEARCH }
        assertEquals(1, local.size)
        assertEquals("bookmark:b1", local.first().id)
        assertFalse(local.first().displayUrl.contains("https://"))
    }

    @Test
    fun `search row uses the configured engine for search actions`() {
        val bing = normal.copy(engineId = "bing")
        val rows = engine.suggestions("cats and dogs", bing, LocalSuggestionIndex())

        val search = rows.first()
        assertEquals(SuggestionKind.SEARCH, search.kind)
        assertEquals("Bing", search.displayUrl)
        assertEquals(SuggestionAction.Search("cats and dogs", "bing"), search.action)
        assertEquals(
            "https://www.bing.com/search?q=cats%20and%20dogs",
            SearchEngineCatalog.searchUrl("bing", search.title),
        )
    }
}
