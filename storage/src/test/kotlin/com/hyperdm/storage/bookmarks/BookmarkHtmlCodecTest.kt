package com.hyperdm.storage.bookmarks

import com.google.common.truth.Truth.assertThat
import com.hyperdm.browser.manage.Bookmark
import org.junit.Test

class BookmarkHtmlCodecTest {

    private val folders = listOf(
        BookmarkFolder("f1", null, "Tech & Dev", 0),
        BookmarkFolder("f2", "f1", "Kotlin <Guide>", 1),
        BookmarkFolder("f3", null, "Déjà vu '26", 2),
    )

    private val bookmarks = listOf(
        Bookmark("b1", null, "Root page", "example.com/…", 1_700_000_000_000L, "https://example.com/root"),
        Bookmark(
            "b2", null, "Kotlin & \"Compose\" <Notes> 'A' 😀", "kotlinlang.org/…", 1_700_000_100_000L,
            "https://kotlinlang.org/docs/home.html?x=1&y=2",
        ),
        Bookmark("b3", null, "Favorites", "developer.android.com/…", 1_700_000_200_000L, "https://developer.android.com/"),
        Bookmark("b4", null, "Old", "old.example.org/…", 1_600_000_000_000L, "http://old.example.org:80/page"),
    )

    private val placements = mapOf("b2" to "f2", "b3" to "f1")

    @Test
    fun htmlRoundTrip_preservesTitlesUrlsAndNestedFolderPaths() {
        val html = BookmarkHtmlCodec.exportHtml(bookmarks, folders, placements)
        assertThat(html).contains("<!DOCTYPE NETSCAPE-Bookmark-file-1>")

        val parsed = BookmarkHtmlCodec.parseHtml(html)
        assertThat(parsed.skippedCount).isEqualTo(0)
        assertThat(parsed.items).hasSize(4)

        val byUrl = parsed.items.associateBy { it.url }
        assertThat(byUrl.getValue("https://example.com/root").folderPath).isEmpty()
        assertThat(byUrl.getValue("https://kotlinlang.org/docs/home.html?x=1&y=2").title)
            .isEqualTo("Kotlin & \"Compose\" <Notes> 'A' 😀")
        assertThat(byUrl.getValue("https://kotlinlang.org/docs/home.html?x=1&y=2").folderPath)
            .containsExactly("Tech & Dev", "Kotlin <Guide>").inOrder()
        assertThat(byUrl.getValue("https://developer.android.com/").folderPath)
            .containsExactly("Tech & Dev")
    }

    @Test
    fun tabDelimitedRoundTrip_preservesTitlesAndFolderPaths() {
        val tsv = BookmarkHtmlCodec.exportTabDelimited(bookmarks, folders, placements)
        val parsed = BookmarkHtmlCodec.parseTabDelimited(tsv)

        assertThat(parsed.skippedCount).isEqualTo(0)
        assertThat(parsed.items).hasSize(4)
        val target = parsed.items.first { it.url == "https://kotlinlang.org/docs/home.html?x=1&y=2" }
        assertThat(target.title).isEqualTo(bookmarks.first { it.id == "b2" }.title)
        assertThat(target.folderPath).containsExactly("Tech & Dev", "Kotlin <Guide>").inOrder()
    }

    @Test
    fun parseHtml_skipsUnsafeSchemesAndStripsCredentialsAndFragments() {
        val html = """
            <!DOCTYPE NETSCAPE-Bookmark-file-1>
            <DL><p>
            <DT><H3>Folder</H3>
            <DL><p>
            <DT><A HREF="javascript:alert(1)">JS</A>
            <DT><A HREF="data:text/html,hi">Data</A>
            <DT><A HREF='https://user:secret@Example.COM:443/a%20b?q=1#token'>Safe</A>
            <DT><A HREF=ftp://example.com/file>FTP</A>
            </DL><p>
            </DL><p>
        """.trimIndent()

        val parsed = BookmarkHtmlCodec.parseHtml(html)
        assertThat(parsed.skippedCount).isEqualTo(3)
        assertThat(parsed.items).hasSize(1)
        assertThat(parsed.items[0].url).isEqualTo("https://example.com/a%20b?q=1")
        assertThat(parsed.items[0].folderPath).containsExactly("Folder")
    }

    @Test
    fun parseHtml_handlesChromeStyleMarkupAndNumericEntities() {
        val chromeLike = """
            <DT><A HREF="https://a.example/" ADD_DATE="1700000000">A &amp; B &#39;quoted&#39; &amp;lt;tag&amp;gt;</A>
            <DT><H3 PERSONAL_TOOLBAR_FOLDER="true">Bar</H3><p>
            <DL><p><DT><A href='http://b.example/x'>B</A></DL><p>
        """.trimIndent()
        val parsed = BookmarkHtmlCodec.parseAny(chromeLike)
        assertThat(parsed.items).hasSize(2)
        val b = parsed.items.first { it.url == "http://b.example/x" }
        assertThat(b.folderPath).containsExactly("Bar")
        val a = parsed.items.first { it.url == "https://a.example/" }
        assertThat(a.title).contains("A & B 'quoted'")
    }

    @Test
    fun parseTabDelimited_supportsTwoOrThreeColumnsAndSkipsBlankLines() {
        val input = "https://one.example/a\tOne\n\n# comment\nhttps://two.example/b\tTwo\tF1/F2\nbad-line\tBad\n"
        val result = BookmarkHtmlCodec.parseTabDelimited(input)
        assertThat(result.items).hasSize(2)
        assertThat(result.items[1].folderPath).containsExactly("F1", "F2").inOrder()
        assertThat(result.skippedCount).isEqualTo(1)
    }
}
