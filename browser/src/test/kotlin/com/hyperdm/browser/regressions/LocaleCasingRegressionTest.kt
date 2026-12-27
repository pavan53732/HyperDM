package com.hyperdm.browser.regressions

import com.hyperdm.browser.manage.Bookmark
import com.hyperdm.browser.manage.BookmarkStore
import com.hyperdm.browser.manage.HistoryEntry
import com.hyperdm.browser.protection.BrowserFilterRule
import com.hyperdm.browser.protection.BrowserFilterSnapshot
import com.hyperdm.browser.reader.ReaderSearch
import com.hyperdm.browser.search.AddressSuggestionEngine
import com.hyperdm.browser.search.LocalSuggestionIndex
import com.hyperdm.browser.search.SearchEngineCatalog
import com.hyperdm.browser.search.SearchProfileSettings
import com.hyperdm.browser.search.SuggestionKind
import com.hyperdm.browser.search.UrlDisplayFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * Wave 15 regression coverage for Turkish casing (`tr-TR`): case folding must be
 * locale-independent, so search, suggestion, display, and filter matching return the same
 * results under a Turkish default locale as under the JVM default.
 *
 * A locale-sensitive fold (e.g. `lowercase(Locale.getDefault())`) turns ASCII `I` into
 * dotless `ı` and Turkish `İ` into plain `i`, which changes matches for titles such as
 * `INDIR`, `GİRİŞ`, and `FİLTRE`. Every assertion below is checked under both locales and
 * pins the exact expected rows, so a regression fails in one of the two runs.
 */
class LocaleCasingRegressionTest {

    private val turkish = Locale.forLanguageTag("tr-TR")
    private val engine = AddressSuggestionEngine()
    private val settings = SearchProfileSettings()

    private fun history(id: String, title: String, url: String, visitedAt: Long = 100L) = HistoryEntry(
        id = id,
        tabId = "t1",
        urlLabel = "label",
        title = title,
        visitedAtEpochMs = visitedAt,
        sourceUrl = url,
    )

    private fun bookmark(id: String, title: String, url: String, savedAt: Long = 50L) = Bookmark(
        id = id,
        tabId = "t1",
        title = title,
        urlLabel = "label",
        savedAtEpochMs = savedAt,
        sourceUrl = url,
    )

    private val index = LocalSuggestionIndex.from(
        history = listOf(
            history("h1", "INDIR", "https://indir.example.com/page", 300L),
            history("h2", "GİRİŞ Sayfası", "https://ornek.example.com/sayfa", 200L),
            // ASCII "GIRIS": the reference fold yields "giris"; a Turkish default-locale fold
            // would yield "gırıs" and silently drop this row.
            history("h3", "GIRIS", "https://giris.example.com/", 250L),
        ),
        bookmarks = listOf(
            bookmark("b1", "FİLTRE Ayarları", "https://ayarlar.example.com/", 150L),
        ),
    )

    private fun <T> withLocale(locale: Locale, block: () -> T): T {
        val previous = Locale.getDefault()
        Locale.setDefault(locale)
        try {
            return block()
        } finally {
            Locale.setDefault(previous)
        }
    }

    private fun suggestionIds(query: String): List<String> = withLocale(turkish) {
        engine.suggestions(query, settings, index).map { it.id }
    }

    @Test
    fun `ascii capital I title matches lowercase query under Turkish and default locale`() {
        // "INDIR".lowercase(ROOT) == "indir", so the query "indir" must match. A default-locale
        // fold under tr-TR yields "ındır" and silently drops the history row.
        val underDefault = withLocale(Locale.US) { engine.suggestions("indir", settings, index).map { it.id } }
        val underTurkish = suggestionIds("indir")

        assertEquals(listOf("search:indir", "history:h1"), underDefault)
        assertEquals(listOf("search:indir", "history:h1"), underTurkish)
    }

    @Test
    fun `Turkish dotted capital title matches its own query under both locales`() {
        val underDefault = withLocale(Locale.US) { engine.suggestions("GİRİŞ", settings, index) }
        val underTurkish = withLocale(turkish) { engine.suggestions("GİRİŞ", settings, index) }

        assertEquals(listOf("search:GİRİŞ", "history:h2"), underDefault.map { it.id })
        assertEquals(underDefault.map { it.id }, underTurkish.map { it.id })
        assertTrue(underTurkish.any { it.kind == SuggestionKind.HISTORY && it.title == "GİRİŞ Sayfası" })
    }

    @Test
    fun `ascii query giris does not match the dotted-capital Turkish title in either locale`() {
        // Root folding keeps "GİRİŞ" distinct from "giris" (U+0307 after the i); under a
        // Turkish default locale the two would wrongly collide.
        val underDefault = withLocale(Locale.US) { engine.suggestions("giris", settings, index).map { it.id } }
        val underTurkish = suggestionIds("giris")

        assertEquals(listOf("search:giris", "history:h3"), underDefault)
        assertEquals(listOf("search:giris", "history:h3"), underTurkish)
    }

    @Test
    fun `dotted-less query does not match the Turkish dotted-capital title in either locale`() {
        // Query "Giriş" folds to "giriş" under the reference fold, which is not a substring of
        // "GİRİŞ Sayfası" folded to "gi̇ri̇ş sayfası". Under a Turkish default-locale fold both
        // become "giriş ..." and the history row is wrongly added.
        val underDefault = withLocale(Locale.US) { engine.suggestions("Giriş", settings, index).map { it.id } }
        val underTurkish = suggestionIds("Giriş")

        assertEquals(listOf("search:Giriş"), underDefault)
        assertEquals(listOf("search:Giriş"), underTurkish)
    }

