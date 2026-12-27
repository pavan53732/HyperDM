package com.hyperdm.core.userscript

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class UserscriptIncludePatternTest {

    private fun rule(raw: String): UserscriptIncludeRule {
        return when (val result = UserscriptIncludeRule.parse(raw)) {
            is UserscriptIncludePatternResult.Valid -> result.rule
            is UserscriptIncludePatternResult.Invalid -> throw AssertionError("Expected valid rule for $raw: ${result.detail}")
        }
    }

    private fun issue(raw: String): UserscriptIncludePatternIssue =
        when (val result = UserscriptIncludeRule.parse(raw)) {
            is UserscriptIncludePatternResult.Valid -> throw AssertionError("Expected invalid rule for $raw")
            is UserscriptIncludePatternResult.Invalid -> result.issue
        }

    private fun assertGlobMatch(raw: String, vararg urls: String) {
        val parsed = rule(raw)
        assertThat(parsed.kind).isEqualTo(UserscriptIncludeRule.Kind.GLOB)
        for (url in urls) assertWithMessage("$raw should match $url").that(parsed.matches(url)).isTrue()
    }

    private fun assertGlobNoMatch(raw: String, vararg urls: String) {
        val parsed = rule(raw)
        for (url in urls) assertWithMessage("$raw should not match $url").that(parsed.matches(url)).isFalse()
    }

    private fun assertRegexMatch(raw: String, vararg urls: String) {
        val parsed = rule(raw)
        assertThat(parsed.kind).isEqualTo(UserscriptIncludeRule.Kind.REGEX)
        for (url in urls) assertWithMessage("$raw should match $url").that(parsed.matches(url)).isTrue()
    }

    private fun assertRegexNoMatch(raw: String, vararg urls: String) {
        val parsed = rule(raw)
        for (url in urls) assertWithMessage("$raw should not match $url").that(parsed.matches(url)).isFalse()
    }

    @Test
    fun `glob star matches any sequence including slashes query and fragment`() {
        assertGlobMatch(
            "https://example.com/*",
            "https://example.com/",
            "https://example.com/a/b/c?x=1&y=2#top",
        )
        assertGlobNoMatch("https://example.com/*", "https://other.com/", "https://example.com.evil.test/")
    }

    @Test
    fun `glob question mark and other characters are literal`() {
        assertGlobMatch("https://example.com/?page=*", "https://example.com/?page=2", "https://example.com/?page=")
        assertGlobNoMatch("https://example.com/?page=*", "https://example.com/x?page=2", "https://example.com/")
        assertGlobMatch("https://example.com/a+b(c).html", "https://example.com/a+b(c).html")
        assertGlobNoMatch("https://example.com/a+b(c).html", "https://example.com/aab(c).html")
    }

    @Test
    fun `glob without wildcards requires an exact normalised url`() {
        assertGlobMatch("https://example.com/path", "https://example.com/path")
        assertGlobMatch("https://example.com/", "https://example.com", "https://example.com/")
        assertGlobNoMatch("https://example.com/path", "https://example.com/path?x=1", "https://example.com/path#frag")
    }

    @Test
    fun `glob is matched against the normalised url with lowercase scheme and host`() {
        assertGlobMatch("https://example.com/page", "HTTPS://EXAMPLE.COM/page")
        assertGlobNoMatch("https://example.com/page", "https://example.com/PAGE")
        assertGlobMatch("https://*.example.com/*", "https://sub.example.com/a", "https://a.b.example.com/a")
        assertGlobNoMatch("https://*.example.com/*", "https://badexample.com/a", "https://example.com/a")
        assertGlobMatch("http://example.com:8080/*", "http://example.com:8080/x")
        assertGlobNoMatch("http://example.com:8080/*", "http://example.com/x")
    }

    @Test
    fun `glob star alone matches every http url`() {
        assertGlobMatch("*", "http://a.test/", "https://b.test/x?y=1")
        assertGlobNoMatch("*", "ftp://a.test/", "not a url")
    }

    @Test
    fun `regex rule matches anywhere in the normalised url with javascript test semantics`() {
        val parsed = rule("""/^https:\/\/example\.com\/app\//""")
        assertThat(parsed.regexSource).isEqualTo("""^https:\/\/example\.com\/app\/""")
        assertThat(parsed.regexFlags).isEmpty()
        assertThat(parsed.matches("https://example.com/app/dashboard")).isTrue()
        assertThat(parsed.matches("https://example.com/other")).isFalse()
        assertRegexMatch("/example\\.com/", "https://example.com/x")
        assertRegexMatch("/user\\?id=[0-9]+/", "https://example.com/page?user?id=42&next=1")
        assertRegexNoMatch("/user\\?id=[0-9]+/", "https://example.com/page?user?id=abc")
    }

    @Test
    fun `regex flags are honoured and canonicalised`() {
        val parsed = rule("/EXAMPLE\\.COM/i")
        assertThat(parsed.regexFlags).isEqualTo("i")
        assertThat(parsed.matches("https://example.com/x")).isTrue()
        assertRegexNoMatch("/EXAMPLE\\.COM/", "https://example.com/x")

        val multi = rule("/^HTTPS:\\/\\/example\\.com\\/page$/mi")
        assertThat(multi.regexFlags).isEqualTo("im")
        assertThat(multi.matches("https://example.com/page")).isTrue()

        val dotAll = rule("""/foo.bar/s""")
        assertThat(dotAll.matches("https://example.com/fooXbar")).isTrue()
        val withDotAll = (UserscriptRegex.compile("foo.bar", "s") as UserscriptRegexResult.Valid).regex
        val withoutDotAll = (UserscriptRegex.compile("foo.bar", "") as UserscriptRegexResult.Valid).regex
        assertThat(withDotAll.containsMatch("foo\nbar")).isTrue()
        assertThat(withoutDotAll.containsMatch("foo\nbar")).isFalse()
    }

    @Test
    fun `escaped slashes inside regex rules are respected`() {
        val parsed = rule("""/a\/b/""")
        assertThat(parsed.kind).isEqualTo(UserscriptIncludeRule.Kind.REGEX)
        assertThat(parsed.regexSource).isEqualTo("""a\/b""")
        assertThat(parsed.matches("https://example.com/a/b")).isTrue()
    }

    @Test
    fun `unsafe regexes are rejected with typed errors`() {
        assertThat(issue("/(a+)+$/")).isEqualTo(UserscriptIncludePatternIssue.UNSAFE_REGEX)
        assertThat(issue("/(a*)*/")).isEqualTo(UserscriptIncludePatternIssue.UNSAFE_REGEX)
        assertThat(issue("/(a|a)+$/")).isEqualTo(UserscriptIncludePatternIssue.UNSAFE_REGEX)
        assertThat(issue("/(?:ab|ab|abc)*/")).isEqualTo(UserscriptIncludePatternIssue.UNSAFE_REGEX)
        assertThat(issue("/(a)\\1/")).isEqualTo(UserscriptIncludePatternIssue.UNSAFE_REGEX)
        assertThat(issue("/a{1001}/")).isEqualTo(UserscriptIncludePatternIssue.UNSAFE_REGEX)
        assertThat(issue("/a{1,5000}/")).isEqualTo(UserscriptIncludePatternIssue.UNSAFE_REGEX)

        val deep = "(".repeat(UserscriptLimits.MAX_REGEX_GROUP_DEPTH + 1) + "a" +
            ")".repeat(UserscriptLimits.MAX_REGEX_GROUP_DEPTH + 1)
        assertThat(issue("/$deep/")).isEqualTo(UserscriptIncludePatternIssue.UNSAFE_REGEX)
    }

    @Test
    fun `safe bounded regexes with alternation are accepted`() {
        assertRegexMatch("""/^https:\/\/example\.com\/(foo|bar)\/.*$/""", "https://example.com/foo/1", "https://example.com/bar/x")
        assertRegexNoMatch("""/^https:\/\/example\.com\/(foo|bar)\/.*$/""", "https://example.com/baz/1")
        assertRegexMatch("/https?:\\/\\/example\\.com\\//", "http://example.com/", "https://example.com/")
        assertRegexMatch("/colou?r/", "https://example.com/color", "https://example.com/colour")
    }

    @Test
    fun `invalid regex syntax and flags are rejected`() {
        assertThat(issue("/(/")).isEqualTo(UserscriptIncludePatternIssue.INVALID_REGEX)
        assertThat(issue("/[a-/")).isEqualTo(UserscriptIncludePatternIssue.INVALID_REGEX)
        assertThat(issue("//")).isEqualTo(UserscriptIncludePatternIssue.INVALID_REGEX)
        assertThat(issue("/abc/g")).isEqualTo(UserscriptIncludePatternIssue.INVALID_REGEX_FLAGS)
        assertThat(issue("/abc/u")).isEqualTo(UserscriptIncludePatternIssue.INVALID_REGEX_FLAGS)
        assertThat(issue("/abc/x")).isEqualTo(UserscriptIncludePatternIssue.INVALID_REGEX_FLAGS)
        assertThat(issue("/abc/imsx")).isEqualTo(UserscriptIncludePatternIssue.INVALID_REGEX_FLAGS)
    }

    @Test
    fun `empty and oversized patterns and invalid characters are rejected`() {
        assertThat(issue("")).isEqualTo(UserscriptIncludePatternIssue.EMPTY)
        assertThat(issue("*" + "a".repeat(UserscriptLimits.MAX_PATTERN_LENGTH)))
            .isEqualTo(UserscriptIncludePatternIssue.TOO_LONG)
        assertThat(issue("https://example.com/a b")).isEqualTo(UserscriptIncludePatternIssue.INVALID_CHARACTER)
        assertThat(issue("https://example.com/a\u0000b")).isEqualTo(UserscriptIncludePatternIssue.INVALID_CHARACTER)
        val longRegex = "/" + "a".repeat(UserscriptLimits.MAX_REGEX_LENGTH + 1) + "/"
        assertThat(issue(longRegex)).isEqualTo(UserscriptIncludePatternIssue.TOO_LONG)
    }

    @Test
    fun `rule metadata is exposed for install review`() {
        assertThat(rule("https://example.com/*").raw).isEqualTo("https://example.com/*")
        assertThat(rule("https://example.com/*").regexSource).isNull()
        assertThat(rule("https://example.com/*").regexFlags).isNull()
        assertThat(rule("/abc/i").raw).isEqualTo("/abc/i")
    }
}
