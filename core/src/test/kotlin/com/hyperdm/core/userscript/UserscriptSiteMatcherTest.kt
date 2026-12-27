package com.hyperdm.core.userscript

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class UserscriptSiteMatcherTest {

    private fun parseOk(source: String): UserscriptManifest = when (val result = UserscriptHeaderParser.parse(source)) {
        is UserscriptParseResult.Success -> result.manifest
        is UserscriptParseResult.Failure -> throw AssertionError("Expected success but got ${result.errors}")
    }

    private fun header(vararg lines: String): String = buildString {
        appendLine("// ==UserScript==")
        appendLine("// @name Matcher")
        for (line in lines) appendLine("// $line")
        appendLine("// ==/UserScript==")
    }

    @Test
    fun `script without match or include targets runs nowhere`() {
        val manifest = parseOk(header("@exclude https://example.com/*"))
        assertThat(UserscriptSiteMatcher.from(manifest).hasIncludeTargets).isFalse()
        assertThat(manifest.matchesUrl("https://example.com/page")).isFalse()
        assertThat(manifest.matchesUrl("https://anything.test/")).isFalse()
    }

    @Test
    fun `match patterns select pages and exclude-match always wins`() {
        val manifest = parseOk(
            header(
                "@match *://*.example.com/*",
                "@exclude-match https://admin.example.com/*",
            ),
        )
        val matcher = UserscriptSiteMatcher.from(manifest)
        assertThat(matcher.hasIncludeTargets).isTrue()
        assertThat(matcher.hasExclusions).isTrue()
        assertThat(manifest.matchesUrl("https://example.com/page")).isTrue()
        assertThat(manifest.matchesUrl("http://www.example.com/page")).isTrue()
        assertThat(manifest.matchesUrl("https://admin.example.com/page")).isFalse()
        assertThat(manifest.matchesUrl("https://other.test/")).isFalse()
    }

    @Test
    fun `include globs and regexes select pages and exclude rules override them`() {
        val manifest = parseOk(
            header(
                "@include https://example.com/app/*",
                "@include /https:\\/\\/example\\.com\\/docs\\//",
                "@exclude https://example.com/app/private/*",
                "@exclude /\\/logout/",
            ),
        )
        assertThat(manifest.matchesUrl("https://example.com/app/home")).isTrue()
        assertThat(manifest.matchesUrl("https://example.com/docs/guide")).isTrue()
        assertThat(manifest.matchesUrl("https://example.com/app/private/settings")).isFalse()
        assertThat(manifest.matchesUrl("https://example.com/app/logout")).isFalse()
        assertThat(manifest.matchesUrl("https://example.com/other")).isFalse()
    }

    @Test
    fun `match and include targets are combined`() {
        val manifest = parseOk(
            header(
                "@match https://a.test/*",
                "@include https://b.test/*",
                "@exclude-match https://b.test/blocked*",
            ),
        )
        assertThat(manifest.matchesUrl("https://a.test/anything")).isTrue()
        assertThat(manifest.matchesUrl("https://b.test/ok")).isTrue()
        assertThat(manifest.matchesUrl("https://b.test/blocked-path")).isFalse()
        assertThat(manifest.matchesUrl("https://c.test/")).isFalse()
    }

    @Test
    fun `non http pages and malformed urls never match`() {
        val manifest = parseOk(header("@match *://*/*"))
        assertThat(manifest.matchesUrl("about:blank")).isFalse()
        assertThat(manifest.matchesUrl("file:///sdcard/page.html")).isFalse()
        assertThat(manifest.matchesUrl("ftp://example.com/")).isFalse()
        assertThat(manifest.matchesUrl("")).isFalse()
        assertThat(manifest.matchesUrl("not a url")).isFalse()
    }

    @Test
    fun `exclusion only manifests parse and report no positive targets`() {
        val manifest = parseOk(
            header(
                "@exclude https://skip.test/*",
                "@exclude-match https://skip2.test/*",
            ),
        )
        val matcher = UserscriptSiteMatcher.from(manifest)
        assertThat(matcher.hasIncludeTargets).isFalse()
        assertThat(matcher.hasExclusions).isTrue()
        assertThat(matcher.matches("https://skip.test/page")).isFalse()
    }
}
