package com.hyperdm.storage.savedpages

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SavedPageFilenamePolicyTest {

    @Test
    fun stripsPathTraversalAndForbiddenCharacters() {
        val name = SavedPageFilenamePolicy.htmlFilename("../../etc/passwd\\evil|file")
        assertThat(name).endsWith(".html")
        assertThat(name).doesNotContain("/")
        assertThat(name).doesNotContain("\\")
        assertThat(name).doesNotContain("|")
        assertThat(name.startsWith(".")).isFalse()
    }

    @Test
    fun removesBidiSpoofingAndControlCharacters() {
        val name = SavedPageFilenamePolicy.pdfFilename("invoice\u202Efdp.exe\u0000\u0007report")
        assertThat(name).endsWith(".pdf")
        assertThat(name.contains('\u202E')).isFalse()
        assertThat(name.contains('\u0000')).isFalse()
        assertThat(name.contains('\u0007')).isFalse()
    }

    @Test
    fun avoidsDoubleExtensionsCaseInsensitively() {
        assertThat(SavedPageFilenamePolicy.pdfFilename("Annual Report.PDF")).isEqualTo("Annual Report.pdf")
        assertThat(SavedPageFilenamePolicy.htmlFilename("Page.HTML")).isEqualTo("Page.html")
    }

    @Test
    fun enforces255Utf8ByteLimitIncludingExtension() {
        val longUnicode = "文档报告🚀".repeat(80)
        val name = SavedPageFilenamePolicy.htmlFilename(longUnicode)
        assertThat(name).endsWith(".html")
        assertThat(name.toByteArray(Charsets.UTF_8).size).isAtMost(255)
    }

    @Test
    fun fallsBackForBlankTitlesAndMakesUniqueNames() {
        assertThat(SavedPageFilenamePolicy.pdfFilename("   ...  ")).isEqualTo("saved-page.pdf")
        assertThat(SavedPageFilenamePolicy.htmlFilename("Page", listOf("Page.html", "Page (2).html")))
            .isEqualTo("Page (3).html")
    }

    @Test
    fun fallbackStemUsesOnlyRedactedHostNeverQueryOrPath() {
        val stem = SavedPageFilenamePolicy.fallbackStem("https://example.com/private/path?token=secret123")
        assertThat(stem).contains("example.com")
        assertThat(stem).doesNotContain("token")
        assertThat(stem).doesNotContain("secret123")
        assertThat(stem).doesNotContain("private")
    }
}