    @Test
    fun `Turkish dotted capital bookmark title does not match plain ascii filtre in either locale`() {
        // The bookmark title "FİLTRE Ayarları" folds to "fi̇ltre ayarları" (with U+0307), which
        // does not contain the ASCII query "filtre". A default-locale fold under tr-TR turns it
        // into "filtre ayarları" and adds a row that the default locale never shows.
        val underDefault = withLocale(Locale.US) { engine.suggestions("filtre", settings, index).map { it.id } }
        val underTurkish = suggestionIds("filtre")

        assertEquals(listOf("search:filtre"), underDefault)
        assertEquals(listOf("search:filtre"), underTurkish)
    }

    @Test
    fun `Turkish dotted capital bookmark title matches its own query under both locales`() {
        val underDefault = withLocale(Locale.US) { engine.suggestions("FİLTRE", settings, index).map { it.id } }
        val underTurkish = suggestionIds("FİLTRE")

        assertEquals(listOf("search:FİLTRE", "bookmark:b1"), underDefault)
        assertEquals(listOf("search:FİLTRE", "bookmark:b1"), underTurkish)
    }

    @Test
    fun `host and display lowercasing for ascii capital I is locale independent`() {
        val formatted = withLocale(turkish) { UrlDisplayFormatter.format("https://INDIR.EXAMPLE.COM/File") }
        val formattedDefault = withLocale(Locale.US) { UrlDisplayFormatter.format("https://INDIR.EXAMPLE.COM/File") }

        assertEquals("indir.example.com/File", formatted)
        assertEquals(formattedDefault, formatted)
    }

    @Test
    fun `bookmark host label and title filter fold ascii capital I under Turkish locale`() {
        val (label, source) = withLocale(turkish) {
            val store = BookmarkStore()
            val added = store.add("t1", "https://INDIR.EXAMPLE.COM/File", "INDIR")
            assertNotNull(added)
            assertEquals(1, store.list("indir").size)
            assertEquals(0, store.list("ındır").size)
            added!!.urlLabel to added.sourceUrl
        }

        assertTrue(label.startsWith("indir.example.com/"))
        assertEquals("https://indir.example.com/File", source)
    }

    @Test
    fun `search query encoding of Turkish characters is byte for byte identical under Turkish locale`() {
        val encoded = withLocale(turkish) { SearchEngineCatalog.encodeQuery("GİRİŞ indir") }
        val encodedDefault = withLocale(Locale.US) { SearchEngineCatalog.encodeQuery("GİRİŞ indir") }

        assertEquals("G%C4%B0R%C4%B0%C5%9E%20indir", encoded)
        assertEquals(encodedDefault, encoded)
    }

    @Test
    fun `reader search folds ascii capital I in text under Turkish locale`() {
        val underTurkish = withLocale(turkish) { ReaderSearch.countMatches("INDIR butonu", "indir") }
        val underDefault = withLocale(Locale.US) { ReaderSearch.countMatches("INDIR butonu", "indir") }

        assertEquals(1, underDefault)
        assertEquals(1, underTurkish)
    }

    @Test
    fun `reader search matches its own Turkish dotted title and rejects ascii giris under both locales`() {
        withLocale(turkish) {
            assertEquals(1, ReaderSearch.countMatches("GİRİŞ ekranı", "GİRİŞ"))
            assertEquals(0, ReaderSearch.countMatches("GİRİŞ ekranı", "giris"))
            assertEquals(0, ReaderSearch.countMatches("Giriş ekranı", "GİRİŞ"))
        }
        withLocale(Locale.US) {
            assertEquals(1, ReaderSearch.countMatches("GİRİŞ ekranı", "GİRİŞ"))
            assertEquals(0, ReaderSearch.countMatches("GİRİŞ ekranı", "giris"))
            assertEquals(0, ReaderSearch.countMatches("Giriş ekranı", "GİRİŞ"))
        }
    }

    @Test
    fun `compile-free path and host matching lowercases uppercase hosts under Turkish locale`() {
        val snapshot = BrowserFilterSnapshot(
            network = listOf(
                BrowserFilterRule(
                    hostPattern = "ads.example",
                    pathPattern = "/track*",
                    allow = false,
                    sourceName = "Fixture",
                    source = "||ads.example^/track*",
                    original = "||ads.example^/track*",
                ),
            ),
        )

        val underTurkish = withLocale(turkish) {
            snapshot.networkDecision("https://ADS.EXAMPLE/TRACK/pixel.gif", siteEnabled = true)
        }
        val underDefault = withLocale(Locale.US) {
            snapshot.networkDecision("https://ADS.EXAMPLE/TRACK/pixel.gif", siteEnabled = true)
        }

        assertNotNull(underDefault)
        assertNotNull(underTurkish)
        assertEquals("Fixture", underTurkish?.sourceName)
        assertEquals(underDefault, underTurkish)
        assertNull(withLocale(turkish) { snapshot.networkDecision("https://ADS.EXAMPLE/TRACK/pixel.gif", siteEnabled = false) })
    }
}
