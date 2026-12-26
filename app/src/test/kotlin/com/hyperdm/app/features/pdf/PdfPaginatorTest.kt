package com.hyperdm.app.features.pdf

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfPaginatorTest {

    @Test
    fun wrapsLongLinesAndSplitsPages() {
        val text = (1..10).joinToString("\n") { "line-$it " + "word ".repeat(40) }
        val pages = PdfPaginator.paginate(text, maxCharsPerLine = 50, maxLinesPerPage = 5)
        assertThat(pages.size).isGreaterThan(1)
        pages.forEach { page ->
            assertThat(page.size).isAtMost(5)
            page.forEach { line -> assertThat(line.length).isAtMost(50) }
        }
    }

    @Test
    fun hardBreaksVeryLongTokensWithoutSpaces() {
        val token = "x".repeat(200)
        val wrapped = PdfPaginator.wrapLines(token, maxCharsPerLine = 40)
        assertThat(wrapped).hasSize(5)
        assertThat(wrapped.joinToString("")).isEqualTo(token)
    }
}
