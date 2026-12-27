package com.hyperdm.browser.regressions

import com.hyperdm.browser.manage.Bookmark
import com.hyperdm.browser.manage.BookmarkStore
import com.hyperdm.browser.manage.HistoryEntry
import com.hyperdm.browser.protection.BrowserFilterRule
import com.hyperdm.browser.protection.BrowserFilterSnapshot
import com.hyperdm.browser.reader.ReaderSearch
import com.hyperdm.browser.search.AddressInputResolver
import com.hyperdm.browser.search.AddressSuggestionEngine
import com.hyperdm.browser.search.LocalSuggestionIndex
import com.hyperdm.browser.search.ResolvedAddress
import com.hyperdm.browser.search.SearchEngineCatalog
import com.hyperdm.browser.search.SearchProfileSettings
import com.hyperdm.browser.search.SuggestionAction
import com.hyperdm.browser.search.SuggestionKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 15 regression coverage for user input that contains regex metacharacters
 * (`(`, `)`, `[`, `]`, `{`, `}`, `*`, `+`, `?`, `\`, `|`, `^`, `$`), balanced or not.
 *
 * The search, suggestion, bookmark, reader-search, and filter paths must treat such input as
 * literal text (or reject it as unparseable). None of them may compile it into a pattern and
 * throw `PatternSyntaxException`, or crash on an unbalanced bracket.
 */
class RegexMetacharRegressionTest {

    private val metacharacters = listOf("(", ")", "[", "]", "{", "}", "*", "+", "?", "\\", "|", "^", "$")

    private val resolver = AddressInputResolver()
    private val engine = AddressSuggestionEngine()
    private val settings = SearchProfileSettings()

    private val index = LocalSuggestionIndex.from(
        history = listOf(
            HistoryEntry(
                id = "h1",
                tabId = "t1",
                urlLabel = "label",
                title = "Release (Beta) [2024]",
                visitedAtEpochMs = 300L,
                sourceUrl = "https://example.com/release",
            ),
        ),
        bookmarks = listOf(
            Bookmark(
                id = "b1",
                tabId = "t1",
                title = "C++ Notes",
                urlLabel = "label",
                savedAtEpochMs = 150L,
                sourceUrl = "https://example.com/cpp",
            ),
        ),
    )

    @Test
    fun `every metacharacter is resolved to a literal search instead of a host or pattern`() {
        for (ch in metacharacters) {
            val resolved = resolver.resolve(ch, "google")
            assertTrue("query <$ch> must route to search", resolved is ResolvedAddress.Search)
            val search = resolved as ResolvedAddress.Search
            assertEquals("google", search.engineId)
            assertEquals(ch, search.query)
            assertEquals(SearchEngineCatalog.searchUrl("google", ch), search.url)
        }
    }

    @Test
    fun `malformed regex shaped queries never throw and stay literal searches`() {
        val queries = listOf(
            "(((", "[[", "a[b", "x(y", "{2,}", "a+b", "foo?", "c\\d", "a|b", "^start$",
            "(?:x)", "[a-z]+", "*ads*", "(unbalanced", "]", "\\", "a.example(", "a(b.example",
        )
        for (query in queries) {
            val resolved = resolver.resolve(query, "google")
            assertTrue("query <$query> must route to search", resolved is ResolvedAddress.Search)
            assertEquals(query, (resolved as ResolvedAddress.Search).query)
            assertEquals(SearchEngineCatalog.encodeQuery(query), resolved.url.substringAfter("q="))
        }
    }

    @Test
    fun `suggestion engine returns the literal search row for metacharacter input`() {
        for (query in listOf("(", "[", "c++ (2024)", "a[b]{2}", "a\\b", "ads|filter", "^$", "*")) {
            val rows = engine.suggestions(query, settings, index)
            assertTrue("query <$query> must produce rows", rows.isNotEmpty())
            val first = rows.first()
            assertEquals(SuggestionKind.SEARCH, first.kind)
            assertEquals(query.trim(), first.title)
            assertEquals(SuggestionAction.Search(query.trim(), "google"), first.action)
        }
    }

    @Test
    fun `local suggestions match metacharacter queries as literal substrings`() {
        assertEquals(listOf("search:(", "history:h1"), engine.suggestions("(", settings, index).map { it.id })
        assertEquals(listOf("search:[", "history:h1"), engine.suggestions("[", settings, index).map { it.id })
        assertEquals(listOf("search:[2024]", "history:h1"), engine.suggestions("[2024]", settings, index).map { it.id })
        assertEquals(listOf("search:c++", "bookmark:b1"), engine.suggestions("c++", settings, index).map { it.id })
        assertEquals(listOf("search:?"), engine.suggestions("?", settings, index).map { it.id })
        assertEquals(listOf("search:*"), engine.suggestions("*", settings, index).map { it.id })
        assertEquals(listOf("search:.*"), engine.suggestions(".*", settings, index).map { it.id })
    }

    @Test
    fun `search url encodes every metacharacter byte-wise with no regex interpretation`() {
        // URLEncoder keeps '*' verbatim (it is a safe character) and encodes the rest; no
        // metacharacter is compiled into a pattern.
        val query = "a(b[c{d*e+f?g\\h|i^j\$k"
        val url = SearchEngineCatalog.searchUrl("google", query)

        assertEquals(
            "https://www.google.com/search?q=a%28b%5Bc%7Bd*e%2Bf%3Fg%5Ch%7Ci%5Ej%24k",
            url,
        )
    }

    @Test
    fun `bookmark filter treats metacharacters as literal substrings and never throws`() {
        val store = BookmarkStore()
        store.add("t1", "https://example.com/a", "Release (Beta) [2024]")
        store.add("t2", "https://example.com/b", "Plain Title")

        assertEquals(listOf("Release (Beta) [2024]"), store.list("(").map { it.title })
        assertEquals(listOf("Release (Beta) [2024]"), store.list(")").map { it.title })
        assertEquals(listOf("Release (Beta) [2024]"), store.list("[").map { it.title })
        assertEquals(listOf("Release (Beta) [2024]"), store.list("(Beta) [2024]").map { it.title })
        assertEquals(listOf("Release (Beta) [2024]"), store.list("Release (Beta").map { it.title })
        assertTrue(store.list("{").isEmpty())
        assertTrue(store.list(".*").isEmpty())
        assertTrue(store.list("\\").isEmpty())
        assertTrue(store.list("Beta|Plain").isEmpty())
        assertTrue(store.list("^Release$").isEmpty())
    }

    @Test
    fun `reader search treats every metacharacter as literal text`() {
        val text = "list ( ) [ ] { } * + ? \\ | ^ \$ end"
        for (ch in metacharacters) {
            assertEquals("needle <$ch> must match once", 1, ReaderSearch.countMatches(text, ch))
        }
        assertEquals(1, ReaderSearch.countMatches("price (a[b]{2}) here", "(a[b]{2})"))
        assertEquals(0, ReaderSearch.countMatches("abc", "("))
        assertEquals(0, ReaderSearch.countMatches("abc", "a.*"))
        assertEquals(1, ReaderSearch.countMatches("a.*b", "a.*"))
        assertEquals(3, ReaderSearch.countMatches("(x) (y) (z)", "("))
        assertEquals(0, ReaderSearch.countMatches("abc", "["))
        assertEquals("( [", ReaderSearch.normalize("  (   [  "))
    }

    @Test
    fun `browser path rule patterns with metacharacters match literally and never throw`() {
        val snapshot = BrowserFilterSnapshot(
            network = listOf(
                BrowserFilterRule("ads.example", "/ads/(promo)", false, "Fixture", "||ads.example^/ads/(promo)", "||ads.example^/ads/(promo)"),
                BrowserFilterRule("ads.example", "/ads/c++guide", false, "Fixture", "||ads.example^/ads/c++guide", "||ads.example^/ads/c++guide"),
            ),
        )

        assertNotNull(snapshot.networkDecision("https://ads.example/ads/(promo)", siteEnabled = true))
        // A regex interpretation would match "/ads/promo" (group) or "/ads/ads/promo"; literal does not.
        assertNull(snapshot.networkDecision("https://ads.example/ads/promo", siteEnabled = true))
        assertNotNull(snapshot.networkDecision("https://ads.example/ads/c++guide", siteEnabled = true))
        // '++' as a regex quantifier would also match "/ads/cguide"; literal does not.
        assertNull(snapshot.networkDecision("https://ads.example/ads/cguide", siteEnabled = true))
    }

    @Test
    fun `malformed metacharacter path urls are rejected without throwing`() {
        // URI(...) rejects '[', ']', '{', '}', '|', '\\' and '^' in a path. Evaluating such a URL
        // must yield "no decision" instead of letting the parse failure escape the filter path:
        // BrowserFilterRegistry.kt catches only IllegalArgumentException while java.net.URI
        // throws URISyntaxException (a plain Exception, not an IllegalArgumentException).
        val snapshot = BrowserFilterSnapshot(
            network = listOf(
                BrowserFilterRule("ads.example", "/ads/(promo)", false, "Fixture", "||ads.example^/ads/(promo)", "||ads.example^/ads/(promo)"),
            ),
        )
        val paths = listOf("/ads/[", "/ads/a]b", "/ads/{2}", "/ads/a}b", "/ads/(a|b)", "/ads/a^b", "/ads/a\\b")
        for (path in paths) {
            assertNull(
                "path <$path> must yield no decision instead of throwing",
                snapshot.networkDecision("https://ads.example$path", siteEnabled = true),
            )
        }
    }
}
